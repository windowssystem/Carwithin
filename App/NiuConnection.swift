import Foundation

/// NX 风速 Pro. Mirrors the Android NiuConnection framing contributed by wirket (#326).
/// The rider joins the instrument network before starting this output.
final class NiuConnection: @unchecked Sendable {
    static let probe = Data([0x5a,0xa5,0,10,5,9,0,0,0,0,1,0x1c,0xd3,0x96])
    static let hello = Data([0x5a,0xa5,0,6,5,7,0,0x34,0x68,0x96])
    private let lock = NSLock()
    private var socket: TailingSocket?
    private var stopped = false
    private var error: Error?

    func start(local: String, target: String) throws -> (Int, Int) {
        let s = try TailingSocket.create()
        try lock.withLock {
            guard !stopped, socket == nil else { throw TailingError.closed }
            socket = s
        }
        do {
            try s.connect(localIP: local, remoteIP: target, port: 11119)
            try s.write(Self.probe)
            Thread.sleep(forTimeInterval: 0.35)
            try s.write(Self.hello)
            let deadline = ProcessInfo.processInfo.systemUptime + 8
            while try Self.readReply(s, deadline: deadline) != 0x0607 {}
            Thread.sleep(forTimeInterval: 0.22)
            try s.write(Self.hello)
            DispatchQueue.global(qos: .utility).async { [weak self] in
                do {
                    while true { _ = try Self.readReply(s, deadline: nil) }
                } catch {
                    self?.fail(error)
                }
            }
            return (800, 480)
        } catch {
            close()
            throw error
        }
    }

    private static func readReply(_ socket: TailingSocket, deadline: TimeInterval?) throws -> UInt16 {
        func read(_ n: Int) throws -> Data {
            let left = deadline.map { $0 - ProcessInfo.processInfo.systemUptime }
            if let left, left <= 0 { throw TailingError.timeout("小牛仪表握手超时") }
            return try socket.readExactly(n, timeout: left)
        }
        var last: UInt8 = 0
        for _ in 0..<8192 {
            let byte = try read(1)[0]
            defer { last = byte }
            guard last == 0x5a, byte == 0xa5 else { continue }
            let bytes = try read(2)
            let count = Int(bytes[0]) * 256 + Int(bytes[1])
            guard (3...8192).contains(count) else { throw TailingError.protocolFailure("小牛仪表回复长度异常") }
            let body = try read(count)
            guard body.last == 0x96 else { throw TailingError.protocolFailure("小牛仪表回复帧尾异常") }
            return UInt16(body[0]) << 8 | UInt16(body[1])
        }
        throw TailingError.protocolFailure("小牛仪表回复缺少帧头")
    }

    static func packetize(_ frame: Data, write: (Data) throws -> Void) throws {
        let total = frame.count
        guard (1...0xffffff).contains(total) else { throw TailingError.protocolFailure("小牛视频帧长度异常") }
        for offset in stride(from: 0, to: total, by: 4096) {
            let count = min(4096, total - offset)
            let left = (total - offset - 1) / 4096
            var packet = Data([0x5a, 0xa5, UInt8((count + 16) >> 8), UInt8(truncatingIfNeeded: count + 16),
                               3, 5, 0, 0, 0, 0, 0, 0, UInt8(total >> 16), UInt8(truncatingIfNeeded: total >> 8),
                               UInt8(truncatingIfNeeded: total), UInt8(left >> 8), UInt8(truncatingIfNeeded: left)])
            let start = frame.startIndex + offset
            packet.append(frame[start..<(start + count)])
            packet.append(contentsOf: [0, 0, 0x96])
            try write(packet)
        }
    }

    func checkHealth() throws {
        try lock.withLock {
            if let error { throw error }
            if stopped { throw TailingError.closed }
        }
    }

    func send(_ frame: Data) throws {
        try checkHealth()
        guard let s = lock.withLock({ socket }) else { throw TailingError.closed }
        try Self.packetize(frame) { try s.write($0) }
    }

    private func fail(_ reason: Error) {
        lock.withLock { if !stopped { error = reason } }
        close()
    }

    func close() {
        let s = lock.withLock { () -> TailingSocket? in
            stopped = true
            defer { socket = nil }
            return socket
        }
        s?.close()
    }
}
