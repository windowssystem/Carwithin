// SPDX-License-Identifier: GPL-3.0-or-later
// Native event/video session adapted from PlayPort's AirPlaySession and media engine.
import Foundation
import CryptoKit
import AVFoundation

/// Runs on the receiver queue. Only count the stream actually passed to external outputs.
/// A static map may legitimately be quiet. Bound requests and never restart the session here.
struct BackgroundVideoProgress {
    private(set) var lastFrame: TimeInterval?
    private(set) var map = false
    private(set) var attempts = 0
    private var nextCheck: TimeInterval = .infinity
    private var awaitingFrame = false

    mutating func begin(now: TimeInterval) {
        attempts = 0
        nextCheck = now + 5
        awaitingFrame = false
    }

    mutating func end() {
        nextCheck = .infinity
        awaitingFrame = false
    }

    mutating func received(map: Bool, now: TimeInterval) -> Bool {
        let resumed = awaitingFrame && self.map == map
        self.map = map
        lastFrame = now
        awaitingFrame = false
        return resumed
    }

    mutating func needsKeyFrame(map: Bool, now: TimeInterval) -> Bool {
        guard attempts < 3, now >= nextCheck, let lastFrame, now - lastFrame >= 5,
              self.map == map else { return false }
        attempts += 1
        nextCheck = now + (attempts == 1 ? 10 : 20)
        awaitingFrame = true
        return true
    }
}

final class CarPlayMediaSession {
    var projectedVideo = BackgroundVideoProgress()
    /// Shared by media instances on one pair-verified RTSP connection, including full TEARDOWN.
    final class VerifiedMediaStreams {
        enum Refusal: Error { case reusedID, exhausted }
        private var screenIDs: Set<UInt64> = []
        private var eventAccepted = false
        func claimEvent() -> Bool {
            guard !eventAccepted else { return false }
            eventAccepted = true
            return true
        }
        func checkScreenID(_ id: UInt64) throws {
            guard !screenIDs.contains(id) else { throw Refusal.reusedID }
            // Bound storage per verified control session without evicting retired IDs.
            guard screenIDs.count < 4096 else { throw Refusal.exhausted }
        }
        func rememberScreenID(_ id: UInt64) { screenIDs.insert(id) }
    }
    private let queue: DispatchQueue
    private let verifiedStreams: VerifiedMediaStreams?
    private let tracksOpeningPicture: Bool
    private let useUptimeClock: Bool
    private let secret: SymmetricKey
    private let peerAddress: String
    private var eventListener: MediaTCPListener?
    // Protocol reference: xmz28/DiPlay-Android 43963bb, CarPlayClusterDisplay.
    static let mapUUID = "b7e6c5a0-2222-4000-8000-000000000002"
    private var mapListener: MediaTCPListener?
    private var mapConnection: MediaTCPConnection?
    private var mapID: UInt64?
    private var lastMapRequest = -Double.infinity
    // Only the 450RR H.264 receiver opts in. Nil epoch means this output no longer accepts input.
    var koveMapInputEpoch: (() -> UInt64?)?
    private var mapRetry: (epoch: UInt64, timer: DispatchSourceTimer)?
    var browserScreens: BrowserScreenRouter?
    var onResumeBrowserMain: (() -> Void)?
    private var videoListener: MediaTCPListener?
    private var event: MediaTCPConnection?
    private var video: MediaTCPConnection?
    private var timing: MediaTiming?
    private var audio: [Int: CarPlayAudio] = [:]
    private var hadAudio = false
    private let audioEnabled: Bool
    private let hevc: Bool
    private var eventCipher: ControlCipher?
    private var eventParser = RTSPParser(allowResponses: true)
    private var screen: ScreenStream?
    private var screenConnectionID: UInt64?
    private var cseq = 0
    private var videoPackets = 0
    private var videoBytes = 0
    private(set) var videoSourceID: UUID?
    private(set) var videoSourceActive = false
    // Diagnostic milestones only. A TCP connection never implies Pair-Verify succeeded.
    enum StartupMilestone: Int {
        case controlTCP, record, screenSetup, videoTCP
    }
    var onStartupMilestone: ((StartupMilestone) -> Void)?
    var onLog: ((String) -> Void)?
    var onBrowserAudio: ((Int, AVAudioPCMBuffer, UInt64) -> Void)?
    var onVideo: ((Data, VideoCodec) -> Void)?
    /// Queue-confined source lifecycle. No timer: a quiet TCP stream can be a static page.
    /// Consumers opt in; existing output transports keep their current stop policies.
    var onVideoSourceState: ((UUID, Bool) -> Void)?
    init(queue: DispatchQueue, secret: SymmetricKey, peerAddress: String, audioEnabled: Bool, hevc: Bool,
         verifiedStreams: VerifiedMediaStreams? = nil, tracksOpeningPicture: Bool = false,
         useUptimeClock: Bool = false) {
        self.useUptimeClock = useUptimeClock
        self.queue = queue; self.secret = secret; self.peerAddress = peerAddress
        self.audioEnabled = audioEnabled; self.hevc = hevc
        self.verifiedStreams = verifiedStreams
        self.tracksOpeningPicture = verifiedStreams != nil || tracksOpeningPicture
    }
    func setup(_ data: Data) throws -> Data {
        guard let values = try PropertyListSerialization.propertyList(from: data, format: nil) as? [String: Any] else {
            throw ProtocolError.malformed(CWL("SETUP 属性列表"))
        }
        onLog?(CWL("SETUP 字段：{1}", [String(describing: values.keys.sorted().joined(separator: ", "))]))
        var response: [String: Any] = [:]
        if let streams = values["streams"] as? [[String: Any]] {
            var replies: [[String: Any]] = []
            for stream in streams {
                guard let type = stream["type"] as? NSNumber else { throw ProtocolError.malformed(CWL("媒体流类型")) }
                onLog?(CWL("已请求媒体流 {1}，音频格式 {2}", [String(describing: type), String(describing: (stream["audioFormat"] as? NSNumber)?.stringValue ?? CWL("无"))]))
                if [100, 101, 102].contains(type.intValue), audioEnabled {
                    guard eventListener != nil, let connectionID = stream["streamConnectionID"] as? NSNumber,
                          let bits = stream["audioFormat"] as? NSNumber else { throw ProtocolError.malformed(CWL("音频 SETUP 字段")) }
                    let format = try ReceiverAudioFormat(bits: bits.uint64Value)
                    let audioType = (stream["audioType"] as? String ?? "").lowercased()
                    let requestsMicrophone = type.intValue == 100 && ["telephony", "speechrecognition", "default"].contains(audioType)
                        && ((stream["input"] as? Bool) == true || (stream["dataPort"] as? NSNumber)?.intValue ?? 0 > 0)
                    let microphonePort = requestsMicrophone ? (stream["dataPort"] as? NSNumber).flatMap { UInt16(exactly: $0.intValue) }.flatMap { $0 > 0 ? $0 : nil } : nil
                    audio.removeValue(forKey: type.intValue)?.stop()
                    let output = try CarPlayAudio(secret: secret, peerAddress: peerAddress,
                        connectionID: connectionID.uint64Value, format: format, microphonePort: microphonePort)
                    output.onLog = { [weak self] in self?.onLog?($0) }
                    // Keep calls and Siri on the iPhone; only intended playback goes to LAN viewers.
                    if let onBrowserAudio, !requestsMicrophone, !["telephony", "speechrecognition"].contains(audioType) {
                        let streamType = type.intValue
                        output.onBrowserAudio = { buffer, stamp in onBrowserAudio(streamType, buffer, stamp) }
                    }
                    audio[type.intValue] = output
                    hadAudio = true
                    replies.append(["type": type, "dataPort": output.dataPort, "controlPort": output.controlPort,
                                    "streamConnectionID": connectionID])
                    onLog?(CWL("音频流 {1} 已就绪：{2} {3} Hz / {4} 声道", [String(describing: type), String(describing: format.name), String(describing: format.sampleRate), String(describing: format.channels)]))
                    continue
                }
                guard type.intValue == 110 || (type.intValue == 111 && browserScreens != nil && verifiedStreams != nil), let connectionID = stream["streamConnectionID"] as? NSNumber,
                      verifiedStreams == nil || (CFGetTypeID(connectionID) == CFNumberGetTypeID() && !CFNumberIsFloatType(connectionID)) else {
                    throw ProtocolError.malformed(CWL("不支持的媒体流类型 {1}", [String(describing: type)]))
                }
                guard eventListener != nil else { throw ProtocolError.malformed(CWL("初始 SETUP 前请求了屏幕流")) }
                if type.intValue == 111 {
                    replies.append(["type": 111, "dataPort": try setupMap(connectionID.uint64Value)])
                    continue
                }
                replies.append(["type": 110, "dataPort": try setupScreen(connectionID.uint64Value)])
                onStartupMilestone?(.screenSetup)
            }
            response["streams"] = replies
        } else {
            guard eventListener == nil else { throw ProtocolError.malformed(CWL("重复的初始 SETUP")) }
            let timingPort = (values["timingPort"] as? NSNumber)?.intValue ?? 0
            guard (0...65535).contains(timingPort) else { throw ProtocolError.malformed(CWL("时钟同步端口")) }
            timing = try MediaTiming(queue: queue, peerAddress: peerAddress, peerPort: UInt16(timingPort),
                                     useUptimeClock: useUptimeClock)
            if useUptimeClock {
                onLog?("本机 iOS 16 对时采用系统运行时间")
                timing?.onClockMapped = { [weak self] in self?.onLog?("本机 iOS 16 已完成首次对时") }
            }
            let listener = try MediaTCPListener(queue: queue, peerAddress: peerAddress); eventListener = listener
            listener.onConnection = { [weak self, weak listener] connection in
                guard let self else { return }
                guard self.verifiedStreams == nil || self.eventListener === listener else { connection.stop(); return }
                self.acceptEvent(connection)
            }
            if let proposed = values["features"] as? [String] {
                onLog?(CWL("iPhone 提议的会话功能：{1}", [String(describing: proposed.joined(separator: ", "))]))
            }
            var features = hevc ? ["hevc", "viewAreas"] : ["viewAreas"]
            if browserScreens != nil && verifiedStreams != nil { features.append("altScreen") }
            response = ["eventPort": listener.port, "timingPort": timing!.port, "enabledFeatures": features]
            onLog?(CWL("事件/时钟同步监听器已就绪：{1}/{2}", [String(describing: listener.port), String(describing: timing!.port)]))
        }
        return try PropertyListSerialization.data(fromPropertyList: response, format: .binary, options: 0)
    }

    private func setupMap(_ id: UInt64) throws -> UInt16 {
        guard let verifiedStreams else { throw ProtocolError.malformed("altScreen") }
        if mapID == id, let mapListener { return mapListener.port }
        try verifiedStreams.checkScreenID(id)
        let listener = try MediaTCPListener(queue: queue, peerAddress: peerAddress)
        verifiedStreams.rememberScreenID(id)
        stopMap()
        mapID = id
        mapListener = listener
        listener.onConnection = { [weak self, weak listener] connection in
            guard let self, let listener, self.mapListener === listener, self.mapConnection == nil else {
                connection.stop(); return
            }
            let screen = ScreenStream(secret: self.secret, connectionID: id)
            self.mapConnection = connection
            connection.reportsTerminalState = true
            connection.onBytes = { [weak self, weak connection] bytes in
                guard let self, let connection, self.mapConnection === connection else { return }
                for unit in try screen.append(bytes) {
                    self.browserScreens?.receive(unit, codec: screen.codec, map: true)
                }
                if self.mapRetry != nil, self.browserScreens?.needsMapOpening == false { self.cancelMapRetry() }
            }
            connection.onClose = { [weak self, weak connection] _ in
                guard let self, let connection, self.mapConnection === connection else { return }
                self.stopMap()
            }
            connection.start()
            self.onLog?("副屏 111 已连接，等待地图关键帧")
            if self.koveMapInputEpoch != nil { self.startMapRetryIfNeeded() }
            else { self.retryMapOpening(on: connection) }
        }
        return listener.port
    }

    private func retryMapOpening(on connection: MediaTCPConnection) {
        for delay in [1, 3, 6] {
            queue.asyncAfter(deadline: .now() + .seconds(delay)) { [weak self, weak connection] in
                guard let self, let connection, self.mapConnection === connection,
                      self.browserScreens?.showingMap == false else { return }
                self.requestMapKeyFrame()
            }
        }
    }

    private func cancelMapRetry() {
        mapRetry?.timer.cancel()
        mapRetry = nil
    }

    // A single timer per active instrument pair. Schedule from the last tick so app
    // suspension never produces a burst of overdue commands on resume.
    private func startMapRetryIfNeeded() {
        guard videoSourceActive, let connection = mapConnection, hasEventChannel,
              browserScreens?.needsMapOpening == true, let epoch = koveMapInputEpoch?(),
              mapRetry?.epoch != epoch else { return }
        // The previous pair's last request must not throttle this handshake's first one.
        if mapRetry != nil { lastMapRequest = -.infinity }
        cancelMapRetry()
        let timer = DispatchSource.makeTimerSource(queue: queue)
        mapRetry = (epoch, timer)
        // Immediate, then at 1, 3, 6, 10, 15, 20 seconds, then every 10 seconds.
        var gaps = [2, 3, 4, 5, 5].makeIterator()
        timer.setEventHandler { [weak self, weak connection] in
            guard let self, let connection, self.mapConnection === connection,
                  let retry = self.mapRetry, retry.epoch == epoch else { return }
            guard self.videoSourceActive, self.hasEventChannel, self.koveMapInputEpoch?() == epoch,
                  self.browserScreens?.needsMapOpening == true else {
                self.cancelMapRetry()
                return
            }
            retry.timer.schedule(deadline: .now() + .seconds(gaps.next() ?? 10))
            self.requestMapKeyFrame()
        }
        timer.schedule(deadline: .now() + .seconds(1))
        timer.resume()
        requestMapKeyFrame()
    }

    /// A decoder tied to 110 may start after 111's only configuration and opening IDR.
    /// Keep 111 selected while waiting for a fresh picture from that display.
    @discardableResult func recoverMapIfSelected() -> Bool {
        guard videoSourceActive, mapConnection != nil, let router = browserScreens,
              koveMapInputEpoch?() != nil else { return false }
        if router.beginMapOpening() { onLog?("副屏 111 等待新的地图关键帧") }
        startMapRetryIfNeeded()
        // While 111 has not produced any picture, keep 110's fallback recovery too.
        return router.showingMap
    }

    @discardableResult func requestMapKeyFrame() -> Bool {
        let now = ProcessInfo.processInfo.systemUptime
        guard mapConnection != nil, now - lastMapRequest >= 0.5,
              sendCommand(["type": "forceKeyFrame", "params": ["uuid": Self.mapUUID]], label: "副屏关键帧") else { return false }
        lastMapRequest = now
        return true
    }

    private func stopMap(resume: Bool = true) {
        cancelMapRetry()
        let connection = mapConnection, listener = mapListener
        mapConnection = nil; mapListener = nil; mapID = nil; lastMapRequest = -.infinity
        connection?.stop(); listener?.stop()
        if browserScreens?.endMap() == true, resume {
            onLog?("副屏已断开，等待主屏关键帧")
            onResumeBrowserMain?()
        }
    }

    private func setupScreen(_ id: UInt64) throws -> UInt16 {
        guard let verifiedStreams else { return try setupLegacyScreen(id) }
        // A repeated SETUP for the live stream may reuse its reply, never a fresh cipher.
        if screenConnectionID == id, let videoListener { return videoListener.port }
        try verifiedStreams.checkScreenID(id)
        let listener = try MediaTCPListener(queue: queue, peerAddress: peerAddress)
        verifiedStreams.rememberScreenID(id)
        stopVideoSource()
        let sourceID = UUID()
        videoListener = listener; videoSourceID = sourceID; screenConnectionID = id
        listener.onConnection = { [weak self, weak listener] connection in
            guard let self, let listener, self.videoListener === listener, self.video == nil else { connection.stop(); return }
            self.acceptVideo(connection, id: id, sourceID: sourceID)
        }
        onLog?(CWL("视频监听器已在端口 {1} 就绪", [String(describing: listener.port)]))
        return listener.port
    }

    private func setupLegacyScreen(_ id: UInt64) throws -> UInt16 {
        video?.stop(); video = nil; videoListener?.stop()
        screen = ScreenStream(secret: secret, connectionID: id, tracksOpeningPicture: tracksOpeningPicture)
        videoPackets = 0
        videoBytes = 0
        let listener = try MediaTCPListener(queue: queue, peerAddress: peerAddress); videoListener = listener
        listener.onConnection = { [weak self] connection in
            guard let self, self.video == nil else { connection.stop(); return }
            self.videoBytes = 0
            self.videoPackets = 0
            self.video = connection; self.onLog?(CWL("视频 TCP 通道已连接"))
            self.onStartupMilestone?(.videoTCP)
            connection.onBytes = { [weak self] bytes in
                guard let self, let screen = self.screen else { return }
                self.videoBytes += bytes.count
                do {
                    for unit in try screen.append(bytes) {
                        self.videoPackets += 1
                        if self.videoPackets <= 2 {
                            self.onLog?(CWL("已解码 {1} 访问单元 {2}（{3} 字节）", [String(describing: screen.codec.displayName), String(describing: self.videoPackets), String(describing: unit.count)]))
                        }
                        self.onVideo?(unit, screen.codec)
                    }
                } catch { self.onLog?(CWL("视频数据被拒绝：{1}", [String(describing: error)])); throw error }
            }
            connection.onClose = { [weak self] _ in self?.video = nil; self?.onLog?(CWL("视频通道已关闭")) }
            connection.start()
            self.armFirstVideoRecovery()
        }
        onLog?(CWL("视频监听器已在端口 {1} 就绪", [String(describing: listener.port)]))
        return listener.port
    }

    private func acceptVideo(_ connection: MediaTCPConnection, id: UInt64, sourceID: UUID) {
        let screen = ScreenStream(secret: secret, connectionID: id)
        self.screen = screen; video = connection
        connection.reportsTerminalState = true
        videoBytes = 0; videoPackets = 0
        onLog?(CWL("视频 TCP 通道已连接"))
        onStartupMilestone?(.videoTCP)
        videoSourceActive = true
        onVideoSourceState?(sourceID, true)
        if koveMapInputEpoch != nil { recoverMapIfSelected() }
        connection.onBytes = { [weak self, weak connection] bytes in
            guard let self, let connection, self.video === connection else { return }
            self.videoBytes += bytes.count
            do {
                for unit in try screen.append(bytes) {
                    self.videoPackets += 1
                    if self.videoPackets <= 2 {
                        self.onLog?(CWL("已解码 {1} 访问单元 {2}（{3} 字节）", [screen.codec.displayName, String(self.videoPackets), String(unit.count)]))
                    }
                    self.onVideo?(unit, screen.codec)
                }
            } catch { self.onLog?(CWL("视频数据被拒绝：{1}", [String(describing: error)])); throw error }
        }
        connection.onClose = { [weak self, weak connection] reason in
            guard let self, let connection, self.video === connection else { return }
            let framing = screen.finish()
            switch reason {
            case .rejectedInput: self.onLog?("CarPlay screen: rejected record; waiting for new SETUP")
            case .ioError(let code): self.onLog?("CarPlay screen: TCP error \(code), partial=\(framing == .partialRecord); waiting for new SETUP")
            case .eof: self.onLog?(framing == .partialRecord ? "CarPlay screen: EOF inside record; waiting for new SETUP"
                                                              : "CarPlay screen: EOF at record boundary; waiting for new SETUP")
            }
            self.stopVideoSource()
        }
        connection.start()
        armFirstVideoRecovery()
    }

    private func armFirstVideoRecovery() {
        guard let video, let event else { return }
        recoverFirstVideoUnit(on: video, event: event, attempt: 1)
    }

    private func recoverFirstVideoUnit(on connection: MediaTCPConnection, event: MediaTCPConnection, attempt: Int) {
        queue.asyncAfter(deadline: .now() + (attempt == 1 ? 2 : 3)) { [weak self, weak connection, weak event] in
            guard let self, let connection, let event, self.video === connection, self.event === event else { return }
            guard self.videoPackets == 0 || (self.tracksOpeningPicture && self.screen?.hasOpeningPicture == false) else { return }
            let sent = self.requestKeyFrame()
            self.onLog?(CWL("等待首帧：视频 TCP 已读 {1} 字节，第 {2} 次关键帧请求{3}", [String(describing: self.videoBytes), String(describing: attempt), String(describing: sent ? CWL("已发送") : CWL("未发送"))]))
            if attempt < 2 { self.recoverFirstVideoUnit(on: connection, event: event, attempt: attempt + 1) }
        }
    }
    private func acceptEvent(_ connection: MediaTCPConnection) {
        guard event == nil else { connection.stop(); return }
        // Event keys derive from Pair-Verify alone. A second TCP socket under the
        // same secret cannot safely restart the counters for forceKeyFrame or HID.
        guard verifiedStreams?.claimEvent() != false else {
            onLog?("CarPlay event: retired channel; a new verified control session is required")
            connection.stop()
            return
        }
        event = connection
        connection.reportsTerminalState = verifiedStreams != nil
        eventCipher = ControlCipher(readKey: PairVerify.derive(secret, salt: "Events-Salt", info: "Events-Read-Encryption-Key"),
            writeKey: PairVerify.derive(secret, salt: "Events-Salt", info: "Events-Write-Encryption-Key"))
        onLog?(CWL("加密事件通道已连接"))
        connection.onBytes = { [weak self, weak connection] bytes in
            guard let self, let connection, self.verifiedStreams == nil || self.event === connection, let cipher = self.eventCipher else { return }
            for request in try self.eventParser.append(cipher.receive(bytes)) {
                if request.method.hasPrefix("RTSP/") || request.method.hasPrefix("HTTP/") {
                    // Answer to one of our commands; only failures are worth a log line.
                    if request.target != "200" { self.onLog?(CWL("iPhone 拒绝了事件命令（状态 {1}，CSeq {2}）", [String(describing: request.target), String(describing: request.headers["cseq"] ?? "?")])) }
                    continue
                }
                try connection.send(cipher.encrypt(RTSPResponse().encoded(for: request)))
            }
        }
        connection.onClose = { [weak self, weak connection] _ in
            guard let self, self.verifiedStreams == nil || self.event === connection else { return }
            self.cancelMapRetry()
            self.event = nil; self.eventCipher = nil; self.onLog?(CWL("事件通道已关闭"))
        }
        connection.start()
        flushNightMode()
        if koveMapInputEpoch != nil { startMapRetryIfNeeded() }
        armFirstVideoRecovery()
    }
    var hasProjectedVideoConnection: Bool { browserScreens?.showingMap == true ? mapConnection != nil : video != nil }
    var hasEventChannel: Bool { event != nil && eventCipher != nil }
    /// Full multitouch state: every slot is reported each time; missing slots report up.
    func touch(_ contacts: [CarPlayInfo.TouchContact]) {
        _ = sendHID(CarPlayInfo.HID.touch, CarPlayInfo.touchReport(contacts), label: CWL("触控"))
    }
    /// Momentary HID key: the press report followed by the all-released report.
    func pressHID(_ uuid: String, _ report: Data, release: Data) {
        guard sendHID(uuid, report, label: CWL("按键")) else { onLog?(CWL("按键未发送：事件通道尚未连接")); return }
        _ = sendHID(uuid, release, label: CWL("按键"))
    }
    func requestSiri() {
        guard sendCommand(["type": "requestSiri", "params": ["siriAction": 2]], label: "Siri") else {
            onLog?(CWL("Siri 未发送：事件通道尚未连接")); return
        }
        _ = sendCommand(["type": "requestSiri", "params": ["siriAction": 3]], label: "Siri")
    }
    /// Latest wanted day/night state; kept until the event channel can carry it.
    private var pendingNightMode: Bool?
    func setNightMode(_ night: Bool) {
        pendingNightMode = night
        flushNightMode()
    }
    private func flushNightMode() {
        guard let night = pendingNightMode, hasEventChannel else { return }
        if sendCommand(["type": "setNightMode", "params": ["nightMode": night]], label: CWL("夜间模式")) {
            pendingNightMode = nil
            onLog?(CWL("已通知 iPhone 切换为{1}外观", [String(describing: night ? CWL("夜间") : CWL("白天"))]))
        }
    }
    private func sendHID(_ uuid: String, _ report: Data, label: String) -> Bool {
        sendCommand(["type": "hidSendReport", "uuid": uuid, "hidReport": report], label: label)
    }
    /// Asks the iPhone to encode an IDR/IRAP picture now. CarPlay only sends one keyframe at stream
    /// start, so every decoder recovery and every late browser viewer depends on this command.
    func requestKeyFrame() -> Bool { sendCommand(["type": "forceKeyFrame"], label: CWL("关键帧请求")) }
    /// Car-initiated command on the encrypted event channel (same framing as HID reports).
    private func sendCommand(_ command: [String: Any], label: String) -> Bool {
        guard let event, let eventCipher else { return false }
        do {
            let body = try PropertyListSerialization.data(fromPropertyList: command, format: .binary, options: 0)
            cseq += 1
            let header = "POST /command RTSP/1.0\r\nContent-Type: application/x-apple-binary-plist\r\nContent-Length: \(body.count)\r\nCSeq: \(cseq)\r\n\r\n"
            try event.send(eventCipher.encrypt(Data(header.utf8) + body))
            return true
        } catch {
            onLog?(CWL("{1}写入失败：{2}", [String(describing: label), String(describing: error)]))
            event.stop()
            if verifiedStreams != nil { cancelMapRetry(); self.event = nil; self.eventCipher = nil }
            return false
        }
    }
    func stop() {
        guard verifiedStreams == nil || eventListener != nil || timing != nil else { return }
        stopMap(resume: false)
        audio.values.forEach { $0.stop() }; audio.removeAll()
        if verifiedStreams == nil || hadAudio { hadAudio = false; CarPlayAudio.endMediaSession() }
        stopVideoSource()
        eventListener?.stop(); event?.stop(); timing?.stop()
        eventListener = nil; videoListener = nil; event = nil; video = nil; timing = nil; screen = nil; eventCipher = nil
    }
    func feedback() throws -> Data? {
        guard !audio.isEmpty, let timing else { return nil }
        let streams = audio.map { $0.value.feedback(type: $0.key, ntp: timing.timestamp()) }
        return try PropertyListSerialization.data(fromPropertyList: ["streams": streams], format: .binary, options: 0)
    }
    /// A stream-specific teardown must not terminate the other live streams.
    func teardown(_ body: Data) throws -> Bool {
        guard !body.isEmpty, let values = try PropertyListSerialization.propertyList(from: body, format: nil) as? [String: Any],
              let streams = values["streams"] as? [[String: Any]] else { stop(); return true }
        for stream in streams {
            guard let type = stream["type"] as? NSNumber else { continue }
            if type.intValue == 110 { stopVideoSource() }
            if type.intValue == 111 { stopMap() }
            audio.removeValue(forKey: type.intValue)?.stop()
        }
        return false
    }
    private func stopVideoSource() {
        cancelMapRetry()
        if koveMapInputEpoch != nil { lastMapRequest = -.infinity }
        browserScreens?.endMain()
        let sourceID = videoSourceID, wasActive = videoSourceActive
        let oldVideo = video, oldListener = videoListener
        // Invalidate ownership before closing. A delayed close from the old connection
        // must not clear a newly accepted connection or end its source generation.
        if verifiedStreams != nil { screen?.finish() }
        video = nil; videoListener = nil; screen = nil; screenConnectionID = nil
        videoSourceID = nil; videoSourceActive = false
        oldVideo?.stop(); oldListener?.stop()
        if wasActive, let sourceID { onVideoSourceState?(sourceID, false) }
    }
    deinit { stop() }
}

/// Queue-confined. Never mix parameter sets or predictive frames between displays.
final class BrowserScreenRouter {
    typealias Output = (Data, VideoCodec, Bool, Bool) -> Void
    private let output: Output
    private var main = VideoParameterSets(codec: .h264)
    private var secondary = VideoParameterSets(codec: .h264)
    private var source: Bool?
    private var pendingMapOpening = false
    var showingMap: Bool { source == true }
    var needsMapOpening: Bool { !showingMap || pendingMapOpening }
    init(output: @escaping Output) { self.output = output }

    func beginMapOpening() -> Bool {
        guard showingMap, !pendingMapOpening else { return false }
        pendingMapOpening = true
        return true
    }

    func endMain() {
        pendingMapOpening = false
        main = VideoParameterSets(codec: .h264)
        if !showingMap { source = nil }
    }

    @discardableResult func endMap() -> Bool {
        pendingMapOpening = false
        secondary = VideoParameterSets(codec: .h264)
        guard showingMap else { return false }
        source = nil
        return true
    }

    func receive(_ unit: Data, codec: VideoCodec, map: Bool) {
        guard let ranges = try? AnnexB.unitRanges(in: unit) else { return }
        var sets = map ? secondary : main
        if sets.codec != codec { sets = VideoParameterSets(codec: codec) }
        var keyframe = false
        for range in ranges {
            let first = unit[range.lowerBound]
            if codec.parameterSet(firstByte: first) != nil {
                guard range.count <= 65535, let parameter = try? AnnexB.unit(range, in: unit) else { return }
                sets.absorb(parameter)
            }
            if codec.isRandomAccess(firstByte: first) { keyframe = true }
        }
        if map { secondary = sets } else { main = sets }
        guard map || !showingMap else { return }
        let changed = source != map
        if !changed && !pendingMapOpening { output(unit, codec, map, false); return }
        guard sets.isComplete, keyframe else { return }
        var opening = Data()
        for parameter in sets.ordered {
            opening.append(contentsOf: [0, 0, 0, 1])
            opening.append(parameter)
        }
        opening.append(unit)
        source = map
        pendingMapOpening = false
        output(opening, codec, map, changed)
    }
}
