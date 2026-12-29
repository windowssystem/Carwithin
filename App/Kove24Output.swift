import CoreImage
import Foundation
import VideoToolbox

/// CarPlay H.264 -> bounded decoder -> aspect-fit compositor -> 600x1024 H.264 -> ThinkerRide.
final class KoveOutput {
    private let queue = DispatchQueue(label: "CarWithin.kove.output", qos: .userInitiated)
    private var session: Session?

    deinit { stop() }

    func start(localAddress: String, profile: Kove800XProfile,
               onState: @escaping (String) -> Void, onLog: @escaping (String) -> Void,
               onControl: @escaping (CarPlayControl) -> Void, requestKeyframe: @escaping () -> Void) {
        stop()
        let next = Session(queue: queue, localAddress: localAddress, profile: profile,
                           onState: onState, onLog: onLog, onControl: onControl, requestKeyframe: requestKeyframe)
        session = next
        next.start()
    }

    func append(_ data: Data, codec: VideoCodec, keyframe: Bool) {
        guard codec == .h264 else { return }
        session?.append(data, keyframe: keyframe)
    }

    func enteringBackground() {
        session?.refreshAfterTransition()
    }

    func stop() {
        guard let previous = session else { return }
        session = nil
        previous.cancel()
        queue.async { previous.close() }
    }

    private final class Session: @unchecked Sendable {
        let queue: DispatchQueue
        let profile: Kove800XProfile
        let onState: (String) -> Void
        let onLog: (String) -> Void
        let requestKeyframe: () -> Void
        private let lock = NSLock()
        private var cancelled = false
        private var acceptingFrames = true
        private var queued = 0
        private var skipping = false
        private var decoded: CVPixelBuffer?
        private var decodeError: Error?
        private var encoded: Result<H264EncodedFrame, Error>?
        private let connection: KoveConnection
        private var decoder: TailingH264Decoder?
        private var encoder: H264Encoder?
        private var parameters = VideoParameterSets(codec: .h264)
        private var waitingForIDR = true
        private var latest: CVPixelBuffer?
        private lazy var compositor = CIContext(options: [.useSoftwareRenderer: true, .cacheIntermediates: false])
        private var retryDecodeAt = 0.0
        private var retryEncodeAt = 0.0
        private var lastDecodedAt = 0.0
        private var lastRequest = -Double.infinity
        private var lastFailureLog: [String: Double] = [:]
        private var needsOutputIDR = true
        private var useSoftwareOnRetry = false
        private var decodedCount = 0
        private var sentCount = 0
        private var lastProgress = 0.0
        private var emptyEncodes = 0
        private var emptyDecodes = 0
        private var status = ""

        init(queue: DispatchQueue, localAddress: String, profile: Kove800XProfile,
             onState: @escaping (String) -> Void, onLog: @escaping (String) -> Void,
             onControl: @escaping (CarPlayControl) -> Void, requestKeyframe: @escaping () -> Void) {
            self.queue = queue
            self.profile = profile
            self.onState = onState
            self.onLog = onLog
            self.requestKeyframe = requestKeyframe
            self.connection = KoveConnection(localAddress: localAddress, profile: profile,
                onLog: onLog, onControl: onControl)
        }

        func start() {
            report("正在连接凯越 800X 蓝牙与仪表…")
            connection.start()
            DispatchQueue.global(qos: .userInitiated).async { [self] in
                var first = true
                var videoGeneration: UInt64 = 0
                var nextFrame = ProcessInfo.processInfo.systemUptime
                do {
                    while active {
                        let generation: UInt64
                        do {
                            generation = try connection.waitForVideo()
                        } catch TailingError.timeout {
                            report("正在等待凯越 800X 回连，请在仪表打开屏幕导航…")
                            continue
                        }
                        if generation != videoGeneration {
                            videoGeneration = generation
                            askForIDR()
                            first = true
                            nextFrame = ProcessInfo.processInfo.systemUptime
                            report("凯越 800X 已连接，等待 CarPlay 画面…")
                        }
                        let ready = queue.sync { () -> Bool in
                            let now = ProcessInfo.processInfo.systemUptime
                            if now >= retryDecodeAt && (waitingForIDR || now - lastDecodedAt >= 3) {
                                askForIDR()
                            }
                            return latest != nil
                        }
                        if !ready {
                            report("凯越 800X 已连接，等待 CarPlay 画面…")
                            Thread.sleep(forTimeInterval: 0.05)
                            continue
                        }
                        let remaining = nextFrame - ProcessInfo.processInfo.systemUptime
                        if remaining > 0 { Thread.sleep(forTimeInterval: min(remaining, 0.04)); continue }
                        nextFrame = ProcessInfo.processInfo.systemUptime + 1.0 / Double(profile.fps)
                        let result = queue.sync { () -> H264EncodedFrame? in
                            guard active, let image = latest else { return nil }
                            // Drain Core Image temporaries before the next frame in this long-lived loop.
                            return autoreleasepool {
                                encode(image, at: ProcessInfo.processInfo.systemUptime, forceKeyframe: first)
                            }
                        }
                        guard let result else {
                            first = true
                            report("凯越 800X 正在恢复视频编码…")
                            Thread.sleep(forTimeInterval: 0.05)
                            continue
                        }
                        do {
                            try connection.sendH264(result.data, generation: generation)
                        } catch TailingError.closed {
                            first = true
                            continue
                        } catch TailingError.timeout {
                            first = true
                            continue
                        }
                        sentCount += 1
                        let now = ProcessInfo.processInfo.systemUptime
                        if first || now - lastProgress >= 20 {
                            lastProgress = now
                            let progress = queue.sync { (decodedCount, lastDecodedAt) }
                            onLog("凯越 800X 视频进度 · 通道 \(generation) · 解码 \(progress.0) · 已发 \(sentCount) · 最新画面距今 \(Int((now - min(now, progress.1)) * 1000)) ms")
                        }
                        first = false
                        report("正在投屏 · \(profile.title) · H.264 · 等比显示 \(profile.viewportWidth)×\(profile.viewportHeight)")
                    }
                } catch {
                    if active {
                        onLog("凯越 800X 输出失败：\(error.localizedDescription)")
                        report("凯越 800X 连接失败：\(error.localizedDescription)")
                    }
                }
                connection.stop()
                queue.async { [self] in close() }
            }
        }

        private var active: Bool { lock.withLock { !cancelled } }

        func refreshAfterTransition() {
            // The system may invalidate video sessions shortly after backgrounding.
            // Get a fresh picture after the transition, without waiting for unlock.
            queue.asyncAfter(deadline: .now() + 0.6) { [weak self] in
                guard let self, self.active, self.acceptingFrames else { return }
                self.needsOutputIDR = true
                self.askForIDR()
            }
        }

        func cancel() {
            lock.withLock { cancelled = true }
            connection.stop()
        }

        // A missed or premature IDR must not leave a full queue stuck skipping P-frames.
        private func askForIDR() {
            let shouldRequest = lock.withLock {
                let now = ProcessInfo.processInfo.systemUptime
                guard !cancelled, acceptingFrames, now - lastRequest >= 1 else { return false }
                lastRequest = now
                return true
            }
            if shouldRequest { requestKeyframe() }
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
            if needsKeyframe { askForIDR() }
            guard accepted else { return }
            queue.async { [self] in
                defer { lock.withLock { queued -= 1 } }
                guard lock.withLock({ !cancelled && acceptingFrames }) else { return }
                autoreleasepool { decode(data, keyframe: keyframe) }
            }
        }

        private func decode(_ data: Data, keyframe: Bool) {
            do {
                var picture: [Data] = []
                for unit in try AnnexB.units(in: data) {
                    if VideoCodec.h264.parameterSet(unit) != nil {
                        if parameters.absorb(unit) { waitingForIDR = true; latest = nil }
                    } else { picture.append(unit) }
                }
                if waitingForIDR {
                    guard parameters.isComplete, keyframe, !picture.isEmpty else { return }
                    guard ProcessInfo.processInfo.systemUptime >= retryDecodeAt else { return }
                    needsOutputIDR = true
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
                    presentationTimeMicroseconds: Int64(ProcessInfo.processInfo.systemUptime * 1_000_000), isKeyframe: keyframe)
                decoder.waitForFrames()
                let (image, error) = lock.withLock {
                    defer { decoded = nil; decodeError = nil }
                    return (decoded, decodeError)
                }
                if let error { throw error }
                if let image {
                    latest = image
                    decodedCount += 1
                    lastDecodedAt = ProcessInfo.processInfo.systemUptime
                    emptyDecodes = 0
                } else {
                    emptyDecodes += 1
                    if emptyDecodes >= 12 { throw ConfigurationError("解码器连续未输出画面") }
                }
            } catch {
                decoder?.invalidate()
                decoder = nil
                lock.withLock { decoded = nil; decodeError = nil }
                latest = nil
                emptyDecodes = 0
                waitingForIDR = true
                retryDecodeAt = ProcessInfo.processInfo.systemUptime + 0.25
                logCodecFailure("解码", error)
            }
        }

        private func encode(_ image: CVPixelBuffer, at now: Double, forceKeyframe: Bool) -> H264EncodedFrame? {
            do {
                if encoder == nil {
                    guard now >= retryEncodeAt else { return nil }
                    needsOutputIDR = true
                    func create(_ software: Bool) throws -> H264Encoder {
                        try H264Encoder(width: profile.width, height: profile.height,
                            fps: profile.fps, bitrate: profile.bitrate,
                            profileLevel: kVTProfileLevel_H264_High_4_1, softwareOnly: software) { [weak self] result in
                            guard let self else { return }
                            self.lock.withLock { self.encoded = result }
                        }
                    }
                    if useSoftwareOnRetry, #available(iOS 17.4, macOS 10.9, *) {
                        // Camera use or screen lock can revoke a hardware session.
                        // Software H.264 is optional. Fall back in the same attempt.
                        encoder = try? create(true)
                        if encoder == nil { useSoftwareOnRetry = false }
                    }
                    if encoder == nil { encoder = try create(false) }
                }
                guard let encoder else { return nil }
                let stamp = CMTime(seconds: now, preferredTimescale: 1_000_000)
                let requireIDR = forceKeyframe || needsOutputIDR
                try encoder.encode(try fittedImage(image), presentationTime: stamp, forceKeyframe: requireIDR)
                encoder.complete()
                let result = lock.withLock {
                    defer { encoded = nil }
                    return encoded
                }
                guard let frame = try result?.get(), !requireIDR || frame.isKeyframe else {
                    throw H264EncoderError.frameDropped
                }
                needsOutputIDR = false
                emptyEncodes = 0
                return frame
            } catch {
                if case H264EncoderError.frameDropped = error, emptyEncodes < 4 {
                    emptyEncodes += 1
                    return nil
                }
                encoder?.invalidate()
                encoder = nil
                emptyEncodes = 0
                useSoftwareOnRetry.toggle()
                retryEncodeAt = now + 0.5
                lock.withLock { encoded = nil }
                logCodecFailure("编码", error)
                return nil
            }
        }

        private func fittedImage(_ image: CVPixelBuffer) throws -> CVPixelBuffer {
            let width = profile.width, height = profile.height
            var buffer: CVPixelBuffer?
            let status = CVPixelBufferCreate(kCFAllocatorDefault, width, height, kCVPixelFormatType_32BGRA,
                [kCVPixelBufferIOSurfacePropertiesKey: [:]] as CFDictionary, &buffer)
            guard status == kCVReturnSuccess, let buffer else {
                throw ConfigurationError("凯越 800X 画面缓冲区创建失败（\(status)）")
            }
            let source = CIImage(cvPixelBuffer: image)
            let layout = profile.contentLayout(sourceWidth: CVPixelBufferGetWidth(image), sourceHeight: CVPixelBufferGetHeight(image))
            let scaled = source.transformed(by: CGAffineTransform(scaleX: CGFloat(layout.scale), y: CGFloat(layout.scale)))
            let positioned = scaled.transformed(by: CGAffineTransform(translationX: CGFloat(layout.x), y: CGFloat(layout.y)))
            let bounds = CGRect(x: 0, y: 0, width: width, height: height)
            // Some TFTs show rows just outside the nominal viewport. Never replicate
            // map pixels into those rows. Keep the dock and the original 1:1 geometry.
            let background = CIImage(color: .black).cropped(to: bounds)
            compositor.render(positioned.composited(over: background),
                              to: buffer, bounds: bounds, colorSpace: CGColorSpaceCreateDeviceRGB())

            // BGRA starts at the top. Round only the two upper corners of the viewport.
            guard CVPixelBufferLockBaseAddress(buffer, []) == kCVReturnSuccess else {
                throw ConfigurationError("凯越 800X 画面缓冲区锁定失败")
            }
            defer { CVPixelBufferUnlockBaseAddress(buffer, []) }
            guard let base = CVPixelBufferGetBaseAddress(buffer) else {
                throw ConfigurationError("凯越 800X 画面缓冲区不可用")
            }
            let top = profile.viewportTop
            let left = (width - profile.viewportWidth) / 2
            let stride = CVPixelBufferGetBytesPerRow(buffer)
            let radius = 28
            for y in 0..<radius {
                let dy = Double(radius - y) - 0.5
                let inset = Int((Double(radius) - sqrt(Double(radius * radius) - dy * dy)).rounded())
                let row = base.advanced(by: (top + y) * stride).assumingMemoryBound(to: UInt32.self)
                for x in 0..<inset {
                    row[left + x] = 0xff000000
                    row[left + profile.viewportWidth - 1 - x] = 0xff000000
                }
            }
            return buffer
        }

        private func logCodecFailure(_ stage: String, _ error: Error) {
            let now = ProcessInfo.processInfo.systemUptime
            if now - (lastFailureLog[stage] ?? -Double.infinity) > 4 {
                lastFailureLog[stage] = now
                onLog("凯越 800X \(stage)恢复：\(error.localizedDescription)")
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
            connection.stop()
            decoder?.invalidate(); decoder = nil
            encoder?.invalidate(); encoder = nil
            latest = nil
        }
    }
}
