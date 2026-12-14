// SPDX-License-Identifier: GPL-3.0-or-later
import CoreMedia
import CoreVideo
import Darwin
import Foundation
import ImageIO
import ReplayKit

/// ReplayKit Broadcast Upload Extension that streams the live iPhone screen (for example Amap or
/// Baidu Maps in two-wheeler / e-bike routing mode) directly to a Yadea 5/6/7-inch TFT dashboard
/// over TCP 8888 (control) + UDP 8889 (fragmented JPEG).
final class SampleHandler: RPBroadcastSampleHandler {
    private let lock = NSLock()
    private let encodeQueue = DispatchQueue(label: "CarWithin.yadea.broadcast.encode", qos: .userInitiated)
    private let encoder = YadeaMirrorEncoder()

    private var config = YadeaMirrorConfig.default
    private var stopped = false
    private var encoding = false
    private var lastAcceptedUptime: TimeInterval = 0
    private var negotiatedDisplay: YadeaDisplay = .fallback
    private var activeConnection: YadeaConnection?
    private var latestJPEG: Data?
    private var latestJPEGID: UInt64 = 0

    private static let retryWindowSeconds: TimeInterval = 180
    private static let stableSeconds: TimeInterval = 10
    private static let healthCheckInterval: TimeInterval = 0.2
    private static let idleResendInterval: TimeInterval = 0.5

    override func broadcastStarted(withSetupInfo setupInfo: [String: NSObject]?) {
        let fetched = Self.fetchConfigFromMainApp() ?? .default
        lock.withLock {
            config = fetched
            stopped = false
            encoding = false
            lastAcceptedUptime = 0
            latestJPEG = nil
            latestJPEGID = 0
            negotiatedDisplay = .fallback
        }
        notifyMainApp(state: "正在连接雅迪仪表（屏幕镜像）…", log: "屏幕镜像已启动，正在连接雅迪仪表…", active: true)
        startSenderLoop()
    }

    override func broadcastPaused() {
        notifyMainApp(state: "屏幕镜像已暂停", log: "屏幕镜像已暂停", active: true)
    }

    override func broadcastResumed() {
        notifyMainApp(state: "屏幕镜像已恢复", log: "屏幕镜像已恢复", active: true)
    }

    override func broadcastFinished() {
        let connection: YadeaConnection? = lock.withLock {
            stopped = true
            latestJPEG = nil
            return activeConnection
        }
        connection?.requestStop()
        notifyMainApp(state: "屏幕镜像已停止", log: "雅迪屏幕镜像已停止", active: false)
    }

    override func processSampleBuffer(_ sampleBuffer: CMSampleBuffer, with sampleBufferType: RPSampleBufferType) {
        guard sampleBufferType == .video else { return }
        guard let pixelBuffer = CMSampleBufferGetImageBuffer(sampleBuffer) else { return }

        let now = ProcessInfo.processInfo.systemUptime
        let (shouldEncode, display, framing): (Bool, YadeaDisplay, YadeaMirrorFraming) = lock.withLock {
            guard !stopped, !encoding else { return (false, negotiatedDisplay, config.framing) }
            let interval = 1.0 / Double(max(1, negotiatedDisplay.fps))
            guard now - lastAcceptedUptime >= interval * 0.85 else {
                return (false, negotiatedDisplay, config.framing)
            }
            encoding = true
            lastAcceptedUptime = now
            return (true, negotiatedDisplay, config.framing)
        }
        guard shouldEncode else { return }

        let rawOrientation = (CMGetAttachment(sampleBuffer, key: RPVideoSampleOrientationKey as CFString, attachmentModeOut: nil) as? NSNumber)?.uint32Value
        let orientation = rawOrientation.flatMap(CGImagePropertyOrientation.init(rawValue:)) ?? .up
        let targetSize = CGSize(width: display.width, height: display.height)

        encodeQueue.async { [weak self] in
            guard let self else { return }
            defer { self.lock.withLock { self.encoding = false } }
            guard self.lock.withLock({ !self.stopped }) else { return }
            guard let jpeg = self.encoder.encode(pixelBuffer: pixelBuffer,
                                                 orientation: orientation,
                                                 targetSize: targetSize,
                                                 framing: framing,
                                                 byteLimit: YadeaProtocol.imageHardLimit) else { return }
            self.lock.withLock {
                guard !self.stopped else { return }
                self.latestJPEG = jpeg
                self.latestJPEGID &+= 1
            }
        }
    }

    private func startSenderLoop() {
        DispatchQueue.global(qos: .userInitiated).async { [weak self] in
            guard let self else { return }
            var retryAttempt = 0
            var retryWindowStarted: TimeInterval?

            while self.isActive {
                if let refreshed = Self.fetchConfigFromMainApp() {
                    self.lock.withLock { self.config = refreshed }
                }
                let currentConfig = self.lock.withLock { self.config }
                guard let endpoint = YadeaMirrorNetwork.resolveEndpoint(configuredTarget: currentConfig.target) else {
                    if retryAttempt == 0 || retryAttempt % 6 == 0 {
                        self.notifyMainApp(state: "屏幕镜像等待雅迪 Wi-Fi…",
                                           log: "屏幕镜像未检测到雅迪 Wi-Fi，请先连接 YD…ICM 热点", active: true)
                    }
                    retryAttempt += 1
                    if !self.sleepInterruptible(2.0) { break }
                    continue
                }

                let connection = YadeaConnection { [weak self] line in
                    self?.notifyMainApp(state: nil, log: "[镜像] \(line)", active: true)
                }
                let registered = self.lock.withLock { () -> Bool in
                    guard !self.stopped else { return false }
                    self.activeConnection = connection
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
                                                       tcpPort: currentConfig.tcpPort, udpPort: currentConfig.udpPort)
                    connected = true
                    connectedAt = ProcessInfo.processInfo.systemUptime
                    self.lock.withLock { self.negotiatedDisplay = display }
                    guard self.isActive else { break }

                    self.notifyMainApp(
                        state: "正在屏幕镜像 · \(display.width)×\(display.height) · \(display.fps) FPS",
                        log: "雅迪屏幕镜像已连接：\(display.width)×\(display.height) @ \(display.fps) FPS",
                        active: true
                    )

                    let frameInterval = 1.0 / Double(max(1, display.fps))
                    var nextFrame = ProcessInfo.processInfo.systemUptime
                    var lastHealthCheck = nextFrame
                    var lastSentID: UInt64 = 0
                    var lastSendAt: TimeInterval = 0
                    var statsStarted = nextFrame
                    var sentFrames = 0
                    var totalBytes = 0
                    var maxBytes = 0
                    var lastTransientLog = -Double.infinity

                    while self.isActive {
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
                            let remaining = nextFrame - now
                            if remaining > 0 {
                                Thread.sleep(forTimeInterval: min(remaining, 0.015))
                                return true
                            }
                            nextFrame += frameInterval
                            if nextFrame < now - frameInterval { nextFrame = now }
                            guard self.isActive else { return false }

                            let snapshot = self.lock.withLock { (self.latestJPEG, self.latestJPEGID) }
                            guard let jpeg = snapshot.0 else {
                                Thread.sleep(forTimeInterval: 0.025)
                                return true
                            }
                            // Send immediately on new frame, or periodically keep dashboard refreshed on static screen.
                            let isNewFrame = snapshot.1 != lastSentID
                            if !isNewFrame, now - lastSendAt < Self.idleResendInterval {
                                return true
                            }

                            do {
                                try connection.sendJPEG(jpeg)
                                lastSentID = snapshot.1
                                lastSendAt = now
                                sentFrames += 1
                                totalBytes += jpeg.count
                                maxBytes = max(maxBytes, jpeg.count)
                            } catch let error as NinebotSocketError where error.isTransient {
                                if now - lastTransientLog >= 5 {
                                    lastTransientLog = now
                                    self.notifyMainApp(state: nil,
                                                       log: "[镜像] UDP 发送缓冲区繁忙，已跳过一帧：\(error.localizedDescription)",
                                                       active: true)
                                }
                            }

                            let elapsed = now - statsStarted
                            if elapsed >= 10, sentFrames > 0 {
                                let fps = Double(sentFrames) / elapsed
                                let avgKB = Double(totalBytes) / Double(sentFrames) / 1024.0
                                let maxKB = Double(maxBytes) / 1024.0
                                self.notifyMainApp(
                                    state: String(format: "正在屏幕镜像 · %dx%d · %.1f FPS", display.width, display.height, fps),
                                    log: String(format: "[镜像] 窗口 %.1f 秒：%.1f FPS，JPEG 平均 %.1f / 最大 %.1f KiB", elapsed, fps, avgKB, maxKB),
                                    active: true
                                )
                                statsStarted = now
                                sentFrames = 0; totalBytes = 0; maxBytes = 0
                            }
                            return true
                        }
                        if !shouldContinue { break }
                    }
                } catch {
                    failure = error
                }

                if connected {
                    connection.finish()
                } else {
                    connection.close()
                }
                self.lock.withLock {
                    if self.activeConnection === connection { self.activeConnection = nil }
                }
                guard self.isActive, let error = failure else { break }

                let now = ProcessInfo.processInfo.systemUptime
                if connected, now - connectedAt >= Self.stableSeconds {
                    retryAttempt = 0
                    retryWindowStarted = nil
                }
                let windowStart = retryWindowStarted ?? now
                retryWindowStarted = windowStart
                if now - windowStart >= Self.retryWindowSeconds {
                    let message = "屏幕镜像重连超过 3 分钟仍失败：\(error.localizedDescription)"
                    self.notifyMainApp(state: message, log: "[镜像] \(message)", active: false)
                    self.finishBroadcastWithError(NSError(
                        domain: "CarWithin.YadeaBroadcast",
                        code: -1,
                        userInfo: [NSLocalizedDescriptionKey: message]
                    ))
                    break
                }

                retryAttempt += 1
                let delay = retryAttempt <= 1 ? 1 : retryAttempt == 2 ? 2 : retryAttempt == 3 ? 4 : 5
                self.notifyMainApp(
                    state: "屏幕镜像连接中断，\(delay) 秒后重试（第 \(retryAttempt) 次）",
                    log: retryAttempt <= 3 || retryAttempt % 6 == 0
                        ? "[镜像] 连接中断（\(error.localizedDescription)），\(delay) 秒后重试（第 \(retryAttempt) 次）"
                        : nil,
                    active: true
                )
                if !self.sleepInterruptible(TimeInterval(delay)) { break }
            }
        }
    }

    private var isActive: Bool { lock.withLock { !stopped } }

    private func sleepInterruptible(_ duration: TimeInterval) -> Bool {
        let deadline = ProcessInfo.processInfo.systemUptime + duration
        while isActive {
            let remaining = deadline - ProcessInfo.processInfo.systemUptime
            if remaining <= 0 { return true }
            Thread.sleep(forTimeInterval: min(remaining, 0.05))
        }
        return false
    }

    private static func fetchConfigFromMainApp() -> YadeaMirrorConfig? {
        let sock = Darwin.socket(AF_INET, SOCK_DGRAM, 0)
        guard sock >= 0 else { return nil }
        defer { Darwin.close(sock) }
        var timeout = timeval(tv_sec: 0, tv_usec: 100_000)
        _ = setsockopt(sock, SOL_SOCKET, SO_RCVTIMEO, &timeout, socklen_t(MemoryLayout<timeval>.size))

        var addr = sockaddr_in()
        addr.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
        addr.sin_family = sa_family_t(AF_INET)
        addr.sin_port = YadeaMirrorConfig.bridgePort.bigEndian
        addr.sin_addr.s_addr = inet_addr("127.0.0.1")

        let query = YadeaMirrorMessage(op: "config", state: nil, log: nil, active: nil)
        guard let payload = try? JSONEncoder().encode(query) else { return nil }
        _ = payload.withUnsafeBytes { bytes in
            withUnsafePointer(to: &addr) {
                $0.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                    Darwin.sendto(sock, bytes.baseAddress, bytes.count, 0, $0, socklen_t(MemoryLayout<sockaddr_in>.size))
                }
            }
        }
        var reply = [UInt8](repeating: 0, count: 2048)
        let count = Darwin.recv(sock, &reply, reply.count, 0)
        guard count > 0 else { return nil }
        return try? JSONDecoder().decode(YadeaMirrorConfig.self, from: Data(reply.prefix(count)))
    }

    private func notifyMainApp(state: String?, log: String?, active: Bool) {
        let sock = Darwin.socket(AF_INET, SOCK_DGRAM, 0)
        guard sock >= 0 else { return }
        defer { Darwin.close(sock) }

        var addr = sockaddr_in()
        addr.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
        addr.sin_family = sa_family_t(AF_INET)
        addr.sin_port = YadeaMirrorConfig.bridgePort.bigEndian
        addr.sin_addr.s_addr = inet_addr("127.0.0.1")

        let msg = YadeaMirrorMessage(op: "status", state: state, log: log, active: active)
        guard let payload = try? JSONEncoder().encode(msg) else { return }
        _ = payload.withUnsafeBytes { bytes in
            withUnsafePointer(to: &addr) {
                $0.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                    Darwin.sendto(sock, bytes.baseAddress, bytes.count, 0, $0, socklen_t(MemoryLayout<sockaddr_in>.size))
                }
            }
        }
    }
}
