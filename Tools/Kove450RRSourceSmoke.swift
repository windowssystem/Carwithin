import Foundation
import CryptoKit
import VideoToolbox

// Touch is outside the video lifecycle exercised here.
enum CarPlayInfo {
    struct TouchContact {}
    enum HID { static let touch = "test" }
    static func touchReport(_ contacts: [TouchContact]) -> Data { Data() }
}

private func plist(_ value: [String: Any]) throws -> Data {
    try PropertyListSerialization.data(fromPropertyList: value, format: .binary, options: 0)
}
private func dictionary(_ data: Data) throws -> [String: Any] {
    guard let value = try PropertyListSerialization.propertyList(from: data, format: nil) as? [String: Any]
    else { throw Failure(message: "expected a property list dictionary") }
    return value
}
private func connect(_ port: UInt16) throws -> TailingSocket {
    let socket = try TailingSocket.create()
    try socket.connect(localIP: "127.0.0.1", remoteIP: "127.0.0.1", port: port)
    return socket
}
private func eventReader(_ key: SymmetricKey) -> ControlCipher {
    ControlCipher(readKey: PairVerify.derive(key, salt: "Events-Salt", info: "Events-Write-Encryption-Key"),
                 writeKey: PairVerify.derive(key, salt: "Events-Salt", info: "Events-Read-Encryption-Key"))
}
private func expectKeyRequest(on event: TailingSocket, cipher: ControlCipher, display: String? = nil,
                              timeout: TimeInterval = 4) throws {
    let head = try event.readExactly(2, timeout: timeout)
    let length = Int(head[0]) | Int(head[1]) << 8
    var parser = RTSPParser()
    guard let request = try parser.append(cipher.receive(head + event.readExactly(length + 16, timeout: 1))).first,
          request.method == "POST", request.target == "/command" else {
        throw Failure(message: "expected encrypted event command")
    }
    let body = try dictionary(request.body)
    let target = (body["params"] as? [String: Any])?["uuid"] as? String
    try expect(body["type"] as? String == "forceKeyFrame" && target == display, "incorrect keyframe request or display")
}
private func header(_ size: Int, kind: UInt8) -> Data {
    var data = Data(count: 128)
    for offset in 0..<4 { data[offset] = UInt8(truncatingIfNeeded: size >> (8 * offset)) }
    data[4] = kind
    return data
}

// Synthetic, independently decodable IDR followed by a different picture in the same sequence.
private struct ScreenPictures {
    let config: Data, first: Data, second: Data
    init(phase: Int) throws {
        let source = try SyntheticSource(width: 160, height: 96)
        let idr = try source.frame(phase: phase, key: true)
        let delta = try source.frame(phase: (phase + 1) % 4)
        let units = try AnnexB.units(in: idr.data)
        var sets = VideoParameterSets(codec: .h264)
        for unit in units { sets.absorb(unit) }
        let avcc = try sets.decoderConfigurationRecord()
        config = header(avcc.count, kind: 1) + avcc
        first = try AnnexB.lengthPrefixed(units.filter { VideoCodec.h264.parameterSet($0) == nil })
        second = try AnnexB.lengthPrefixed(AnnexB.units(in: delta.data).filter { VideoCodec.h264.parameterSet($0) == nil })
    }
}
private func sealed(_ picture: Data, secret: SymmetricKey, id: UInt64, counter: UInt64) throws -> Data {
    let key = PairVerify.derive(secret, salt: "DataStream-Salt\(id)", info: "DataStream-Output-Encryption-Key")
    let head = header(picture.count + 16, kind: 0)
    let nonce = Data(count: 4) + Data((0..<8).map { UInt8(truncatingIfNeeded: counter >> (8 * $0)) })
    let box = try ChaChaPoly.seal(picture, using: key, nonce: .init(data: nonce), authenticating: head)
    return head + box.ciphertext + box.tag
}

// Verify a fresh decoded pixel for each picture. The probe is replaced with each source.
private final class PictureProbe {
    private var sets = VideoParameterSets(codec: .h264)
    private var decoder: TailingH264Decoder?
    private let image = Box<CVPixelBuffer?>(nil), failure = Box<Error?>(nil)
    private var frame: Int64 = 0
    func receive(_ data: Data, codec: VideoCodec) throws -> Int? {
        try expect(codec == .h264, "unexpected source codec")
        let units = try AnnexB.units(in: data)
        for unit in units { sets.absorb(unit) }
        let pictures = units.filter { codec.parameterSet($0) == nil }
        guard !pictures.isEmpty else { return nil }
        let key = pictures.contains(where: codec.isRandomAccess)
        if decoder == nil {
            try expect(key && sets.isComplete, "replacement requires its own parameter sets and IDR")
            decoder = try TailingH264Decoder(configuration: sets.decoderConfigurationRecord(),
                output: { [image] in image.set($0) }, failure: { [failure] in failure.set($0) })
        }
        image.set(nil); failure.set(nil); frame += 1
        try decoder!.decode(AnnexB.lengthPrefixed(pictures), presentationTimeMicroseconds: frame * 33_333, isKeyframe: key)
        decoder!.waitForFrames()
        if let error = failure.get() { throw error }
        guard let pixel = image.get(), CVPixelBufferGetWidth(pixel) == 160, CVPixelBufferGetHeight(pixel) == 96,
              CVPixelBufferGetPixelFormatType(pixel) == kCVPixelFormatType_32BGRA else { throw Failure(message: "missing current image") }
        CVPixelBufferLockBaseAddress(pixel, .readOnly)
        defer { CVPixelBufferUnlockBaseAddress(pixel, .readOnly) }
        let offset = 20 * CVPixelBufferGetBytesPerRow(pixel) + 20 * 4
        let sample = CVPixelBufferGetBaseAddress(pixel)!.advanced(by: offset).assumingMemoryBound(to: UInt8.self)
        let rgb = [sample[2], sample[1], sample[0]]
        let colors = [[1,0,0], [0,1,0], [0,0,1], [1,1,0]]
        guard let phase = colors.firstIndex(where: { zip($0, rgb).allSatisfy { $0.0 == 1 ? $0.1 > 190 : $0.1 < 65 } })
        else { throw Failure(message: "wrong decoded color") }
        return phase
    }
}

@main struct Kove450RRSourceSmoke {
    // The cluster decoder starts with 110. Unlike a browser, it can miss an entire
    // 111 opening picture (including the only copy of the map's SPS/PPS).
    static func testEarlyMap() throws {
        let queue = DispatchQueue(label: "test.kove.early-map")
        let secret = SymmetricKey(size: .bits256)
        let media = CarPlayMediaSession(queue: queue, secret: secret, peerAddress: "127.0.0.1",
            audioEnabled: false, hevc: false, verifiedStreams: .init())
        defer { queue.sync { media.stop() } }
        func setup(_ request: [String: Any]) throws -> [String: Any] {
            try queue.sync { try dictionary(media.setup(plist(request))) }
        }
        func open(_ type: Int, _ id: UInt64) throws -> TailingSocket {
            let reply = try setup(["streams": [["type": type, "streamConnectionID": id]]])
            guard let stream = (reply["streams"] as? [[String: Any]])?.first,
                  let port = (stream["dataPort"] as? NSNumber)?.uint16Value else { throw Failure(message: "missing screen port") }
            return try connect(port)
        }
        let lease = KoveVideoSourceLease()
        let early = DispatchSemaphore(value: 0), attached = DispatchSemaphore(value: 0)
        let picture = DispatchSemaphore(value: 0)
        var decoder = PictureProbe(), colors: [Int] = [], failure: Error?
        var epoch: UInt64? = 0
        media.koveMapInputEpoch = { [weak media] in lease.accepts(media?.videoSourceID) ? epoch : nil }
        media.onVideoSourceState = { id, active in
            if active { _ = lease.begin(id); decoder = PictureProbe(); attached.signal() }
            else { _ = lease.end(id) }
        }
        media.onVideo = { [weak media] data, codec in
            media?.browserScreens?.receive(data, codec: codec, map: false)
        }
        media.browserScreens = BrowserScreenRouter { [weak media] data, codec, _, _ in
            guard lease.accepts(media?.videoSourceID) else { early.signal(); return }
            do {
                if let color = try decoder.receive(data, codec: codec) { colors.append(color) }
            } catch { failure = error }
            picture.signal()
        }
        func expectPictures(_ expected: [Int]) throws {
            try expect(picture.wait(timeout: .now() + 2) == .success, "no new map picture")
            if let error = queue.sync(execute: { failure }) { throw error }
            try expect(queue.sync { colors == expected }, "wrong screen or stale map picture")
        }
        let reply = try setup(["timingPort": 0])
        guard let port = (reply["eventPort"] as? NSNumber)?.uint16Value else { throw Failure(message: "missing event port") }
        let map = try open(111, 11)
        defer { map.close() }
        let primary = try ScreenPictures(phase: 0), secondary = try ScreenPictures(phase: 2)
        try map.write(secondary.config + sealed(secondary.first, secret: secret, id: 11, counter: 0))
        try expect(early.wait(timeout: .now() + 2) == .success, "111 must open before 110")
        let main = try open(110, 12)
        defer { main.close() }
        try expect(attached.wait(timeout: .now() + 2) == .success, "missing main source")
        try main.write(primary.config + sealed(primary.first, secret: secret, id: 12, counter: 0))
        // The event socket can also arrive after both pictures.
        let event = try connect(port)
        defer { event.close() }
        let cipher = eventReader(secret)
        func expectMapRequest(within timeout: TimeInterval = 4) throws {
            try expectKeyRequest(on: event, cipher: cipher, display: CarPlayMediaSession.mapUUID, timeout: timeout)
        }
        func expectQuiet(_ reason: String, for interval: TimeInterval = 1.4) throws {
            do { _ = try event.readExactly(1, timeout: interval); throw Failure(message: reason) }
            catch TailingError.timeout {}
        }
        try expectMapRequest()
        try map.write(sealed(secondary.second, secret: secret, id: 11, counter: 1))
        // Ignore the entire fast round. Neither a 110 IDR nor a 111 delta should satisfy it.
        for gap: TimeInterval in [1, 2, 3, 4] {
            let start = ProcessInfo.processInfo.systemUptime
            try expectMapRequest(within: gap + 1.5)
            try expect(ProcessInfo.processInfo.systemUptime - start >= gap - 0.4, "overlapping map retries")
        }
        try expect(picture.wait(timeout: .now()) == .timedOut, "forwarded a delta before the new map IDR")
        // Re-handshake without replacing the CarPlay source. An unfinished old round
        // must not consume the next pair's immediate request or one-second retry.
        queue.sync { epoch = 2 }
        try expect(queue.sync { media.recoverMapIfSelected() }, "missed second instrument")
        try expectMapRequest(within: 2)
        try expectMapRequest(within: 2)
        try map.write(sealed(secondary.first, secret: secret, id: 11, counter: 2))
        try expectPictures([2])
        try map.write(sealed(secondary.second, secret: secret, id: 11, counter: 3))
        try expectPictures([2, 3])
        try expectQuiet("static map requested a new opening", for: 2.6)
        // A replacement 110 owns a new decoder. The live 111 keeps its own cipher and parameters.
        let next = try open(110, 13)
        defer { next.close() }
        try expect(attached.wait(timeout: .now() + 2) == .success, "replacement not attached")
        try next.write(primary.config + sealed(primary.first, secret: secret, id: 13, counter: 0))
        try expectMapRequest()
        try map.write(sealed(secondary.first, secret: secret, id: 11, counter: 4))
        try expectPictures([2, 3, 2])
        try expect(queue.sync { media.recoverMapIfSelected() }, "decoder recovery missed the selected map")
        try expectMapRequest()
        _ = try queue.sync { try media.teardown(plist(["streams": [["type": 111]]])) }
        try expect(queue.sync { !media.recoverMapIfSelected() }, "retired map captured a main request")
        try next.write(sealed(primary.first, secret: secret, id: 13, counter: 1))
        try expectPictures([2, 3, 2, 0])
        try expectQuiet("retry after map teardown")
        let replacement = try open(111, 14)
        defer { replacement.close() }
        try replacement.write(secondary.config)
        try expectMapRequest()
        try expectMapRequest()
        queue.sync { epoch = nil } // Output stopped while the CarPlay session is still live.
        try expectQuiet("retry after instrument stop", for: 2.6)
        print("PASS early map: 111 before 110, late event, slow retry, new pair, decoded updates, static, new lease, fallback and stop")
    }

    static func testBrowserMap() throws {
        let queue = DispatchQueue(label: "test.browser.dual")
        let secret = SymmetricKey(size: .bits256)
        let media = CarPlayMediaSession(queue: queue, secret: secret, peerAddress: "127.0.0.1",
            audioEnabled: false, hevc: false, verifiedStreams: .init())
        defer { queue.sync { media.stop() } }
        func setup(_ request: [String: Any]) throws -> [String: Any] {
            try queue.sync { try dictionary(media.setup(plist(request))) }
        }
        let picture = DispatchSemaphore(value: 0)
        var output: [Int] = [], mainFrames = 0, resumeRequests = 0
        media.onResumeBrowserMain = { resumeRequests += 1 }
        media.browserScreens = BrowserScreenRouter { data, codec, map, changed in
            guard changed, let phase = try? PictureProbe().receive(data, codec: codec) else { return }
            output.append(map ? 100 + phase : phase)
            picture.signal()
        }
        media.onVideo = { [weak media] unit, codec in
            mainFrames += 1
            media?.browserScreens?.receive(unit, codec: codec, map: false)
        }
        let initial = try setup(["timingPort": 0])
        try expect((initial["enabledFeatures"] as? [String])?.contains("altScreen") == true, "altScreen missing")
        func port(_ type: Int, _ id: Int) throws -> UInt16 {
            let reply = try setup(["streams": [["type": type, "streamConnectionID": id]]])
            guard let info = (reply["streams"] as? [[String: Any]])?.first, info["type"] as? Int == type,
                  let port = info["dataPort"] as? NSNumber else { throw Failure(message: "bad display reply") }
            return port.uint16Value
        }
        let alt = try port(111, 9)
        try expect(try port(111, 9) == alt, "duplicate SETUP replaced listener")
        do { _ = try port(110, 9); throw Failure(message: "duplicate screen ID") }
        catch CarPlayMediaSession.VerifiedMediaStreams.Refusal.reusedID {}
        let map = try connect(alt), main = try connect(port(110, 10))
        defer { main.close(); map.close() }
        let a = try ScreenPictures(phase: 0), b = try ScreenPictures(phase: 2)
        try map.write(b.config)
        try main.write(a.config + sealed(a.first, secret: secret, id: 10, counter: 0))
        try expect(picture.wait(timeout: .now() + 3) == .success && queue.sync { output == [0] }, "no primary fallback")
        try map.write(sealed(b.first, secret: secret, id: 9, counter: 0))
        try expect(picture.wait(timeout: .now() + 3) == .success && queue.sync { output == [0,102] }, "no map")
        try main.write(sealed(a.second, secret: secret, id: 10, counter: 1))
        for _ in 0..<100 where queue.sync(execute: { mainFrames < 3 }) { usleep(10000) }
        try expect(queue.sync { mainFrames >= 3 && media.browserScreens?.showingMap == true }, "main stream lost")
        _ = try queue.sync { try media.teardown(plist(["streams": [["type": 111]]])) }
        try expect(queue.sync { resumeRequests == 1 }, "missing fallback keyframe request")
        try main.write(sealed(a.first, secret: secret, id: 10, counter: 2))
        try expect(picture.wait(timeout: .now() + 3) == .success && queue.sync { output == [0,102,0] }, "no main after map ended")
        print("PASS: independent 111-first and 110 streams, decoded main/map/main, isolated teardown")
    }

    static func main() throws {
        var watch = BackgroundVideoProgress()
        watch.begin(now: 0)
        try expect(!watch.needsKeyFrame(map: false, now: 6), "no recovery before first frame")
        _ = watch.received(map: true, now: 7)
        try expect(!watch.needsKeyFrame(map: true, now: 11), "live source")
        try expect(!watch.needsKeyFrame(map: false, now: 12), "wrong display")
        try expect(watch.needsKeyFrame(map: true, now: 12), "quiet map")
        try expect(!watch.needsKeyFrame(map: true, now: 17), "recovery throttle")
        try expect(watch.received(map: true, now: 18), "map resumed")
        try expect(!watch.received(map: true, now: 19), "one recovery log")
        try expect(watch.needsKeyFrame(map: true, now: 24), "second recovery")
        try expect(watch.needsKeyFrame(map: true, now: 44), "third recovery")
        try expect(!watch.needsKeyFrame(map: true, now: 90), "bounded retries")
        watch.end()
        _ = watch.received(map: false, now: 100)
        watch.begin(now: 110)
        try expect(!watch.needsKeyFrame(map: false, now: 111), "new background grace")
        try expect(watch.needsKeyFrame(map: false, now: 115), "main screen recovery")
        watch.end()
        try expect(!watch.needsKeyFrame(map: false, now: 180), "foreground cancellation")
        print("PASS: background stream selection, grace, recovery, throttle and cancellation")
        try testEarlyMap()
        try testBrowserMap()
        let queue = DispatchQueue(label: "test.carplay.video")
        let secret = SymmetricKey(size: .bits256)
        let history = CarPlayMediaSession.VerifiedMediaStreams(), lease = KoveVideoSourceLease()
        func newMedia(_ key: SymmetricKey, _ streams: CarPlayMediaSession.VerifiedMediaStreams) -> CarPlayMediaSession {
            CarPlayMediaSession(queue: queue, secret: key, peerAddress: "127.0.0.1", audioEnabled: false, hevc: false, verifiedStreams: streams)
        }
        var session = newMedia(secret, history)
        defer { queue.sync { session.stop() } }
        let notified = DispatchSemaphore(value: 0), picture = DispatchSemaphore(value: 0)
        var changes: [(UUID, Bool)] = [], colors: [Int] = [], logs: [String] = []
        var probe = PictureProbe(), failure: Error?
        func observe() {
            session.onLog = { logs.append($0) }
            session.onVideoSourceState = { id, active in
                if active { _ = lease.begin(id); probe = PictureProbe() } else { _ = lease.end(id) }
                changes.append((id, active)); notified.signal()
            }
            session.onVideo = { data, codec in
                do { if let color = try probe.receive(data, codec: codec) { colors.append(color); picture.signal() } }
                catch { failure = error; picture.signal() }
            }
        }
        func initial() throws -> UInt16 {
            let reply = try queue.sync { try dictionary(session.setup(plist(["timingPort": 0]))) }
            try expect((reply["enabledFeatures"] as? [String])?.contains("altScreen") == false, "unexpected altScreen")
            guard let port = (reply["eventPort"] as? NSNumber)?.uint16Value else { throw Failure(message: "missing event port") }
            return port
        }
        func setup(_ stream: UInt64) throws -> UInt16 {
            let reply = try queue.sync { try dictionary(session.setup(plist(["streams": [["type": 110, "streamConnectionID": stream]]]))) }
            guard let port = ((reply["streams"] as? [[String: Any]])?.first?["dataPort"] as? NSNumber)?.uint16Value
            else { throw Failure(message: "missing video port") }
            return port
        }
        var index = 0, decoded = 0
        @discardableResult func next(_ active: Bool, _ id: UUID? = nil) throws -> UUID {
            try expect(notified.wait(timeout: .now() + 4) == .success, "missing lifecycle transition \(index)")
            let change = queue.sync { changes[index] }
            try expect(change.1 == active && (id == nil || change.0 == id), "unexpected owner or transition")
            index += 1
            return change.0
        }
        func nextPicture(_ expected: Int) throws {
            try expect(picture.wait(timeout: .now() + 4) == .success, "missing decoded image")
            try queue.sync {
                if let failure { throw failure }
                try expect(colors[decoded] == expected, "old or incorrect decoded image")
            }
            decoded += 1
        }
        func refusedID(_ id: UInt64) throws {
            do { _ = try setup(id); throw Failure(message: "retired stream ID reused") }
            catch CarPlayMediaSession.VerifiedMediaStreams.Refusal.reusedID {}
        }
        func retired(_ port: UInt16, id: UInt64, reason: String) throws {
            do {
                let old = try connect(port); defer { old.close() }
                _ = try old.readExactly(1, timeout: 1)
                throw Failure(message: "retired port produced data")
            } catch TailingError.system(_, let e) where [ECONNREFUSED, ECONNRESET].contains(e) {}
            catch TailingError.closed {}
            try refusedID(id)
            try expect(queue.sync { logs.contains(where: { $0.contains(reason) }) && changes.count == index && colors.count == decoded },
                       "retired port started output or lost close reason \(reason)")
        }
        observe()
        var event = try connect(initial()); defer { event.close() }
        var eventCipher = eventReader(secret)
        let frames = try ScreenPictures(phase: 0), replacement = try ScreenPictures(phase: 2)
        let firstID: UInt64 = 0xf123456789abcdef
        let port = try setup(firstID), first = try connect(port), a = try next(true)
        try expectKeyRequest(on: event, cipher: eventCipher) // silent first TCP still asks the iPhone
        let firstWire = try sealed(frames.first, secret: secret, id: firstID, counter: 0)
        try first.write(frames.config + firstWire.prefix(71)); try first.write(Data(firstWire.dropFirst(71)))
        try nextPicture(0)
        for bad in [NSNumber(value: true), NSNumber(value: 1.5)] {
            do {
                _ = try queue.sync { try session.setup(plist(["streams": [["type": 110, "streamConnectionID": bad]]])) }
                throw Failure(message: "non-integer stream ID accepted")
            } catch ProtocolError.malformed {}
        }
        try expect(try setup(firstID) == port, "live SETUP retransmission changed the port")
        try first.write(sealed(frames.second, secret: secret, id: firstID, counter: 1))
        try nextPicture(1)
        let audioOnly = try queue.sync { try session.teardown(plist(["streams": [["type": 100]]])) }
        try expect(!audioOnly && lease.accepts(a), "audio-only TEARDOWN interrupted static video")
        first.close(); try next(false, a)
        try retired(port, id: firstID, reason: "EOF at record boundary")

        let resumedPort = try setup(2), resumed = try connect(resumedPort), b = try next(true)
        try expect(a != b && lease.accepts(b), "fresh TCP owner")
        try resumed.write(replacement.config) // parameter sets are not a picture
        try expectKeyRequest(on: event, cipher: eventCipher)
        try resumed.write(sealed(replacement.first, secret: secret, id: 2, counter: 0))
        try nextPicture(2)
        try resumed.write(sealed(replacement.second, secret: secret, id: 2, counter: 1))
        try nextPicture(3)
        do { _ = try event.readExactly(1, timeout: 3.3); throw Failure(message: "retry from an old or recovered connection") }
        catch TailingError.timeout {}
        try expect(lease.accepts(b), "quiet page lost its source")
        // Replacement while a TCP owner exists; a late close cannot retire its successor.
        let thirdPort = try setup(3); try next(false, b)
        let third = try connect(thirdPort), c = try next(true)
        resumed.close()
        try third.write(frames.config + sealed(frames.first, secret: secret, id: 3, counter: 0)); try nextPicture(0)
        try expect(lease.accepts(c) && lease.end(b) == nil, "old close displaced the new owner")
        var damaged = try sealed(frames.second, secret: secret, id: 3, counter: 1)
        damaged[damaged.count - 1] ^= 1
        try third.write(damaged); try next(false, c); third.close()
        try retired(thirdPort, id: 3, reason: "rejected record")

        for (id, count) in [(UInt64(4), 53), (UInt64(5), 131)] {
            let port = try setup(id), truncated = try connect(port), owner = try next(true)
            let wire = try sealed(frames.first, secret: secret, id: id, counter: 0)
            try truncated.write(Data(wire.prefix(count))); truncated.close(); try next(false, owner)
            try retired(port, id: id, reason: "EOF inside record")
        }
        let last = try connect(setup(6)), d = try next(true)
        try last.write(replacement.config + sealed(replacement.first, secret: secret, id: 6, counter: 0)); try nextPicture(2)
        let videoOnly = try queue.sync { try session.teardown(plist(["streams": [["type": 110]]])) }
        try next(false, d); last.close()
        try expect(!videoOnly && !lease.accepts(d), "video-only TEARDOWN")
        let full = try connect(setup(7)), e = try next(true)
        try expect(try queue.sync { try session.teardown(Data()) }, "full TEARDOWN")
        try next(false, e); full.close()
        queue.sync { session.stop(); session = newMedia(secret, history); observe() }
        let retiredEvent = try connect(initial()); defer { retiredEvent.close() }
        do { _ = try retiredEvent.readExactly(1, timeout: 1); throw Failure(message: "event cipher restarted with old keys") }
        catch TailingError.closed {} catch TailingError.system(_, ECONNRESET) {}
        try expect(queue.sync { !session.hasEventChannel }, "retired event accepted")
        try refusedID(firstID) // same pair-verified control session even after full media teardown
        let final = try connect(setup(8)), f = try next(true)
        try final.write(frames.config + sealed(frames.first, secret: secret, id: 8, counter: 0)); try nextPicture(0)
        queue.sync { session.stop(); session.stop() }; try next(false, f); final.close()
        event.close()
        let freshSecret = SymmetricKey(size: .bits256)
        queue.sync { session = newMedia(freshSecret, .init()); observe() }
        event = try connect(initial()); eventCipher = eventReader(freshSecret)
        let fresh = try connect(setup(firstID)), g = try next(true)
        try expectKeyRequest(on: event, cipher: eventCipher)
        try fresh.write(replacement.config + sealed(replacement.first, secret: freshSecret, id: firstID, counter: 0))
        try nextPicture(2)
        queue.sync { session.stop() }; try next(false, g); fresh.close()
        try expect(queue.sync { changes.count == index && colors.count == decoded }, "duplicate end or extra image")
        let old = lease.begin(a), current = lease.begin(b)
        try expect(!lease.isCurrent(old) && lease.isCurrent(current) && lease.end(a) == nil, "stale UI owner")
        guard let waiting = lease.end(b) else { throw Failure(message: "missing end token") }
        lease.invalidate()
        try expect(!lease.isCurrent(current) && !lease.isCurrent(waiting) && !lease.accepts(b), "receiver stop")
        print("PASS source: \(decoded) independently decoded color pictures, 3 encrypted forceKeyFrame requests, clean/partial/rejected streams, retired ports, fresh SETUP and fresh control keys, teardown and stale callbacks")

        // NativeReceiver omits verified streams for the browser and other models.
        // A normal EOF leaves their listener available; the source continues its record counter.
        let legacyKey = SymmetricKey(size: .bits256), closed = DispatchSemaphore(value: 0)
        queue.sync {
            session = CarPlayMediaSession(queue: queue, secret: legacyKey, peerAddress: "127.0.0.1", audioEnabled: false, hevc: false)
            probe = PictureProbe()
            observe()
            session.onLog = { if $0 == CWL("视频通道已关闭") { closed.signal() } }
        }
        _ = try initial()
        let legacyID: UInt64 = 9
        let legacyPort = try setup(legacyID), firstPeer = try connect(legacyPort)
        defer { firstPeer.close() }
        try firstPeer.write(frames.config + sealed(frames.first, secret: legacyKey, id: legacyID, counter: 0))
        try nextPicture(0)
        firstPeer.close()
        try expect(closed.wait(timeout: .now() + 3) == .success, "legacy connection closed normally")
        let secondPeer = try connect(legacyPort)
        defer { secondPeer.close() }
        try secondPeer.write(sealed(frames.second, secret: legacyKey, id: legacyID, counter: 1))
        try nextPicture(1)
        try expect(queue.sync { changes.count == index && session.videoSourceID == nil && !session.videoSourceActive },
                   "legacy output entered the 450RR video lifecycle")
        print("PASS legacy source: two decoded pictures across EOF on the original listener, no 450RR source callbacks")

        // Ninebot keeps the original media listener, but setup bytes alone cannot open its picture.
        queue.sync {
            session.stop()
            session = CarPlayMediaSession(queue: queue, secret: legacyKey, peerAddress: "127.0.0.1",
                                          audioEnabled: false, hevc: false, tracksOpeningPicture: true)
            probe = PictureProbe()
            observe()
        }
        event.close()
        event = try connect(initial())
        eventCipher = eventReader(legacyKey)
        var milestones = [CarPlayMediaSession.StartupMilestone]()
        queue.sync { session.onStartupMilestone = { milestones.append($0) } }
        let ninebotID: UInt64 = 10
        let ninebot = try connect(setup(ninebotID))
        defer { ninebot.close() }
        try ninebot.write(frames.config)
        try expectKeyRequest(on: event, cipher: eventCipher)
        try expect(queue.sync { milestones == [.screenSetup, .videoTCP] }, "screen setup and video TCP must be distinct")
        try ninebot.write(sealed(frames.first, secret: legacyKey, id: ninebotID, counter: 0))
        try nextPicture(0)
        do {
            _ = try event.readExactly(1, timeout: 3.4)
            throw Failure(message: "Ninebot requested another keyframe after receiving its first picture")
        } catch TailingError.timeout {}
        print("PASS Ninebot source: configuration alone triggers a keyframe request, a decoded IDR stops retries")

        // A second session receives parameters only. Bound the requests even if it never sends an IDR.
        let configOnly = try connect(setup(11))
        defer { configOnly.close() }
        try configOnly.write(frames.config)
        try expectKeyRequest(on: event, cipher: eventCipher)
        try expectKeyRequest(on: event, cipher: eventCipher)
        do {
            _ = try event.readExactly(1, timeout: 3.4)
            throw Failure(message: "Opening picture recovery exceeded two attempts")
        } catch TailingError.timeout {}
        print("PASS tracked source: no picture after SETUP, retries limited to two encrypted requests")
    }
}
