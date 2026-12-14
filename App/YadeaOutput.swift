// SPDX-License-Identifier: GPL-3.0-or-later
import CoreGraphics
import CoreImage
import CoreVideo
import Foundation

/// Decodes CarPlay H.264 on a dedicated decode queue and streams bounded JPEG frames to a Yadea
/// dashboard over TCP 8888 (control) + UDP 8889 (fragmented JPEG) on an independent sender thread.
/// Uses CPU rendering / 1:1 CVPixelBuffer fast path so projection continues smoothly while locked.
final class YadeaOutput {
    private let decodeQueue = DispatchQueue(label: "CarWithin.yadea.decode", qos: .userInitiated)
    private let stateLock = NSLock()
    private var session: Session?
    private var lastLaunch: LaunchConfig?
    private var bmsImage: CGImage?
    private var bmsConfiguration = ANTBMSCardConfiguration()

    private struct LaunchConfig {
        let endpointProvider: () -> (local: String, target: String)
        let controlPort: UInt16
        let videoPort: UInt16
        let onState: (String) -> Void
        let onLog: (String) -> Void
        let onDisplay: ((YadeaDisplay) -> Void)?
        let requestKeyframe: () -> Void
    }

    deinit { stop() }

    func setBMSOverlay(_ image: CGImage?, configuration: ANTBMSCardConfiguration) {
        let current: Session? = stateLock.withLock {
            bmsImage = image
            bmsConfiguration = configuration
            return session
        }
        current?.setBMSOverlay(image, configuration: configuration)
    }

    func start(localAddress: String, targetAddress: String,
               controlPort: UInt16 = YadeaProtocol.controlPort,
               videoPort: UInt16 = YadeaProtocol.videoPort,
               endpointProvider: (() -> (local: String, target: String))? = nil,
               onState: @escaping (String) -> Void,
               onLog: @escaping (String) -> Void,
               onDisplay: ((YadeaDisplay) -> Void)? = nil,
               requestKeyframe: @escaping () -> Void) {
        let resolvedProvider = endpointProvider ?? { (localAddress, targetAddress) }
        let launch = LaunchConfig(
            endpointProvider: resolvedProvider,
            controlPort: controlPort,
            videoPort: videoPort,
            onState: onState,
            onLog: onLog,
            onDisplay: onDisplay,
            requestKeyframe: requestKeyframe
        )
        let previous: Session? = stateLock.withLock {
            let old = session
            session = nil
            lastLaunch = launch
            return old
        }
        if let previous {
            previous.cancel()
            decodeQueue.async { previous.close() }
        }
        launchSession(launch)
    }

    func retryNow() {
        let (current, launch): (Session?, LaunchConfig?) = stateLock.withLock {
            (session, lastLaunch)
        }
        if let current, current.triggerRetryNow() {
            return
        }
        if let launch {
            launchSession(launch)
        }
    }

    func append(_ data: Data, codec: VideoCodec, keyframe: Bool) {
        guard codec == .h264 else { return }
        let current = stateLock.withLock { session }
        current?.append(data, keyframe: keyframe)
    }

    func stop() {
        let previous: Session? = stateLock.withLock {
            lastLaunch = nil
            let old = session
            session = nil
            return old
        }
        guard let previous else { return }
        previous.cancel()
        decodeQueue.async { previous.close() }
    }

    private func launchSession(_ launch: LaunchConfig) {
        let next = Session(
            decodeQueue: decodeQueue,
            endpointProvider: launch.endpointProvider,
            controlPort: launch.controlPort,
            videoPort: launch.videoPort,
            onState: launch.onState,
            onLog: launch.onLog,
            onDisplay: launch.onDisplay,
            requestKeyframe: launch.requestKeyframe
        )
        let (overlay, configuration, replaced): (CGImage?, ANTBMSCardConfiguration, Session?) = stateLock.withLock {
            let old = session
            session = next
            return (bmsImage, bmsConfiguration, old)
        }
        if let replaced {
            replaced.cancel()
            decodeQueue.async { replaced.close() }
        }
        next.setBMSOverlay(overlay, configuration: configuration)
        next.start()
    }

    private final class Session: @unchecked Sendable {
        let decodeQueue: DispatchQueue
        let endpointProvider: () -> (local: String, target: String)
        let controlPort: UInt16
        let videoPort: UInt16
        let onState: (String) -> Void
        let onLog: (String) -> Void
        let onDisplay: ((YadeaDisplay) -> Void)?
        let requestKeyframe: () -> Void

        // Shared handoff state protected by `lock` (held for microseconds only).
        private let lock = NSLock()
        private var cancelled = false
        private var hasEnded = false
        private var acceptingFrames = true
        private var queued = 0
        private var skipping = false
        private var decoded: CVPixelBuffer?
        private var decodeError: Error?
        private var activeConnection: YadeaConnection?
        private var latestFrame: CVPixelBuffer?
        private var latestFrameID: UInt64 = 0
        private var bmsImage: CGImage?
        private var bmsConfiguration = ANTBMSCardConfiguration()
        private var bmsRevision: UInt64 = 0
        private var retrySignal: UInt64 = 0
        private var forceReconnectRequested = false

        // Decode-queue-only state.
        private var decoder: TailingH264Decoder?
        private var parameters = VideoParameterSets(codec: .h264)
        private var waitingForIDR = true
        private var lastCodecFailure = -Double.infinity
        private var consecutiveCodecFailures = 0

        // Sender-thread-only state.
        private let canvas = InstrumentVideoCanvas()
        private var appliedBMSRevision: UInt64 = 0
        private var lastEncodedFrameID: UInt64 = 0
        private var lastTransientUDPLog = -Double.infinity
        private var status = ""

        private static let retryWindowSeconds: TimeInterval = 180
        private static let stableSeconds: TimeInterval = 10
        private static let healthCheckInterval: TimeInterval = 0.2

        init(decodeQueue: DispatchQueue,
             endpointProvider: @escaping () -> (local: String, target: String),
             controlPort: UInt16, videoPort: UInt16,
             onState: @escaping (String) -> Void,
             onLog: @escaping (String) -> Void,
             onDisplay: ((YadeaDisplay) -> Void)?,
             requestKeyframe: @escaping () -> Void) {
            self.decodeQueue = decodeQueue
            self.endpointProvider = endpointProvider
            self.controlPort = controlPort
            self.videoPort = videoPort
            self.onState = onState
            self.onLog = onLog
            self.onDisplay = onDisplay
            self.requestKeyframe = requestKeyframe
        }

        func setBMSOverlay(_ image: CGImage?, configuration: ANTBMSCardConfiguration) {
            lock.withLock {
                bmsImage = image
                bmsConfiguration = configuration
                bmsRevision &+= 1
            }
        }

        /// Wakes any retry backoff immediately or forces a fresh reconnect if currently stuck.
        /// Returns false if this session has already exited its worker loop.
        func triggerRetryNow() -> Bool {
            let (handled, connection): (Bool, YadeaConnection?) = lock.withLock {
                guard !cancelled, !hasEnded else { return (false, nil) }
                retrySignal &+= 1
                forceReconnectRequested = true
                return (true, activeConnection)
            }
            if handled {
                onLog(CWL("已手动触发雅迪仪表立即重连"))
                connection?.close()
            }
            return handled
        }

        func start() {
            report(CWL("正在连接雅迪仪表…"))
            DispatchQueue.global(qos: .userInitiated).async { [self] in
                var retryAttempt = 0
                var retryWindowStarted: TimeInterval?

                while active {
                    let endpoint = endpointProvider()
                    let connection = YadeaConnection(log: onLog)
                    let registered = lock.withLock { () -> Bool in
                        guard !cancelled else { return false }
                        activeConnection = connection
                        forceReconnectRequested = false
                        return true
                    }
                    guard registered else {
                        connection.close()
                        break
                    }

                    var connected = false
                    var connectedAt: TimeInterval = 0
                    var failure: Error?
                    do {
                        let display = try connection.start(local: endpoint.local, target: endpoint.target,
                                                           tcpPort: controlPort, udpPort: videoPort)
                        connected = true
                        connectedAt = ProcessInfo.processInfo.systemUptime
                        guard active else { break }

                        if let onDisplay, display.negotiated {
                            DispatchQueue.main.async { onDisplay(display) }
                        }

                        // Ensure the first frame after (re)connect encodes immediately.
                        lastEncodedFrameID = 0
                        if lock.withLock({ latestFrame == nil }) {
                            requestKeyframe()
                        }

                        let bounds = CGRect(x: 0, y: 0, width: display.width, height: display.height)
                        let qualities: [CGFloat] = display.width * display.height > 320 * 240
                            ? [0.72, 0.64, 0.54, 0.44, 0.34, 0.22, 0.12]
                            : [0.80, 0.72, 0.62, 0.50, 0.35, 0.20, 0.10]
                        let frameInterval = 1.0 / Double(max(1, display.fps))

                        report(CWL("仪表已连接 · {1}×{2} @ {3} FPS，等待 CarPlay 画面…",
                                   [String(display.width), String(display.height), String(display.fps)]))
                        onLog(CWL("雅迪 JPEG 转码使用 CPU，锁屏后继续更新画面（上限 80 KiB）"))

                        var nextFrame: TimeInterval?
                        var lastHealthCheck = ProcessInfo.processInfo.systemUptime
                        var statsStarted = lastHealthCheck
                        var sentFrames = 0
                        var droppedFrames = 0
                        var totalBytes = 0
                        var maxBytes = 0

                        while active {
                            let shouldContinue = try autoreleasepool { () throws -> Bool in
                                let now = ProcessInfo.processInfo.systemUptime
                                if now - lastHealthCheck >= Self.healthCheckInterval {
                                    try connection.checkHealth()
                                    lastHealthCheck = now
                                }
                                if retryAttempt > 0, now - connectedAt >= Self.stableSeconds {
                                    retryAttempt = 0
                                    retryWindowStarted = nil
                                }

                                let snapshot = lock.withLock {
                                    (frame: latestFrame, frameID: latestFrameID,
                                     bms: bmsImage, bmsConfig: bmsConfiguration, bmsRev: bmsRevision)
                                }
                                guard let frame = snapshot.frame else {
                                    Thread.sleep(forTimeInterval: 0.025)
                                    return true
                                }

                                let targetTime = nextFrame ?? now
                                let remaining = targetTime - now
                                if remaining > 0 {
                                    Thread.sleep(forTimeInterval: min(remaining, 0.015))
                                    return true
                                }
                                var upcoming = targetTime + frameInterval
                                if upcoming < now - frameInterval {
                                    upcoming = now
                                }
                                nextFrame = upcoming
                                guard active else { return false }

                                var bmsChanged = false
                                if snapshot.bmsRev != appliedBMSRevision {
                                    canvas.setBMSOverlay(snapshot.bms, configuration: snapshot.bmsConfig)
                                    appliedBMSRevision = snapshot.bmsRev
                                    bmsChanged = true
                                }
                                let needsRefresh = snapshot.frameID != lastEncodedFrameID || bmsChanged
                                guard let jpeg = canvas.boundedJPEG(frame, in: bounds, refresh: needsRefresh,
                                                                    byteLimit: YadeaProtocol.imageHardLimit,
                                                                    qualities: qualities) else {
                                    droppedFrames += 1
                                    return true
                                }
                                lastEncodedFrameID = snapshot.frameID

                                do {
                                    try connection.sendJPEG(jpeg)
                                    sentFrames += 1
                                    totalBytes += jpeg.count
                                    maxBytes = max(maxBytes, jpeg.count)
                                    report(CWL("正在投屏 · {1}×{2} · JPEG · {3} FPS",
                                               [String(display.width), String(display.height), String(display.fps)]))
                                } catch let error as NinebotSocketError where error.isTransient {
                                    droppedFrames += 1
                                    let t = ProcessInfo.processInfo.systemUptime
                                    if t - lastTransientUDPLog >= 5 {
                                        lastTransientUDPLog = t
                                        onLog(CWL("雅迪 UDP 发送缓冲区繁忙，已跳过一帧：{1}", [error.localizedDescription]))
                                    }
                                }

                                let elapsed = ProcessInfo.processInfo.systemUptime - statsStarted
                                if elapsed >= 5, sentFrames > 0 {
                                    let fps = Double(sentFrames) / elapsed
                                    let avgKB = Double(totalBytes) / Double(sentFrames) / 1024.0
                                    let maxKB = Double(maxBytes) / 1024.0
                                    onLog(String(format: CWL("雅迪窗口 %.1f 秒：发送 %.1f FPS，JPEG 平均 %.1f / 最大 %.1f KiB，跳过 %d 帧"),
                                                 elapsed, fps, avgKB, maxKB, droppedFrames))
                                    statsStarted = ProcessInfo.processInfo.systemUptime
                                    sentFrames = 0; droppedFrames = 0; totalBytes = 0; maxBytes = 0
                                }
                                return true
                            }
                            if !shouldContinue { break }
                        }
                    } catch {
                        failure = error
                    }

                    let manualReconnect = lock.withLock { () -> Bool in
                        if activeConnection === connection { activeConnection = nil }
                        let forced = forceReconnectRequested
                        forceReconnectRequested = false
                        return forced
                    }
                    if connected && !manualReconnect {
                        connection.finish()
                    } else {
                        connection.close()
                    }

                    guard active else { break }
                    if manualReconnect {
                        retryAttempt = 0
                        retryWindowStarted = nil
                        report(CWL("正在重新连接雅迪仪表…"))
                        continue
                    }
                    guard let error = failure else { break }

                    let now = ProcessInfo.processInfo.systemUptime
                    if connected, now - connectedAt >= Self.stableSeconds {
                        retryAttempt = 0
                        retryWindowStarted = nil
                    }
                    let windowStart = retryWindowStarted ?? now
                    retryWindowStarted = windowStart
                    if now - windowStart >= Self.retryWindowSeconds {
                        let message = CWL("雅迪持续重连超过 3 分钟仍失败，请检查仪表 Wi-Fi 或点「立即重连仪表」：{1}",
                                          [error.localizedDescription])
                        onLog(message)
                        report(message)
                        break
                    }

                    retryAttempt += 1
                    let delay: Int = retryAttempt <= 1 ? 1 : retryAttempt == 2 ? 2 : retryAttempt == 3 ? 4 : 5
                    if retryAttempt <= 3 || retryAttempt % 6 == 0 {
                        onLog(CWL("雅迪连接中断（{1}），{2} 秒后重试（第 {3} 次）",
                                  [error.localizedDescription, String(delay), String(retryAttempt)]))
                    }
                    report(CWL("雅迪连接中断，{1} 秒后自动重连（第 {2} 次）",
                               [String(delay), String(retryAttempt)]))

                    let signalBeforeSleep = lock.withLock { retrySignal }
                    let sleepResult = sleepInterruptible(TimeInterval(delay), retrySignal: signalBeforeSleep)
                    if sleepResult == .cancelled { break }
                    if sleepResult == .manualRetry {
                        retryAttempt = 0
                        retryWindowStarted = nil
                        report(CWL("正在重新连接雅迪仪表…"))
                    } else {
                        report(CWL("正在重连雅迪仪表（第 {1} 次）…", [String(retryAttempt)]))
                    }
                }

                lock.withLock { hasEnded = true }
                decodeQueue.async { [self] in close() }
            }
        }

        private enum SleepOutcome { case elapsed, manualRetry, cancelled }

        private func sleepInterruptible(_ duration: TimeInterval, retrySignal initialSignal: UInt64) -> SleepOutcome {
            let deadline = ProcessInfo.processInfo.systemUptime + duration
            while true {
                let (isCancelled, signal) = lock.withLock { (cancelled, retrySignal) }
                if isCancelled { return .cancelled }
                if signal != initialSignal { return .manualRetry }
                let remaining = deadline - ProcessInfo.processInfo.systemUptime
                if remaining <= 0 { return .elapsed }
                Thread.sleep(forTimeInterval: min(remaining, 0.025))
            }
        }

        private var active: Bool { lock.withLock { !cancelled } }

        func cancel() {
            let connection: YadeaConnection? = lock.withLock {
                cancelled = true
                return activeConnection
            }
            connection?.requestStop()
        }

        func append(_ data: Data, keyframe: Bool) {
            let (accepted, needsKeyframe) = lock.withLock {
                guard !cancelled, acceptingFrames else { return (false, false) }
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
            if needsKeyframe { requestKeyframe() }
            guard accepted else { return }
            decodeQueue.async { [self] in
                defer { lock.withLock { queued -= 1 } }
                guard lock.withLock({ !cancelled && acceptingFrames }) else { return }
                decode(data, keyframe: keyframe)
            }
        }

        private func decode(_ data: Data, keyframe: Bool) {
            autoreleasepool {
                do {
                    var picture: [Data] = []
                    for unit in try AnnexB.units(in: data) {
                        if VideoCodec.h264.parameterSet(unit) != nil {
                            if parameters.absorb(unit) { waitingForIDR = true }
                        } else {
                            picture.append(unit)
                        }
                    }
                    if waitingForIDR {
                        guard parameters.isComplete, keyframe, !picture.isEmpty else { return }
                        // Immediately recover on the first IDR after a lock-screen invalidation (-12903);
                        // only throttle if consecutive rebuild attempts keep failing.
                        if consecutiveCodecFailures >= 2,
                           ProcessInfo.processInfo.systemUptime - lastCodecFailure < 0.5 {
                            requestKeyframe()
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
                    }
                    guard let decoder, !picture.isEmpty else { return }
                    try decoder.decode(AnnexB.lengthPrefixed(picture),
                        presentationTimeMicroseconds: Int64(ProcessInfo.processInfo.systemUptime * 1_000_000),
                        isKeyframe: keyframe)
                    decoder.waitForFrames()
                    let (image, error) = lock.withLock {
                        defer { decoded = nil; decodeError = nil }
                        return (decoded, decodeError)
                    }
                    if let error { throw error }
                    if let image {
                        consecutiveCodecFailures = 0
                        lock.withLock {
                            latestFrame = image
                            latestFrameID &+= 1
                        }
                    }
                } catch {
                    consecutiveCodecFailures += 1
                    decoder?.invalidate()
                    decoder = nil
                    lock.withLock { decoded = nil; decodeError = nil }
                    waitingForIDR = true
                    let now = ProcessInfo.processInfo.systemUptime
                    if now - lastCodecFailure > 4 {
                        onLog(CWL("雅迪解码恢复：{1}", [error.localizedDescription]))
                    }
                    lastCodecFailure = now
                    requestKeyframe()
                }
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
            let connection: YadeaConnection? = lock.withLock {
                acceptingFrames = false
                latestFrame = nil
                return activeConnection
            }
            connection?.requestStop()
            decoder?.invalidate()
            decoder = nil
        }
    }
}
