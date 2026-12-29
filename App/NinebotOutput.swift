import CoreImage
import Foundation
import ImageIO
import VideoToolbox

/// Runs codecs and UDP writes off the CarPlay receive queue.
final class NinebotOutput {
    static let width = 848
    static let height = 480
    static let fps = 30
    static let sevenInchFormat = (width: 1024, height: 600, fps: 25)
    static let fourThreeFormat = (width: 480, height: 272, fps: 10)

    private static let reportKey = "ninebot43LastProjectionReport"
    static var lastProjectionReport: String? { UserDefaults.standard.string(forKey: reportKey) }

    enum Mode {
        case fiveInch, sevenInch, fourThreeInch
    }

    /// Use the same source port, packet and reply parser as a running session.
    static func verifyInstrument(localIP: String, targetIP: String, mode: Mode) -> Bool {
        probe(localIP: localIP, targetIP: targetIP, mode: mode, requireExactMode: true) != nil
    }

    /// Discovery borrows the projection port. Cancel must release it before a manual start.
    final class DiscoveryProbe: @unchecked Sendable {
        private let lock = NSLock()
        private var socket: NinebotUDPSocket?
        private var cancelled = false

        func open(localIP: String, targetIP: String) throws -> NinebotUDPSocket {
            lock.lock()
            defer { lock.unlock() }
            guard !cancelled, socket == nil else { throw NinebotSocketError.closed }
            let port = NinebotH264Packetizer.controlPort
            let value = try NinebotUDPSocket(localIP: localIP, localPort: port, remoteIP: targetIP, remotePort: port)
            socket = value
            return value
        }

        func cancel() {
            lock.lock()
            defer { lock.unlock() }
            cancelled = true
            socket?.close()
            socket = nil
        }
    }

    /// The 5 and 7 inch units take the same request. Only the latter includes a conversation ID.
    static func identifyInstrument(localIP: String, targetIP: String, jpeg: Bool, discovery: DiscoveryProbe = DiscoveryProbe()) -> Mode? {
        probe(localIP: localIP, targetIP: targetIP, mode: jpeg ? .fourThreeInch : .fiveInch, requireExactMode: false, discovery: discovery)
    }

    private static func probe(localIP: String, targetIP: String, mode: Mode, requireExactMode: Bool,
                              discovery: DiscoveryProbe = DiscoveryProbe()) -> Mode? {
        do {
            let socket = try discovery.open(localIP: localIP, targetIP: targetIP)
            defer { discovery.cancel() }
            let counter = UInt32.random(in: 1...UInt32.max)
            let packet = mode == .fourThreeInch ? NinebotJPEGPacketizer.heartbeat(counter: counter)
                                               : NinebotH264Packetizer.heartbeat(counter: counter)
            try socket.send(packet, retryOnBackpressure: false)
            let deadline = ProcessInfo.processInfo.systemUptime + 0.6
            while ProcessInfo.processInfo.systemUptime < deadline {
                if let response = try socket.receive() {
                    if (!requireExactMode || mode == .sevenInch),
                       NinebotH264Packetizer.sevenInchHeartbeatReply(response)?.counter == counter { return .sevenInch }
                    if mode != .sevenInch, NinebotH264Packetizer.heartbeatReplyCounter(response) == counter { return mode }
                } else {
                    Thread.sleep(forTimeInterval: 0.02)
                }
            }
        } catch { return nil }
        return nil
    }

    typealias DecoderFactory = (Data, @escaping (CVPixelBuffer) -> Void, @escaping (Error) -> Void) throws -> TailingH264Decoder
    private let makeDecoder: DecoderFactory
    init(makeDecoder: @escaping DecoderFactory = TailingH264Decoder.init(configuration:output:failure:)) {
        self.makeDecoder = makeDecoder
    }

    private let queue = DispatchQueue(label: "CarWithin.ninebot", qos: .userInitiated)
    private var session: Session?

    private var bmsImage: CGImage?
    private var bmsConfiguration = ANTBMSCardConfiguration()

    func setBMSOverlay(_ image: CGImage?, configuration: ANTBMSCardConfiguration) {
        bmsImage = image; bmsConfiguration = configuration
        let current = session
        queue.async { current?.setBMSOverlay(image, configuration: configuration) }
    }

    deinit { stop() }

    func start(localAddress: String, targetAddress: String, mode: Mode, onState: @escaping (String) -> Void,
               onLog: @escaping (String) -> Void, requestKeyframe: @escaping () -> Void,
               currentWiFiAddress: (() -> String?)? = nil, waitsForNavigationAfterLoss: Bool = false, requestNavigation: (() -> Void)? = nil, onTransportRecovered: ((String) -> Void)? = nil) {
        stop()
        let next = Session(queue: queue, makeDecoder: makeDecoder, mode: mode, targetAddress: targetAddress, onState: onState, onLog: onLog,
                           requestKeyframe: requestKeyframe, currentWiFiAddress: currentWiFiAddress,
                           waitsForNavigationAfterLoss: waitsForNavigationAfterLoss, requestNavigation: requestNavigation,
                           onTransportRecovered: onTransportRecovered)
        session = next
        let overlay = bmsImage, configuration = bmsConfiguration
        queue.async {
            next.setBMSOverlay(overlay, configuration: configuration)
            next.start(localAddress)
        }
    }

    func navigationConfirmed() {
        let current = session
        queue.async { current?.navigationConfirmed() }
    }

    func append(_ data: Data, codec: VideoCodec, keyframe: Bool) {
        guard codec == .h264 else { return }
        session?.append(data, keyframe: keyframe)
    }

    func stop() {
        guard let previous = session else { return }
        session = nil
        previous.cancel()
        queue.async { previous.close() }
    }

    private final class Session: @unchecked Sendable {
        let queue: DispatchQueue
        let makeDecoder: DecoderFactory
        let mode: Mode
        var sevenInch: Bool { mode == .sevenInch }
        var usesJPEG: Bool { mode == .fourThreeInch }
        private var kcp: NinebotKCPVideo?
        let onState: (String) -> Void
        let onLog: (String) -> Void
        let requestKeyframe: () -> Void
        private let targetAddress: String
        private let currentWiFiAddress: (() -> String?)?
        private let waitsForNavigationAfterLoss: Bool
        private let requestNavigation: (() -> Void)?
        private let onTransportRecovered: ((String) -> Void)?
        private var lastNavigationConfirmation = -Double.infinity
        private var recoveryAt: Double?
        private var recoveryNeedsNavigation = false
        private var waitingForRecoveryReply = false
        private var boundAddress: String?
        private var recoveryAttempt = 0
        private let lock = NSLock()
        private var cancelled = false
        private var acceptingFrames = true
        private var queued = 0
        private var skipping = false
        private var decoded: CVPixelBuffer?
        private var decodeError: Error?
        private var encoded: Result<H264EncodedFrame, Error>?

        private var timer: DispatchSourceTimer?
        private var video: NinebotUDPSocket?
        private var control: NinebotUDPSocket?
        private let packetizer = NinebotH264Packetizer()
        private lazy var jpegPacketizer = NinebotJPEGPacketizer()
        private var jpegTimestamp: UInt32 = 0
        private var jpegFramesSent = 0
        private var jpegFramesDropped = 0
        private var pendingJPEGInputTime: TimeInterval?
        private var lastJPEGDeliveryMS: Int?
        private var lastJPEGReport = 0.0
        // JPEG and KCP receivers must answer a probe from the current socket before video starts.
        private static let replyTimeout: TimeInterval = 4
        private var pendingHeartbeats: [UInt32: TimeInterval] = [:]
        private var startupRetries = 0
        private var decoder: TailingH264Decoder?
        private var encoder: H264Encoder?
        private var parameters = VideoParameterSets(codec: .h264)
        private var waitingForIDR = true
        private var decoderRetry: DispatchWorkItem?
        // If both immediate requests are lost, the dashboard can still acknowledge
        // the same cached JPEG forever. Retry only after a confirmed decode fault.
        private var jpegRecoveryAt: TimeInterval?
        private var jpegRecoveryAttempts = 0
        private var pendingIDR: (data: Data, inputTime: TimeInterval?, missedPicture: Bool)?
        private var latest: CVPixelBuffer?
        private let canvas = InstrumentVideoCanvas()
        private var fresh = false
        private var origin = ProcessInfo.processInfo.systemUptime
        private var lastFrame = -Double.infinity
        private var lastKeyframe = -Double.infinity
        private var lastCodecFailure = -Double.infinity
        private var nextHeartbeat = 0.0
        private var counter: UInt32 = 0
        private var lastReply: Double?
        private var sentPicture = false
        private var acknowledgedVideo = false
        private var nextVideoFrame = 0.0
        private var jpegSendScheduled = false
        private var status = ""
        private var link = NinebotLinkQuality()
        private var loggedQualityAt = -Double.infinity
        private var mismatchAt: Double?
        private var activeRate = 0
        private var emptyEncodes = 0

        func setBMSOverlay(_ image: CGImage?, configuration: ANTBMSCardConfiguration) {
            canvas.setBMSOverlay(image, configuration: configuration)
            fresh = true
            scheduleFreshJPEG()
        }

        init(queue: DispatchQueue, makeDecoder: @escaping DecoderFactory, mode: Mode, targetAddress: String,
             onState: @escaping (String) -> Void, onLog: @escaping (String) -> Void,
             requestKeyframe: @escaping () -> Void, currentWiFiAddress: (() -> String?)?,
             waitsForNavigationAfterLoss: Bool, requestNavigation: (() -> Void)?, onTransportRecovered: ((String) -> Void)?) {
            self.queue = queue
            self.makeDecoder = makeDecoder
            self.mode = mode
            self.targetAddress = targetAddress
            self.currentWiFiAddress = currentWiFiAddress
            self.waitsForNavigationAfterLoss = waitsForNavigationAfterLoss
            self.requestNavigation = requestNavigation
            self.onTransportRecovered = onTransportRecovered
            if mode == .fourThreeInch { counter = .max }
            self.onState = onState
            self.onLog = onLog
            self.requestKeyframe = requestKeyframe
        }

        func start(_ local: String) {
            guard lock.withLock({ !cancelled && acceptingFrames }) else { return }
            do {
                try openTransport(local)
                report(sevenInch ? CWL("等待九号 7 寸仪表回应…") : CWL("等待九号仪表回应…"))
                switch mode {
                case .fourThreeInch: onLog(CWL("九号 4.3 寸：JPEG/RTP UDP 5012 · RTCP UDP 5013 · 480×272 · 最高 10 FPS"))
                case .sevenInch: onLog(CWL("九号 7 寸：KCP/UDP 5012 · RTCP/UDP 5013 · 1024×600 · H.264 Baseline 3.1 · 25 FPS"))
                case .fiveInch: onLog(CWL("九号 5 寸：UDP 5012/5013 · 848×480 · H.264 Baseline · 30 FPS"))
                }
                scheduleTicks()
            } catch let error as NinebotSocketError where startupRetries < 8 &&
                    (error.isAddressInUse || (usesJPEG && (error.isTransient || error.isRoutingError))) {
                startupRetries += 1
                if startupRetries == 1 {
                    onLog(error.localizedDescription)
                }
                report(error.isAddressInUse ? CWL("九号投屏端口被占用，请退出其他投屏应用，正在重试…") : CWL("未收到仪表回应，请检查 Wi-Fi 和仪表 IP。"))
                queue.asyncAfter(deadline: .now() + 1) { [weak self] in
                    guard let self else { return }
                    if !self.usesJPEG, let currentWiFiAddress = self.currentWiFiAddress {
                        guard let address = currentWiFiAddress() else {
                            self.beginTransportRecovery("等待仪表 Wi-Fi 恢复")
                            self.scheduleTicks()
                            return
                        }
                        self.start(address)
                    } else {
                        self.start(local)
                    }
                }
            } catch let error as NinebotSocketError where !usesJPEG && error.isRoutingError && currentWiFiAddress != nil {
                beginTransportRecovery(error.localizedDescription)
                scheduleTicks()
            } catch { fail(error) }
        }

        private func openTransport(_ local: String) throws {
            let videoPort = NinebotH264Packetizer.videoPort
            let controlPort = NinebotH264Packetizer.controlPort
            let videoSocket = try NinebotUDPSocket(localIP: local, localPort: videoPort, remoteIP: targetAddress, remotePort: videoPort)
            control = try NinebotUDPSocket(localIP: local, localPort: controlPort, remoteIP: targetAddress, remotePort: controlPort)
            video = videoSocket
            boundAddress = local
            link = NinebotLinkQuality()
            loggedQualityAt = -.infinity
            mismatchAt = nil
        }

        private func scheduleTicks() {
            guard timer == nil else { return }
            let timer = DispatchSource.makeTimerSource(queue: queue)
            timer.schedule(deadline: .now(), repeating: .milliseconds(sevenInch ? 10 : usesJPEG ? 20 : 33), leeway: .milliseconds(3))
            timer.setEventHandler { [weak self] in
                autoreleasepool { self?.tick() }
            }
            self.timer = timer
            timer.resume()
        }

        func navigationConfirmed() {
            lastNavigationConfirmation = ProcessInfo.processInfo.systemUptime
            recoveryNeedsNavigation = false
        }

        private func beginTransportRecovery(_ reason: String, needsNavigation: Bool = false) {
            kcp = nil // releases the old UDP socket and its retransmission queue
            acknowledgedVideo = false
            video = nil
            control = nil
            recoveryNeedsNavigation = needsNavigation
            let delays = [1.5, 3.0, 5.0]
            let delay = delays[recoveryAttempt]
            recoveryAttempt = min(recoveryAttempt + 1, delays.count - 1)
            onLog("九号 UDP 暂停：\(reason)，\(delay) 秒后检查连接")
            report(CWL("仪表连接中断，正在等待恢复…"))
            recoveryAt = ProcessInfo.processInfo.systemUptime + delay
        }

        private func recoverTransportIfReady(at now: Double) {
            guard let recoveryAt, now >= recoveryAt else { return }
            self.recoveryAt = now + 2
            guard let local = currentWiFiAddress?() else { return }
            if recoveryNeedsNavigation {
                requestNavigation?()
                // A 7-inch unit can already be awake and offer its own KCP conversation.
                if usesJPEG { return }
            }
            do {
                try openTransport(local)
            } catch {
                beginTransportRecovery(error.localizedDescription)
                return
            }
            self.recoveryAt = nil
            origin = now
            waitingForRecoveryReply = true
            if usesJPEG {
                // A new BLE navigation session starts at zero. For a Wi-Fi-only
                // rebind continue the counter to reject delayed acknowledgements.
                if waitsForNavigationAfterLoss { counter = .max }
                jpegPacketizer = NinebotJPEGPacketizer()
            }
            recoveryNeedsNavigation = false
            nextHeartbeat = 0
            lastReply = nil
            pendingHeartbeats.removeAll()
            sentPicture = false
            lastFrame = -.infinity
            lastKeyframe = -.infinity
            nextVideoFrame = 0
            onLog("九号 UDP 已重新绑定 5012/5013（本机 Wi-Fi \(local)），等待仪表回应")
            report(CWL("等待九号仪表回应…"))
        }

        private var active: Bool { lock.withLock { !cancelled } }

        func cancel() { lock.withLock { cancelled = true } }

        func append(_ data: Data, keyframe: Bool) {
            let (accepted, needsKeyframe) = lock.withLock {
                guard !cancelled, acceptingFrames else { return (false, false) }
                if queued >= 6 {
                    let request = !usesJPEG && !skipping
                    skipping = true
                    return (false, request)
                }
                guard !skipping || keyframe else { return (false, false) }
                skipping = false
                queued += 1
                return (true, false)
            }
            if needsKeyframe { requestKeyframe() }
            guard accepted else { return }
            let inputTime = usesJPEG ? ProcessInfo.processInfo.systemUptime : nil
            queue.async { [self] in
                defer {
                    let needsKeyframe = lock.withLock {
                        queued -= 1
                        return usesJPEG && queued == 0 && skipping && acceptingFrames && !cancelled
                    }
                    if needsKeyframe { requestKeyframe() }
                }
                guard lock.withLock({ !cancelled && acceptingFrames }) else { return }
                autoreleasepool { decode(data, keyframe: keyframe, inputTime: inputTime) }
            }
        }

        private func decode(_ data: Data, keyframe: Bool, inputTime: TimeInterval?) {
            do {
                var picture: [Data] = []
                for unit in try AnnexB.units(in: data) {
                    if VideoCodec.h264.parameterSet(unit) != nil {
                        if parameters.absorb(unit) {
                            waitingForIDR = true
                            pendingIDR = nil
                        }
                    } else { picture.append(unit) }
                }
                if decoderRetry != nil {
                    if keyframe, parameters.isComplete, picture.contains(where: VideoCodec.h264.isRandomAccess) {
                        pendingIDR = (data, inputTime, false)
                    } else if picture.contains(where: { (1...5).contains(VideoCodec.h264.nalType($0) ?? 0) }) {
                        pendingIDR?.missedPicture = true
                    }
                    return
                }
                if waitingForIDR {
                    guard parameters.isComplete, keyframe, !picture.isEmpty else { return }
                    decoder?.invalidate()
                    decoder = try makeDecoder(parameters.decoderConfigurationRecord(), { [weak self] image in
                            guard let self else { return }
                            self.lock.withLock { self.decoded = image }
                        }, { [weak self] error in
                            guard let self else { return }
                            self.lock.withLock { self.decodeError = error }
                        })
                    waitingForIDR = false
                }
                guard let decoder, !picture.isEmpty else { return }
                try decoder.decode(AnnexB.lengthPrefixed(picture),
                    presentationTimeMicroseconds: Int64(ProcessInfo.processInfo.systemUptime * 1_000_000), isKeyframe: keyframe)
                decoder.waitForFrames()
                let (image, error) = lock.withLock {
                    defer { decoded = nil; decodeError = nil }
                    return (decoded, decodeError)
                }
                if let error { throw error }
                if let image {
                    latest = image
                    jpegRecoveryAt = nil
                    jpegRecoveryAttempts = 0
                    fresh = true
                    pendingJPEGInputTime = lastReply == nil ? nil : inputTime
                    scheduleFreshJPEG()
                }
            } catch {
                decoder?.invalidate()
                decoder = nil
                lock.withLock { decoded = nil; decodeError = nil }
                waitingForIDR = true
                logCodecFailure(CWL("解码"), error)
                scheduleDecoderRetry()
            }
        }

        // Keep one starting picture while VideoToolbox settles after an interruption.
        // A stationary map may supply a single IDR and then no more video.
        private func scheduleDecoderRetry() {
            guard decoderRetry == nil else { return }
            let work = DispatchWorkItem { [weak self] in
                guard let self else { return }
                self.decoderRetry = nil
                let pending = self.pendingIDR
                self.pendingIDR = nil
                guard self.lock.withLock({ !self.cancelled && self.acceptingFrames }) else { return }
                if let pending {
                    self.decode(pending.data, keyframe: true, inputTime: pending.inputTime)
                }
                // Displaying the saved IDR is safe. Subsequent deltas need an unbroken chain.
                let needsAnotherKeyframe = self.waitingForIDR || (pending?.missedPicture ?? true)
                if needsAnotherKeyframe, self.decoderRetry == nil {
                    self.waitingForIDR = true
                    if self.usesJPEG {
                        self.jpegRecoveryAt = ProcessInfo.processInfo.systemUptime + 1.5
                        self.jpegRecoveryAttempts = 0
                    }
                    self.requestKeyframe()
                }
            }
            decoderRetry = work
            queue.asyncAfter(deadline: .now() + 0.5, execute: work)
            requestKeyframe()
        }

        private func tick() {
            guard active else { return }
            let now = ProcessInfo.processInfo.systemUptime
            recoverTransportIfReady(at: now)
            guard let video, let control else { return }
            do {
                if now >= nextHeartbeat {
                    if let currentWiFiAddress, currentWiFiAddress() != boundAddress {
                        beginTransportRecovery("Wi-Fi 地址已断开或改变", needsNavigation: needsNavigationForRecovery)
                        return
                    }
                    nextHeartbeat = now + 1
                    counter &+= 1
                    let heartbeat = usesJPEG ? NinebotJPEGPacketizer.heartbeat(counter: counter)
                                           : NinebotH264Packetizer.heartbeat(counter: counter)
                    do {
                        try control.send(heartbeat)
                        pendingHeartbeats = pendingHeartbeats.filter { now - $0.value < Self.replyTimeout }
                        pendingHeartbeats[counter] = now
                    }
                    catch let error as NinebotSocketError where error.isTransient || (usesJPEG && !waitsForNavigationAfterLoss && error.isRoutingError) {}
                }
                for _ in 0..<8 {
                    guard let response = try control.receive(toleratingRoutingErrors: usesJPEG && !waitsForNavigationAfterLoss) else { break }
                    let wide = NinebotH264Packetizer.sevenInchHeartbeatReply(response)
                    let standard = NinebotH264Packetizer.heartbeatReplyCounter(response)
                    // 4.3 and 5 share a 20-byte response. A 16-byte mpv echo
                    // alone cannot prove the presence of a 4.3-inch display.
                    if let other = sevenInch ? standard : wide?.counter,
                       lastReply == nil, let sent = pendingHeartbeats[other], now - sent < Self.replyTimeout {
                        if mismatchAt == nil {
                            let hint = sevenInch ? CWL("收到普通仪表回应，请核对九号 5 寸或 4.3 寸档位。")
                                                : CWL("收到七寸仪表回应，请核对九号 7 寸档位。")
                            onLog(hint)
                            report(hint)
                        }
                        mismatchAt = now
                        continue
                    }
                    if !sevenInch, sentPicture, let lastReply, now - lastReply < Self.replyTimeout,
                       NinebotLinkQuality.indicatesLoss(response, videoSSRC: usesJPEG ? jpegPacketizer.ssrc : 0) {
                        if link.loss(at: now), !usesJPEG {
                            lastKeyframe = -.infinity
                            lastFrame = -.infinity
                        }
                        continue
                    }
                    if sevenInch, let reply = wide {
                        guard let sentAt = takeHeartbeat(reply.counter, at: now) else { continue }
                        if kcp?.conversation != reply.conversation {
                            if kcp != nil { waitingForRecoveryReply = true }
                            kcp = try NinebotKCPVideo(socket: video, conversation: reply.conversation)
                            acknowledgedVideo = false
                            sentPicture = false
                            lastFrame = -.infinity
                            lastKeyframe = -.infinity
                            onLog(CWL("九号 7 寸已协商 KCP 会话号：{1}", [String(describing: reply.conversation)]))
                        }
                        lastReply = sentAt
                        recoveryAttempt = 0
                        confirmTransportRecovery()
                    } else if !sevenInch, let reply = standard {
                        guard counter &- reply < 8 else { continue }
                        if usesJPEG {
                            guard let sentAt = takeHeartbeat(reply, at: now) else { continue }
                            if lastReply == nil {
                                onLog(CWL("九号 4.3 寸收到 RTCP 回应 #{1}", [String(describing: reply)]))
                            }
                            confirmTransportRecovery()
                            recoveryAttempt = 0
                            lastReply = sentAt
                        } else {
                            guard let sentAt = takeHeartbeat(reply, at: now) else { continue }
                            if now - (lastReply ?? -.infinity) >= Self.replyTimeout {
                                // The instrument may have missed every frame sent before it was ready.
                                // Start it from the latest image even if the source map is stationary.
                                lastFrame = -.infinity
                                lastKeyframe = -.infinity
                                sentPicture = false
                                onLog("九号 5 寸收到 RTCP 回应 #\(reply)")
                            }
                            confirmTransportRecovery()
                            recoveryAttempt = 0
                            lastReply = sentAt
                        }
                    }
                }
                if let mismatchAt, lastReply == nil {
                    if now - mismatchAt < Self.replyTimeout { return }
                    self.mismatchAt = nil
                }
                if let lastReply, now - lastReply < Self.replyTimeout, now - loggedQualityAt >= 10 {
                    loggedQualityAt = now
                    let detail = sevenInch ? "KCP ACK=\(acknowledgedVideo)" :
                        usesJPEG ? "JPEG q\(Int(link.jpegQuality * 100))" : "目标 \(link.bitrate / 1000) kbps"
                    onLog("九号 \(mode) 心跳往返 \(link.rttMS) ms，\(detail)，丢包反馈 \(link.reports) 次")
                }
                if usesJPEG {
                    guard let lastReply else {
                        if now - origin >= Self.replyTimeout {
                            if waitsForNavigationAfterLoss && waitingForRecoveryReply {
                                beginTransportRecovery("4.3 寸重绑后未收到 RTCP", needsNavigation: true)
                            } else {
                                report(CWL("未收到仪表回应，请检查 Wi-Fi 和仪表 IP。"))
                            }
                        }
                        return
                    }
                    guard now - lastReply < Self.replyTimeout else {
                        // A manual Wi-Fi projection can recover without a BLE navigation request.
                        if currentWiFiAddress != nil {
                            beginTransportRecovery("4.3 寸 RTCP 超时", needsNavigation: needsNavigationForRecovery)
                            return
                        }
                        let message = CWL("仪表已停止回应，4.3 寸投屏已结束。")
                        onLog(message)
                        report(message)
                        close()
                        return
                    }
                    if let due = jpegRecoveryAt, now >= due, decoderRetry == nil {
                        jpegRecoveryAttempts += 1
                        jpegRecoveryAt = jpegRecoveryAttempts < 3 ? now + Double(jpegRecoveryAttempts + 1) : nil
                        onLog("九号 4.3 寸解码中断后仍未收到新画面，补请求关键帧（\(jpegRecoveryAttempts)/3）")
                        requestKeyframe()
                    }
                    if !jpegSendScheduled { try sendJPEGFrame(to: video, at: now) }
                    if jpegRecoveryAttempts > 0 {
                        report(CWL("仪表仍在回应，正在等待新的 CarPlay 画面。"))
                    } else {
                        report(sentPicture ? CWL("仪表已回应。手机已发送画面，仪表显示状态未知。") : CWL("仪表已回应，等待发送画面…"))
                    }
                    return
                }
                if currentWiFiAddress != nil, let lastReply, now - lastReply >= Self.replyTimeout {
                    beginTransportRecovery(sevenInch ? "7 寸 RTCP 超时" : "5 寸 RTCP 超时",
                                           needsNavigation: needsNavigationForRecovery)
                    return
                }
                if sevenInch, waitingForRecoveryReply, waitsForNavigationAfterLoss,
                   now - origin >= Self.replyTimeout {
                    beginTransportRecovery("7 寸重新连接后仍未收到仪表回应", needsNavigation: true)
                    return
                }
                if let lastReply, now - lastReply < 4 {
                    if sevenInch, !acknowledgedVideo {
                        report(sentPicture ? CWL("等待仪表确认视频数据…") : CWL("仪表已回应，等待发送画面…"))
                    } else {
                        report(sevenInch ? CWL("仪表已确认收到数据，正在发送画面") :
                               sentPicture ? CWL("仪表已回应，正在发送画面") : CWL("仪表已回应，等待发送画面…"))
                    }
                } else if now - origin > 4 {
                    report(CWL("未收到仪表回应，请检查 Wi-Fi 和仪表 IP。"))
                }
                if sevenInch {
                    guard let kcp, let lastReply, now - lastReply < Self.replyTimeout else { return }
                    switch try kcp.poll(at: now) {
                    case .resumeAt(let sequence):
                        self.kcp = try NinebotKCPVideo(socket: video, conversation: kcp.conversation, resumeAt: sequence)
                        sentPicture = false
                        lastFrame = -.infinity
                        lastKeyframe = -.infinity
                        onLog("九号 7 寸沿用 KCP 会话，按仪表序号 \(sequence) 重发关键帧")
                        return
                    case .acknowledged where !acknowledgedVideo:
                        acknowledgedVideo = true
                        onLog(CWL("九号 7 寸仪表已确认收到 KCP 视频数据"))
                    default: break
                    }
                    guard kcp.canAcceptFrame(at: now), now >= nextVideoFrame else { return }
                }
                guard !waitingForRecoveryReply, let latest, fresh || now - lastFrame >= 0.5 else { return }
                if sevenInch {
                    let interval = 1 / Double(NinebotOutput.sevenInchFormat.fps)
                    nextVideoFrame = max(nextVideoFrame, now - interval / 2) + interval
                }
                lastFrame = now
                fresh = false
                guard let frame = encode(latest, at: now) else { return }
                let timestamp = UInt32(truncatingIfNeeded: Int64(now * 1_000))
                let packets = packetizer.packets(for: frame.data, timestampMilliseconds: timestamp,
                                                isKeyframe: frame.isKeyframe, repeatKeyframe: false)
                do {
                    if sevenInch {
                        guard let kcp, try kcp.enqueueFrame(packets) else { lastKeyframe = -.infinity; return }
                        sentPicture = true
                        if frame.isKeyframe { lastKeyframe = now }
                        return
                    }
                    for (index, packet) in packets.enumerated() {
                        guard active else { return }
                        try video.send(packet)
                        if packets.count > 12, index + 1 < packets.count, (index + 1).isMultiple(of: 8) {
                            usleep(750)
                        }
                    }
                    sentPicture = true
                    if frame.isKeyframe { lastKeyframe = now }
                } catch let error as NinebotSocketError where error.isTransient {
                    lastKeyframe = -.infinity
                }
            } catch { handleTransportError(error) }
        }

        private func takeHeartbeat(_ counter: UInt32, at now: TimeInterval) -> TimeInterval? {
            guard let sentAt = pendingHeartbeats.removeValue(forKey: counter),
                  sentAt > (lastReply ?? -.infinity), now - sentAt < Self.replyTimeout else { return nil }
            mismatchAt = nil
            link.reply(after: now - sentAt, at: now)
            return sentAt
        }

        private func confirmTransportRecovery() {
            guard waitingForRecoveryReply, let boundAddress else { return }
            waitingForRecoveryReply = false
            requestKeyframe()
            onTransportRecovered?(boundAddress)
        }

        private var needsNavigationForRecovery: Bool {
            waitsForNavigationAfterLoss && lastNavigationConfirmation <= (lastReply ?? -.infinity)
        }

        private func handleTransportError(_ error: Error) {
            let linkTimedOut = (error as? NinebotKCPVideo.Failure) == .noAcknowledgement
            if currentWiFiAddress != nil,
               linkTimedOut || (error as? NinebotSocketError)?.requiresRebind == true {
                beginTransportRecovery(error.localizedDescription, needsNavigation: needsNavigationForRecovery)
            } else {
                fail(error)
            }
        }

        // A map update can arrive just after a control tick. Schedule one encode
        // at the first eligible video deadline and use the newest decoded image
        // available then. The control timer still drives heartbeats and idle repeats.
        private func scheduleFreshJPEG() {
            guard usesJPEG, !jpegSendScheduled, latest != nil, let lastReply else { return }
            let now = ProcessInfo.processInfo.systemUptime
            guard now - lastReply < Self.replyTimeout else { return }
            jpegSendScheduled = true
            queue.asyncAfter(deadline: .now() + max(0, nextVideoFrame - now)) { [weak self] in
                guard let self else { return }
                self.jpegSendScheduled = false
                guard self.active, self.fresh, let video = self.video else { return }
                do {
                    try autoreleasepool {
                        try self.sendJPEGFrame(to: video, at: ProcessInfo.processInfo.systemUptime)
                    }
                }
                catch { self.handleTransportError(error) }
            }
        }

        private func sendJPEGFrame(to video: NinebotUDPSocket, at now: Double) throws {
            let format = NinebotOutput.fourThreeFormat
            guard let lastReply, now - lastReply < Self.replyTimeout,
                  let latest, now >= nextVideoFrame, fresh || now - lastFrame >= 0.5 else { return }
            let interval = 1 / Double(format.fps)
            nextVideoFrame = now + interval
            lastFrame = now
            let bounds = CGRect(x: 0, y: 0, width: format.width, height: format.height)
            let refresh = fresh
            fresh = false
            let inputTime = pendingJPEGInputTime
            pendingJPEGInputTime = nil
            guard let jpeg = canvas.jpeg(latest, in: bounds, refresh: refresh, quality: link.jpegQuality) else {
                logCodecFailure(CWL(" JPEG 编码"), ConfigurationError(CWL("无法生成九号 4.3 寸画面")))
                return
            }
            jpegTimestamp = UInt32(truncatingIfNeeded: Self.unixMilliseconds)
            let packets = try jpegPacketizer.packets(for: jpeg, timestamp: jpegTimestamp)
            do {
                for (index, packet) in packets.enumerated() {
                    guard active else { return }
                    try video.send(packet)
                    // Bound the delay even for a busy map, keeping control ticks responsive.
                    if packets.count > 4, index + 1 < packets.count, index < 48, index % 3 == 2 {
                        usleep(300)
                    }
                }
                sentPicture = true
                jpegFramesSent += 1
                if let inputTime {
                    lastJPEGDeliveryMS = Int(((ProcessInfo.processInfo.systemUptime - inputTime) * 1_000).rounded())
                }
            } catch let error as NinebotSocketError where error.isTransient {
                jpegFramesDropped += 1
                _ = link.loss(at: now)
            }
            if now - lastJPEGReport >= 5 {
                lastJPEGReport = now
                saveJPEGReport(status)
                onLog(CWL("九号 4.3 寸 JPEG：已发送 {1} 帧，发送丢弃 {2} 帧，当前 {3} 字节", [String(describing: jpegFramesSent), String(describing: jpegFramesDropped), String(describing: jpeg.count)]))
            }
        }

        private func saveJPEGReport(_ state: String) {
            let time = DateFormatter.localizedString(from: Date(), dateStyle: .short, timeStyle: .medium)
            let counts = CWL("手机已发送 {1} 帧，丢弃 {2} 帧。", [String(jpegFramesSent), String(jpegFramesDropped)])
            var lines = [time, state, counts]
            if let lastJPEGDeliveryMS {
                lines.append(CWL("最近新画面：手机收到至发出 {1} ms", [String(lastJPEGDeliveryMS)]))
            }
            UserDefaults.standard.set(lines.joined(separator: "\n"), forKey: NinebotOutput.reportKey)
        }

        private static var unixMilliseconds: UInt64 { UInt64(Date().timeIntervalSince1970 * 1_000) }

        private func encode(_ image: CVPixelBuffer, at now: Double) -> H264EncodedFrame? {
            do {
                let rate = sevenInch ? 2_000_000 : link.bitrate
                if let encoder, activeRate != rate {
                    try encoder.updateVideoRate(rate)
                    if rate > activeRate { lastKeyframe = -.infinity }
                    activeRate = rate
                }
                if encoder == nil {
                    guard now - lastCodecFailure >= 0.5 else { return nil }
                    let format = sevenInch ? NinebotOutput.sevenInchFormat : (NinebotOutput.width, NinebotOutput.height, NinebotOutput.fps)
                    encoder = try H264Encoder(width: format.0, height: format.1, fps: format.2, bitrate: rate,
                                              profileLevel: sevenInch ? kVTProfileLevel_H264_Baseline_3_1 : kVTProfileLevel_H264_Baseline_AutoLevel) { [weak self] result in
                        guard let self else { return }
                        self.lock.withLock { self.encoded = result }
                    }
                    activeRate = rate
                    lastKeyframe = -.infinity
                }
                guard let encoder else { return nil }
                try encoder.encode(try fittedImage(image), presentationTime: CMTime(seconds: now, preferredTimescale: 1_000_000),
                                   forceKeyframe: now - lastKeyframe >= 0.5)
                encoder.complete()
                let result = lock.withLock {
                    defer { encoded = nil }
                    return encoded
                }
                guard let result else { throw H264EncoderError.frameDropped }
                let frame = try result.get()
                emptyEncodes = 0
                return frame
            } catch H264EncoderError.frameDropped where !sevenInch && emptyEncodes < 2 {
                emptyEncodes += 1
                lastKeyframe = -.infinity
                return nil
            } catch H264EncoderError.frameDropped where sevenInch {
                return nil
            } catch {
                emptyEncodes = 0
                lastKeyframe = -.infinity
                encoder?.invalidate()
                encoder = nil
                lock.withLock { encoded = nil }
                logCodecFailure(CWL("编码"), error)
                return nil
            }
        }

        private func fittedImage(_ image: CVPixelBuffer) throws -> CVPixelBuffer {
            let width = sevenInch ? NinebotOutput.sevenInchFormat.width : NinebotOutput.width
            let height = sevenInch ? NinebotOutput.sevenInchFormat.height : NinebotOutput.height
            return try canvas.fittedImage(image, width: width, height: height)
        }

        private func logCodecFailure(_ stage: String, _ error: Error) {
            let now = ProcessInfo.processInfo.systemUptime
            if now - lastCodecFailure > 4 { onLog(CWL("九号{1}恢复：{2}", [String(describing: stage), String(describing: error.localizedDescription)])) }
            lastCodecFailure = now
        }

        private func report(_ message: String) {
            guard active, message != status else { return }
            status = message
            if usesJPEG { saveJPEGReport(message) }
            DispatchQueue.main.async { [weak self] in
                guard let self, self.active else { return }
                self.onState(message)
            }
        }

        private func fail(_ error: Error) {
            let message = (error as? NinebotSocketError)?.isAddressInUse == true
                ? CWL("九号 UDP 5012 或 5013 仍被占用，请退出其他投屏应用后重试。")
                : CWL("九号输出失败：{1}", [String(describing: error.localizedDescription)])
            onLog(message)
            report(message)
            close()
        }

        func close() {
            guard lock.withLock({
                let wasOpen = acceptingFrames
                acceptingFrames = false
                return wasOpen
            }) else { return }
            decoderRetry?.cancel()
            decoderRetry = nil
            pendingIDR = nil
            timer?.cancel()
            timer = nil
            if usesJPEG {
                if !status.isEmpty { saveJPEGReport(status) }
                if let lastReply, ProcessInfo.processInfo.systemUptime - lastReply < Self.replyTimeout {
                    try? control?.send(jpegPacketizer.bye(timestamp: jpegTimestamp, unixMilliseconds: Self.unixMilliseconds))
                }
            } else {
                try? control?.send(NinebotH264Packetizer.bye)
            }
            control = nil
            kcp = nil
            video = nil
            decoder?.invalidate()
            decoder = nil
            encoder?.invalidate()
            encoder = nil
            latest = nil
            canvas.setBMSOverlay(nil, configuration: ANTBMSCardConfiguration())
            canvas.reset()
        }
    }
}
