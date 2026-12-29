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

/// Only closed-set events and numeric telemetry leave the live session. No frame, SSID,
/// target address, imported profile name, or raw log message belongs in this record.
final class ProjectionJournal {
    enum Event: String {
        case starting, listening, endpoint, requested, control, keyframe
        case negotiated, encoded, sent, disconnected, recovering, transportFailed, noWiFi, blankMap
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
        var summary: String {
            let marks = events.sorted { $0.value < $1.value }.map { "\($0.key)=\($0.value)ms" }.joined(separator: " ")
            return "\(started) · \(system) · build=\(build) output=\(output) +\(elapsed)s bg=\(background) memory=\(lastMiB)MiB peak=\(peakMiB)MiB warnings=\(warnings) last=\(last) · \(marks)"
        }
    }

    private let defaults: UserDefaults
    private let key = "projection.active.v1"
    private let interruptedKey = "projection.interrupted.v1"
    private var origin: TimeInterval = 0
    private var entry: Entry?
    var currentSummary: String? { entry?.summary }
    private(set) var previous: Entry?

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        if let last = defaults.data(forKey: key) {
            defaults.set(last, forKey: interruptedKey)
            defaults.removeObject(forKey: key)
        }
        previous = defaults.data(forKey: interruptedKey).flatMap { try? JSONDecoder().decode(Entry.self, from: $0) }
    }

    func begin(output: Int, build: String, system: String) {
        origin = ProcessInfo.processInfo.systemUptime
        entry = Entry(output: output, build: build, system: system, started: Date())
        mark(.starting)
    }
    func mark(_ event: Event) {
        guard var value = entry, value.last != event.rawValue else { return }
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
        if let data = try? JSONEncoder().encode(current) { defaults.set(data, forKey: key) }
    }
    func end() -> String? {
        guard let current = entry else { return nil }
        entry = nil
        defaults.removeObject(forKey: key)
        return current.summary
    }
    func clearPrevious() {
        previous = nil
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
