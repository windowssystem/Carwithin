import AVFoundation
import CoreGraphics
import CoreVideo
import Foundation
import VideoToolbox

final class DeclaredJPEGOutput {
    private var session: Session?
    private var overlay: CGImage?
    private var overlayConfiguration = ANTBMSCardConfiguration()

    func setBMSOverlay(_ image: CGImage?, configuration: ANTBMSCardConfiguration) {
        overlay = image
        overlayConfiguration = configuration
        session?.setBMSOverlay(image, configuration: configuration)
    }

    func start(local: String, preset: VehiclePreset, state: @escaping (String) -> Void,
               keyframe: @escaping () -> Void,
               negotiated: ((DeclaredJPEGProtocol.Display?) -> Void)? = nil) {
        stop()
        guard let rules = preset.protocolRules, let controlPort = preset.controlPort,
              let videoPort = preset.videoPort else { return }
        let next = Session(passthrough: rules.passthroughH264 == true, state: state, keyframe: keyframe)
        session = next
        next.setBMSOverlay(overlay, configuration: overlayConfiguration)
        next.connect(local: local, target: preset.address, control: controlPort, video: videoPort, rules: rules, negotiated: negotiated)
    }

    func append(_ data: Data, codec: VideoCodec, keyframe: Bool) {
        if codec == .h264 { session?.append(data, keyframe: keyframe) }
    }

    func stop() {
        session?.stop()
        session = nil
    }

    deinit { stop() }

    private final class Session: @unchecked Sendable {
        private let queue = DispatchQueue(label: "CarWithin.DeclaredJPEG")
        private let lock = NSLock()
        private var active = true
        private var ready = false
        private var pending = 0
        private var droppedInput = false
        private var waitingForKeyframe = true
        private var latest: CVPixelBuffer?
        private var fresh = false
        private var decodeError: Error?
        private let passthrough: Bool
        private var videoWasReady = false
        private let state: (String) -> Void
        private let keyframe: () -> Void

        private let canvas = InstrumentVideoCanvas()
        private var connection: DeclaredJPEGConnection?
        private var timer: DispatchSourceTimer?
        private var encoder: H264Encoder?
        private var encoded: Result<H264EncodedFrame, Error>?
        private var lastKeyframe = -Double.infinity
        private var decoder: TailingH264Decoder?
        private var parameters = VideoParameterSets(codec: .h264)
        private var announcedFrame = false
        private var announcedDecodedFrame = false
        private var lastDecoderDiagnostic = -Double.infinity
        private var nextFrame = 0.0
        private var retry: (() -> Void)?
        private var disconnectedAt: TimeInterval?
        private var retryCount = 0
        private var refresh = PullStallWatchdog()

        init(passthrough: Bool, state: @escaping (String) -> Void, keyframe: @escaping () -> Void) {
            self.passthrough = passthrough
            self.state = state
            self.keyframe = keyframe
        }

        func connect(local: String, target: String, control: UInt16, video: UInt16, rules: DeclaredJPEGProtocol,
                     negotiated: ((DeclaredJPEGProtocol.Display?) -> Void)?) {
            queue.async { [self] in
                guard lock.withLock({ active }) else { return }
                // Only reopen a fixed-canvas TCP/UDP pair. Dynamic canvases are
                // negotiated with NativeReceiver once per source session.
                if negotiated == nil && !rules.usesH264 && rules.udpControl != true && rules.heartbeat != nil {
                    retry = { [weak self] in
                        guard let self, let since = self.disconnectedAt,
                              self.lock.withLock({ self.active }) else { return }
                        guard ProcessInfo.processInfo.systemUptime - since < 180 else {
                            self.report("仪表重连超时，已停止重试")
                            return
                        }
                        guard let current = ReceiverConfiguration.wifiIPv4Address(),
                              current != target, TailingDiscovery.isOnSameSubnet(localIP: current, peerIP: local) else {
                            self.scheduleRetry()
                            return
                        }
                        self.connect(local: current, target: target, control: control, video: video,
                                     rules: rules, negotiated: nil)
                    }
                }
                report(CWL("正在连接自定义协议仪表…"))
                do {
                    let connection = try DeclaredJPEGConnection(local: local, target: target, controlPort: control,
                                                                videoPort: video, rules: rules)
                    self.connection = connection
                    let display = try connection.start { self.lock.withLock { self.active } }
                    guard lock.withLock({ active }) else { return }
                    let bounds = CGRect(x: 0, y: 0, width: display.width, height: display.height)
                    let timer = DispatchSource.makeTimerSource(queue: queue)
                    let frameInterval = 1 / Double(display.fps)
                    timer.schedule(deadline: .now(), repeating: min(frameInterval, 0.05), leeway: .milliseconds(5))
                    timer.setEventHandler { [weak self] in
                        self?.tick(bounds: bounds, frameInterval: frameInterval, frameLimit: rules.frameLimit,
                                   h264Bitrate: rules.h264Bitrate, fps: display.fps)
                    }
                    self.timer = timer
                    nextFrame = ProcessInfo.processInfo.systemUptime
                    refresh = PullStallWatchdog()
                    if disconnectedAt != nil { report("仪表已重新握手，等待新画面") }
                    timer.resume()
                    lock.withLock { ready = true }
                    let dimensions = "\(display.width)×\(display.height) · \(display.fps) FPS"
                    report(rules.udpControl == true
                        ? CWL("仪表 UDP 已就绪，等待应答 · {1}", [dimensions])
                        : CWL("仪表已连接 · {1}", [dimensions]))
                    negotiated?(display)
                    keyframe()
                } catch {
                    fail(error)
                    negotiated?(nil)
                }
            }
        }

        func append(_ data: Data, keyframe: Bool) {
            let (accepted, gap, recover) = lock.withLock {
                guard active, ready else { return (false, false, false) }
                if pending >= 4 {
                    let recover = !droppedInput
                    droppedInput = true
                    return (false, false, recover)
                }
                let gap = droppedInput
                droppedInput = false
                pending += 1
                return (true, gap, false)
            }
            if recover { self.keyframe() }
            guard accepted else { return }
            queue.async { [self] in
                defer { lock.withLock { pending -= 1 } }
                guard lock.withLock({ active && ready }) else { return }
                if gap { waitingForKeyframe = true }
                do {
                    if passthrough {
                        guard let connection, connection.canSend, keyframe || !waitingForKeyframe else { return }
                        try connection.send(data, keyframe: keyframe)
                        waitingForKeyframe = false
                        if !announcedFrame { announcedFrame = true; report(CWL("自定义协议仪表正在投屏")) }
                        return
                    }
                    var picture: [Data] = []
                    var formatChanged = false
                    for unit in try AnnexB.units(in: data) {
                        if VideoCodec.h264.parameterSet(unit) != nil {
                            if parameters.absorb(unit) { formatChanged = true }
                        } else {
                            picture.append(unit)
                        }
                    }
                    if formatChanged { waitingForKeyframe = true }
                    if waitingForKeyframe || decoder == nil {
                        // SPS/PPS may arrive as an independent access unit before the IDR.
                        guard parameters.isComplete, keyframe, !picture.isEmpty else {
                            let now = ProcessInfo.processInfo.systemUptime
                            if keyframe, now - lastDecoderDiagnostic >= 2 {
                                lastDecoderDiagnostic = now
                                report(CWL("自定义协议等待 H.264 参数集或有效关键帧"))
                                self.keyframe()
                            }
                            return
                        }
                        decoder?.invalidate()
                        decoder = try TailingH264Decoder(configuration: parameters.decoderConfigurationRecord(),
                            output: { [weak self] image in
                                guard let self else { return }
                                self.lock.withLock { self.latest = image; self.fresh = true }
                            }, failure: { [weak self] error in
                                guard let self else { return }
                                self.lock.withLock { self.decodeError = error }
                            })
                        waitingForKeyframe = false
                    }
                    if !picture.isEmpty {
                        try decoder?.decode(AnnexB.lengthPrefixed(picture),
                                            presentationTimeMicroseconds: Int64(ProcessInfo.processInfo.systemUptime * 1_000_000),
                                            isKeyframe: keyframe)
                        decoder?.waitForFrames()
                        if let error = lock.withLock({ let error = decodeError; decodeError = nil; return error }) {
                            throw error
                        }
                        if lock.withLock({ fresh }) {
                            refresh.recordDecodedFrame(at: ProcessInfo.processInfo.systemUptime)
                        }
                        if !announcedDecodedFrame, lock.withLock({ latest != nil }) {
                            announcedDecodedFrame = true
                            report(CWL("自定义协议已解码首帧，等待发往仪表"))
                        }
                    }
                } catch let error as NinebotSocketError where passthrough && error.isTransient {
                    self.keyframe()
                } catch {
                    if passthrough { fail(error); return }
                    decoder?.invalidate()
                    decoder = nil
                    lock.withLock { decodeError = nil }
                    waitingForKeyframe = true
                    let now = ProcessInfo.processInfo.systemUptime
                    if now - lastDecoderDiagnostic >= 2 {
                        lastDecoderDiagnostic = now
                        report(CWL("自定义协议 H.264 解码恢复：{1}", [error.localizedDescription]))
                    }
                    self.keyframe()
                }
            }
        }

        func setBMSOverlay(_ image: CGImage?, configuration: ANTBMSCardConfiguration) {
            queue.async { [self] in canvas.setBMSOverlay(image, configuration: configuration) }
        }

        func stop() {
            lock.withLock { active = false }
            queue.async { [self] in close() }
        }

        private func tick(bounds: CGRect, frameInterval: TimeInterval, frameLimit: Int, h264Bitrate: Int?, fps: Int) {
            guard lock.withLock({ active }), let connection else { return }
            do {
                try connection.checkHeartbeat()
                if passthrough {
                    if connection.canSend && !videoWasReady {
                        report(CWL("自定义协议收到仪表 UDP 应答"))
                        keyframe()
                    } else if !connection.canSend {
                        waitingForKeyframe = true
                    }
                    videoWasReady = connection.canSend
                    return
                }
                let now = ProcessInfo.processInfo.systemUptime
                guard now + 0.002 >= nextFrame else { return }
                nextFrame += frameInterval
                if nextFrame <= now { nextFrame = now + frameInterval }
                if connection.canSend && (waitingForKeyframe || self.refresh.lastDecodedAt == nil),
                   self.refresh.evaluatePull(at: now, waitingForIDR: waitingForKeyframe, canRebuildCodec: true).requestKeyframe {
                    keyframe()
                }
                let (image, refresh) = lock.withLock {
                    defer { fresh = false }
                    return (latest, fresh)
                }
                if connection.canSend && !videoWasReady && h264Bitrate != nil {
                    report(CWL("自定义协议收到仪表 UDP 应答"))
                    lastKeyframe = -Double.infinity
                }
                videoWasReady = connection.canSend
                guard let image, connection.canSend else { return }
                if let h264Bitrate {
                    let width = Int(bounds.width)
                    let height = Int(bounds.height)
                    if encoder == nil {
                        encoder = try H264Encoder(width: width, height: height, fps: fps, bitrate: h264Bitrate,
                            profileLevel: kVTProfileLevel_H264_Baseline_AutoLevel) { [weak self] result in
                                guard let self else { return }
                                self.lock.withLock { self.encoded = result }
                            }
                    }
                    guard let encoder else { return }
                    try encoder.encode(try canvas.fittedImage(image, width: width, height: height),
                        presentationTime: CMTime(seconds: now, preferredTimescale: 1_000_000),
                        forceKeyframe: now - lastKeyframe >= 0.5)
                    encoder.complete()
                    let result = lock.withLock { let value = encoded; encoded = nil; return value }
                    if let frame = try result?.get() {
                        try connection.send(frame.data, keyframe: frame.isKeyframe)
                        if frame.isKeyframe { lastKeyframe = now }
                        if !announcedFrame { announcedFrame = true; report(CWL("自定义协议仪表正在投屏")) }
                    }
                    return
                }
                guard let jpeg = canvas.boundedJPEG(image, in: bounds, refresh: refresh,
                                                    byteLimit: frameLimit, qualities: [0.7, 0.5, 0.3, 0.1]) else { return }
                try connection.send(jpeg)
                if disconnectedAt != nil { disconnectedAt = nil; retryCount = 0 }
                if !announcedFrame { announcedFrame = true; report(CWL("自定义协议仪表正在投屏")) }
            } catch H264EncoderError.frameDropped {
                // VideoToolbox can discard frames under bitrate pressure.
            } catch let error as NinebotSocketError where error.isTransient {
                // Skip a frame when the datagram socket is busy.
            } catch { fail(error) }
        }

        private func scheduleRetry() {
            guard let retry, lock.withLock({ active }) else { return }
            let delays = [1.0, 2.0, 4.0, 5.0]
            let delay = delays[min(retryCount, delays.count - 1)]
            retryCount += 1
            queue.asyncAfter(deadline: .now() + delay) { retry() }
        }

        private func fail(_ error: Error) {
            report(CWL("自定义协议仪表连接失败：{1}", [error.localizedDescription]))
            lock.withLock { ready = false }
            close()
            if retry != nil, (error as? TailingError)?.isTransportInterruption == true ||
                (error as? NinebotSocketError)?.requiresRebind == true {
                if disconnectedAt == nil { disconnectedAt = ProcessInfo.processInfo.systemUptime }
                report("仪表链路中断，等待重新连接…")
                scheduleRetry()
            }
        }

        private func close() {
            timer?.cancel()
            timer = nil
            connection?.finish()
            connection = nil
            decoder?.invalidate()
            decoder = nil
            encoder?.invalidate()
            encoder = nil
            waitingForKeyframe = true
            videoWasReady = false
            lastKeyframe = -.infinity
            announcedDecodedFrame = false
            announcedFrame = false
            canvas.discardRenderCaches()
            lock.withLock {
                latest = nil
                fresh = false
                encoded = nil
                decodeError = nil
            }
        }

        private func report(_ message: String) {
            DispatchQueue.main.async { [weak self] in
                guard let self, self.lock.withLock({ self.active }) else { return }
                self.state(message)
            }
        }
    }
}
