import Foundation

/// The phone call and AVAudioSession notifications may arrive in either order.
/// No call identity or audio content is retained.
struct ProjectionAudioGate {
    private(set) var callActive = false
    private(set) var interrupted = false
    var busy: Bool { callActive || interrupted }

    enum Event { case call(Bool), interruption(Bool) }

    /// True only on the transition back to an available session.
    mutating func accept(_ event: Event) -> Bool {
        let wasBusy = busy
        switch event {
        case .call(let active): callActive = active
        case .interruption(let active): interrupted = active
        }
        return wasBusy && !busy
    }
}

/// A reconnect belongs to the same user-initiated projection.
struct ProjectionFullscreenRequest {
    private var pending = false

    mutating func start(enabled: Bool, reconnecting: Bool) {
        if !reconnecting { pending = enabled }
    }

    mutating func cancel() { pending = false }

    mutating func takeIfReady(foreground: Bool, unobstructed: Bool) -> Bool {
        guard pending, foreground else { return false }
        pending = false
        return unobstructed
    }
}

enum LocalProjectionCompatibility {
    case warnBeforeUpgrade, unsupported, unverified

    static func policy(_ version: OperatingSystemVersion) -> Self {
        if version.majorVersion == 27 && version.minorVersion == 4 { return .unsupported }
        if version.majorVersion < 27 || (version.majorVersion == 27 && version.minorVersion < 4) {
            return .warnBeforeUpgrade
        }
        return .unverified
    }
}

/// Use monotonic time. Duplicate battery notifications must not postpone a stop.
struct InstrumentPowerPolicy {
    static let delays = [5, 10, 30, 60]
    private var wasPowered = false
    private var unpluggedAt: TimeInterval?

    mutating func remaining(powered: Bool?, delay: Int, now: TimeInterval) -> TimeInterval? {
        if powered == true {
            wasPowered = true
            unpluggedAt = nil
        }
        guard powered == false, wasPowered else {
            unpluggedAt = nil
            return nil
        }
        let start = unpluggedAt ?? now
        unpluggedAt = start
        let seconds = Self.delays.contains(delay) ? delay : 5
        return max(0, start + Double(seconds) - now)
    }

    static func permitsLock(enabled: Bool, backgroundReady: Bool, firstVideo: TimeInterval?, now: TimeInterval) -> Bool {
        guard enabled, backgroundReady, let firstVideo else { return false }
        return now - firstVideo >= 30
    }
}

/// Only closed-set events and numeric telemetry leave the live session. No frame, SSID,
/// target address, imported profile name, or raw log message belongs in this record.
final class ProjectionJournal {
    enum Event: String {
        case starting, listening, endpoint, requested, control, keyframe
        case negotiated, encoded, sent, disconnected, recovering, transportFailed, noWiFi, blankMap, staleSource
    }
    struct Audio: Codable {
        var calls = 0
        var interruptions = 0
        var routeChanges = 0
        var lastBusyMilliseconds: Int?
    }

    struct Entry: Codable {
        var output: Int
        var build: String
        var system: String
        var started: Date
        var elapsed = 0
        var background = false
        var warnings = 0
        var peakMiB = 0
        var lastMiB = 0
        var events: [String: Int] = [:]
        var last = ""
        // Optional for compatibility with entries persisted by 1.4.0.
        var audio: Audio?
        var mode: String?
        var video: String?
        var lastProblem: String?
        var report: String {
            let counts = audio.map { audio in
                let duration = audio.lastBusyMilliseconds.map { "\($0) ms" } ?? "—"
                return "中断开始 \(audio.interruptions) 次 · 通话开始 \(audio.calls) 次 · 输出类型变化 \(audio.routeChanges) 次 · 最近一次音频占用时长 \(duration)"
            } ?? "未记录音频统计"
            let problem = lastProblem.map { "\($0) +\(events[$0] ?? 0) ms" } ?? "未记录"
            return """
            \(started) · 构建 \(build) · 输出编号 \(output) · \(mode ?? "—")
            初始画布 \(video ?? "—") · 已记录 \(elapsed) 秒 · 内存峰值 \(peakMiB) MiB
            最后阶段 \(last) · 最近异常 \(problem)
            \(counts)
            """
        }
        var summary: String {
            let marks = events.sorted { $0.value < $1.value }.map { "\($0.key)=\($0.value)ms" }.joined(separator: " ")
            return "\(started) · \(system) · build=\(build) output=\(output) +\(elapsed)s bg=\(background) memory=\(lastMiB)MiB peak=\(peakMiB)MiB warnings=\(warnings) last=\(last) · \(marks)"
        }
    }

    private let defaults: UserDefaults
    private static let key = "projection.active.v1"
    private static let completedKey = "projection.completed.v1"
    private var busySince: TimeInterval?
    static func exportSummary(defaults: UserDefaults = .standard) -> String {
        for (key, state) in [(Self.key, "进行中"), (completedKey, "已结束"), ("projection.interrupted.v1", "未记录正常结束")] {
            guard let data = defaults.data(forKey: key),
                  let value = try? JSONDecoder().decode(Entry.self, from: data) else { continue }
            return "===== 最近一次本机投屏（" + state + "，可能与所选历史日志不同）=====\n" + value.report + "\n\n"
        }
        return ""
    }
    private let interruptedKey = "projection.interrupted.v1"
    private var origin: TimeInterval = 0
    private var entry: Entry?
    var currentSummary: String? { entry?.summary }
    private(set) var previous: Entry?

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        if let last = defaults.data(forKey: Self.key) {
            defaults.removeObject(forKey: Self.completedKey)
            defaults.set(last, forKey: interruptedKey)
            defaults.removeObject(forKey: Self.key)
        }
        previous = defaults.data(forKey: interruptedKey).flatMap { try? JSONDecoder().decode(Entry.self, from: $0) }
    }

    func begin(output: Int, build: String, system: String, mode: String? = nil, video: String? = nil) {
        busySince = nil
        origin = ProcessInfo.processInfo.systemUptime
        entry = Entry(output: output, build: build, system: system, started: Date())
        entry?.audio = Audio()
        entry?.mode = mode
        entry?.video = video
        mark(.starting)
    }
    func routeChanged() {
        guard var value = entry else { return }
        value.audio?.routeChanges += 1
        save(value)
    }

    func audioChanged(from old: ProjectionAudioGate, to new: ProjectionAudioGate,
                      now: TimeInterval = ProcessInfo.processInfo.systemUptime) {
        guard var value = entry, old.callActive != new.callActive || old.interrupted != new.interrupted else { return }
        if !old.callActive && new.callActive { value.audio?.calls += 1 }
        if !old.interrupted && new.interrupted { value.audio?.interruptions += 1 }
        if !old.busy && new.busy { busySince = now }
        if !new.busy, let start = busySince {
            value.audio?.lastBusyMilliseconds = Int(max(0, now - start) * 1000)
            busySince = nil
        }
        save(value)
    }

    func mark(_ event: Event) {
        guard var value = entry, value.last != event.rawValue else { return }
        if [.disconnected, .transportFailed, .noWiFi, .blankMap, .staleSource].contains(event) {
            value.lastProblem = event.rawValue
        }
        value.last = event.rawValue
        value.events[value.last] = Int((ProcessInfo.processInfo.systemUptime - origin) * 1000)
        save(value)
    }
    func sample(background: Bool, memory: Int?, warning: Bool = false) {
        guard var value = entry else { return }
        value.background = background
        if warning { value.warnings += 1 }
        if let memory {
            value.lastMiB = memory
            value.peakMiB = max(value.peakMiB, memory)
        }
        save(value)
    }
    private func save(_ value: Entry) {
        var current = value
        current.elapsed = Int(ProcessInfo.processInfo.systemUptime - origin)
        entry = current
        if let data = try? JSONEncoder().encode(current) { defaults.set(data, forKey: Self.key) }
    }
    func end() -> String? {
        guard var current = entry else { return nil }
        current.elapsed = Int(ProcessInfo.processInfo.systemUptime - origin)
        if let data = try? JSONEncoder().encode(current) { defaults.set(data, forKey: Self.completedKey) }
        entry = nil
        defaults.removeObject(forKey: Self.key)
        return current.summary
    }
    func clearPrevious() {
        previous = nil
        defaults.removeObject(forKey: Self.completedKey)
        defaults.removeObject(forKey: interruptedKey)
    }
}

/// Only used by the opt-in NWT150 map recovery. A static navigation screen with
/// texture or color does not qualify. Store consecutive results, never pixels.
struct BlankMapMonitor {
    enum Action { case none, refresh, recover }
    private var sampledAt: TimeInterval?
    private var consecutive = 0
    private var finished = false

    mutating func sample(at now: TimeInterval, isUniform: () -> Bool) -> Action {
        guard !finished else { return .none }
        if let sampledAt {
            guard now - sampledAt >= 1 else { return .none }
            if now - sampledAt > 3 { consecutive = 0 }
        }
        sampledAt = now
        consecutive = isUniform() ? consecutive + 1 : 0
        if consecutive == 3 { return .refresh }
        if consecutive == 7 {
            finished = true
            return .recover
        }
        return .none
    }

    static func looksBlank(width: Int, height: Int, stride: Int, bgra: UnsafePointer<UInt8>) -> Bool {
        guard width >= 64, height >= 64, stride >= width * 4 else { return false }
        var darkest = 255, lightest = 0
        // Sample the map interior, excluding the dock, banners and status bar.
        for y in 6..<26 {
            let row = bgra.advanced(by: (y * height / 32) * stride)
            for x in 12..<52 {
                let i = (x * width / 64) * 4
                let b = Int(row[i]), g = Int(row[i + 1]), r = Int(row[i + 2])
                darkest = min(darkest, r, g, b)
                lightest = max(lightest, r, g, b)
                if lightest - darkest > 12 || lightest > 235 { return false }
            }
        }
        return true
    }
}
