import Foundation
import Darwin

private enum Failure: Error { case failed(String) }
private func expect(_ condition: @autoclosure () throws -> Bool, _ message: String) throws {
    if try !condition() { throw Failure.failed(message) }
}
private func rejects(_ message: String, _ action: () throws -> Void) throws {
    do { try action() } catch { return }
    throw Failure.failed(message)
}
private func hex(_ s: String) -> Data { Data(s.split(separator: " ").map { UInt8($0, radix: 16)! }) }
private final class Box<T>: @unchecked Sendable {
    let lock = NSLock(); var value: T
    init(_ value: T) { self.value = value }
    func get() -> T { lock.lock(); defer { lock.unlock() }; return value }
    func set(_ value: T) { lock.lock(); self.value = value; lock.unlock() }
}
enum PxcConnection {
    enum Variant { case standard, standardHeartbeat, storr500, ns150la, ns125la, ns150gx25, yilianTravel, qj600RS, ufr150vvl, easyConnLegacy, zontes150D, cfmoto800MTX, voge250RR, nwt150Pro2025, cfmoto800NK, rc401 }
}
struct CfmotoProfile {
    let width: Int; let height: Int; let fps: Int; let bitrate: Int; let label: String
    var discoversEasyConn = false
    var pxcVariant: PxcConnection.Variant = .standard
    var acknowledgesChannelAuth = false
    var acknowledgesInstrumentLog = false
    var requiresFreshVideoAfterCodecFailure = false
    var packageOverride: String? = nil
    var usesAdvancedEasyConnProfile = false
    var overridesLegacyCaptureSize = false
    var overridesPhoneSourceSize = false
}
@main struct Kove450RRTests {
    // Capability/parameter-set bytes only. No original video, account or location data.
    static let ok = hex("4F 4B 80 02 60 01 80 02 60 01 1E D0 07")
    static let sample = hex("00 00 00 01 27 4D 00 1E AB 40 50 16 C8 00 00 01 28 EE 3C 80 00 00 00 01 65 88")
    static func parse(_ bytes: Data) throws -> Kove450RRProtocol.Reply {
        var input = bytes
        return try Kove450RRProtocol.read { n in
            defer { input = Data(input.dropFirst(n)) }
            return Data(input.prefix(n))
        }
    }
    static func main() throws {
        verifyKoveSettings()
        try fixtures()
        try lengthBoundaries()
        try pushFlow()
        try changedCapabilities()
        try terminalControl()
        try refusedPort()
        try handshakeFailure(legacy: false)
        try handshakeFailure(legacy: true)
        try handshakeTimeouts()
        try cancellation()
        print("PASS KOVE450RR: captured OK/per-NAL fixtures, bounds, isolated preset, fragmented TCP, 15s without ACK, periodic messages, EOF, rejection, legacy 420 guard, handshake deadlines/cancellation, stalled-write cancellation")
    }
    static func lengthBoundaries() throws {
        let limit = EryaProtocol.maximumPayload
        func nal(_ size: Int, start: [UInt8]) -> Data {
            Data(start) + Data([0x65]) + Data(repeating: 0x55, count: size - 1)
        }
        let startCodes: [[UInt8]] = [[0, 0, 1], [0, 0, 0, 1]]
        for start in startCodes {
            let packet = try Kove450RRProtocol.video(nal(limit - 8, start: start), milliseconds: .max)
            try expect(packet.wire.count == limit + 12 && packet.wire.uint32LE(8) == UInt32(limit), "normalized NAL payload at exact limit")
            try expect(packet.wire[16..<20] == Data([0, 0, 0, 1]), "normalized 4-byte start code")
            try rejects("normalized payload one byte over limit") {
                _ = try Kove450RRProtocol.video(nal(limit - 7, start: start), milliseconds: 0)
            }
        }
        let mixed = nal(2, start: [0, 0, 1]) + nal(3, start: [0, 0, 0, 1])
        let packets = try Kove450RRProtocol.video(mixed, milliseconds: 42)
        try expect(packets.types == [5, 5] && packets.wire.count == 45, "mixed 3/4-byte codes")
        try expect(packets.wire.uint32LE(12) == 42 && packets.wire.uint32LE(34) == 42, "same AU timestamp for mixed codes")
        let count = Kove450RRProtocol.maximumNALUnits
        let small = nal(2, start: [0, 0, 1])
        let largeBytes = Kove450RRProtocol.maximumAccessUnitBytes - (count - 1) * small.count - 3
        var maximum = nal(largeBytes, start: [0, 0, 1])
        for _ in 1..<count { maximum.append(small) }
        let maximumPacket = try Kove450RRProtocol.video(maximum, milliseconds: 0)
        try expect(maximum.count == Kove450RRProtocol.maximumAccessUnitBytes && maximumPacket.types.count == count,
                   "entire AU and NAL count at limits")
        try expect(maximumPacket.wire.count == Kove450RRProtocol.maximumWireBytes, "cumulative normalized wire at exact limit")
        try rejects("whole AU one byte over limit") { _ = try Kove450RRProtocol.video(maximum + Data([0x55]), milliseconds: 0) }
        var tooMany = Data()
        for _ in 0...count { tooMany.append(small) }
        try rejects("257 NALs rejected before materialization") { _ = try Kove450RRProtocol.video(tooMany, milliseconds: 0) }
        for bad in [Data(), hex("00 00"), hex("00 00 01"), hex("00 00 00 01"),
                    hex("00 00 01 65"), hex("00 00 01 77 88"), hex("00 00 01 00"), hex("00 00 01 98"), hex("00 00 01 18"),
                    hex("00 00 01 00 00 00 01 65 88"), hex("12 00 00 01 65 88"),
                    hex("00 00 01 65 88 00 00 01")] {
            try rejects("empty, invalid, or truncated NAL framing") { _ = try Kove450RRProtocol.video(bad, milliseconds: 0) }
        }
        print("PASS KOVE450RR NAL limits: 3/4/mixed codes, exact/+1 payload and AU boundaries, 256/257 NALs, cumulative wire limit, malformed input")
    }
    static func fixtures() throws {
        guard case .parameters(let p) = try parse(ok) else { throw Failure.failed("OK") }
        try p.validate()
        try expect(p.rawTail == 2000 && p.fps == 30 && p.landscapeHeight == 352, "capture fields")
        for index in [2, 4, 6, 8, 10, 11] {
            var bad = ok; bad[index] ^= 1
            try rejects("unobserved capability rejected") {
                if case .parameters(let p) = try parse(bad) { try p.validate() }
            }
        }
        for length in 0..<ok.count { try rejects("truncated OK") { _ = try parse(Data(ok.prefix(length))) } }
        try rejects("oversized event") { _ = try parse(hex("AA BB CC 0F 00 00 00 00 FF FF FF FF")) }
        for bad in [Data("[]".utf8), Data("{".utf8), Data([0xff]), Data()] {
            try rejects("invalid video event") { _ = try parse(EryaProtocol.packet(15, payload: bad)) }
        }
        try rejects("other protocol") { _ = try parse(hex("FE FE")) }
        try expect(Kove450RRProtocol.start() == hex("AA BB CC 04 00 00 00 00 04 00 00 00 60 01 80 02"), "source short/long edges")
        try expect(Kove450RRProtocol.periodic() == hex("AA BB CC 06 00 00 00 00 04 00 00 00 80 02 60 01"), "landscape source dimensions")
        let result = try Kove450RRProtocol.video(sample, milliseconds: 0x12345678)
        let expected = hex("AA BB CC 00 00 00 00 00 11 00 00 00 78 56 34 12 00 00 00 01 27 4D 00 1E AB 40 50 16 C8 AA BB CC 00 00 00 00 00 0C 00 00 00 78 56 34 12 00 00 00 01 28 EE 3C 80 AA BB CC 00 00 00 00 00 0A 00 00 00 78 56 34 12 00 00 00 01 65 88")
        try expect(result.wire == expected && result.types == [7, 8, 5], "independent per-NAL fixture; shared timestamp; zero reserved header")
        for stamp in [UInt32(0), UInt32.max] {
            let wire = try Kove450RRProtocol.video(sample, milliseconds: stamp).wire
            try expect(wire[12..<16].allSatisfy { $0 == (stamp == 0 ? 0 : 255) }, "timestamp boundary")
        }
        for bad in [Data(), hex("00 00 00 02 65 88"), hex("00 00 01"), hex("00 00 01 FF"), Data(repeating: 0, count: 2 * 1024 * 1024)] {
            try rejects("invalid Annex-B") { _ = try Kove450RRProtocol.video(bad, milliseconds: 0) }
        }
        try expect(MotorcycleProfile.kove450RRManIsland2.transport == .kove450RRH264 && MotorcycleProfile.kove450RRManIsland2.usesEryaPorts, "independent transport")
        try expect(MotorcycleProfile.kove450RRManIsland2.width == 640 && MotorcycleProfile.kove450RRManIsland2.height == 352 && MotorcycleProfile.kove450RRManIsland2.fps == 30, "preset dimensions")
        try expect(MotorcycleProfile.koveInstrument.transport == .erya && MotorcycleProfile.koveInstrument.height == 480 && MotorcycleProfile.koveInstrument.fps == 10, "JPEG preset unchanged")
        try expect(MotorcycleProfile.kove450RR.transport == .erya && MotorcycleProfile.kove450RR.usesEryaPorts, "450RR JPEG stays on Erya")
        let hard = MotorcycleProfile.kove800XHard
        try expect(hard.transport == .kove800XEY && !hard.usesEryaPorts, "800X Hard uses its independent EY transport")
        let jpeg5 = MotorcycleProfile.shouqu5JPEG
        try expect(jpeg5.transport == .shouqu && jpeg5.shouquVideoSize == nil && !jpeg5.usesEryaPorts
                   && jpeg5.width == 800 && jpeg5.height == 480 && jpeg5.fps == 5, "Shouqu 5-inch JPEG stays outside both H.264 paths")
        try expect(MotorcycleProfile.kove450Rally.transport == .thinkerRide && MotorcycleProfile.kove625X.transport == .yunmo, "other KOVE transports unchanged")
    }
    static func pushFlow() throws {
        let control = try TailingSocket.listening(localIP: "127.0.0.1", port: 0)
        let video = try TailingSocket.listening(localIP: "127.0.0.1", port: 0)
        let connection = Kove450RRConnection(log: { _ in })
        defer { connection.close(); control.close(); video.close() }
        let done = DispatchSemaphore(value: 0), peerError = Box<Error?>(nil), count = Box(0)
        DispatchQueue.global().async {
            defer { done.signal() }
            do {
                let c = try control.accept(remoteIP: "127.0.0.1"), v = try video.accept(remoteIP: "127.0.0.1")
                defer { c.close(); v.close() }
                try expect(v.readExactly(16) == Kove450RRProtocol.start(), "start on video only")
                for byte in ok { try v.write(Data([byte])) } // TCP fragmentation
                var nals = 0, periodic = 0
                while nals < 6 {
                    let h = [UInt8](try v.readExactly(12, timeout: 20))
                    try expect(h[0..<3] == [0xaa, 0xbb, 0xcc][0..<3] && h[4..<8].allSatisfy { $0 == 0 }, "header")
                    let length = (0..<4).reduce(0) { $0 | Int(h[8 + $1]) << (8 * $1) }
                    let body = try v.readExactly(length)
                    if h[3] == 6 { periodic += 1; try expect(body == hex("80 02 60 01"), "periodic body") }
                    else {
                        try expect(h[3] == 0 && body[4..<8] == hex("00 00 00 01"), "one NAL payload")
                        try expect(body.uint32LE(0) == (nals < 3 ? 0xfffffff0 : 14_984), "only current AUs admitted")
                        nals += 1
                    }
                }
                count.set(periodic)
                do { _ = try c.readExactly(1, timeout: 0.1); throw Failure.failed("unexpected control write") }
                catch TailingError.timeout(_) {} // control is receive-only
                // Closing peer sockets is the observed official teardown behavior.
            } catch { peerError.set(error) }
        }
        let size = try connection.start(local: "127.0.0.1", target: "127.0.0.1", videoPort: video.localPort, controlPort: control.localPort)
        try expect(size.0 == 640 && size.1 == 352, "negotiated output")
        let stale = try connection.send(sample, milliseconds: 42, ifCurrent: { false })
        try expect(!stale, "discarded picture cannot enter the socket writer")
        try connection.send(sample, milliseconds: 0xfffffff0)
        Thread.sleep(forTimeInterval: 15) // exceed the old JPEG 12s ACK watchdog
        try connection.checkHealth()
        try connection.send(sample, milliseconds: 14_984)
        try expect(done.wait(timeout: .now() + 3) == .success, "peer complete")
        if let error = peerError.get() { throw error }
        try expect(count.get() >= 7 && count.get() <= 8, "2-second periodic, independent of frames")
        Thread.sleep(forTimeInterval: 0.1)
        try rejects("EOF ends session") { try connection.checkHealth() }
    }
    static func handshakeFailure(legacy: Bool) throws {
        let c = try TailingSocket.listening(localIP: "127.0.0.1", port: 0), v = try TailingSocket.listening(localIP: "127.0.0.1", port: 0)
        let done = DispatchSemaphore(value: 0), peerError = Box<Error?>(nil)
        defer { c.close(); v.close() }
        DispatchQueue.global().async {
            defer { done.signal() }
            do {
                let cp = try c.accept(remoteIP: "127.0.0.1"), vp = try v.accept(remoteIP: "127.0.0.1")
                defer { cp.close(); vp.close() }
                _ = try vp.readExactly(16)
                var reply = ok
                if !legacy { reply[11] = 0xa4; reply[12] = 1 } // 420 cannot enable H.264
                try vp.write(reply)
                do { _ = try vp.readExactly(12, timeout: 2) } catch TailingError.closed {}
            } catch { peerError.set(error) }
        }
        if legacy {
            let connection = EryaConnection(log: { _ in }); defer { connection.close() }
            var rejected = false
            do { _ = try connection.start(local: "127.0.0.1", target: "127.0.0.1", videoPort: v.localPort, controlPort: c.localPort) }
            catch { rejected = error.localizedDescription.contains("420") && error.localizedDescription.contains("2000") }
            try expect(rejected, "legacy 420 validation remains active")
        } else {
            let connection = Kove450RRConnection(log: { _ in }); defer { connection.close() }
            try rejects("JPEG capability rejected by H264 dialect") {
                _ = try connection.start(local: "127.0.0.1", target: "127.0.0.1", videoPort: v.localPort, controlPort: c.localPort)
            }
        }
        try expect(done.wait(timeout: .now() + 3) == .success, "rejection closes sockets")
        if let error = peerError.get() { throw error }
    }
    static func cancellation() throws {
        let c = try TailingSocket.listening(localIP: "127.0.0.1", port: 0), v = try TailingSocket.listening(localIP: "127.0.0.1", port: 0)
        let connection = Kove450RRConnection(log: { _ in })
        let stopPeer = DispatchSemaphore(value: 0), done = DispatchSemaphore(value: 0), sender = DispatchSemaphore(value: 0)
        let peerError = Box<Error?>(nil)
        defer { connection.close(); stopPeer.signal(); c.close(); v.close() }
        DispatchQueue.global().async {
            defer { done.signal() }
            do {
                let cp = try c.accept(remoteIP: "127.0.0.1"), vp = try v.accept(remoteIP: "127.0.0.1")
                defer { cp.close(); vp.close() }
                _ = try vp.readExactly(16); try vp.write(ok)
                _ = stopPeer.wait(timeout: .now() + 10) // deliberately stop reading video
            } catch { peerError.set(error) }
        }
        _ = try connection.start(local: "127.0.0.1", target: "127.0.0.1", videoPort: v.localPort, controlPort: c.localPort)
        DispatchQueue.global().async {
            defer { sender.signal() }
            let large = hex("00 00 00 01 65") + Data(repeating: 0x55, count: 1_800_000)
            do { for _ in 0..<100 { try connection.send(large, milliseconds: 0) } } catch {}
        }
        Thread.sleep(forTimeInterval: 0.2)
        let start = ProcessInfo.processInfo.systemUptime
        connection.close()
        try expect(ProcessInfo.processInfo.systemUptime - start < 1, "close interrupts stalled write")
        try expect(sender.wait(timeout: .now() + 2) == .success, "producer wakes on cancel")
        stopPeer.signal(); try expect(done.wait(timeout: .now() + 2) == .success, "peer closes")
        if let error = peerError.get() { throw error }
    }
    static func handshakeTimeouts() throws {
        // A silent peer, a truncated OK and cancellation before OK all must terminate.
        for mode in 0..<3 {
            let c = try TailingSocket.listening(localIP: "127.0.0.1", port: 0), v = try TailingSocket.listening(localIP: "127.0.0.1", port: 0)
            let connection = Kove450RRConnection(log: { _ in })
            let ready = DispatchSemaphore(value: 0), peerDone = DispatchSemaphore(value: 0), clientDone = DispatchSemaphore(value: 0)
            let clientError = Box<Error?>(nil), peerError = Box<Error?>(nil)
            defer { connection.close(); c.close(); v.close() }
            DispatchQueue.global().async {
                defer { peerDone.signal() }
                do {
                    let cp = try c.accept(remoteIP: "127.0.0.1"), vp = try v.accept(remoteIP: "127.0.0.1")
                    defer { cp.close(); vp.close() }
                    _ = try vp.readExactly(16)
                    if mode == 1 { try vp.write(Data([0x4f, 0x4b, 0x80])) }
                    ready.signal()
                    do { _ = try vp.readExactly(1, timeout: 10); throw Failure.failed("unexpected data before OK") }
                    catch TailingError.closed {}
                } catch { peerError.set(error); ready.signal() }
            }
            DispatchQueue.global().async {
                defer { clientDone.signal() }
                do { _ = try connection.start(local: "127.0.0.1", target: "127.0.0.1", videoPort: v.localPort, controlPort: c.localPort) }
                catch { clientError.set(error) }
            }
            try expect(ready.wait(timeout: .now() + 3) == .success, "timeout peer ready")
            if mode == 2 { connection.close() }
            try expect(clientDone.wait(timeout: .now() + (mode == 2 ? 1 : 10)) == .success, "handshake bounded")
            if mode == 2 {
                try expect(clientError.get() != nil, "cancel rejects handshake")
            } else {
                guard let error = clientError.get(), case TailingError.timeout(_) = error else { throw Failure.failed("expected handshake timeout") }
            }
            try expect(peerDone.wait(timeout: .now() + 2) == .success, "timeout closes peer")
            if let error = peerError.get() { throw error }
        }
    }
    static func changedCapabilities() throws {
        let c = try TailingSocket.listening(localIP: "127.0.0.1", port: 0), v = try TailingSocket.listening(localIP: "127.0.0.1", port: 0)
        let eventSeen = DispatchSemaphore(value: 0), failed = DispatchSemaphore(value: 0), done = DispatchSemaphore(value: 0)
        let peerError = Box<Error?>(nil)
        let connection = Kove450RRConnection { line in
            if line.contains("video event received") { eventSeen.signal() }
            if line.contains("video failed") { failed.signal() }
        }
        defer { connection.close(); c.close(); v.close() }
        let total = 230, largeNAL = Data([0,0,1,0x65]) + Data(repeating: 0x55, count: 8192)
        DispatchQueue.global().async {
            defer { done.signal() }
            do {
                let cp = try c.accept(remoteIP: "127.0.0.1"), vp = try v.accept(remoteIP: "127.0.0.1")
                defer { cp.close(); vp.close() }
                _ = try vp.readExactly(16)
                try vp.write(ok + ok + EryaProtocol.packet(15, payload: Data("{}".utf8)))
                var pictures = 0, periodic = 0
                while pictures < total {
                    let h = try vp.readExactly(12), length = Int(h.uint32LE(8))
                    try expect(h.prefix(3) == Data([0xaa,0xbb,0xcc]) && length <= 8201, "non-interleaved header")
                    let body = try vp.readExactly(length)
                    if h[3] == 6 { try expect(body == hex("80 02 60 01"), "periodic payload"); periodic += 1 }
                    else {
                        try expect(h[3] == 0 && body.count == 8201 && body.uint32LE(0) == UInt32(pictures)
                                   && body.dropFirst(4) == Data([0]) + largeNAL, "serialized complete video payload")
                        pictures += 1
                    }
                }
                try expect(periodic > 0, "periodic packet interspersed with continuous video")
                var changed = ok; changed[4] ^= 1
                try vp.write(changed)
                do { _ = try vp.readExactly(1, timeout: 2); throw Failure.failed("unexpected packet after changed OK") }
                catch TailingError.closed {}
            } catch { peerError.set(error) }
        }
        func start() throws { _ = try connection.start(local: "127.0.0.1", target: "127.0.0.1", videoPort: v.localPort, controlPort: c.localPort) }
        try start()
        try expect(eventSeen.wait(timeout: .now() + 2) == .success, "duplicate OK and coalesced event")
        try rejects("cannot start running instance twice") { try start() }
        for index in 0..<total {
            try connection.send(largeNAL, milliseconds: UInt32(index))
            Thread.sleep(forTimeInterval: 0.01)
        }
        try expect(failed.wait(timeout: .now() + 3) == .success, "changed OK ends established session")
        try expect(done.wait(timeout: .now() + 3) == .success, "peer sees EOF after changed OK")
        if let error = peerError.get() { throw error }
        try rejects("closed session cannot restart") { try start() }
    }

    // A real POSIX peer can half-close its write direction or use an abortive close.
    // Both must wake the other channel, even with no video frames in flight.
    static func terminalControl() throws {
        for reset in [false, true] {
            let listener = socket(AF_INET, SOCK_STREAM, 0)
            try expect(listener >= 0, "control listener")
            defer { Darwin.close(listener) }
            var address = sockaddr_in()
            address.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
            address.sin_family = sa_family_t(AF_INET)
            address.sin_addr.s_addr = inet_addr("127.0.0.1")
            var size = socklen_t(address.sin_len)
            let bound = withUnsafeMutablePointer(to: &address) { local in
                local.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                    Darwin.bind(listener, $0, size) == 0 && listen(listener, 1) == 0 && getsockname(listener, $0, &size) == 0
                }
            }
            try expect(bound, "local control port")
            let v = try TailingSocket.listening(localIP: "127.0.0.1", port: 0)
            let trigger = DispatchSemaphore(value: 0), ended = DispatchSemaphore(value: 0), done = DispatchSemaphore(value: 0)
            let peerError = Box<Error?>(nil)
            let connection = Kove450RRConnection { if $0.contains("control failed") { ended.signal() } }
            defer { trigger.signal(); connection.close(); v.close() }
            DispatchQueue.global().async {
                defer { done.signal() }
                do {
                    var descriptor = pollfd(fd: listener, events: Int16(POLLIN), revents: 0)
                    try expect(poll(&descriptor, 1, 3000) == 1, "accept deadline")
                    let fd = accept(listener, nil, nil)
                    try expect(fd >= 0, "accepted control")
                    var open = true
                    defer { if open { Darwin.close(fd) } }
                    let vp = try v.accept(remoteIP: "127.0.0.1"); defer { vp.close() }
                    _ = try vp.readExactly(16); try vp.write(ok)
                    try expect(trigger.wait(timeout: .now() + 3) == .success, "client started")
                    if reset {
                        var option = linger(l_onoff: 1, l_linger: 0)
                        try expect(setsockopt(fd, SOL_SOCKET, SO_LINGER, &option, socklen_t(MemoryLayout.size(ofValue: option))) == 0, "abortive close")
                        Darwin.close(fd); open = false
                    } else { try expect(shutdown(fd, SHUT_WR) == 0, "control write EOF") }
                    do { _ = try vp.readExactly(1, timeout: 2); throw Failure.failed("stale output after terminal control") }
                    catch TailingError.closed {}
                } catch { peerError.set(error) }
            }
            _ = try connection.start(local: "127.0.0.1", target: "127.0.0.1", videoPort: v.localPort,
                                     controlPort: UInt16(bigEndian: address.sin_port))
            trigger.signal()
            try expect(ended.wait(timeout: .now() + 3) == .success, "terminal control is reported")
            try expect(done.wait(timeout: .now() + 3) == .success, "terminal control releases video")
            if let error = peerError.get() { throw error }
            try rejects("terminal transport cannot send") { try connection.send(sample, milliseconds: 1) }
        }
    }
    static func refusedPort() throws {
        let socket = try TailingSocket.listening(localIP: "127.0.0.1", port: 0)
        let port = try socket.localPort; socket.close()
        let attempts = Box(0)
        let connection = Kove450RRConnection { if $0.contains("control TCP port=") { attempts.set(attempts.get() + 1) } }
        defer { connection.close() }
        try rejects("refused control port") {
            _ = try connection.start(local: "127.0.0.1", target: "127.0.0.1", videoPort: port, controlPort: port)
        }
        try expect(attempts.get() == 3, "bounded refused-port retries")
        print("PASS lifecycle: duplicate/coalesced/changed OK, serialized periodic/video packets, TCP half-close and RST, refused-port retries")
    }
}
