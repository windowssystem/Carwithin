import CoreImage
import Foundation
import VideoToolbox

/// 春风仪表（HUName 形如 CFMOTO-xxxxxx）的输出规格。
/// 仪表原生像素：5 寸 800×386，6.2 寸 1024×515；H.264 4:2:0 要求偶数，
/// 1024×515 按 1024×516 编码，协议里回给仪表的就是实际编码尺寸。
///
/// 2026-11-26 改动（对齐极核 AE2 Pro 逻辑，见 TailingDisplayProfile.zeehoAE2）：
/// 5 寸不再写死 30 FPS / 3.5 Mbit/s，改成默认 25 FPS / 2.5 Mbit/s，
/// 实际帧率、码率跟仪表协商结果走：码率 = 2_500_000 * fps / 25。
/// 尺寸也不再按 16 对齐（800×386 会被压成 800×384），
/// 改成只保证偶数（800×386 保持 800×386，1024×515 编成 1024×516）。
struct CfmotoProfile: Equatable {
    let width: Int
    let height: Int
    let fps: Int
    let bitrate: Int
    let label: String

    var discoversEasyConn = false
    var pxcVariant: PxcConnection.Variant = .standard
    var acknowledgesChannelAuth = false
    var acknowledgesInstrumentLog = false
    var requiresFreshVideoAfterCodecFailure = false
    /// 覆盖探测/身份回包里的 packageName（部分亿连车机只认特定包名）。
    var packageOverride: String? = nil
    var usesAdvancedEasyConnProfile = false
    var overridesLegacyCaptureSize = false
    var overridesPhoneSourceSize = false

    static let fiveInch = CfmotoProfile(width: 800, height: 386, fps: 25, bitrate: 2_500_000, label: "春风 5 寸")
    static let sixInch = CfmotoProfile(width: 1024, height: 515, fps: 30, bitrate: 4_500_000, label: "春风 6.2 寸")

    var encodeWidth: Int { width - width % 2 }
    var encodeHeight: Int { height % 2 == 0 ? height : height + 1 }
    var sourceFPS: Int { max(30, fps) }
    var title: String { "\(width)×\(height)" }

    /// 极核 AE2 逻辑：只保证偶数，不按 16 对齐。
    /// 800×386 → 800×386，1024×515 → 1024×516。
    var pxcWidth: Int { width & ~1 }
    var pxcHeight: Int { height % 2 == 0 ? height : height + 1 }

    /// 极核码率公式：2.5 Mbit/s @25 FPS，按协商帧率线性换算。
    static func bitrate(for fps: Int) -> Int { 2_500_000 * max(1, fps) / 25 }
}

/// 春风仪表投屏输出：把 CarPlay 的 H.264 解回像素，缩放成仪表尺寸重新编码，
/// 再按仪表逐帧请求（PXC 协议，10920/10921/10922）送过去。
/// 握手、身份、SN 校验、媒体配置全部由 PxcConnection 负责。
final class CfmotoOutput {
    private let queue: DispatchQueue
    private var session: Session?

    init(name: String = "cfmoto") {
        queue = DispatchQueue(label: "CarWithin.\(name)", qos: .userInitiated)
    }

    deinit { stop() }

    func start(localAddress: String, targetAddress: String, phone: TailingPhoneInfo, profile: CfmotoProfile,
               onState: @escaping (String) -> Void, onLog: @escaping (String) -> Void,
               requestKeyframe: @escaping () -> Void, onGiveUp: (() -> Void)? = nil,
               onReconnected: ((String) -> Void)? = nil, testPattern: Bool = false,
               onNegotiatedCanvas: ((PxcConnection.MediaSize) -> Void)? = nil,
               onTouch: (([InstrumentTouchPoint]) -> Void)? = nil,
               instrumentTouchEnabled: Bool = false, progress: ((ProjectionJournal.Event) -> Void)? = nil) {
        stop()
        let next = Session(queue: queue, localAddress: localAddress, targetAddress: targetAddress,
                           phone: phone, profile: profile, testPattern: testPattern,
                           onState: onState, onLog: onLog, requestKeyframe: requestKeyframe, onGiveUp: onGiveUp,
                           onReconnected: onReconnected, onNegotiatedCanvas: onNegotiatedCanvas,
                           onTouch: onTouch, instrumentTouchEnabled: instrumentTouchEnabled)
        next.progress = progress
        session = next
        next.start()
    }

    func append(_ data: Data, codec: VideoCodec, keyframe: Bool) {
        guard codec == .h264 else { return }
        session?.append(data, keyframe: keyframe)
    }

    func requestMirrorPage(completion: @escaping (Bool) -> Void) {
        guard let session else { completion(false); return }
        session.requestMirrorPage(completion: completion)
    }

    func enteringBackground() {
        session?.enteringBackground()
    }

    func stop() {
        guard let previous = session else { return }
        session = nil
        previous.cancel()
        queue.async { previous.close() }
    }

    private final class Session: @unchecked Sendable {
        let queue: DispatchQueue
        let profile: CfmotoProfile
        let onState: (String) -> Void
        let onLog: (String) -> Void
        let requestKeyframe: () -> Void
        let onGiveUp: (() -> Void)?
        let onReconnected: ((String) -> Void)?
        let onNegotiatedCanvas: ((PxcConnection.MediaSize) -> Void)?
        let onTouch: (([InstrumentTouchPoint]) -> Void)?
        let instrumentTouchEnabled: Bool
        private let lock = NSLock()
        private var cancelled = false
        private var acceptingFrames = true
        private var queued = 0
        private var receivedFrames = 0
        private var skipping = false
        private var decoded: CVPixelBuffer?
        private var decodeError: Error?
        private var encoded: Result<H264EncodedFrame, Error>?

        private let localAddress: String
        private let targetAddress: String
        private let phone: TailingPhoneInfo
        private var encodeWidth: Int
        private var encodeHeight: Int
        /// 极核逻辑：帧率、码率不写死，跟仪表协商结果走。
        /// 协商前用 profile 的默认值（5 寸 25 FPS / 2.5 Mbit/s），协商后用仪表报的 fps 换算。
        private var effectiveFps: Int
        private var effectiveBitrate: Int
        private var connection: PxcConnection?
        private var decoder: TailingH264Decoder?
        private var encoder: H264Encoder?
        private var scaledBuffer: CVPixelBuffer?
        private var scaledBufferSize = (0, 0)
        private let testPattern: Bool
        private var testPatternBuffer: CVPixelBuffer?
        private var parameters = VideoParameterSets(codec: .h264)
        private var waitingForIDR = true
        private var latest: CVPixelBuffer?
        private var usesFreshVideoRecovery: Bool {
            profile.pxcVariant == .ns150gx25 || profile.requiresFreshVideoAfterCodecFailure
        }
        private var recoversStalledPull: Bool {
            profile.pxcVariant != .ufr150vvl
        }
        private var pendingUFRFrames: [CVPixelBuffer] = []
        private lazy var compositor = CIContext(options: [.useSoftwareRenderer: true, .cacheIntermediates: false])
        private var lastKeyframe = -Double.infinity
        private var pullWatchdog = PullStallWatchdog()
        private var codecCooldown = CodecCooldownRecovery()
        var progress: ((ProjectionJournal.Event) -> Void)?
        private var mapMonitor = BlankMapMonitor()
        private let checksMap = UserDefaults.standard.bool(forKey: "nwtRecoverBlankMap")

        private func inspectMap(_ image: CVPixelBuffer) {
            guard checksMap, profile.pxcVariant == .nwt150Pro2025 else { return }
            let action = mapMonitor.sample(at: ProcessInfo.processInfo.systemUptime) {
                guard CVPixelBufferGetPixelFormatType(image) == kCVPixelFormatType_32BGRA,
                      CVPixelBufferLockBaseAddress(image, .readOnly) == kCVReturnSuccess else { return false }
                defer { CVPixelBufferUnlockBaseAddress(image, .readOnly) }
                guard let data = CVPixelBufferGetBaseAddress(image) else { return false }
                return BlankMapMonitor.looksBlank(width: CVPixelBufferGetWidth(image), height: CVPixelBufferGetHeight(image),
                                                  stride: CVPixelBufferGetBytesPerRow(image),
                                                  bgra: data.assumingMemoryBound(to: UInt8.self))
            }
            switch action {
            case .none: break
            case .refresh: requestKeyframe()
            case .recover: progress?(.blankMap)
            }
        }
        private var status = ""

        init(queue: DispatchQueue, localAddress: String, targetAddress: String, phone: TailingPhoneInfo,
             profile: CfmotoProfile, testPattern: Bool, onState: @escaping (String) -> Void, onLog: @escaping (String) -> Void,
             requestKeyframe: @escaping () -> Void, onGiveUp: (() -> Void)?,
             onReconnected: ((String) -> Void)?, onNegotiatedCanvas: ((PxcConnection.MediaSize) -> Void)?,
             onTouch: (([InstrumentTouchPoint]) -> Void)?, instrumentTouchEnabled: Bool) {
            self.queue = queue
            self.localAddress = localAddress
            self.targetAddress = targetAddress
            self.phone = phone
            self.profile = profile
            self.testPattern = testPattern
            self.encodeWidth = profile.pxcWidth
            self.encodeHeight = profile.pxcHeight
            self.effectiveFps = profile.fps
            self.effectiveBitrate = profile.bitrate
            self.onState = onState
            self.onLog = onLog
            self.requestKeyframe = requestKeyframe
            self.onGiveUp = onGiveUp
            self.onReconnected = onReconnected
            self.onNegotiatedCanvas = onNegotiatedCanvas
            self.onTouch = onTouch
            self.instrumentTouchEnabled = instrumentTouchEnabled
        }

        func start() {
            let isVoge250RR = profile.pxcVariant == .voge250RR
            let isNWT150 = profile.pxcVariant == .nwt150Pro2025
            report("正在连接\(profile.label)仪表…")
            if onNegotiatedCanvas != nil {
                onLog("\(profile.label) · 已取得本机 Wi-Fi IPv4，开始连接仪表")
            }
            DispatchQueue.global(qos: .userInitiated).async { [self] in
                let retryEasyConn = profile.discoversEasyConn && !profile.pxcVariant.respondsToEveryPull
                    && profile.pxcVariant != .easyConnLegacy && !profile.pxcVariant.usesCfmotoCRCP && !isNWT150
                // A video-source observer must not change legacy or model-specific retry rules.
                let followsWiFi = profile.pxcVariant.usesWakeProbe || isNWT150 || retryEasyConn ||
                    profile == .fiveInch || profile == .sixInch || profile.pxcVariant.usesCfmotoCRCP
                var retryAttempt = 0
                var lastEndpoint: PxcConnection.NegotiatedEndpoint?
                let retryDelays = isVoge250RR ? [3.0, 5.0, 10.0, 30.0] : [1.5, 3.0, 5.0]
                var disconnectedSince: TimeInterval?
                let identityProvider: () throws -> TailingIdentity =
                    profile.pxcVariant == .ns150la ? NS150LAIdentity.load : TailingIdentity.load
                if profile.pxcVariant == .easyConnLegacy, !waitForFirstVideoFrame() {
                    queue.async { [self] in close() }
                    return
                }
                while active {
                    var attemptAddress = localAddress
                    if profile.pxcVariant == .easyConnLegacy, let since = disconnectedSince {
                        if reconnectExpired(since: since) { break }
                        guard ReceiverConfiguration.wifiIPv4Address() == localAddress else {
                            report("等待仪表 Wi-Fi 恢复…")
                            sleepWhileActive(retryDelays[1])
                            continue
                        }
                    }
                    if let since = disconnectedSince, followsWiFi {
                        if reconnectExpired(since: since) { break }
                        let current = ReceiverConfiguration.wifiIPv4Address()
                        let retryAddress = profile.pxcVariant.usesWakeProbe
                            ? PxcConnection.ns150laRetryAddress(initial: localAddress, current: current)
                            : current.flatMap { TailingDiscovery.isOnSameSubnet(localIP: $0, peerIP: localAddress) ? $0 : nil }
                        guard let retryAddress else {
                            report("等待重新连接仪表 Wi-Fi…")
                            sleepWhileActive(retryDelays[0])
                            continue
                        }
                        attemptAddress = retryAddress
                    }
                    if isVoge250RR {
                        guard let current = PxcConnection.ns150laRetryAddress(
                            initial: localAddress, current: ReceiverConfiguration.wifiIPv4Address()) else {
                            report("等待重新连接仪表 Wi-Fi…")
                            sleepWhileActive(retryDelays[0])
                            continue
                        }
                        attemptAddress = current
                    }
                    let legacyCaptureSize = profile.overridesLegacyCaptureSize
                        ? (width: profile.pxcWidth, height: profile.pxcHeight) : nil
                    // The previous endpoint has already negotiated on this Wi-Fi address.
                    // Each probe group tries four times. Periodically allow full discovery
                    // again and never skip discovery on an IP change or a first launch.
                    let fastRetry = disconnectedSince != nil && lastEndpoint?.localIP == attemptAddress
                        && retryAttempt % 4 != 0
                    let sourcePhone = profile.overridesPhoneSourceSize
                        ? TailingPhoneInfo(package: phone.package, versionCode: phone.versionCode, model: phone.model,
                                           systemVersion: phone.systemVersion, width: profile.width, height: profile.height,
                                           rotation: phone.rotation)
                        : phone
                    let aligned = profile.overridesPhoneSourceSize ? PxcConnection.MediaSize(width: 800, height: 352, fps: profile.fps) : nil
                    let conn = PxcConnection(localIP: attemptAddress, targetIP: targetAddress,
                                             phone: sourcePhone, dashboard: profile.label,
                                             identityProvider: identityProvider,
                                             discoversEasyConn: profile.discoversEasyConn,
                                             variant: profile.pxcVariant, ns150gxOutputSize: aligned,
                                             acknowledgesChannelAuth: profile.acknowledgesChannelAuth,
                                             acknowledgesInstrumentLog: profile.acknowledgesInstrumentLog,
                                             packageOverride: profile.packageOverride,
                                             legacyCaptureSize: legacyCaptureSize,
                                             usesAdvancedEasyConnProfile: profile.usesAdvancedEasyConnProfile,
                                             instrumentTouchEnabled: instrumentTouchEnabled, log: onLog)
                    conn.onTouch = { [weak self] points in self?.onTouch?(points) }
                    guard installConnection(conn) else { break }
                    do {
                        try conn.start(previous: fastRetry ? lastEndpoint : nil)
                        guard active else { break }
                        if profile.discoversEasyConn && profile.pxcVariant == .standardHeartbeat {
                            lastEndpoint = conn.negotiatedEndpoint
                        }
                        progress?(.negotiated)
                        let size = conn.mediaSize
                        let outputSize = size
                        onNegotiatedCanvas?(size)
                        let recovered = disconnectedSince != nil
                        queue.sync {
                            if recovered {
                                latest = nil
                                waitingForIDR = true
                                pullWatchdog = PullStallWatchdog()
                            }
                            encodeWidth = outputSize.width
                            encodeHeight = outputSize.height
                            // 极核逻辑：用仪表报的 fps，码率按 2.5 Mbit/s @25 FPS 线性换算。
                            // 例：仪表报 25 → 2.5 Mbit/s，报 30 → 3.0 Mbit/s。
                            effectiveFps = profile.pxcVariant == .easyConnLegacy ? 30 : ((profile == .fiveInch || isVoge250RR) ? size.fps : profile.fps)
                            effectiveBitrate = profile.pxcVariant == .easyConnLegacy ? 6_000_000 : (profile == .fiveInch ? CfmotoProfile.bitrate(for: size.fps) : profile.bitrate)
                            encoder?.invalidate()
                            encoder = nil
                            lastKeyframe = -.infinity
                        }
                        onLog("\(profile.label)协商尺寸 \(size.width)×\(size.height)@\(size.fps)，输出 \(outputSize.width)×\(outputSize.height)，编码 \(effectiveFps) FPS / \(String(format: "%.1f", Double(effectiveBitrate) / 1_000_000)) Mbit/s")
                        if onNegotiatedCanvas != nil {
                            report(CWL("控制已连接，等待仪表拉帧…"))
                        } else {
                            report(testPattern ? CWL("仪表已连接，正在准备测试图案…") : "仪表已连接，等待 CarPlay 画面…")
                        }
                        if recovered {
                            onLog("\(profile.label)已重新握手（本机 Wi-Fi \(attemptAddress)），等待新画面")
                            onReconnected?(attemptAddress)
                            if onReconnected == nil { requestKeyframe() }
                        }
                        if isVoge250RR {
                            try pumpVoge250RR(conn)
                            break
                        }
                        var first = true
                        var reportedFirstWrite = false
                        var nextFrame = ProcessInfo.processInfo.systemUptime
                        let respondsToEveryPull = profile.pxcVariant.respondsToEveryPull
                        let usesPacedFrameReplies = usesFreshVideoRecovery
                        let recoversStalledPull = self.recoversStalledPull
                        let interval = 1.0 / Double(effectiveFps)
                        while active {
                            try conn.checkHealth()
                            if onNegotiatedCanvas != nil, !reportedFirstWrite, conn.hasWrittenLegacyVideo {
                                reportedFirstWrite = true
                                progress?(.sent)
                                report(CWL("正在向仪表发帧 · {1}", ["\(encodeWidth)×\(encodeHeight) · H.264"]))
                            }
                            if respondsToEveryPull { try conn.waitForH264Request() }
                            let ready = queue.sync {
                                let hasImage = profile.pxcVariant == .ufr150vvl ? !pendingUFRFrames.isEmpty : latest != nil
                                if recoversStalledPull && (respondsToEveryPull || !hasImage) {
                                    refreshStalledPull(at: ProcessInfo.processInfo.systemUptime)
                                }
                                return hasImage
                            }
                            if usesPacedFrameReplies {
                                if !ready {
                                    try conn.sendEmptyFrame()
                                    continue
                                }
                                while active {
                                    try conn.checkHealth()
                                    let remaining = nextFrame - ProcessInfo.processInfo.systemUptime
                                    if remaining <= 0 { break }
                                    Thread.sleep(forTimeInterval: min(remaining, 0.02))
                                }
                                guard active else { break }
                                let now = ProcessInfo.processInfo.systemUptime
                                nextFrame = (now - nextFrame > interval) ? (now + interval) : (nextFrame + interval)
                            } else {
                                let remaining = nextFrame - ProcessInfo.processInfo.systemUptime
                                if !ready || remaining > 0 {
                                    if respondsToEveryPull { try conn.sendEmptyFrame() }
                                    else { Thread.sleep(forTimeInterval: ready ? min(remaining, 0.04) : 0.05) }
                                    continue
                                }
                                if !respondsToEveryPull { try conn.waitForH264Request() }
                                nextFrame = ProcessInfo.processInfo.systemUptime + interval
                            }
                            guard active else { break }
                            let result = queue.sync { () -> H264EncodedFrame? in
                                guard active else { return nil }
                                let now = ProcessInfo.processInfo.systemUptime
                                if recoversStalledPull && !respondsToEveryPull {
                                    refreshStalledPull(at: now)
                                }
                                guard let image = nextImage() else { return nil }
                                let frame = encode(image, at: now, forceKeyframe: first)
                                if recoversStalledPull {
                                    pullWatchdog.recordEncodeOutcome(succeeded: frame != nil, at: now)
                                }
                                return frame
                            }
                            guard let result else {
                                if respondsToEveryPull { try conn.sendEmptyFrame(); continue }
                                // 仪表已经拉帧，这里保留请求，最多等 3 秒以容忍锁屏重建期间的编码恢复与关键帧到达。
                                var recovered: H264EncodedFrame?
                                for _ in 0..<60 where active && recovered == nil {
                                    try conn.checkHealth()
                                    Thread.sleep(forTimeInterval: 0.05)
                                    recovered = queue.sync {
                                        let now = ProcessInfo.processInfo.systemUptime
                                        if recoversStalledPull {
                                            refreshStalledPull(at: now)
                                        }
                                        guard let image = nextImage() else { return nil }
                                        let frame = encode(image, at: now, forceKeyframe: true)
                                        if recoversStalledPull {
                                            pullWatchdog.recordEncodeOutcome(succeeded: frame != nil, at: now)
                                        }
                                        return frame
                                    }
                                }
                                guard let recovered else { throw TailingError.timeout("等待 H.264 编码画面") }
                                if first { progress?(.encoded) }
                                try conn.sendH264(recovered.data, keyframe: recovered.isKeyframe)
                                retryAttempt = 0; disconnectedSince = nil
                                if first && profile.pxcVariant != .easyConnLegacy { progress?(.sent) }
                                first = false
                                if !reportedFirstWrite { reportVideoSubmitted() }
                                continue
                            }
                            if first { progress?(.encoded) }
                            try conn.sendH264(result.data, keyframe: result.isKeyframe)
                            retryAttempt = 0; disconnectedSince = nil
                            if first && profile.pxcVariant != .easyConnLegacy { progress?(.sent) }
                            first = false
                            if !reportedFirstWrite { reportVideoSubmitted() }
                        }
                    } catch {
                        if active {
                            if retryEasyConn && (error as? TailingError)?.isTransportInterruption != true {
                                onLog("\(profile.label)输出失败：\(error.localizedDescription)")
                                break
                            }
                            let now = ProcessInfo.processInfo.systemUptime
                            if disconnectedSince == nil { disconnectedSince = now; progress?(.disconnected) }
                            clearConnection(conn)
                            conn.close()
                            if !isVoge250RR, let since = disconnectedSince, reconnectExpired(since: since, now: now) { break }
                            let delay = lastEndpoint?.localIP == attemptAddress
                                ? retryDelays[0] : retryDelays[min(retryAttempt, retryDelays.count - 1)]
                            retryAttempt += 1
                            if onNegotiatedCanvas != nil { onLog("\(profile.label) · 失败前阶段：\(status)") }
                            onLog("\(profile.label)输出中断（\(error.localizedDescription)），\(String(format: "%.1f", delay)) 秒后自动重连（第 \(retryAttempt) 次）")
                            report("\(profile.label)断开，正在重连…")
                            sleepWhileActive(delay)
                            continue
                        }
                    }
                    clearConnection(conn)
                    conn.close()
                }
                closeCurrentConnection()
                queue.async { [self] in close() }
            }
        }

        // Do not open the dashboard pull queue until a decoded CarPlay frame is available.
        private func waitForFirstVideoFrame() -> Bool {
            let deadline = ProcessInfo.processInfo.systemUptime + 45
            report("等待 iPhone 建立视频流…")
            requestKeyframe()
            while active {
                if queue.sync(execute: { latest != nil }) { return active }
                if ProcessInfo.processInfo.systemUptime >= deadline {
                    onLog("\(profile.label)：45 秒内未收到可解码的 CarPlay 首帧，尚未连接仪表")
                    report("CarPlay 未提供可用画面，请重新启动")
                    onGiveUp?()
                    return false
                }
                Thread.sleep(forTimeInterval: 0.05)
            }
            return false
        }

        private func pumpVoge250RR(_ conn: PxcConnection) throws {
            var generation = -1
            var nextFrame = -Double.infinity
            var first = true
            var needsKeyframe = true
            var missingFrameSince: TimeInterval?
            var stats = VogeVideoStats()
            let interval = 1.0 / Double(effectiveFps)
            while active {
                let current = try conn.waitForH264Request()
                if current != generation {
                    generation = current
                    nextFrame = -.infinity
                    first = true
                    needsKeyframe = true
                    missingFrameSince = nil
                    stats = VogeVideoStats()
                    queue.sync {
                        latest = nil
                        waitingForIDR = true
                        encoder?.invalidate()
                        encoder = nil
                        lastKeyframe = -.infinity
                    }
                    if !testPattern { requestKeyframe() }
                }
                while active, conn.streamGeneration == generation {
                    try conn.checkHealth()
                    let now = ProcessInfo.processInfo.systemUptime
                    if let since = missingFrameSince, now - since >= 5 {
                        throw TailingError.timeout("等待无极 250RR 的 H.264 画面")
                    }
                    if now < nextFrame {
                        // A lone pull can wait for the next frame. When the dashboard
                        // pipelines pulls, acknowledge the surplus without replaying H.264.
                        if conn.hasQueuedVogePull(generation: generation) {
                            if try conn.sendVogeVideo(nil, generation: generation) { stats.emptyReplies += 1 }
                            break
                        }
                        Thread.sleep(forTimeInterval: min(nextFrame - now, 0.01))
                        continue
                    }
                    // Pace from the start of encoding, so encoding and TCP writes do not
                    // add to the frame interval. Do not send catch-up bursts after a delay.
                    let encodeStarted = ProcessInfo.processInfo.systemUptime
                    let frame = queue.sync { () -> H264EncodedFrame? in
                        let image = testPattern ? renderTestPattern(at: encodeStarted) : latest
                        guard let image else { return nil }
                        return encode(image, at: encodeStarted, forceKeyframe: needsKeyframe || encodeStarted - lastKeyframe >= 0.5)
                    }
                    guard active, conn.streamGeneration == generation else { break }
                    guard let frame, !needsKeyframe || (frame.isKeyframe && H264AnnexB.containsNAL(type: 5, in: frame.data)) else {
                        needsKeyframe = true
                        if missingFrameSince == nil { missingFrameSince = encodeStarted }
                        stats.retries += 1
                        if conn.hasQueuedVogePull(generation: generation) {
                            if try conn.sendVogeVideo(nil, generation: generation) { stats.emptyReplies += 1 }
                            break
                        }
                        Thread.sleep(forTimeInterval: 0.01)
                        continue
                    }
                    let writeStarted = ProcessInfo.processInfo.systemUptime
                    guard try conn.sendVogeVideo(frame.data, keyframe: frame.isKeyframe, generation: generation) else { break }
                    needsKeyframe = false
                    missingFrameSince = nil
                    let sent = ProcessInfo.processInfo.systemUptime
                    nextFrame = encodeStarted + interval
                    if let summary = stats.record(frame, at: sent, encodeTime: writeStarted - encodeStarted, writeTime: sent - writeStarted) {
                        onLog(summary)
                    }
                    if first {
                        first = false
                        if testPattern { onLog("无极 250RR 测试图案：已发送首个 H.264 关键帧（\(encodeWidth)×\(encodeHeight)）") }
                        report(testPattern ? CWL("测试图案发送中 · {1}×{2}", [String(encodeWidth), String(encodeHeight)])
                                           : "正在投屏 · \(encodeWidth)×\(encodeHeight) · H.264")
                    }
                    break
                }
            }
        }

        private struct VogeVideoStats {
            private var start: TimeInterval?
            private var frames = 0
            private var bytes = 0
            private var largestFrame = 0
            private var maxEncode: TimeInterval = 0
            private var maxWrite: TimeInterval = 0
            var retries = 0
            var emptyReplies = 0

            mutating func record(_ frame: H264EncodedFrame, at now: TimeInterval,
                                 encodeTime: TimeInterval, writeTime: TimeInterval) -> String? {
                let start = self.start ?? now
                self.start = start
                frames += 1
                bytes += frame.data.count
                largestFrame = max(largestFrame, frame.data.count)
                maxEncode = max(maxEncode, encodeTime)
                maxWrite = max(maxWrite, writeTime)
                let elapsed = now - start
                guard elapsed >= 5 else { return nil }
                let summary = String(format: "无极 250RR 视频 %.1f FPS / %.2f Mbit/s，最大帧 %.1f KiB，最长编码 %.0f ms / 写入 %.0f ms，等待新帧 %d 次，空响应 %d",
                                     Double(frames) / elapsed, Double(bytes) * 8 / elapsed / 1_000_000,
                                     Double(largestFrame) / 1024, maxEncode * 1000, maxWrite * 1000, retries, emptyReplies)
                self = VogeVideoStats(start: now)
                return summary
            }
        }

        private func renderTestPattern(at time: TimeInterval) -> CVPixelBuffer? {
            let width = encodeWidth, height = encodeHeight
            if testPatternBuffer.map({ CVPixelBufferGetWidth($0) != width || CVPixelBufferGetHeight($0) != height }) ?? true {
                var buffer: CVPixelBuffer?
                let result = CVPixelBufferCreate(kCFAllocatorDefault, width, height, kCVPixelFormatType_32BGRA,
                                                [kCVPixelBufferIOSurfacePropertiesKey: [:]] as CFDictionary, &buffer)
                guard result == kCVReturnSuccess else { return nil }
                testPatternBuffer = buffer
            }
            guard let buffer = testPatternBuffer else { return nil }
            let bounds = CGRect(x: 0, y: 0, width: width, height: height)
            let strip = bounds.height * 0.2
            let colors: [CIColor] = [CIColor(red: 1, green: 0, blue: 0),
                                     CIColor(red: 0, green: 1, blue: 0),
                                     CIColor(red: 0, green: 0, blue: 1)]
            var pattern = CIImage(color: .black).cropped(to: bounds)
            for (index, color) in colors.enumerated() {
                let band = CGRect(x: CGFloat(index) * bounds.width / 3, y: strip,
                                  width: bounds.width / 3, height: bounds.height - strip)
                pattern = CIImage(color: color).cropped(to: band).composited(over: pattern)
            }
            let progress = CGFloat(time.truncatingRemainder(dividingBy: 2) / 2)
            let marker = CGRect(x: progress * bounds.width * 0.9, y: 0, width: bounds.width * 0.1, height: strip)
            pattern = CIImage(color: .white).cropped(to: marker).composited(over: pattern)
            compositor.render(pattern, to: buffer, bounds: bounds, colorSpace: CGColorSpaceCreateDeviceRGB())
            return buffer
        }

        private var active: Bool { lock.withLock { !cancelled } }

        private func reconnectExpired(since: TimeInterval, now: TimeInterval = ProcessInfo.processInfo.systemUptime) -> Bool {
            guard now - since >= 180 else { return false }
            onLog("\(profile.label)连续 3 分钟无法连接仪表，已自动停止以节省后台资源")
            report("\(profile.label)持续连接失败，已自动停止")
            onGiveUp?()
            return true
        }

        func requestMirrorPage(completion: @escaping (Bool) -> Void) {
            guard let conn = lock.withLock({ connection }) else { completion(false); return }
            DispatchQueue.global(qos: .userInitiated).async { [weak self, weak conn] in
                guard let self, let conn, self.active else { completion(false); return }
                do {
                    guard try conn.requestMirrorPage() else { completion(false); return }
                    self.queue.async {
                        guard self.lock.withLock({ !self.cancelled && self.connection === conn }) else {
                            completion(false); return
                        }
                        self.lastKeyframe = -.infinity
                        self.requestKeyframe()
                        completion(true)
                    }
                } catch {
                    self.onLog("本田手动恢复投屏页失败：\(error.localizedDescription)")
                    completion(false)
                }
            }
        }

        private func installConnection(_ next: PxcConnection) -> Bool {
            let previous: PxcConnection? = lock.withLock {
                guard !cancelled else { return nil }
                let old = connection
                connection = next
                return old
            }
            previous?.close()
            return active
        }

        private func clearConnection(_ target: PxcConnection) {
            lock.withLock {
                if connection === target { connection = nil }
            }
        }

        private func closeCurrentConnection() {
            let current = lock.withLock { () -> PxcConnection? in
                let old = connection
                connection = nil
                return old
            }
            current?.close()
        }

        private func sleepWhileActive(_ seconds: TimeInterval) {
            let deadline = ProcessInfo.processInfo.systemUptime + seconds
            while active {
                let remaining = deadline - ProcessInfo.processInfo.systemUptime
                if remaining <= 0 { break }
                Thread.sleep(forTimeInterval: min(remaining, 0.05))
            }
        }

        func enteringBackground() {
            guard !testPattern, recoversStalledPull, profile.pxcVariant != .voge250RR else { return }
            queue.async { [weak self] in
                guard let self, self.lock.withLock({ !self.cancelled && self.acceptingFrames }) else { return }
                // Foreground VT sessions can be invalidated shortly after didEnterBackground.
                // Retire them on the codec queue even if a static source sends no more P-frames.
                // Keep the connection and SPS/PPS, but never submit the previous surface as fresh video.
                self.decoder?.invalidate()
                self.decoder = nil
                self.encoder?.invalidate()
                self.encoder = nil
                self.lock.withLock {
                    self.decoded = nil
                    self.decodeError = nil
                    self.encoded = nil
                }
                self.latest = nil
                self.waitingForIDR = true
                self.lastKeyframe = -.infinity
                self.pullWatchdog = PullStallWatchdog()
                let now = ProcessInfo.processInfo.systemUptime
                self.handleCooldownKeyframeAction(self.codecCooldown.beginBackgroundTransition(at: now))
                self.onLog("\(self.profile.label) 转入后台，等待新关键帧重建视频")
            }
        }

        func cancel() {
            let current = lock.withLock { () -> PxcConnection? in
                cancelled = true
                let old = connection
                connection = nil
                return old
            }
            current?.close()
        }

        func append(_ data: Data, keyframe: Bool) {
            var firstFrame = false
            let (accepted, needsKeyframe) = lock.withLock {
                guard !cancelled, acceptingFrames else { return (false, false) }
                receivedFrames += 1
                if receivedFrames == 1 { firstFrame = true }
                if queued >= 6 {
                    let request = !skipping
                    skipping = true
                    return (false, request)
                }
                guard !skipping || keyframe else { return (false, false) }
                skipping = false
                queued += 1
                return (true, false)
            }
            if firstFrame { onLog("\(profile.label) 已收到 CarPlay 视频帧（首帧 \(data.count) 字节，关键帧=\(keyframe)）") }
            if needsKeyframe { requestKeyframe() }
            guard accepted else { return }
            queue.async { [self] in
                defer { lock.withLock { queued -= 1 } }
                guard lock.withLock({ !cancelled && acceptingFrames }) else { return }
                decode(data, keyframe: keyframe)
            }
        }

        // Some encoders silently drop frames across a screen lock. Only recover
        // while the instrument is still pulling. Keep isolated drops harmless.
        private func refreshStalledPull(at now: TimeInterval) {
            let evaluation = pullWatchdog.evaluatePull(
                at: now,
                waitingForIDR: waitingForIDR,
                canRebuildCodec: codecCooldown.canRebuild(at: now)
            )
            if evaluation.rebuildEncoder {
                encoder?.invalidate()
                encoder = nil
                lock.withLock { encoded = nil }
                lastKeyframe = -.infinity
                onLog("\(profile.label) 连续未编码出画面，重建编码器")
            }
            guard evaluation.requestKeyframe else { return }
            // Static maps may legitimately produce no new frames. Keep the last
            // image until a new IDR arrives instead of blanking the display.
            lastKeyframe = -.infinity
            requestKeyframe()
            onLog("\(profile.label) 仪表持续拉帧，已请求刷新视频源")
        }

        private func requestKeyframeAfterCooldown(at now: TimeInterval = ProcessInfo.processInfo.systemUptime) {
            handleCooldownKeyframeAction(codecCooldown.keyframeAction(at: now))
        }

        private func handleCooldownKeyframeAction(_ action: CodecCooldownRecovery.KeyframeAction) {
            switch action {
            case .requestNow:
                lastKeyframe = -.infinity
                requestKeyframe()
            case .coalesced:
                break
            case let .scheduleAfter(delay: delay, token: token):
                queue.asyncAfter(deadline: .now() + delay) { [weak self] in
                    guard let self, self.lock.withLock({ !self.cancelled && self.acceptingFrames }) else { return }
                    let now = ProcessInfo.processInfo.systemUptime
                    let stillNeeded = self.waitingForIDR || (self.usesFreshVideoRecovery && self.latest == nil)
                    if let next = self.codecCooldown.fireScheduledKeyframe(token: token, at: now, stillNeeded: stillNeeded) {
                        self.handleCooldownKeyframeAction(next)
                    }
                }
            }
        }

        private func nextImage() -> CVPixelBuffer? {
            guard profile.pxcVariant == .ufr150vvl else { return latest }
            guard !pendingUFRFrames.isEmpty else { return nil }
            return pendingUFRFrames.removeFirst()
        }

        private func decode(_ data: Data, keyframe: Bool) {
            autoreleasepool {
                do {
                    var picture: [Data] = []
                    for unit in try AnnexB.units(in: data) {
                        if VideoCodec.h264.parameterSet(unit) != nil {
                            if parameters.absorb(unit) {
                                waitingForIDR = true
                                discardStaleFrame()
                            }
                        } else { picture.append(unit) }
                    }
                    if waitingForIDR {
                        guard parameters.isComplete, keyframe, !picture.isEmpty else { return }
                        let now = ProcessInfo.processInfo.systemUptime
                        guard codecCooldown.canRebuild(at: now) else {
                            requestKeyframeAfterCooldown(at: now)
                            return
                        }
                        decoder?.invalidate()
                        decoder = try TailingH264Decoder(configuration: parameters.decoderConfigurationRecord(),
                            output: { [weak self] image in
                                guard let self else { return }
                                self.lock.withLock { self.decoded = image }
                            }, failure: { [weak self] error in
                                guard let self else { return }
                                self.lock.withLock { self.decodeError = error }
                            })
                        waitingForIDR = false
                        codecCooldown.markRecovered()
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
                        #if DEBUG
                        InstrumentLab.current?.decoded(image)
                        #endif
                        inspectMap(image)
                        if profile.pxcVariant == .ufr150vvl {
                            if pendingUFRFrames.count == 6 {
                                pendingUFRFrames.removeAll()
                                waitingForIDR = true
                                requestKeyframe()
                            } else {
                                pendingUFRFrames.append(image)
                            }
                        } else {
                            latest = image
                            pullWatchdog.recordDecodedFrame(at: ProcessInfo.processInfo.systemUptime)
                        }
                    }
                } catch {
                    decoder?.invalidate()
                    decoder = nil
                    lock.withLock { decoded = nil; decodeError = nil }
                    waitingForIDR = true
                    discardStaleFrame()
                    #if DEBUG
                    InstrumentLab.current?.decoderFailed()
                    #endif
                    logCodecFailure("解码", error)
                    requestKeyframeAfterCooldown()
                }
            }
        }

        private func encode(_ image: CVPixelBuffer, at now: Double, forceKeyframe: Bool) -> H264EncodedFrame? {
            autoreleasepool {
                do {
                    if encoder == nil {
                        guard codecCooldown.canRebuild(at: now) else { return nil }
                        let level = [.ns150la, .easyConnLegacy].contains(profile.pxcVariant) ? kVTProfileLevel_H264_Baseline_3_1 : kVTProfileLevel_H264_Baseline_AutoLevel
                        encoder = try H264Encoder(width: encodeWidth, height: encodeHeight,
                                                  fps: effectiveFps, bitrate: effectiveBitrate, profileLevel: level) { [weak self] result in
                            guard let self else { return }
                            self.lock.withLock { self.encoded = result }
                        }
                        lastKeyframe = -.infinity
                    }
                    guard let encoder else { return nil }
                    let stamp = CMTime(seconds: now, preferredTimescale: 1_000_000)
                    let output = try fittedImage(image)
                    #if DEBUG
                    InstrumentLab.current?.scaled(output)
                    #endif
                    try encoder.encode(output, presentationTime: stamp,
                                       forceKeyframe: forceKeyframe || lastKeyframe == -.infinity)
                    encoder.complete()
                    let result = lock.withLock {
                        defer { encoded = nil }
                        return encoded
                    }
                    let frame = try result?.get()
                    if frame?.isKeyframe == true { lastKeyframe = now }
                    return frame
                } catch H264EncoderError.frameDropped {
                    return nil
                } catch {
                    encoder?.invalidate()
                    encoder = nil
                    lastKeyframe = -.infinity
                    lock.withLock { encoded = nil }
                    let discarded = discardStaleFrame()
                    logCodecFailure("编码", error)
                    if discarded || waitingForIDR {
                        requestKeyframeAfterCooldown()
                    }
                    return nil
                }
            }
        }

        @discardableResult
        private func discardStaleFrame() -> Bool {
            guard usesFreshVideoRecovery, latest != nil else { return false }
            latest = nil
            lastKeyframe = -.infinity
            onLog("\(profile.label) 已停止发送旧画面，等待新帧")
            return true
        }

        private func fittedImage(_ image: CVPixelBuffer) throws -> CVPixelBuffer {
            let width = encodeWidth, height = encodeHeight
            if CVPixelBufferGetWidth(image) == width, CVPixelBufferGetHeight(image) == height { return image }
            let buffer: CVPixelBuffer
            if let existing = scaledBuffer, scaledBufferSize == (width, height) {
                buffer = existing
            } else {
                var created: CVPixelBuffer?
                let status = CVPixelBufferCreate(kCFAllocatorDefault, width, height, kCVPixelFormatType_32BGRA,
                                                 [kCVPixelBufferIOSurfacePropertiesKey: [:]] as CFDictionary, &created)
                guard status == kCVReturnSuccess, let created else {
                    throw ConfigurationError("无法分配\(profile.label)缩放画面（\(status)）")
                }
                scaledBuffer = created
                scaledBufferSize = (width, height)
                buffer = created
            }
            let source = CIImage(cvPixelBuffer: image)
            let fit = min(CGFloat(width) / source.extent.width, CGFloat(height) / source.extent.height)
            let scale = profile.pxcVariant == .voge250RR ? min(1, fit) : fit
            let scaled = source.transformed(by: CGAffineTransform(scaleX: scale, y: scale))
            let positioned = scaled.transformed(by: CGAffineTransform(
                translationX: (CGFloat(width) - scaled.extent.width) / 2,
                y: (CGFloat(height) - scaled.extent.height) / 2))
            let bounds = CGRect(x: 0, y: 0, width: width, height: height)
            compositor.render(positioned.composited(over: CIImage(color: .black)).cropped(to: bounds),
                              to: buffer, bounds: bounds, colorSpace: CGColorSpaceCreateDeviceRGB())
            return buffer
        }

        private func logCodecFailure(_ stage: String, _ error: Error) {
            if codecCooldown.recordFailure(at: ProcessInfo.processInfo.systemUptime) {
                onLog("\(profile.label)\(stage)恢复：\(error.localizedDescription)")
            }
        }

        private func reportVideoSubmitted() {
            let size = "\(encodeWidth)×\(encodeHeight) · H.264"
            if onNegotiatedCanvas != nil {
                report(CWL("画面已提交到发送队列 · {1}", [size]))
            } else {
                report("正在投屏 · \(size)")
            }
        }

        private func report(_ message: String) {
            guard active, message != status else { return }
            status = message
            DispatchQueue.main.async { [weak self] in
                guard let self, self.active else { return }
                self.onState(message)
            }
        }

        func close() {
            lock.withLock { acceptingFrames = false }
            closeCurrentConnection()
            decoder?.invalidate()
            decoder = nil
            encoder?.invalidate()
            encoder = nil
            scaledBuffer = nil
            scaledBufferSize = (0, 0)
            latest = nil
        }
    }
}
