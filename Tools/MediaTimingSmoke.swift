import Foundation
import Darwin

// Loopback only. Compare the first on-wire timestamp before the peer can correct it.
@main
struct MediaTimingSmoke {
    static func main() throws {
        let queue = DispatchQueue(label: "clock.test")
        for local16 in [false, true] {
            let fd = socket(AF_INET, SOCK_DGRAM, 0)
            precondition(fd >= 0)
            defer { close(fd) }
            var address = sockaddr_in()
            address.sin_family = sa_family_t(AF_INET)
            address.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
            address.sin_addr.s_addr = inet_addr("127.0.0.1")
            var size = socklen_t(MemoryLayout<sockaddr_in>.size)
            withUnsafeMutablePointer(to: &address) { p in
                p.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                    precondition(Darwin.bind(fd, $0, size) == 0)
                    precondition(getsockname(fd, $0, &size) == 0)
                }
            }
            let clock = try queue.sync {
                try MediaTiming(queue: queue, peerAddress: "127.0.0.1",
                                peerPort: UInt16(bigEndian: address.sin_port), useUptimeClock: local16)
            }
            defer { queue.sync { clock.stop() } }
            var poller = pollfd(fd: fd, events: Int16(POLLIN), revents: 0)
            for step in 0...2 {
                var bytes = [UInt8](repeating: 0, count: 32)
                precondition(poll(&poller, 1, 3000) == 1)
                precondition(recv(fd, &bytes, bytes.count, 0) == 32 && bytes[1] == 210)
                let stamp = Data(bytes.suffix(8))
                let seconds = Double(stamp.be32(0))
                let base = (local16 ? ProcessInfo.processInfo.systemUptime : Date().timeIntervalSince1970) + 2_208_988_800
                let expected = step == 0 ? 0.0 : (step == 1 || local16 ? 12.0 : 32.0)
                precondition(abs(seconds - base - expected) < 1.5)
                if step == 2 { break }
                var peer = Data()
                peer.putBE32(stamp.be32(0) + (step == 0 ? 12 : 20))
                peer.append(stamp.suffix(4))
                let reply = Data([0x80, 211, 0, 7, 0, 0, 0, 0]) + stamp + peer + peer
                address.sin_port = clock.port.bigEndian
                let sent = withUnsafePointer(to: &address) { p in
                    p.withMemoryRebound(to: sockaddr.self, capacity: 1) { addr in
                        reply.withUnsafeBytes { sendto(fd, $0.baseAddress, $0.count, 0, addr, size) }
                    }
                }
                precondition(sent == 32)
            }
            print("PASS: clock origin, initial mapping and later offset policy, local16=\(local16)")
        }
    }
}
