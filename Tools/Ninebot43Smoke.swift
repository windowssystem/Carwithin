import CoreImage
import Darwin
import Foundation
import ImageIO
import VideoToolbox

// The iOS configuration controller's error is only a localized message wrapper.
typealias ConfigurationError = Failure

struct Failure: LocalizedError, CustomStringConvertible {
    var errorDescription: String? { description }
    let description: String
    init(_ description: String) { self.description = description }
}

private func require(_ condition: Bool, _ message: String) throws {
    if !condition { throw Failure(message) }
}

/// The simulated instrument listens on loopback and replies to
/// the actual source port selected by the OS. No instrument network is needed.
private final class InstrumentPort {
    let descriptor: Int32
    let port: UInt16
    private var sender = sockaddr_in()

    init(port: UInt16 = 0, addressIP: String = "127.0.0.1") throws {
        let fd = socket(AF_INET, SOCK_DGRAM, 0)
        guard fd >= 0 else { throw Failure("socket: \(errno)") }
        var address = sockaddr_in()
        address.sin_family = sa_family_t(AF_INET)
        address.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
        address.sin_port = port.bigEndian
        address.sin_addr.s_addr = inet_addr(addressIP)
        var length = socklen_t(address.sin_len)
        let result = withUnsafeMutablePointer(to: &address) {
            $0.withMemoryRebound(to: sockaddr.self, capacity: 1) { pointer in
                guard bind(fd, pointer, length) == 0 else { return Int32(-1) }
                return getsockname(fd, pointer, &length)
            }
        }
        guard result == 0 else {
            let code = errno
            Darwin.close(fd)
            throw Failure("bind or getsockname: \(code)")
        }
        descriptor = fd
        self.port = UInt16(bigEndian: address.sin_port)
    }

    deinit { Darwin.close(descriptor) }

    func hasDatagram(timeoutMilliseconds: Int32) throws -> Bool {
        var event = pollfd(fd: descriptor, events: Int16(POLLIN), revents: 0)
        let result = poll(&event, 1, timeoutMilliseconds)
        try require(result >= 0, "poll failed")
        return result == 1 && event.revents & Int16(POLLIN) != 0
    }

    func receive(timeoutMilliseconds: Int32 = 1_000) throws -> Data {
        let ready = try hasDatagram(timeoutMilliseconds: timeoutMilliseconds)
        try require(ready, "Timed out waiting for a datagram")
        var data = [UInt8](repeating: 0, count: 2_048)
        var length = socklen_t(MemoryLayout<sockaddr_in>.size)
        let count = withUnsafeMutablePointer(to: &sender) {
            $0.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                recvfrom(descriptor, &data, data.count, 0, $0, &length)
            }
        }
        try require(count > 0, "recvfrom: \(errno)")
        return Data(data.prefix(count))
    }

    func reply(_ data: Data) throws {
        let sent = withUnsafePointer(to: &sender) { address in
            address.withMemoryRebound(to: sockaddr.self, capacity: 1) { pointer in
                data.withUnsafeBytes { sendto(descriptor, $0.baseAddress, $0.count, 0, pointer, socklen_t(address.pointee.sin_len)) }
            }
        }
        try require(sent == data.count, "sendto: \(errno)")
    }

    /// Both ends belong to this test process. Disable writes on the sender that
    /// delivered the last datagram, so its next UDP send returns a real EPIPE.
    func shutDownLocalSenderWrites() throws {
        for fd in 0..<getdtablesize() where fd != descriptor {
            var local = sockaddr_storage()
            var length = socklen_t(MemoryLayout.size(ofValue: local))
            let matches = withUnsafeMutablePointer(to: &local) { storage in
                storage.withMemoryRebound(to: sockaddr.self, capacity: 1) { address in
                    guard getsockname(fd, address, &length) == 0, address.pointee.sa_family == sa_family_t(AF_INET) else { return false }
                    return address.withMemoryRebound(to: sockaddr_in.self, capacity: 1) {
                        $0.pointee.sin_port == sender.sin_port && $0.pointee.sin_addr.s_addr == sender.sin_addr.s_addr
                    }
                }
            }
            if matches {
                try require(shutdown(fd, SHUT_WR) == 0, "Could not shut down the local sender")
                return
            }
        }
        throw Failure("Local test sender socket not found")
    }
}

private final class SimulatedWiFiAddress {
    private let lock = NSLock()
    private var address: String?

    var current: String? {
        get { lock.withLock { address } }
        set { lock.withLock { address = newValue } }
    }
}

@main
struct Ninebot43Smoke {
    private static func verifyColorBars(in jpeg: Data, mirrored: Bool = false) throws {
        guard let source = CGImageSourceCreateWithData(jpeg as CFData, nil),
              let image = CGImageSourceCreateImageAtIndex(source, 0, nil) else { throw Failure("Color-bar JPEG decode failed") }
        try require(image.width == 480 && image.height == 272, "Incorrect color-bar size")
        let rowBytes = image.width * 4
        let colorSpace = CGColorSpace(name: CGColorSpace.sRGB)!
        var bytes = [UInt8](repeating: 0, count: rowBytes * image.height)
        try bytes.withUnsafeMutableBytes { pixels in
            guard let context = CGContext(data: pixels.baseAddress, width: image.width, height: image.height,
                  bitsPerComponent: 8, bytesPerRow: rowBytes, space: colorSpace,
                  bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue | CGBitmapInfo.byteOrder32Big.rawValue) else {
                throw Failure("Failed to create a bitmap for color verification")
            }
            context.draw(image, in: CGRect(x: 0, y: 0, width: image.width, height: image.height))
            let expected = [[255,255,255], [255,255,0], [0,255,255], [0,255,0], [255,0,255], [255,0,0], [0,0,255], [0,0,0]]
            for (bar, rgb) in expected.enumerated() {
                let position = mirrored ? expected.count - 1 - bar : bar
                let x = (2 * position + 1) * image.width / (expected.count * 2)
                for y in [image.height / 4, image.height / 2, 3 * image.height / 4] {
                    let offset = y * rowBytes + x * 4
                    for channel in 0..<3 {
                        try require(abs(Int(pixels[offset + channel]) - rgb[channel]) <= 20,
                                    "Unexpected color in bar \(bar + 1) at y=\(y)")
                    }
                }
            }
        }
    }

    private static func receiveJPEG(from instrument: InstrumentPort) throws -> Data {
        var jpeg = Data()
        while jpeg.count < 1_048_576 {
            let packet = try instrument.receive(timeoutMilliseconds: 5_000)
            try require(packet.count > 20 && packet.count <= 1420, "Unexpected frame packet length")
            try require(packet[0] == 0x90 && (packet[1] & 0x7f) == 0x20, "Unexpected RTP type")
            jpeg.append(packet.dropFirst(20))
            if packet[1] & 0x80 != 0 { return jpeg }
        }
        throw Failure("RTP frame did not end")
    }

    private static func acknowledgement(for heartbeat: Data) -> Data {
        var response = Data([0x85,0xcc,0,4, 0,0,0,1, 0,0,0,0])
        response.append(heartbeat[12..<16])
        response.append(contentsOf: [2,0,0,0])
        return response
    }

    private static func testAutoStart(localAddress: String) throws {
        let instrument = try InstrumentPort(port: NinebotH264Packetizer.controlPort)
        for mode in [NinebotOutput.Mode.fourThreeInch, .fiveInch, .sevenInch] {
            for matchesCounter in [false, true] {
                DispatchQueue.global().async {
                    guard let probe = try? instrument.receive(), probe.count >= 16 else { return }
                    var response = acknowledgement(for: probe)
                    if mode == .sevenInch {
                        response[3] = 5
                        response.append(contentsOf: [1, 0, 0, 0])
                    }
                    if !matchesCounter { response[12] ^= 1 }
                    try? instrument.reply(response)
                }
                let verified = NinebotOutput.verifyInstrument(localIP: localAddress, targetIP: "127.0.0.1", mode: mode)
                try require(verified == matchesCounter, "Unexpected instrument verification for \(mode)")
                DispatchQueue.global().async {
                    guard let probe = try? instrument.receive(), probe.count >= 16 else { return }
                    var reply = acknowledgement(for: probe)
                    if mode == .sevenInch {
                        reply[3] = 5
                        reply.append(contentsOf: [1, 0, 0, 0])
                    }
                    if !matchesCounter { reply[12] ^= 1 }
                    try? instrument.reply(reply)
                }
                let detected = NinebotOutput.identifyInstrument(localIP: localAddress, targetIP: "127.0.0.1",
                                                                jpeg: mode == .fourThreeInch)
                try require(detected == (matchesCounter ? mode : nil), "Wrong dashboard hint for \(mode)")
            }
        }
        let pending = NinebotOutput.DiscoveryProbe()
        let borrowed = try pending.open(localIP: localAddress, targetIP: "127.0.0.1")
        pending.cancel()
        let rebound = try NinebotOutput.DiscoveryProbe().open(localIP: localAddress, targetIP: "127.0.0.1")
        rebound.close()
        borrowed.close()
        let stale = try? pending.open(localIP: localAddress, targetIP: "127.0.0.1")
        try require(stale == nil, "Cancelled identification cannot reclaim the projection port")
        print("PASS: Ninebot auto-start requires a matching control reply for each screen size")
    }

    private static func testBusyPort(localAddress: String) throws {
        let instrument = try InstrumentPort(port: NinebotH264Packetizer.controlPort)
        let retry = DispatchSemaphore(value: 0)
        let output = NinebotOutput()
        defer { output.stop() }

        do {
            let blocker = try InstrumentPort(port: NinebotH264Packetizer.videoPort, addressIP: localAddress)
            output.start(localAddress: localAddress, targetAddress: "127.0.0.1", mode: .fiveInch,
                         onState: { _ in }, onLog: { if $0.contains("errno 48") { retry.signal() } }, requestKeyframe: {},
                         currentWiFiAddress: { localAddress })
            try withExtendedLifetime(blocker) {
                try require(retry.wait(timeout: .now() + 2) == .success, "Expected a 5-inch busy-port retry")
            }
        }

        let heartbeat = try instrument.receive(timeoutMilliseconds: 3_000)
        try require(heartbeat == NinebotH264Packetizer.heartbeat(counter: 1), "No heartbeat after 5-inch UDP port release")
        print("PASS: 5-inch output retries and binds successfully after UDP 5012 is released")
    }

    private static func testReconnect(localAddress: String) throws {
        let instrument = try InstrumentPort(port: NinebotH264Packetizer.controlPort)
        let output = NinebotOutput()
        defer { output.stop() }
        let navigationRequested = DispatchSemaphore(value: 0)
        let transportRecovered = DispatchSemaphore(value: 0)

        output.start(localAddress: localAddress, targetAddress: "127.0.0.1", mode: .fourThreeInch,
                     onState: { _ in }, onLog: { _ in }, requestKeyframe: {},
                     currentWiFiAddress: { localAddress }, waitsForNavigationAfterLoss: true,
                     requestNavigation: { navigationRequested.signal() },
                     onTransportRecovered: { _ in transportRecovered.signal() })
        let first = try instrument.receive()
        try instrument.reply(acknowledgement(for: first))
        // Drain heartbeats until the four-second deadline, then check that
        // the sender remains paused until the second navigation confirmation.
        let deadline = ProcessInfo.processInfo.systemUptime + 5
        while ProcessInfo.processInfo.systemUptime < deadline {
            if try instrument.hasDatagram(timeoutMilliseconds: 100) { _ = try instrument.receive() }
        }
        let restartedEarly = try instrument.hasDatagram(timeoutMilliseconds: 600)
        try require(!restartedEarly, "4.3-inch UDP resumed without a BLE confirmation")
        try require(navigationRequested.wait(timeout: .now() + 2) == .success,
                    "4.3-inch UDP recovery did not request a BLE navigation confirmation")
        output.navigationConfirmed()
        let resumed = try instrument.receive(timeoutMilliseconds: 2_500)
        try require(resumed == NinebotJPEGPacketizer.heartbeat(counter: 0),
                    "4.3-inch UDP did not resume its heartbeat after BLE confirmation")
        try instrument.reply(acknowledgement(for: resumed))
        try require(transportRecovered.wait(timeout: .now() + 1) == .success,
                    "4.3-inch RTCP did not notify video-source recovery")

        let ready = DispatchSemaphore(value: 0)
        let paused = DispatchSemaphore(value: 0)
        output.start(localAddress: localAddress, targetAddress: "127.0.0.1", mode: .fourThreeInch,
                     onState: { _ in }, onLog: {
                         if $0.contains("收到 RTCP") { ready.signal() }
                         if $0.contains("UDP 暂停") { paused.signal() }
                     }, requestKeyframe: {},
                     currentWiFiAddress: { localAddress },
                     onTransportRecovered: { _ in transportRecovered.signal() })
        var manual = Data()
        for _ in 0..<3 {
            manual = try instrument.receive(timeoutMilliseconds: 2_000)
            try instrument.reply(acknowledgement(for: manual))
            if ready.wait(timeout: .now() + 0.3) == .success { break }
        }
        try require(paused.wait(timeout: .now() + 5) == .success, "No RTCP timeout in manual Wi-Fi mode")
        while try instrument.hasDatagram(timeoutMilliseconds: 50) { _ = try instrument.receive() }
        let rebound = try instrument.receive(timeoutMilliseconds: 2_500)
        try require(rebound != manual, "4.3-inch rebind reused the previous heartbeat")
        try instrument.reply(acknowledgement(for: rebound))
        try require(transportRecovered.wait(timeout: .now() + 1) == .success,
                    "4.3-inch Wi-Fi projection must recover without a BLE callback")

        let wifi = SimulatedWiFiAddress()
        wifi.current = localAddress
        output.start(localAddress: "192.0.2.1", targetAddress: "127.0.0.1", mode: .fiveInch,
                     onState: { _ in }, onLog: { _ in }, requestKeyframe: {},
                     currentWiFiAddress: { wifi.current }, onTransportRecovered: { _ in transportRecovered.signal() })
        let expected = NinebotH264Packetizer.heartbeat(counter: 1)
        let firstAfterSwitch = try instrument.receive(timeoutMilliseconds: 2_500)
        let recovered = firstAfterSwitch == expected ? firstAfterSwitch : try instrument.receive(timeoutMilliseconds: 2_500)
        try require(recovered == expected,
                    "5-inch UDP did not bind to the replacement Wi-Fi address")
        try instrument.reply(acknowledgement(for: recovered))
        try require(transportRecovered.wait(timeout: .now() + 1) == .success,
                    "5-inch RTCP did not notify video-source recovery")
        wifi.current = nil
        let sentWhileDisconnected = try instrument.hasDatagram(timeoutMilliseconds: 1_800)
        try require(!sentWhileDisconnected, "5-inch kept sending over its stale Wi-Fi address")
        wifi.current = localAddress
        let afterReconnect = try instrument.receive(timeoutMilliseconds: 4_000)
        try require(afterReconnect == NinebotH264Packetizer.heartbeat(counter: 2),
                    "5-inch did not resume after rejoining Wi-Fi with the same address")
        try instrument.reply(acknowledgement(for: afterReconnect))
        try require(transportRecovered.wait(timeout: .now() + 1) == .success,
                    "5-inch RTCP did not notify video-source recovery after rejoin")
        try instrument.shutDownLocalSenderWrites()
        let afterBrokenPipe = try instrument.receive(timeoutMilliseconds: 5_000)
        try require(afterBrokenPipe.count >= 16, "Missing new 5-inch heartbeat after EPIPE")
        try instrument.reply(acknowledgement(for: afterBrokenPipe))
        try require(transportRecovered.wait(timeout: .now() + 1) == .success, "5-inch output did not reopen the broken socket")
        print("PASS: 4.3-inch respects BLE gating and recovers in manual Wi-Fi mode; 5-inch reconnects after address loss, same-address rejoin and a broken UDP socket")
    }

    private static func testFiveInchFirstReply(localAddress: String, frame: H264EncodedFrame) throws {
        let video = try InstrumentPort(port: NinebotH264Packetizer.videoPort)
        let control = try InstrumentPort(port: NinebotH264Packetizer.controlPort)
        let output = NinebotOutput()
        defer { output.stop() }
        let suggested = DispatchSemaphore(value: 0)
        output.start(localAddress: localAddress, targetAddress: "127.0.0.1", mode: .fiveInch,
                     onState: { _ in }, onLog: { if $0.contains("七寸仪表回应") { suggested.signal() } }, requestKeyframe: {})
        func readPicture(timeout: Int32) throws -> Data {
            guard try video.hasDatagram(timeoutMilliseconds: timeout) else {
                throw Failure("5-inch dashboard received no starting picture after its first control reply")
            }
            var data = Data()
            repeat {
                let packet = try video.receive()
                try require(packet.count > 20, "Incomplete 5-inch packet")
                data.append(packet.dropFirst(20))
                if packet[1] & 0x80 != 0 { return data }
            } while true
        }
        output.append(frame.data, codec: .h264, keyframe: true)
        let probe = try control.receive(timeoutMilliseconds: 3_000)
        _ = try readPicture(timeout: 3_000) // The instrument was not ready for this picture.
        let reply = acknowledgement(for: probe)
        var other = reply
        other[3] = 5
        other.append(Data(repeating: 0, count: 4))
        other[12] ^= 1
        try control.reply(other)
        try require(suggested.wait(timeout: .now() + 0.06) == .timedOut, "Stale counter triggered mismatch")
        other[12] ^= 1
        try control.reply(other)
        try require(suggested.wait(timeout: .now() + 1) == .success, "Seven-inch mismatch was not reported")
        try control.reply(reply)
        let units = try AnnexB.units(in: readPicture(timeout: 350))
        var sets = VideoParameterSets(codec: .h264)
        for unit in units { sets.absorb(unit) }
        try require(sets.isComplete && units.contains(where: VideoCodec.h264.isRandomAccess),
                    "First picture after dashboard readiness needs SPS, PPS and IDR together")
        try control.reply(reply)
        let resent = try video.hasDatagram(timeoutMilliseconds: 150)
        try require(!resent, "A duplicate response restarted the static picture")
        try control.reply(Data([0x81,204,0,3,0,0,0,1,0,0,0,0,1,0,0,0]))
        let repair = try AnnexB.units(in: readPicture(timeout: 300))
        try require(repair.contains(where: VideoCodec.h264.isRandomAccess), "Missing IDR after loss report")
        output.stop()
        let closeDeadline = ProcessInfo.processInfo.systemUptime + 2
        while try control.receive(timeoutMilliseconds: 1_500) != NinebotH264Packetizer.bye {
            try require(ProcessInfo.processInfo.systemUptime < closeDeadline, "5-inch output did not close cleanly")
        }
        let lock = NSLock()
        var decoded: CVPixelBuffer?, decodeError: Error?
        let decoder = try TailingH264Decoder(configuration: sets.decoderConfigurationRecord(),
            output: { image in lock.withLock { decoded = image } },
            failure: { error in lock.withLock { decodeError = error } })
        let picture = try AnnexB.lengthPrefixed(units.filter { VideoCodec.h264.parameterSet($0) == nil })
        try decoder.decode(picture, presentationTimeMicroseconds: 0, isKeyframe: true)
        decoder.waitForFrames()
        try lock.withLock {
            if let decodeError { throw decodeError }
            guard let decoded else { throw Failure("No decoded 5-inch picture") }
            try require(CVPixelBufferGetWidth(decoded) == 848 && CVPixelBufferGetHeight(decoded) == 480,
                        "Unexpected 5-inch picture dimensions")
        }
        print("PASS: a late 5-inch dashboard decodes the cached map at 848×480 and ignores duplicate replies")
    }

    private static func kcpAck(_ push: Data, next: UInt32) -> Data {
        var packet = Data(push.prefix(16))
        packet[4] = 82
        packet[5] = 0
        withUnsafeBytes(of: next.littleEndian) { packet.append(contentsOf: $0) }
        packet.append(Data(repeating: 0, count: 4))
        return packet
    }

    private static func testSevenInchProbe() throws {
        let peer = try InstrumentPort()
        let socket = try NinebotUDPSocket(localIP: "127.0.0.1", localPort: 0, remoteIP: "127.0.0.1", remotePort: peer.port)
        let sender = try NinebotKCPVideo(socket: socket, conversation: 0)
        let queued = try sender.enqueueFrame([Data([1, 2, 3])])
        try require(queued, "Initial KCP frame was rejected")
        // Cross the UInt32 KCP clock rollover while the peer is slow.
        let start = Double(UInt32.max - 1000) / 1000
        _ = try sender.poll(at: start)
        let push = try peer.receive()
        try require(sender.canAcceptFrame(at: start + 1), "Initial video probe ended too early")
        _ = try sender.poll(at: start + 2.1)
        try require(!sender.canAcceptFrame(at: start + 2.1), "Unanswered probe kept encoding")
        let retry = try peer.receive()
        try require(push[12..<16] == retry[12..<16], "KCP stopped retransmitting during probe pause")
        try peer.reply(kcpAck(push, next: 1))
        // sendto can finish before the nonblocking receive queue is readable.
        var confirmed = false
        for tick in 0..<50 {
            switch try sender.poll(at: start + 2.2 + Double(tick) / 1000) {
            case .acknowledged: confirmed = true
            case .resumeAt: throw Failure("Ordinary ACK unexpectedly reset KCP")
            case .waiting: usleep(1000)
            }
            if confirmed { break }
        }
        try require(confirmed, "Lost delayed ACK")
        try require(sender.canAcceptFrame(at: start + 2.2), "Video did not resume after delayed ACK")
        try peer.reply(kcpAck(push, next: 9999))
        for tick in 0..<10 {
            usleep(1000)
            guard case .waiting = try sender.poll(at: start + 2.3 + Double(tick) / 1000) else {
                throw Failure("Late ACK moved a live sender")
            }
        }
        print("PASS: 7-inch pauses new encodes, retransmits, accepts delayed ACK across clock rollover and keeps live sequence")
    }

    private static func testSevenInchReconnect(localAddress: String, frame: H264EncodedFrame) throws {
        let control = try InstrumentPort(port: NinebotH264Packetizer.controlPort)
        let video = try InstrumentPort(port: NinebotH264Packetizer.videoPort)
        let wifi = SimulatedWiFiAddress()
        wifi.current = localAddress
        let navigation = DispatchSemaphore(value: 0)
        let recovery = DispatchSemaphore(value: 0)
        let disconnected = DispatchSemaphore(value: 0)
        let videoTimedOut = DispatchSemaphore(value: 0)
        let videoConfirmed = DispatchSemaphore(value: 0)
        let output = NinebotOutput()
        defer { output.stop() }
        output.start(localAddress: localAddress, targetAddress: "127.0.0.1", mode: .sevenInch,
                     onState: { _ in }, onLog: { message in
                         if message.contains("已确认收到 KCP") { videoConfirmed.signal() }
                         if message.contains("UDP 暂停") {
                             disconnected.signal()
                             if message.contains("KCP") { videoTimedOut.signal() }
                         }
                     },
                     requestKeyframe: {}, currentWiFiAddress: { wifi.current }, waitsForNavigationAfterLoss: true,
                     requestNavigation: { navigation.signal() }, onTransportRecovered: { _ in recovery.signal() })
        output.append(frame.data, codec: .h264, keyframe: true)

        func reply(_ heartbeat: Data, conversation: UInt8) throws {
            var response = acknowledgement(for: heartbeat)
            response[3] = 5
            response.append(contentsOf: [conversation, 0, 0, 0])
            try control.reply(response)
        }

        @discardableResult
        func expectKeyframe(_ conversation: UInt8, sequence: UInt32 = 0) throws -> Data {
            let deadline = ProcessInfo.processInfo.systemUptime + 2
            while ProcessInfo.processInfo.systemUptime < deadline {
                guard try video.hasDatagram(timeoutMilliseconds: 100) else { continue }
                let data = try video.receive()
                // KCP PUSH header (24 bytes), then the first private RTP fragment of an IDR.
                if data.count > 44, data.prefix(4).elementsEqual([conversation, 0, 0, 0]),
                   data[4] == 81, data[24] == 0x90, data[41] & 0x13 == 0x11,
                   data[12..<16].elementsEqual(withUnsafeBytes(of: sequence.littleEndian) { Array($0) }) { return data }
            }
            throw Failure("No independently decodable frame on 7-inch conversation \(conversation)")
        }

        try reply(control.receive(timeoutMilliseconds: 2_000), conversation: 11)
        try expectKeyframe(11)
        let delayed = try control.receive(timeoutMilliseconds: 2_000)
        let current = try control.receive(timeoutMilliseconds: 2_000)
        try reply(current, conversation: 22)
        try reply(delayed, conversation: 11)
        try require(recovery.wait(timeout: .now() + 2) == .success, "Lost the new 7-inch conversation")
        let beforeLoss = try expectKeyframe(22)
        try require(recovery.wait(timeout: .now() + 0.1) == .timedOut, "An older reply restored the old conversation")

        wifi.current = nil
        try require(disconnected.wait(timeout: .now() + 2) == .success, "7-inch output kept the old Wi-Fi socket")
        while try control.hasDatagram(timeoutMilliseconds: 0) { _ = try control.receive() }
        while try video.hasDatagram(timeoutMilliseconds: 0) { _ = try video.receive() }
        wifi.current = localAddress
        let rejoined = try control.receive(timeoutMilliseconds: 5_000)
        try require(navigation.wait(timeout: .now() + 1) == .success, "Missing paired navigation request after rejoin")
        try reply(current, conversation: 11)
        let prematureVideo = try video.hasDatagram(timeoutMilliseconds: 150)
        try require(!prematureVideo, "7-inch output reused a reply from before the rejoin")
        try reply(rejoined, conversation: 22)
        try require(recovery.wait(timeout: .now() + 2) == .success, "No recovery when the dashboard reused its conversation ID")
        let restarted = try expectKeyframe(22)

        // The instrument kept its receive cursor across Wi-Fi loss. An ACK
        // echoing an earlier transmission must not clear the new send queue.
        try video.reply(kcpAck(beforeLoss, next: 8192))
        try video.reply(kcpAck(restarted, next: 8192) + Data([0]))
        try require(videoConfirmed.wait(timeout: .now() + 0.08) == .timedOut, "Stale or malformed ACK confirmed video")
        let ahead = kcpAck(restarted, next: 4096)
        try video.reply(ahead + ahead)
        let aligned = try expectKeyframe(22, sequence: 4096)
        try require(videoConfirmed.wait(timeout: .now() + 0.05) == .timedOut, "Cursor repair confirmed video before new ACK")
        try video.reply(ahead)
        try video.reply(kcpAck(aligned, next: 4097))
        try require(videoConfirmed.wait(timeout: .now() + 1) == .success, "No video confirmation after cursor repair")
        print("PASS: 7-inch same-conversation reconnect resumes with IDR at peer sequence 4096 and waits for a new ACK")

        // Keep control healthy while the instrument stops acknowledging the video channel.
        let ackDeadline = ProcessInfo.processInfo.systemUptime + 12
        while videoTimedOut.wait(timeout: .now()) == .timedOut {
            try require(ProcessInfo.processInfo.systemUptime < ackDeadline, "7-inch video ACK timeout never triggered recovery")
            if try control.hasDatagram(timeoutMilliseconds: 100) {
                try reply(control.receive(), conversation: 22)
            }
        }
        try reply(control.receive(timeoutMilliseconds: 5_000), conversation: 33)
        try require(recovery.wait(timeout: .now() + 2) == .success, "No recovery after 7-inch video ACK timeout")
        try expectKeyframe(33)

        output.stop()
        let deadline = ProcessInfo.processInfo.systemUptime + 2
        while true {
            try require(ProcessInfo.processInfo.systemUptime < deadline, "7-inch stop did not send a goodbye")
            if try control.hasDatagram(timeoutMilliseconds: 100), try control.receive() == NinebotH264Packetizer.bye { break }
        }
        print("PASS: 7-inch conversation rollover, stale replies, same-address Wi-Fi rejoin, missing video ACKs and explicit stop")
    }

    private static func testCarPlayVideo(localAddress: String) throws {
        let width = 960, height = 544
        var pixels: CVPixelBuffer?
        let attributes = [kCVPixelBufferIOSurfacePropertiesKey: [:]] as CFDictionary
        let result = CVPixelBufferCreate(nil, width, height, kCVPixelFormatType_32BGRA, attributes, &pixels)
        guard result == kCVReturnSuccess, let pixels else {
            throw Failure("Could not create test video input")
        }
        let palette: [CIColor] = [.white, .yellow, .cyan, .green, .magenta, .red, .blue, .black]
        let stripeWidth = width / palette.count
        var image = CIImage.empty()
        for (index, color) in palette.enumerated() {
            let rect = CGRect(x: index * stripeWidth, y: 0, width: stripeWidth, height: height)
            image = CIImage(color: color).cropped(to: rect).composited(over: image)
        }
        let context = CIContext()
        context.render(image, to: pixels, bounds: image.extent, colorSpace: CGColorSpaceCreateDeviceRGB())
        let lock = NSLock()
        var encoded: Result<H264EncodedFrame, Error>?
        let encoder = try H264Encoder(width: width, height: height, fps: 10, bitrate: 1_500_000) { frame in
            lock.withLock { encoded = frame }
        }
        defer { encoder.invalidate() }
        try encoder.encode(pixels, presentationTime: .zero, forceKeyframe: true)
        encoder.complete()
        guard let frame = try lock.withLock({ encoded })?.get(), frame.isKeyframe else {
            throw Failure("Missing encoded test keyframe")
        }
        context.render(image.oriented(.upMirrored), to: pixels, bounds: image.extent, colorSpace: CGColorSpaceCreateDeviceRGB())
        lock.withLock { encoded = nil }
        try encoder.encode(pixels, presentationTime: CMTime(value: 1, timescale: 10), forceKeyframe: true)
        encoder.complete()
        guard let mirrored = try lock.withLock({ encoded })?.get(), mirrored.isKeyframe else {
            throw Failure("Missing mirrored test keyframe")
        }
        try testFiveInchFirstReply(localAddress: localAddress, frame: frame)
        try testSevenInchProbe()
        try testSevenInchReconnect(localAddress: localAddress, frame: frame)
        let video = try InstrumentPort(port: NinebotH264Packetizer.videoPort)
        let control = try InstrumentPort(port: NinebotH264Packetizer.controlPort)
        var interruptDecoder = false
        let recoveryRequest = DispatchSemaphore(value: 0)
        let output = NinebotOutput { config, onImage, onFailure in
            try TailingH264Decoder(configuration: config, output: { image in
                let interrupted = lock.withLock {
                    defer { interruptDecoder = false }
                    return interruptDecoder
                }
                if interrupted { onFailure(TailingH264DecoderError.decode(kVTInvalidSessionErr)) }
                else { onImage(image) }
            }, failure: onFailure)
        }
        output.start(localAddress: localAddress, targetAddress: "127.0.0.1", mode: .fourThreeInch,
                     onState: { _ in }, onLog: { _ in }, requestKeyframe: { recoveryRequest.signal() })
        defer { output.stop() }
        output.append(frame.data, codec: .h264, keyframe: true)
        let heartbeat = try control.receive(timeoutMilliseconds: 5_000)
        try require(heartbeat == NinebotJPEGPacketizer.heartbeat(counter: 0), "Unexpected starting heartbeat")
        let unseen = NinebotJPEGPacketizer.heartbeat(counter: UInt32.max)
        try control.reply(acknowledgement(for: unseen))
        let sentPrematurely = try video.hasDatagram(timeoutMilliseconds: 600)
        try require(!sentPrematurely, "Video sent before a matching heartbeat acknowledgement")

        try control.reply(acknowledgement(for: heartbeat))
        try verifyColorBars(in: receiveJPEG(from: video))
        lock.withLock { interruptDecoder = true }
        output.append(frame.data, codec: .h264, keyframe: true)
        try require(recoveryRequest.wait(timeout: .now() + 1) == .success, "Missing decoder restart request")
        // The phone answers once, then the map remains static.
        output.append(mirrored.data, codec: .h264, keyframe: true)
        let recoveryDeadline = ProcessInfo.processInfo.systemUptime + 2
        var recovered = false
        while !recovered, ProcessInfo.processInfo.systemUptime < recoveryDeadline {
            let jpeg = try receiveJPEG(from: video)
            recovered = (try? verifyColorBars(in: jpeg, mirrored: true)) != nil
        }
        try require(recovered, "Dashboard kept the old map after a valid recovery IDR")
        print("PASS: 4.3-inch JPEG shows the new map after an interrupted decode and a single immediate IDR")

        // Drop both requests around decoder restart. An acknowledged dashboard
        // must get another chance even if the source map remains static.
        lock.withLock { interruptDecoder = true }
        output.append(frame.data, codec: .h264, keyframe: true)
        for timeout in [1.0, 1.0, 2.4] {
            try require(recoveryRequest.wait(timeout: .now() + timeout) == .success, "Missing delayed recovery request")
        }
        while try control.hasDatagram(timeoutMilliseconds: 0) {
            try control.reply(acknowledgement(for: control.receive()))
        }
        // Drain whole frames so a paced JPEG cannot leave a fragment at the head of the queue.
        while try video.hasDatagram(timeoutMilliseconds: 0) { _ = try receiveJPEG(from: video) }
        output.append(frame.data, codec: .h264, keyframe: true)
        let delayedMapDeadline = ProcessInfo.processInfo.systemUptime + 2
        var updated = false
        while !updated, ProcessInfo.processInfo.systemUptime < delayedMapDeadline {
            let jpeg = try receiveJPEG(from: video)
            updated = (try? verifyColorBars(in: jpeg, mirrored: false)) != nil
        }
        try require(updated, "Delayed keyframe did not replace the old map")
        print("PASS: delayed 4.3-inch recovery after two unanswered IDR requests")

        // Sparse map updates arrive out of phase with the heartbeat timer. Time
        // a complete local JPEG after the previous frame's 100 ms budget expires.
        var deliveryTimes: [Double] = []
        for i in 0..<16 {
            usleep(UInt32(112_000 + (i % 5) * 3_000))
            while try control.hasDatagram(timeoutMilliseconds: 0) {
                try control.reply(acknowledgement(for: control.receive()))
            }
            let start = ProcessInfo.processInfo.systemUptime
            output.append(frame.data, codec: .h264, keyframe: true)
            _ = try receiveJPEG(from: video)
            deliveryTimes.append((ProcessInfo.processInfo.systemUptime - start) * 1_000)
        }
        let times = deliveryTimes.sorted()
        print(String(format: "4.3-inch local H.264 input to complete JPEG: median %.1f ms (%d updates)",
                     (times[7] + times[8]) / 2, times.count))
        for update in [frame, frame, mirrored] {
            output.append(update.data, codec: .h264, keyframe: true)
        }
        try verifyColorBars(in: receiveJPEG(from: video), mirrored: true)
        let duplicateJPEG = try video.hasDatagram(timeoutMilliseconds: 25)
        try require(!duplicateJPEG, "A burst of updates queued more than one JPEG")
        for _ in 0..<5 {
            let probe = try control.receive(timeoutMilliseconds: 2_000)
            try control.reply(acknowledgement(for: probe))
        }
        try require(recoveryRequest.wait(timeout: .now()) == .timedOut, "Recovery continued after a decoded picture")
        // Drain whole frames so a paced JPEG cannot leave a fragment at the head of the queue.
        while try video.hasDatagram(timeoutMilliseconds: 0) { _ = try receiveJPEG(from: video) }
        try verifyColorBars(in: receiveJPEG(from: video), mirrored: true)

        let finalProbe = try control.receive(timeoutMilliseconds: 2_000)
        let duplicate = acknowledgement(for: finalProbe)
        try control.reply(duplicate)
        for _ in 0..<3 {
            _ = try control.receive(timeoutMilliseconds: 2_000)
            try control.reply(duplicate)
        }
        // A repeated acknowledgement must not extend the four-second deadline.
        let deadline = ProcessInfo.processInfo.systemUptime + 2
        let lostContact = CWL("仪表已停止回应，4.3 寸投屏已结束。")
        while NinebotOutput.lastProjectionReport?.contains(lostContact) != true,
              ProcessInfo.processInfo.systemUptime < deadline { usleep(10_000) }
        try require(NinebotOutput.lastProjectionReport?.contains(lostContact) == true, "Missing timeout report")
        try require(NinebotOutput.lastProjectionReport?.contains(" ms") == true, "Missing phone-side frame timing")
        while try video.hasDatagram(timeoutMilliseconds: 0) { _ = try video.receive() }
        let continuedSending = try video.hasDatagram(timeoutMilliseconds: 750)
        try require(!continuedSending, "Still sending video after the timeout")
        print("PASS: the production 4.3-inch sender waits for a reply, produces 480×272 JPEGs and closes on loss of contact")
    }

    private static func testFeedback() throws {
        var link = NinebotLinkQuality()
        let rr = Data([0x81,201,0,7, 0,0,0,1, 0,0,0,7, 13] + [UInt8](repeating: 0, count: 19))
        try require(NinebotLinkQuality.indicatesLoss(rr, videoSSRC: 7), "Missed RTCP report")
        try require(!NinebotLinkQuality.indicatesLoss(rr, videoSSRC: 0), "Foreign source accepted")
        try require(!NinebotLinkQuality.indicatesLoss(rr.dropLast(), videoSSRC: 7), "Partial report accepted")
        try require(!NinebotLinkQuality.indicatesLoss(NinebotJPEGPacketizer.heartbeat(counter: 4), videoSSRC: 0), "Echo counted as loss")
        link.reply(after: 0.3, at: 1)
        try require(link.level == 0, "Single jitter spike changed quality")
        link.reply(after: 0.2, at: 2)
        try require(link.bitrate < 1_500_000 && link.jpegQuality < 0.8, "No response to sustained delay")
        try require(link.loss(at: 4) && !link.loss(at: 4.1), "Loss cooldown missing")
        try require(link.loss(at: 6) && link.level == 3, "No sustained loss response")
        for tick in 7...30 { link.reply(after: 0.02, at: Double(tick)) }
        try require(link.level == 0 && link.bitrate == 1_500_000 && link.jpegQuality == 0.8, "Quality did not recover")
        print("PASS: validated loss feedback, bounded adaptation, cooldown and clean-link recovery")
    }

    static func main() throws {
        try testFeedback()
        for code in [EAGAIN, EWOULDBLOCK, ENOBUFS, EINTR, ECONNREFUSED] {
            try require(NinebotSocketError.operation("UDP", code).isTransient, "Unexpected session-ending errno \(code)")
        }
        for code in [EHOSTUNREACH, EHOSTDOWN, ENETUNREACH, ENETDOWN, EADDRNOTAVAIL] {
            let error = NinebotSocketError.operation("UDP", code)
            try require(error.isRoutingError && !error.isTransient, "Routing tolerance must be enabled only for the 4.3-inch session")
        }
        for code in [EBADF, EACCES, EINVAL, EADDRINUSE] {
            try require(!NinebotSocketError.operation("UDP", code).isTransient, "Unexpected retry for errno \(code)")
        }

        let control = try InstrumentPort()
        do {
            _ = try NinebotUDPSocket(localIP: "127.0.0.1", localPort: control.port, remoteIP: "127.0.0.1", remotePort: control.port)
            throw Failure("The occupied casting port unexpectedly bound")
        } catch NinebotSocketError.operation(_, let code) {
            try require(code == EADDRINUSE, "Expected the exact bind error for the occupied port, got \(code)")
        }
        let controlSender = try NinebotUDPSocket(localIP: "127.0.0.1", localPort: 0, remoteIP: "127.0.0.1", remotePort: control.port)
        let counter: UInt32 = 0x12345678
        try controlSender.send(NinebotJPEGPacketizer.heartbeat(counter: counter))
        let request = try control.receive()
        try require(request == Data([0x85,0xcc,0,3, 0,0,0,1, 0x6d,0x70,0x76,0, 0x78,0x56,0x34,0x12]), "4.3 heartbeat bytes changed")
        try control.reply(Data([0x85,0xcc,0,4, 0,0,0,1, 0,0,0,0, 0x78,0x56,0x34,0x12, 2,0,0,0]))
        var reply: Data?
        let deadline = ProcessInfo.processInfo.systemUptime + 1
        while reply == nil, ProcessInfo.processInfo.systemUptime < deadline {
            reply = try controlSender.receive()
            if reply == nil { usleep(1_000) }
        }
        try require(reply.flatMap(NinebotH264Packetizer.heartbeatReplyCounter) == counter, "Heartbeat reply failed")

        let video = try InstrumentPort()
        let sender = try NinebotUDPSocket(localIP: "127.0.0.1", localPort: 0, remoteIP: "127.0.0.1", remotePort: video.port)
        let bounds = CGRect(x: 0, y: 0, width: 480, height: 272)
        let board = CIFilter(name: "CICheckerboardGenerator", parameters: [kCIInputWidthKey: 9])!
        let frame = board.outputImage!.cropped(to: bounds)
        let context = CIContext(options: [.useSoftwareRenderer: true])
        guard let jpeg = context.jpegRepresentation(of: frame, colorSpace: CGColorSpaceCreateDeviceRGB()) else {
            throw Failure("JPEG encoding failed")
        }
        let packets = try NinebotJPEGPacketizer(ssrc: 7).packets(for: jpeg, timestamp: 9)
        try require(packets.count > 1, "Expected a fragmented JPEG")
        var receivedJPEG = Data()
        for (index, packet) in packets.enumerated() {
            try sender.send(packet)
            let received = try video.receive()
            try require(received.count > 20 && received.count <= 1420, "Invalid packet size")
            let last = index == packets.count - 1
            let expectedHeader: [UInt8] = [
                0x90, last ? 0xa0 : 0x20, UInt8(index >> 8), UInt8(truncatingIfNeeded: index),
                0,0,0,9, 0,0,0,7, 0,0,0,1, 0,1,0,0
            ]
            try require(received.prefix(20).elementsEqual(expectedHeader), "Unexpected RTP header at fragment \(index)")
            receivedJPEG.append(received.dropFirst(20))
        }
        try require(receivedJPEG == jpeg, "Reassembled JPEG differs from the source")
        guard let source = CGImageSourceCreateWithData(receivedJPEG as CFData, nil),
              let image = CGImageSourceCreateImageAtIndex(source, 0, nil) else { throw Failure("JPEG decode failed") }
        try require(image.width == 480 && image.height == 272, "Incorrect dashboard resolution")
        if let localAddress = CommandLine.arguments.dropFirst().first, !localAddress.isEmpty {
            try testAutoStart(localAddress: localAddress)
            try testReconnect(localAddress: localAddress)
            try testCarPlayVideo(localAddress: localAddress)
            try testBusyPort(localAddress: localAddress)
        } else {
            print("SKIP: production fixed-port session requires a second IPv4 address on this Mac")
        }
        print("PASS: Ninebot 4.3-inch heartbeat, temporary route errors, and 480×272 JPEG over \(packets.count) loopback UDP fragments")
    }
}
