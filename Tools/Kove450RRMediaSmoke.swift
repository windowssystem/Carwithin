import Foundation
import CoreImage
import VideoToolbox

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
struct ConfigurationError: Error { let message: String; init(_ message: String) { self.message = message } }
final class ThinkerRideBLE {
    func connect(id: UUID, byteCat: Bool, ready: @escaping () -> Void, failure: @escaping (String) -> Void) { fatalError("Wrong transport") }
    func stop() {}
}

struct Observation {
    let time: UInt32
    let phase: Int
    let inset: Int
    let key: Bool
}

/// Independent receiver: collect every NAL with the same timestamp into one AU
/// (including multi-slice pictures), then decode that AU exactly once.
final class VideoPeer {
    let observations = Box<[Observation]>([])
    let failure = Box<Error?>(nil)
    let done = DispatchSemaphore(value: 0)
    let stopping = Box(false)
    private var decoder: TailingH264Decoder?
    private var sets = VideoParameterSets(codec: .h264)
    private let image = Box<CVPixelBuffer?>(nil), decodeError = Box<Error?>(nil)
    private var stamp: UInt32?
    private var units: [Data] = []

    func receive(control: TailingSocket, video: TailingSocket) {
        defer { decoder?.invalidate(); done.signal() }
        do {
            let cp = try control.accept(remoteIP: "127.0.0.1"), vp = try video.accept(remoteIP: "127.0.0.1")
            defer { cp.close(); vp.close() }
            try expect(vp.readExactly(16) == Kove450RRProtocol.start(), "start packet")
            try vp.write(Data([0x4f,0x4b,0x80,2,0x60,1,0x80,2,0x60,1,30,0xd0,7]))
            while true {
                let header: Data
                do { header = try vp.readExactly(12, timeout: 6) }
                catch TailingError.closed where stopping.get() { try finishAU(); return }
                try consume(header) { try vp.readExactly($0) }
            }
        } catch { failure.set(error) }
    }
    func consume(_ header: Data, read: (Int) throws -> Data) throws {
        let length = Int(header.uint32LE(8))
        try expect(header.prefix(3) == Data([0xaa,0xbb,0xcc]) && header[4..<8].allSatisfy { $0 == 0 }
                   && length <= EryaProtocol.maximumPayload, "wire envelope")
        let body = try read(length)
        if header[3] == 6 {
            try expect(body == Data([0x80,2,0x60,1]), "periodic dimensions")
            return
        }
        try expect(header[3] == 0 && body.count > 8 && body[4..<8] == Data([0,0,0,1]), "H.264 envelope")
        let parsed = try AnnexB.units(in: Data(body.dropFirst(4)))
        try expect(parsed.count == 1, "one NAL per packet")
        let time = body.uint32LE(0)
        if let previous = stamp, previous != time {
            try expect(time &- previous < 10_000, "forward millisecond time")
            try finishAU()
        }
        stamp = time
        units.append(parsed[0])
    }

    private func finishAU() throws {
        guard let stamp, !units.isEmpty else { return }
        defer { units.removeAll(keepingCapacity: true) }
        let types = units.map { $0[0] & 31 }
        let key = types.contains(5)
        try expect(key || types.contains(1), "timestamp group has no picture")
        if key {
            guard let s = types.firstIndex(of: 7), let p = types.firstIndex(of: 8), let i = types.firstIndex(of: 5),
                  s < i, p < i, units[s].count >= 4 else { throw Failure(message: "IDR lacks SPS/PPS with its timestamp") }
            try expect(units[s][1] == 77 && units[s][3] == 30, "actual Main Level 3.0")
        }
        for unit in units { sets.absorb(unit) }
        if decoder == nil {
            try expect(key && sets.isComplete, "first picture is independently decodable")
            decoder = try TailingH264Decoder(configuration: sets.decoderConfigurationRecord(),
                output: { [image] in image.set($0) }, failure: { [decodeError] in decodeError.set($0) })
        }
        let picture = units.filter { VideoCodec.h264.parameterSet($0) == nil }
        image.set(nil); decodeError.set(nil)
        try decoder!.decode(AnnexB.lengthPrefixed(picture), presentationTimeMicroseconds: Int64(stamp) * 1000, isKeyframe: key)
        decoder!.waitForFrames()
        if let error = decodeError.get() { throw error }
        guard let image = image.get() else { throw Failure(message: "current AU produced no image") }
        let (phase, inset) = try Self.geometry(of: image)
        observations.update { $0.append(.init(time: stamp, phase: phase, inset: inset, key: key)) }
    }
    private static func geometry(of buffer: CVPixelBuffer) throws -> (Int, Int) {
        try expect(CVPixelBufferGetWidth(buffer) == 640 && CVPixelBufferGetHeight(buffer) == 352
                   && CVPixelBufferGetPixelFormatType(buffer) == kCVPixelFormatType_32BGRA, "decoded dimensions/format")
        CVPixelBufferLockBaseAddress(buffer, .readOnly)
        defer { CVPixelBufferUnlockBaseAddress(buffer, .readOnly) }
        let base = CVPixelBufferGetBaseAddress(buffer)!.assumingMemoryBound(to: UInt8.self)
        func color(_ x: Int, _ y: Int) -> Int {
            let p = base.advanced(by: y * CVPixelBufferGetBytesPerRow(buffer) + 4 * x)
            let rgb = [p[2], p[1], p[0]]
            if rgb.allSatisfy({ $0 < 32 }) { return -1 }
            for (i, mask) in [[1,0,0],[0,1,0],[0,0,1],[1,1,0]].enumerated() {
                if zip(rgb, mask).allSatisfy({ $1 == 1 ? $0 > 190 : $0 < 65 }) { return i }
            }
            return -2
        }
        let quadrants = [(120,88),(520,88),(120,264),(520,264)].map(color)
        let phase = quadrants[0]
        try expect(phase >= 0 && quadrants == (0..<4).map { (phase + $0) % 4 }, "color and orientation: \(quadrants)")
        // Measure inside the upper quadrants, away from the chroma transition at mid-frame.
        let edgeY = 88
        try expect(color(2,edgeY) == -1 && color(637,edgeY) == -1, "centered aspect-fit black edges")
        guard let left = (2..<120).first(where: { color($0,edgeY) >= 0 }),
              let right = (2..<120).first(where: { color(639-$0,edgeY) >= 0 }) else { throw Failure(message: "missing fit edges") }
        try expect(abs(left-right) <= 3, "symmetric letterbox")
        return (phase, left)
    }
    func wait(_ label: String, timeout: Double = 5, until predicate: () -> Bool) throws {
        let deadline = ProcessInfo.processInfo.systemUptime + timeout
        while !predicate() {
            if let error = failure.get() { throw error }
            guard ProcessInfo.processInfo.systemUptime < deadline else { throw Failure(message: label) }
            Thread.sleep(forTimeInterval: 0.02)
        }
    }
}

@main struct Kove450RRMediaSmoke {
    static func main() {
        DispatchQueue.global().async {
            do {
                if !CommandLine.arguments.contains("--recovery-only") { try run() }
                try Kove450RRRecoverySmoke.run()
                exit(0)
            }
            catch { FileHandle.standardError.write(Data("FAIL media: \(error)\n".utf8)); exit(1) }
        }
        dispatchMain()
    }
    static func run() throws {
        let c = try TailingSocket.listening(localIP: "127.0.0.1", port: 0), v = try TailingSocket.listening(localIP: "127.0.0.1", port: 0)
        let output = MotorcycleOutput(name: "kove-media-test"), peer = VideoPeer()
        defer { output.stop(); c.close(); v.close() }
        let requests = Box(0), state = Box("")
        DispatchQueue.global().async { peer.receive(control: c, video: v) }
        output.start(localAddress: "127.0.0.1", targetAddress: "127.0.0.1", device: nil, profile: .kove450RRManIsland2,
            eryaVideoPort: try v.localPort, eryaControlPort: try c.localPort, onState: { state.set($0) },
            onLog: { _ in }, requestKeyframe: { requests.update { $0 += 1 } })
        func append(_ frame: H264EncodedFrame) { output.append(frame.data, codec: .h264, keyframe: frame.isKeyframe) }
        let source = try SyntheticSource(width: 960, height: 544)
        for phase in 0..<4 {
            for i in 0..<6 {
                append(try source.frame(phase: phase, key: phase == 0 && i == 0))
                Thread.sleep(forTimeInterval: 0.033)
            }
            try peer.wait("changing input phase \(phase)") { peer.observations.get().last?.phase == phase }
        }
        let prior = peer.observations.get().count
        try peer.wait("quiet, live source continues to show static page") {
            let frames = peer.observations.get()
            return frames.count >= max(40, prior + 12) && frames.filter(\.key).count >= 2
        }
        let staticRun = peer.observations.get()
        try expect(staticRun.dropFirst(prior).allSatisfy { $0.phase == 3 }, "static frame content")
        try expect(staticRun.allSatisfy { abs($0.inset - 9) <= 3 }, "960×544 aspect-fit width")
        let measured = Double(staticRun.count - 1) * 1000 / Double(staticRun.last!.time &- staticRun.first!.time)

        func assertPaused(_ label: String) throws {
            // Allow one AU already in the compositor/TCP pipeline to drain.
            Thread.sleep(forTimeInterval: 0.15)
            let count = peer.observations.get().count
            Thread.sleep(forTimeInterval: 0.30)
            try expect(peer.observations.get().count == count, label)
        }
        output.append(Data([0x44,0x22]), codec: .h264, keyframe: false)
        try peer.wait("decode failure requests IDR") { requests.get() > 0 && state.get() == CWL("仪表已连接，等待有效 CarPlay 关键帧…") }
        try assertPaused("decode failure stops cached frames")
        Thread.sleep(forTimeInterval: 0.15) // allow decoder's existing 0.5 s retry backoff
        append(try source.frame(phase: 1, key: true))
        try peer.wait("recovery IDR after decode failure") { peer.observations.get().contains { $0.phase == 1 && $0.key && $0.time &- staticRun.last!.time < 10_000 } }

        let replacement = try SyntheticSource(width: 800, height: 600)
        let next = try replacement.frame(phase: 2, key: true)
        let units = try AnnexB.units(in: next.data)
        let config = units.filter { VideoCodec.h264.parameterSet($0) != nil }.reduce(into: Data()) { $0 += Data([0,0,0,1]) + $1 }
        let before = peer.observations.get().count, wanted = requests.get()
        output.append(config, codec: .h264, keyframe: false)
        try peer.wait("new parameters require keyframe") { requests.get() > wanted }
        try assertPaused("new parameters cannot repeat old picture")
        append(next)
        try peer.wait("new resolution fits; first recovered picture is IDR") {
            peer.observations.get().dropFirst(before).contains { $0.phase == 2 && $0.key && abs($0.inset - 85) <= 3 }
        }
        let changed = requests.get()
        for _ in 0..<20 { output.append(Data(), codec: .h265, keyframe: false) }
        try peer.wait("codec change requests H.264") { requests.get() > changed }
        try assertPaused("codec change suspends output")
        let boundary = peer.observations.get().count
        append(try replacement.frame(phase: 0, key: true))
        try peer.wait("H.264 resumes after codec change") { peer.observations.get().dropFirst(boundary).contains { $0.phase == 0 && $0.key } }
        // Deliver a valid burst faster than decoding to exhaust the six input slots.
        let burst = try (0..<60).map { _ in try replacement.frame(phase: 0) }
        let beforeBurst = requests.get()
        for frame in burst { append(frame) }
        try peer.wait("input overflow requests a recovery IDR") { requests.get() > beforeBurst }
        try assertPaused("a dropped reference picture suspends the obsolete sequence")
        let drained = peer.observations.get().count
        append(try replacement.frame(phase: 3, key: true))
        try peer.wait("input overflow recovers with fresh IDR") {
            peer.observations.get().dropFirst(drained).contains { $0.phase == 3 && $0.key }
        }
        peer.stopping.set(true)
        output.stop()
        let restarted = VideoPeer()
        DispatchQueue.global().async { restarted.receive(control: c, video: v) }
        output.start(localAddress: "127.0.0.1", targetAddress: "127.0.0.1", device: nil, profile: .kove450RRManIsland2,
            eryaVideoPort: try v.localPort, eryaControlPort: try c.localPort, onState: { _ in }, onLog: { _ in },
            requestKeyframe: {})
        append(try source.frame(phase: 2, key: true))
        try expect(peer.done.wait(timeout: .now() + 3) == .success, "stop closes previous video peer")
        if let error = peer.failure.get() { throw error }
        try restarted.wait("immediate restart outputs only the new session") { restarted.observations.get().count >= 3 }
        restarted.stopping.set(true)
        output.stop()
        try expect(restarted.done.wait(timeout: .now() + 3) == .success, "restarted peer closes")
        if let error = restarted.failure.get() { throw error }
        let afterRestart = restarted.observations.get()
        try expect(afterRestart.first?.key == true && afterRestart.allSatisfy { $0.phase == 2 }, "restart starts with a fresh IDR")
        try statusAfterDiscard(source)
        print(String(format: "PASS media: %d decoded AUs, %d IDRs; updating quadrants, orientation/fit, static page, changed parameters, decoder/codec/overflow recovery, in-flight status invalidation, stop and immediate restart; %.1f FPS in the initial Mac interval",
                     peer.observations.get().count, peer.observations.get().filter(\.key).count, measured))
    }

    // Pause the sender just after its first TCP write. Invalidate the picture on the
    // independent decode queue, then let the sender attempt to publish its old status.
    private static func statusAfterDiscard(_ source: SyntheticSource) throws {
        let c = try TailingSocket.listening(localIP: "127.0.0.1", port: 0)
        let v = try TailingSocket.listening(localIP: "127.0.0.1", port: 0)
        let output = MotorcycleOutput(name: "kove-status-test"), peer = VideoPeer()
        let written = DispatchSemaphore(value: 0), allowReturn = DispatchSemaphore(value: 0)
        let discarded = DispatchSemaphore(value: 0), allowDecode = DispatchSemaphore(value: 0)
        let projecting = DispatchSemaphore(value: 0)
        defer { allowReturn.signal(); allowDecode.signal(); peer.stopping.set(true); output.stop(); c.close(); v.close() }
        DispatchQueue.global().async { peer.receive(control: c, video: v) }
        output.start(localAddress: "127.0.0.1", targetAddress: "127.0.0.1", device: nil, profile: .kove450RRManIsland2,
            eryaVideoPort: try v.localPort, eryaControlPort: try c.localPort,
            onState: { if $0.contains("正在投屏") { projecting.signal() } },
            onLog: { line in
                if line.contains("sent AU=1 ") { written.signal(); _ = allowReturn.wait(timeout: .now() + 5) }
            }, requestKeyframe: {
                discarded.signal(); _ = allowDecode.wait(timeout: .now() + 5)
            })
        output.append(try source.frame(phase: 0, key: true).data, codec: .h264, keyframe: true)
        try expect(written.wait(timeout: .now() + 4) == .success, "first AU reached TCP")
        output.append(Data(), codec: .h265, keyframe: false)
        try expect(discarded.wait(timeout: .now() + 4) == .success, "source invalidated between write and status")
        allowReturn.signal()
        try expect(projecting.wait(timeout: .now() + 0.4) == .timedOut, "stale send reported projecting")
        allowDecode.signal()
        output.append(try source.frame(phase: 1, key: true).data, codec: .h264, keyframe: true)
        try expect(projecting.wait(timeout: .now() + 4) == .success, "fresh source may report projecting")
        try peer.wait("fresh IDR after an in-flight stale write") { peer.observations.get().contains { $0.key && $0.phase == 1 } }
        peer.stopping.set(true); output.stop()
        try expect(peer.done.wait(timeout: .now() + 3) == .success, "status test closed sockets")
        if let error = peer.failure.get() { throw error }
    }
}
