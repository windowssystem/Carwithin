import Foundation

/// Transports one private RTP packet per KCP message. The encoder's sender queue
/// enqueues complete frames, and the session loop handles UDP input and KCP ticks.
final class NinebotKCPVideo {
    private static let mtu: Int32 = 1_400
    private static let maxPendingSegments = 256
    private static let throttleSegments = 64
    private static let startupProbeDuration: TimeInterval = 2
    private static let responseTimeout: TimeInterval = 8

    private let socket: NinebotUDPSocket
    private let connection: UnsafeMutablePointer<ikcpcb>
    private let lock = NSLock()
    private var outputError: Error?
    private var waitingSince: TimeInterval?

    enum Progress {
        case waiting, acknowledged
        case resumeAt(UInt32)
    }

    private var firstSendMS: UInt32?
    private var confirmed = false
    private let canResume: Bool

    init(socket: NinebotUDPSocket, conversation: UInt32, resumeAt: UInt32? = nil) throws {
        canResume = resumeAt == nil
        self.socket = socket
        guard let connection = ikcp_create(conversation, nil) else { throw Failure.setup }
        self.connection = connection
        guard ikcp_setmtu(connection, Self.mtu) == 0 else {
            ikcp_release(connection)
            throw Failure.setup
        }
        // Only seed an empty control block. Resetting a live sender would mix
        // fragments from its old retransmission queue into the new picture.
        if let resumeAt {
            connection.pointee.snd_una = resumeAt
            connection.pointee.snd_nxt = resumeAt
        }
        ikcp_wndsize(connection, 256, 256)
        ikcp_nodelay(connection, 1, 10, 2, 1)
        connection.pointee.user = Unmanaged.passUnretained(self).toOpaque()
        ikcp_setoutput(connection) { buffer, length, _, context in
            guard let buffer, let context, length > 0 else { return -1 }
            return Unmanaged<NinebotKCPVideo>.fromOpaque(context).takeUnretainedValue()
                .sendDatagram(Data(bytes: buffer, count: Int(length)))
        }
    }

    deinit { ikcp_release(connection) }

    var conversation: UInt32 { connection.pointee.conv }

    func canAcceptFrame(at uptime: TimeInterval) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        // Stop encoding new pictures while the initial probe is unanswered.
        // poll() continues retransmitting and enforcing the video ACK timeout.
        if !confirmed, let waitingSince, uptime - waitingSince >= Self.startupProbeDuration { return false }
        return ikcp_waitsnd(connection) < Self.throttleSegments
    }

    func enqueueFrame(_ packets: [Data]) throws -> Bool {
        lock.lock()
        defer { lock.unlock() }

        let payloadLimit = Int(connection.pointee.mss)
        let segments = packets.reduce(0) { $0 + ($1.count + payloadLimit - 1) / payloadLimit }
        // Reject the entire frame before enqueuing any segments when the link is backed up.
        guard Int(ikcp_waitsnd(connection)) + segments <= Self.maxPendingSegments else { return false }
        for packet in packets {
            let result = packet.withUnsafeBytes { bytes in
                ikcp_send(connection, bytes.bindMemory(to: CChar.self).baseAddress, Int32(bytes.count))
            }
            guard result == packet.count else { throw Failure.enqueue }
        }
        return true
    }

    // ikcp_input applies cumulative ACKs before parsing the rest of a datagram.
    // Validate the whole batch first, including a delayed ACK on a reused conv.
    // See zyfzsi/NinebotDash (Fancy), NinebotKCP.swift, for the retained-cursor case.
    private func inspect(_ data: Data, nowMS: UInt32) -> Progress? {
        data.withUnsafeBytes { bytes in
            func word(_ offset: Int) -> UInt32 {
                UInt32(littleEndian: bytes.loadUnaligned(fromByteOffset: offset, as: UInt32.self))
            }
            let lower = connection.pointee.snd_una
            let upper = connection.pointee.snd_nxt
            var offset = 0
            var resume: UInt32?
            while offset < bytes.count {
                guard bytes.count - offset >= 24, word(offset) == conversation else { return nil }
                let cmd = bytes[offset + 4]
                let length = Int(word(offset + 20))
                guard (81...84).contains(cmd), length <= bytes.count - offset - 24,
                      cmd == 81 || length == 0 else { return nil }
                let next = word(offset + 16)
                if cmd == 82, !confirmed {
                    let sn = word(offset + 12)
                    let echoed = word(offset + 8)
                    guard let firstSendMS, (sn &- lower) < (upper &- lower),
                          (echoed &- firstSendMS) <= (nowMS &- firstSendMS) else { return nil }
                }
                if Int32(bitPattern: next &- upper) > 0 {
                    // Never skip live data or chase a concurrent sender. Allow
                    // one correction before the first real video confirmation.
                    guard canResume, !confirmed, cmd == 82, resume == nil || resume == next else { return nil }
                    resume = next
                }
                offset += 24 + length
            }
            return resume.map(Progress.resumeAt) ?? .waiting
        }
    }

    func poll(at uptime: TimeInterval) throws -> Progress {
        lock.lock()
        defer { lock.unlock() }

        let milliseconds = UInt32(truncatingIfNeeded: Int64(uptime * 1_000))
        let before = ikcp_waitsnd(connection)
        for _ in 0..<64 {
            guard let datagram = try socket.receive() else { break }
            guard datagram.count <= Self.mtu, let action = inspect(datagram, nowMS: milliseconds) else { continue }
            if case .resumeAt = action { return action }
            _ = datagram.withUnsafeBytes { bytes in
                ikcp_input(connection, bytes.bindMemory(to: CChar.self).baseAddress, bytes.count)
            }
            if !confirmed, ikcp_waitsnd(connection) < before { confirmed = true }
        }
        let pending = ikcp_waitsnd(connection)
        let acknowledged = pending < before
        if pending == 0 {
            waitingSince = nil
        } else {
            if acknowledged || waitingSince == nil { waitingSince = uptime }
            if let waitingSince, uptime - waitingSince >= Self.responseTimeout { throw Failure.noAcknowledgement }
        }

        ikcp_update(connection, milliseconds)
        if let outputError { throw outputError }
        return acknowledged ? .acknowledged : .waiting
    }

    private func sendDatagram(_ data: Data) -> Int32 {
        do {
            try socket.send(data, retryOnBackpressure: false)
            if firstSendMS == nil { firstSendMS = connection.pointee.current }
            return 0
        } catch let error as NinebotSocketError where error.isTransient {
            // KCP retransmits if the socket briefly cannot accept a datagram.
            return -1
        } catch {
            if outputError == nil { outputError = error }
            return -1
        }
    }

    enum Failure: LocalizedError {
        case setup, enqueue, noAcknowledgement

        var errorDescription: String? {
            switch self {
            case .setup: CWL("无法创建七寸 KCP 视频连接")
            case .enqueue: CWL("七寸 KCP 视频分包入队失败")
            case .noAcknowledgement: CWL("七寸仪表 8 秒内未确认 KCP 视频数据，请检查仪表 Wi-Fi 和投屏状态")
            }
        }
    }
}
