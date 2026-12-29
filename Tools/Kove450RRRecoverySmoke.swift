import Darwin
import Foundation

/// Raw sockets are only used by this loopback peer so that the tests can distinguish
/// a TCP reset, a write-half EOF, and a peer that accepts bytes but stops reading.
private final class LoopbackTCP {
    private var fd: Int32
    private(set) var port: UInt16 = 0

    init(listen smallWindow: Bool = false) throws {
        fd = socket(AF_INET, SOCK_STREAM, 0)
        try expect(fd >= 0, "loopback socket")
        var address = sockaddr_in()
        address.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
        address.sin_family = sa_family_t(AF_INET)
        address.sin_addr.s_addr = inet_addr("127.0.0.1")
        if smallWindow {
            var size: Int32 = 8192
            try expect(setsockopt(fd, SOL_SOCKET, SO_RCVBUF, &size, socklen_t(MemoryLayout<Int32>.size)) == 0, "receive window")
        }
        var size = socklen_t(MemoryLayout.size(ofValue: address))
        let bound = withUnsafeMutablePointer(to: &address) {
            $0.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                Darwin.bind(fd, $0, size) == 0 && Darwin.listen(fd, 8) == 0 && getsockname(fd, $0, &size) == 0
            }
        }
        try expect(bound, "bound loopback port")
        port = UInt16(bigEndian: address.sin_port)
    }
    private init(accepted: Int32) {
        fd = accepted
        var one: Int32 = 1
        _ = setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, &one, socklen_t(MemoryLayout<Int32>.size))
    }
    deinit { close() }
    func readable(_ milliseconds: Int32) -> Bool {
        var p = pollfd(fd: fd, events: Int16(POLLIN), revents: 0)
        return poll(&p, 1, milliseconds) > 0
    }
    func accept() throws -> LoopbackTCP {
        try expect(readable(3500), "no connection on loopback listener")
        let next = Darwin.accept(fd, nil, nil)
        try expect(next >= 0, "accept failed")
        return LoopbackTCP(accepted: next)
    }
    func read(_ count: Int) throws -> Data {
        try expect(count >= 0 && count <= EryaProtocol.maximumPayload, "wire length")
        var data = Data(count: count), offset = 0
        while offset < count {
            try expect(readable(3000), "peer read timed out")
            let n = data.withUnsafeMutableBytes { recv(fd, $0.baseAddress!.advanced(by: offset), count - offset, 0) }
            try expect(n > 0, "unexpected EOF from sender")
            offset += n
        }
        return data
    }
    func write(_ bytes: Data) throws {
        var offset = 0
        while offset < bytes.count {
            let n = bytes.withUnsafeBytes { Darwin.send(fd, $0.baseAddress!.advanced(by: offset), bytes.count - offset, 0) }
            try expect(n > 0, "loopback reply failed")
            offset += n
        }
    }
    func halfClose() throws { try expect(shutdown(fd, SHUT_WR) == 0, "peer half-close") }
    func close(reset: Bool = false) {
        guard fd >= 0 else { return }
        if reset {
            var option = linger(l_onoff: 1, l_linger: 0)
            precondition(setsockopt(fd, SOL_SOCKET, SO_LINGER, &option, socklen_t(MemoryLayout<linger>.size)) == 0)
        }
        Darwin.close(fd); fd = -1
    }
}

private let capturedOK = Data([0x4f,0x4b,0x80,2,0x60,1,0x80,2,0x60,1,30,0xd0,7])
private func eventually(_ message: String, seconds: Double = 4, _ check: () -> Bool) throws {
    let end = Kove450RRConnection.elapsed + seconds
    while !check() {
        guard Kove450RRConnection.elapsed < end else { throw Failure(message: message) }
        Thread.sleep(forTimeInterval: 0.01)
    }
}

private struct ClusterPair {
    let control: LoopbackTCP, video: LoopbackTCP
    private let decoder = VideoPeer()
    init(_ controlListener: LoopbackTCP, _ videoListener: LoopbackTCP) throws {
        control = try controlListener.accept(); video = try videoListener.accept()
        try expect(video.read(16) == Kove450RRProtocol.start(), "each video connection must start with 0x04")
    }
    func firstColor(_ expected: Int, inset: Int? = nil) throws {
        for _ in 0..<24 {
            try decoder.consume(video.read(12), read: video.read)
            if let first = decoder.observations.get().first {
                try expect(first.key && first.phase == expected, "actual opening IDR color \(first.phase), expected \(expected)")
                if let inset { try expect(abs(first.inset - inset) <= 3, "new source dimensions took effect") }
                return
            }
        }
        throw Failure(message: "no complete decodable opening AU")
    }
    func updatedColor(_ expected: Int) throws {
        for _ in 0..<48 {
            try decoder.consume(video.read(12), read: video.read)
            if decoder.observations.get().last?.phase == expected { return }
        }
        throw Failure(message: "no new decoded picture after the old reader closed")
    }
}

private struct Fixture {
    let control: LoopbackTCP, video: LoopbackTCP
    let output = MotorcycleOutput(name: "kove-recovery-loopback")
    let lease = KoveVideoSourceLease(), sourceID = UUID()
    let wifi = Box<String?>("127.0.0.1")
    let logs = Box<[String]>([]), states = Box<[String]>([]), requests = Box(0)
    let defaults: UserDefaults
    let suite = "CarWithin.KoveRecoveryTest." + UUID().uuidString

    static var policy: Kove450RRRecovery.Policy {
        .init(delays: [0.10, 0.15, 0.20], window: 5, opening: 1.6, stableStreaming: 60)
    }
    init(policy: Kove450RRRecovery.Policy = Fixture.policy, logHook: @escaping (String) -> Void = { _ in }) throws {
        control = try LoopbackTCP(); video = try LoopbackTCP(); defaults = UserDefaults(suiteName: suite)!
        let token = lease.begin(sourceID)
        let context = Kove450RRRecovery.context(local: "127.0.0.1", defaults: defaults,
            wifiAddress: { [wifi] in wifi.get() }, sourceCurrent: { [lease] in lease.isCurrent(token) })
        output.start(localAddress: "127.0.0.1", targetAddress: "127.0.0.1", device: nil, profile: .kove450RRManIsland2,
            eryaVideoPort: video.port, eryaControlPort: control.port, koveContext: context, kovePolicy: policy,
            onState: { [states] message in states.update { $0.append(message) } },
            onLog: { [logs] line in logs.update { $0.append(line) }; logHook(line) },
            requestKeyframe: { [requests] in requests.update { $0 += 1 } })
    }
    func shutdown() {
        output.stop(); control.close(); video.close()
        defaults.removePersistentDomain(forName: suite)
    }
    func send(_ frame: H264EncodedFrame) { output.append(frame.data, codec: .h264, keyframe: frame.isKeyframe) }
    func hasLog(_ text: String) -> Bool { logs.get().contains(where: { $0.contains(text) }) }
    func logCount(_ text: String) -> Int { logs.get().filter { $0.contains(text) }.count }
    func accept() throws -> ClusterPair { try ClusterPair(control, video) }
    func project(_ source: SyntheticSource) throws -> ClusterPair {
        let pair = try accept()
        try pair.video.write(capturedOK)
        send(try source.frame(phase: 0, key: true))
        try pair.firstColor(0)
        try eventually("initial first AU written") { hasLog("gen=1 first SPS/PPS/IDR AU written") }
        return pair
    }
    func handshake(_ gen: Int) throws -> ClusterPair {
        let pair = try accept()
        let before = requests.get()
        try pair.video.write(capturedOK)
        try eventually("fresh source keyframe requested after OK") {
            hasLog("gen=\(gen) handshake=OK") && requests.get() > before
        }
        return pair
    }
    func expectNoDial(_ milliseconds: Int32 = 320) throws {
        try expect(!control.readable(milliseconds) && !video.readable(0), "unexpected second or late dial")
    }
}

enum Kove450RRRecoverySmoke {
    static func run() throws {
        let production = Kove450RRRecovery.Policy()
        try expect(production.delays == [1,3,5] && production.window == 30 && production.opening == 10 &&
                   production.stableStreaming == 60, "production recovery bounds")
        let source = try SyntheticSource(width: 960, height: 544)
        try resetAndFreshPictures(source)
        try terminalCases(source)
        try cancellation(source)
        try boundedFailures(source)
        try stableStreaming(source)
        try writeTimeout(source)
    }

    // Hold a failed old control reader after it published its failure, before its final close.
    // Release it only after decoding the replacement stream. Each generation gets its own sockets.
    private static func resetAndFreshPictures(_ source: SyntheticSource) throws {
        let hold = Box(false), released = DispatchSemaphore(value: 0), entered = DispatchSemaphore(value: 0)
        let f = try Fixture { line in
            if hold.get(), line.contains("control failed") {
                hold.set(false); entered.signal(); _ = released.wait(timeout: .now() + 5)
            }
        }
        defer { released.signal(); f.shutdown() }
        let old = try f.project(source)
        let initialEpoch = f.output.koveInputEpoch
        try expect(initialEpoch != nil, "active pair unavailable to map recovery")
        old.video.close(reset: true)
        let refused = try f.accept()
        try expect(f.output.koveInputEpoch == nil, "map recovery continued during handshake")
        try eventually("video reset classified") {
            f.hasLog("gen=1 ended channel=video reason=io(") || f.hasLog("gen=1 ended channel=send reason=io(")
        }
        hold.set(true); try refused.control.halfClose()
        try expect(entered.wait(timeout: .now() + 2) == .success, "old control reader paused")
        let next = try f.accept()
        let stale = try source.frame(phase: 1, key: true)
        for _ in 0..<200 { f.send(stale) }
        let resized = try SyntheticSource(width: 800, height: 480)
        let (opening, predicted) = try resized.predictionPair(phase: 1)
        f.send(opening) // The only new source SPS/PPS arrive before OK.
        let before = f.requests.get()
        try next.video.write(capturedOK)
        try eventually("third pair negotiated and requested fresh picture") { f.requests.get() > before && f.hasLog("gen=3 handshake=OK") }
        try expect(f.output.koveInputEpoch != nil && f.output.koveInputEpoch != initialEpoch, "new pair inherited old map retries")
        f.send(predicted)
        try expect(!next.video.readable(200), "stale/P-only picture escaped before fresh IDR")
        let fresh = try resized.frame(phase: 3, key: true)
        let picture = try AnnexB.units(in: fresh.data).filter { VideoCodec.h264.parameterSet($0) == nil }
        let idrOnly = picture.reduce(into: Data()) { $0.append(contentsOf: [0,0,0,1]); $0.append($1) }
        f.output.append(idrOnly, codec: .h264, keyframe: true)
        try next.firstColor(3, inset: 27)
        released.signal()
        f.send(try resized.frame(phase: 2, key: true))
        try next.updatedColor(2)
        try eventually("successful generation has a first-AU timing") { f.hasLog("gen=3 first SPS/PPS/IDR AU written") }
        try f.expectNoDial()
        try expect(f.logCount("control TCP port=") == 3 && f.logCount("video TCP port=") == 3, "one dial per channel per attempt")
        print("PASS recovery: video RST; control EOF on first reconnect; 200 stale AUs and a P-frame suppressed; new source geometry and phase decoded; still updating after delayed old close")
    }

    private static func stableStreaming(_ source: SyntheticSource) throws {
        var policy = Fixture.policy
        policy.stableStreaming = 0.5; policy.opening = 0.8; policy.maximumWriteGap = 0.18
        let f = try Fixture(policy: policy); defer { f.shutdown() }
        let old = try f.project(source)
        try old.control.halfClose()
        let silent = try f.accept()
        try expect(silent.video.readable(1500), "handshake watchdog releases silent peer")
        let live = try f.handshake(3)
        f.send(try source.frame(phase: 1, key: true))
        try live.firstColor(1)
        f.output.append(Data([0,0,1,0x40]), codec: .h265, keyframe: false)
        try eventually("paused for the changed source codec") {
            f.states.get().contains(CWL("视频源格式已改变，等待 H.264 关键帧。")) ||
            f.states.get().contains(CWL("仪表已连接，等待有效 CarPlay 关键帧…"))
        }
        Thread.sleep(forTimeInterval: 0.65)
        f.send(try source.frame(phase: 3, key: true))
        try live.updatedColor(3)
        try expect(!f.hasLog("stable stream; renewed recovery budget"), "a long gap between two writes cannot renew the budget")
        try eventually("stable writes renew budget") { f.hasLog("stable stream; renewed recovery budget") }
        try live.video.halfClose()
        let restored = try f.handshake(4)
        f.send(try source.frame(phase: 2, key: true))
        try restored.firstColor(2)
        try expect(f.hasLog("gen=2 ended channel=opening reason=timeout") &&
                   f.hasLog("gen=4 handshake=OK attempt=1"), "fresh retry budget after stability")
        print("PASS recovery: silent handshake times out, next attempt decodes, budget renews after sustained writes and excludes an idle gap")
    }

    private static func terminalCases(_ source: SyntheticSource) throws {
        let stop = Data(#"{"fun":"mirrorControl","type":0}"#.utf8)
        let stopPacket = Data([0x45,0x59,0,0,0,UInt8(stop.count),0,0,0,0]) + stop
        do {
            let f = try Fixture(); defer { f.shutdown() }
            let pair = try f.project(source)
            try pair.control.write(stopPacket)
            try eventually("explicit stop classified") { f.hasLog("channel=control reason=stopCommand") }
            try eventually("map recovery stopped with the instrument") { f.output.koveInputEpoch == nil }
            try f.expectNoDial()
        }
        do {
            let parsed = DispatchSemaphore(value: 0), deliver = DispatchSemaphore(value: 0)
            let f = try Fixture { line in
                if line.contains("control event=mirrorControl") {
                    parsed.signal(); _ = deliver.wait(timeout: .now() + 6)
                }
            }
            defer { deliver.signal(); f.shutdown() }
            let pair = try f.project(source); try pair.control.write(stopPacket)
            try expect(parsed.wait(timeout: .now() + 2) == .success, "control reader decoded the stop")
            pair.video.close(reset: true)
            // Keep the logger blocked beyond the first backoff. The worker must already see the stop.
            try eventually("decoded stop published before its log callback returns", seconds: 2) {
                f.hasLog("gen=1 ended channel=control reason=stopCommand")
            }
            try f.expectNoDial()
            try expect(!f.hasLog("recovery attempt="), "started recovery after a decoded stop")
        }
        do {
            let reset = DispatchSemaphore(value: 0), resume = DispatchSemaphore(value: 0)
            let parsed = DispatchSemaphore(value: 0)
            let f = try Fixture { line in
                // Hold both the failing socket and the worker before either can close the control socket.
                if line.contains("video failed:") || line.contains("send failed:") ||
                    (line.contains("gen=1 ended") && line.contains("reason=io(")) {
                    reset.signal(); _ = resume.wait(timeout: .now() + 6)
                }
                if line.contains("control event=mirrorControl") { parsed.signal() }
            }
            defer { resume.signal(); resume.signal(); f.shutdown() }
            let pair = try f.project(source)
            pair.video.close(reset: true)
            try expect(reset.wait(timeout: .now() + 2) == .success, "RST recorded on current pair")
            try pair.control.write(stopPacket)
            try expect(parsed.wait(timeout: .now() + 2) == .success, "stop decoded after RST")
            resume.signal(); resume.signal()
            try eventually("stop supersedes RST on the current pair") {
                f.states.get().contains { $0.contains("mirrorControl/type=0") }
            }
            try f.expectNoDial()
        }
        do {
            let oldReader = DispatchSemaphore(value: 0), resume = DispatchSemaphore(value: 0)
            let f = try Fixture { line in
                if line.contains("control event=funSwitch") {
                    oldReader.signal(); _ = resume.wait(timeout: .now() + 8)
                }
            }
            defer { resume.signal(); f.shutdown() }
            let pair = try f.project(source)
            let first = Data(#"{"fun":"funSwitch"}"#.utf8)
            try pair.control.write(Data([0x45,0x59,0,0,0,UInt8(first.count),0,0,0,0]) + first + stopPacket)
            try expect(oldReader.wait(timeout: .now() + 2) == .success, "old control reader held before the next frame")
            pair.video.close(reset: true)
            let live = try f.handshake(2)
            f.send(try source.frame(phase: 1, key: true)); try live.firstColor(1)
            resume.signal()
            f.send(try source.frame(phase: 2, key: true)); try live.updatedColor(2)
            try f.expectNoDial()
            try expect(f.logCount("control TCP port=") == 2 && !f.hasLog("control event=mirrorControl"),
                       "retired reader affected the new pair")
        }
        do {
            let f = try Fixture(); defer { f.shutdown() }
            let pair = try f.project(source)
            try pair.control.halfClose()
            let next = try f.accept()
            var changed = capturedOK; changed[11] = 0xA4; changed[12] = 1
            try next.video.write(changed)
            try eventually("unrecognized capability is terminal") { f.hasLog("gen=2 ended channel=video reason=invalidProtocol") }
            try f.expectNoDial()
        }
        do {
            let f = try Fixture(); defer { f.shutdown() }
            let pair = try f.accept(); try pair.video.write(capturedOK); try pair.control.halfClose()
            try eventually("initial EOF is terminal") { f.hasLog("gen=1 ended channel=control reason=eof") }
            try f.expectNoDial()
        }
        print("PASS recovery: stop before/after video RST with blocked callbacks, retired reader, mismatched full OK, and loss before initial projection")
    }

    private static func cancellation(_ source: SyntheticSource) throws {
        do {
            var policy = Fixture.policy; policy.delays = [0.6, 0.6, 0.6]
            let f = try Fixture(policy: policy); defer { f.shutdown() }
            let old = try f.project(source); try old.control.halfClose()
            try eventually("entered backoff") { f.hasLog("recovery attempt=1/3") }
            f.output.stop()
            try f.expectNoDial(770)
        }
        for action in ["user", "source ended", "source replaced", "saved port changed", "mode changed", "Wi-Fi address changed"] {
            let f = try Fixture(); defer { f.shutdown() }
            let old = try f.project(source); try old.video.halfClose()
            let pending = try f.accept() // peer holds the OK; cancel a live handshake
            switch action {
            case "user": f.output.stop()
            case "source ended": _ = f.lease.end(f.sourceID)
            case "source replaced": _ = f.lease.begin(UUID())
            case "saved port changed": f.defaults.set("9000", forKey: "motorcycleIP-kove450RRManIsland2-controlPort")
            case "mode changed": f.defaults.set(27, forKey: "headUnitOutputV2")
            default: f.wifi.set("127.0.0.2")
            }
            try expect(pending.video.readable(750), "in-progress handshake not cancelled: \(action)")
            if action != "user" {
                let reason = action.hasPrefix("source") ? "sourceEnded" : "configurationChanged"
                try eventually("cancel reason \(action)") { f.hasLog("reason=\(reason)") }
            }
            try f.expectNoDial()
        }
        print("PASS recovery: explicit stop cancels backoff and active handshake; source end/replacement, port, model and IP change cancel the attempt")
    }

    private static func boundedFailures(_ source: SyntheticSource) throws {
        do {
            let f = try Fixture(); defer { f.shutdown() }
            let pair = try f.project(source)
            f.control.close(); f.video.close(); try pair.control.halfClose()
            try eventually("three refused attempts exhaust budget") { f.states.get().contains(CWL("仪表连接恢复失败，请重新启动 CarPlay。")) }
            try expect(f.logCount("control TCP port=") == 4 && f.logCount("video TCP port=") == 1, "nested retries or extra TCP pair")
        }
        do {
            let f = try Fixture(); defer { f.shutdown() }
            var pair = try f.project(source)
            for gen in 2...4 {
                try pair.control.halfClose()
                pair = try f.handshake(gen)
                f.send(try source.frame(phase: gen % 4, key: true))
                try pair.firstColor(gen % 4)
            }
            try pair.control.halfClose()
            try eventually("rapid successes must not reset budget") { f.states.get().contains(CWL("仪表连接恢复失败，请重新启动 CarPlay。")) }
            try f.expectNoDial()
        }
        do {
            var policy = Fixture.policy; policy.window = 0.7
            let f = try Fixture(policy: policy); defer { f.shutdown() }
            let pair = try f.project(source); f.wifi.set(nil); try pair.video.halfClose()
            let start = Kove450RRConnection.elapsed
            try eventually("missing Wi-Fi expires", seconds: 1.6) { f.states.get().contains(CWL("仪表连接恢复失败，请重新启动 CarPlay。")) }
            try expect(Kove450RRConnection.elapsed - start < 1.6 && f.logCount("control TCP port=") == 1, "dialed without Wi-Fi")
        }
        do {
            var policy = Fixture.policy; policy.window = 1.1; policy.opening = 3
            let f = try Fixture(policy: policy); defer { f.shutdown() }
            let old = try f.project(source); f.wifi.set(nil); try old.control.halfClose()
            try eventually("offline backoff") { f.hasLog("recovery attempt=1/3") }
            try f.expectNoDial(150); f.wifi.set("127.0.0.1")
            let pending = try f.handshake(2)
            // No new source IDR. A valid OK alone cannot yield success.
            try eventually("total deadline includes waiting for the first AU", seconds: 2) { f.states.get().contains(CWL("仪表连接恢复失败，请重新启动 CarPlay。")) }
            try expect(pending.video.readable(250) && !f.hasLog("gen=2 first SPS/PPS/IDR"), "first-picture timeout")
        }
        print("PASS recovery: refused ports, rapid reconnect/reset flapping, Wi-Fi loss/return and first-picture timeout stay within the retry/time budget")
    }

    private static func writeTimeout(_ source: SyntheticSource) throws {
        let control = try LoopbackTCP(), video = try LoopbackTCP(listen: true)
        let logs = Box<[String]>([])
        let link = Kove450RRRecovery(local: "127.0.0.1", target: "127.0.0.1", videoPort: video.port, controlPort: control.port,
            policy: Fixture.policy, context: { .ready }, log: { msg in logs.update { $0.append(msg) } })
        defer { link.close(); control.close(); video.close() }
        let opening = try source.frame(phase: 0, key: true).data, result = Box<Error?>(nil)
        let done = DispatchSemaphore(value: 0)
        DispatchQueue.global().async {
            defer { done.signal() }
            do {
                _ = try link.start()
                try expect(try !link.send(Data([0,0,0,1,0x41,0x55]), milliseconds: 0, ifCurrent: { true }),
                           "opening P-frame is never admitted")
                try expect(try !link.send(Data([0,0,0,1,0x65,0x55]), milliseconds: 0, ifCurrent: { true }),
                           "opening IDR without in-band parameters is never admitted")
                try expect(try link.send(opening, milliseconds: 0, ifCurrent: { true }), "first write")
                let large = Data([0,0,0,1,0x41]) + Data(repeating: 0x55, count: 1_750_000)
                var failed = false
                for _ in 0..<32 {
                    if try !link.send(large, milliseconds: 1, ifCurrent: { true }) { failed = true; break }
                }
                try expect(failed, "a stopped reader should time out the production writer")
                try link.checkHealth(suspendInput: {}, resumeInput: {}, requestKeyframe: {}, state: { _ in })
                try expect(try link.send(opening, milliseconds: 2, ifCurrent: { true }), "reopened writer")
            } catch { result.set(error) }
        }
        let stalled = try ClusterPair(control, video); try stalled.video.write(capturedOK)
        try eventually("video write timeout classified", seconds: 8) {
            logs.get().contains { $0.contains("ended channel=send reason=timeout") }
        }
        let next = try ClusterPair(control, video); try next.video.write(capturedOK)
        try expect(done.wait(timeout: .now() + 3) == .success, "stalled writer recovery")
        if let error = result.get() { throw error }
        try expect(try next.video.read(12)[3] == 0, "video resumed on a new TCP pair")
        print("PASS recovery: real TCP write backpressure/timeout, fresh dial/OK and resumed video write")
    }
}
