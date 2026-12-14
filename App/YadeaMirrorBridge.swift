// SPDX-License-Identifier: GPL-3.0-or-later
import Darwin
import Foundation

/// Lightweight localhost UDP bridge (`127.0.0.1:18887`) hosted by the main CarWithin app.
/// Lets the ReplayKit Broadcast Extension read the user's Yadea IP/port/framing preference and
/// push live mirroring status/logs back to the main app without requiring an App Group entitlement.
final class YadeaMirrorBridgeServer {
    private let queue = DispatchQueue(label: "CarWithin.yadea.mirrorBridge", qos: .utility)
    private let configLock = NSLock()
    private var storedConfig = YadeaMirrorConfig.default
    private var fd: Int32 = -1
    private var source: DispatchSourceRead?

    var onBroadcastConfigRequested: (() -> Void)?
    var onStatus: ((String, Bool) -> Void)?
    var onLog: ((String) -> Void)?

    deinit { stop() }

    func updateConfig(_ config: YadeaMirrorConfig) {
        configLock.withLock { storedConfig = config }
    }

    func start() {
        queue.async { [weak self] in
            self?.startOnQueue()
        }
    }

    func stop() {
        queue.async { [weak self] in
            self?.stopOnQueue()
        }
    }

    private func startOnQueue() {
        guard fd < 0 else { return }
        let sock = Darwin.socket(AF_INET, SOCK_DGRAM, 0)
        guard sock >= 0 else { return }
        var reuse: Int32 = 1
        _ = setsockopt(sock, SOL_SOCKET, SO_REUSEADDR, &reuse, socklen_t(MemoryLayout<Int32>.size))
        var addr = sockaddr_in()
        addr.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
        addr.sin_family = sa_family_t(AF_INET)
        addr.sin_port = YadeaMirrorConfig.bridgePort.bigEndian
        addr.sin_addr.s_addr = inet_addr("127.0.0.1")

        let bound = withUnsafePointer(to: &addr) {
            $0.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                Darwin.bind(sock, $0, socklen_t(MemoryLayout<sockaddr_in>.size))
            }
        }
        guard bound == 0 else {
            Darwin.close(sock)
            return
        }
        let flags = fcntl(sock, F_GETFL, 0)
        if flags >= 0 { _ = fcntl(sock, F_SETFL, flags | O_NONBLOCK) }
        fd = sock

        let readSource = DispatchSource.makeReadSource(fileDescriptor: sock, queue: queue)
        readSource.setEventHandler { [weak self] in
            self?.drainIncoming()
        }
        readSource.setCancelHandler {
            Darwin.close(sock)
        }
        source = readSource
        readSource.resume()
    }

    private func stopOnQueue() {
        if let source {
            self.source = nil
            fd = -1
            source.cancel()
        } else if fd >= 0 {
            Darwin.close(fd)
            fd = -1
        }
    }

    private func drainIncoming() {
        guard fd >= 0 else { return }
        var buffer = [UInt8](repeating: 0, count: 4096)
        while true {
            var peer = sockaddr_in()
            var peerLen = socklen_t(MemoryLayout<sockaddr_in>.size)
            let received = withUnsafeMutablePointer(to: &peer) {
                $0.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                    Darwin.recvfrom(fd, &buffer, buffer.count, 0, $0, &peerLen)
                }
            }
            guard received > 0 else { break }
            let data = Data(buffer.prefix(received))
            guard let message = try? JSONDecoder().decode(YadeaMirrorMessage.self, from: data) else { continue }

            switch message.op {
            case "config":
                let config = configLock.withLock { storedConfig }
                if let reply = try? JSONEncoder().encode(config) {
                    _ = reply.withUnsafeBytes { bytes in
                        withUnsafePointer(to: &peer) { peerPtr in
                            peerPtr.withMemoryRebound(to: sockaddr.self, capacity: 1) { sockPtr in
                                Darwin.sendto(fd, bytes.baseAddress, bytes.count, 0, sockPtr, peerLen)
                            }
                        }
                    }
                }
                DispatchQueue.main.async { [weak self] in
                    self?.onBroadcastConfigRequested?()
                }
            case "status":
                let state = message.state
                let logLine = message.log
                let active = message.active ?? true
                DispatchQueue.main.async { [weak self] in
                    if let logLine, !logLine.isEmpty { self?.onLog?(logLine) }
                    if let state, !state.isEmpty { self?.onStatus?(state, active) }
                }
            default:
                break
            }
        }
    }
}
