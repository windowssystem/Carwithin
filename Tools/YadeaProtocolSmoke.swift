import Darwin
import Foundation

@main
struct YadeaProtocolSmoke {
    static func main() throws {
        testStartupAndEndFrames()
        testReplyReaderSplitCoalescedAndChecksumMismatch()
        testDisplayFallbacks()
        testImageCRCAndTimestampByteOrders()
        testImageChunkingAt1434Bytes()
        testAPCredentialHelpers()
        try testLoopbackTCPAndUDPSessionReuse()
        try testLoopbackNRCFailure()
        try testLoopbackFallbackDisplayOnStartTimeout()
        testCRC16TableMatchesReference()
        try testAutoStartProbeAndNonBlockingEOF()
        print("All Yadea protocol, credential and loopback transport checks passed.")
    }

    private static func hex(_ text: String) -> Data {
        Data(text.split(separator: " ").map { UInt8($0, radix: 16)! })
    }

    private static func expect(_ condition: @autoclosure () throws -> Bool, _ message: String) rethrows {
        if !(try condition()) {
            fputs("FAILED: \(message)\n", stderr)
            exit(1)
        }
    }

    private static func testStartupAndEndFrames() {
        let heartbeat = hex("59 44 3C 00 00 00 10 1F 00 00 00 08 1A 0B 1B 04 05 06 FF FF C0 4B 4A")
        let start = hex("59 44 3C 00 00 00 10 10 00 00 00 08 05 9A F0 FF 00 00 05 9A 91 4B 4A")
        let end = hex("59 44 3C 00 00 00 10 13 00 00 00 08 02 FF FF FF FF FF FF FF 62 4B 4A")

        var expectedStartup = heartbeat
        expectedStartup.append(start)
        let actualStartup = YadeaProtocol.startup(year: 2026, month: 11, day: 27, hour: 4, minute: 5, second: 6)
        expect(actualStartup == expectedStartup, "startup frame bytes mismatch")
        expect(YadeaProtocol.end() == end, "end frame bytes mismatch")
    }

    private static func testReplyReaderSplitCoalescedAndChecksumMismatch() {
        let reader = YadeaProtocol.ReplyReader()
        reader.append(hex("00 59 00 59"))
        expect(reader.poll() == nil, "noise before magic should not yield a frame")

        // Real SUM8 is 0xF1; 0x00 verifies peer checksum mismatch tolerance.
        let response = hex("44 4C 00 00 00 10 20 00 00 00 08 04 00 02 58 00 00 F6 19 00 4B 4A")
        let end = hex("59 44 4C 00 00 00 08 23 00 00 00 00 77 4B 4A")
        reader.append(response.prefix(13))
        expect(reader.poll() == nil, "partial reply should wait for remaining bytes")

        var rest = Data(response.dropFirst(13))
        rest.append(end)
        reader.append(rest)

        let startReply = reader.poll()
        expect(startReply?.command == YadeaProtocol.startResponse, "expected 0x20 start reply")
        let display = startReply.flatMap { YadeaProtocol.display(from: $0.payload) }
        expect(display == YadeaDisplay(width: 1024, height: 600, fps: 25, negotiated: true,
                                       imageFormat: 0, capabilities: 0xF6),
               "parsed 0x20 display mismatch: \(String(describing: display))")
        expect(reader.poll()?.command == YadeaProtocol.endResponse, "expected coalesced 0x23 end reply")
        expect(reader.poll() == nil, "reader should be empty after draining replies")
    }

    private static func testDisplayFallbacks() {
        expect(YadeaProtocol.display(from: Data(count: 7)) == nil, "payload < 8 bytes must return nil")
        expect(YadeaDisplay.fallback == YadeaDisplay(width: 800, height: 480, fps: 10, negotiated: false,
                                                     imageFormat: nil, capabilities: nil),
               "fallback display mismatch")
        let zeros = YadeaProtocol.display(from: Data(count: 8))
        expect(zeros == YadeaDisplay(width: 800, height: 480, fps: 10, negotiated: false,
                                     imageFormat: 0, capabilities: 0),
               "zero payload per-field fallback mismatch: \(String(describing: zeros))")
    }

    private static func testImageCRCAndTimestampByteOrders() {
        var datagrams: [Data] = []
        YadeaProtocol.forEachImageDatagram(jpeg: Data("123456789".utf8), sequence: 1, capturedAtMs: 0x0123456789) {
            datagrams.append($0)
        }
        expect(datagrams.count == 1, "expected 1 datagram for 9-byte image")
        let expected = hex("59 44 3C 00 00 00 25 12 00 00 00 1D 37 4B 00 09 00 00 00 01 00 00 00 09 " +
                           "00 00 00 00 23 45 67 89 31 32 33 34 35 36 37 38 39 5A 4B 4A")
        expect(datagrams[0] == expected, "image datagram wire bytes mismatch")
    }

    private static func testImageChunkingAt1434Bytes() {
        let jpeg = Data((0..<1435).map { UInt8(truncatingIfNeeded: $0) })
        var datagrams: [Data] = []
        YadeaProtocol.forEachImageDatagram(jpeg: jpeg, sequence: 42, capturedAtMs: 100) {
            datagrams.append($0)
        }
        expect(datagrams.map(\.count) == [1469, 36], "chunked datagram sizes mismatch: \(datagrams.map(\.count))")
        let first = datagrams[0], last = datagrams[1]
        expect(first[12] == last[12] && first[13] == last[13], "CRC bytes must match across chunks")
        expect(first.be16(14) == 1434 && last.be16(14) == 1, "chunk lengths mismatch")
        expect(first.be32(16) == 42 && last.be32(16) == 42, "sequence mismatch")
        expect(first.be32(20) == 1435 && last.be32(20) == 1435, "total size mismatch")
        expect(first.be32(24) == 0 && last.be32(24) == 1434, "offset mismatch")
        expect(first.be32(28) == 100 && last.be32(28) == 100, "timestamp mismatch")
        var reassembled = Data(first[32..<1466])
        reassembled.append(last[32])
        expect(reassembled == jpeg, "reassembled JPEG bytes mismatch")
    }

    private static func testAPCredentialHelpers() {
        expect(YadeaProtocol.matchesInstrumentName("YD02030405ICM"), "valid YD...ICM should match")
        expect(YadeaProtocol.matchesInstrumentName("yd1234icm"), "case-insensitive YD...ICM should match")
        expect(!YadeaProtocol.matchesInstrumentName("YDIC"), "short name should not match")
        expect(!YadeaProtocol.matchesInstrumentName("Ninebot"), "other brand should not match")

        expect(YadeaProtocol.passwordFromAP(ssid: "YD02030405ICM", bssid: "AA:BB:CC:DD:EE:FF") == "Yadea@C1:BB:CC:DD:EE:05",
               "AP password derivation mismatch")
        expect(YadeaProtocol.passwordFromAP(ssid: "YDXXXXICM", bssid: "AA:BB:CC:DD:EE:FF") == "Yadea@AA:BB:CC:DD:EE:FF",
               "AP password fallback mismatch")

        let profile = YadeaProtocol.profileFromBLEMAC("AA:01:02:03:04:05")
        expect(profile == YadeaAPProfile(ssid: "YD02030405ICM", password: "Yadea@AA:83:02:03:04:05", wifiMAC: "AA:83:02:03:04:05"),
               "BLE MAC derivation mismatch: \(String(describing: profile))")
        expect(YadeaProtocol.profileFromBLEMAC("AA:01:02") == nil, "short MAC must fail")
        expect(YadeaProtocol.profileFromBLEMAC("AA:01:02:03:04:ZZ") == nil, "non-hex MAC must fail")
    }

    private static func bindLoopbackUDP() throws -> (Int32, UInt16) {
        let fd = Darwin.socket(AF_INET, SOCK_DGRAM, 0)
        expect(fd >= 0, "create UDP test socket")
        var addr = sockaddr_in()
        addr.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
        addr.sin_family = sa_family_t(AF_INET)
        addr.sin_port = 0
        inet_pton(AF_INET, "127.0.0.1", &addr.sin_addr)
        let rc = withUnsafePointer(to: &addr) {
            $0.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                Darwin.bind(fd, $0, socklen_t(MemoryLayout<sockaddr_in>.size))
            }
        }
        expect(rc == 0, "bind UDP test socket")
        var len = socklen_t(MemoryLayout<sockaddr_in>.size)
        _ = withUnsafeMutablePointer(to: &addr) {
            $0.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                getsockname(fd, $0, &len)
            }
        }
        var tv = timeval(tv_sec: 3, tv_usec: 0)
        _ = setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv, socklen_t(MemoryLayout<timeval>.size))
        return (fd, UInt16(bigEndian: addr.sin_port))
    }

    private static func testLoopbackTCPAndUDPSessionReuse() throws {
        let startReply = hex("59 44 4C 00 00 00 10 20 00 00 00 08 04 00 02 58 00 00 F6 19 F1 4B 4A")
        let endReply = hex("59 44 4C 00 00 00 08 23 00 00 00 00 77 4B 4A")
        let listener = try TailingSocket.listening(localIP: "127.0.0.1", port: 0)
        defer { listener.close() }
        let tcpPort = try listener.localPort
        let (udpFD, udpPort) = try bindLoopbackUDP()
        defer { Darwin.close(udpFD) }

        for _ in 0..<2 {
            let serverDone = DispatchSemaphore(value: 0)
            var serverError: Error?
            DispatchQueue.global().async {
                defer { serverDone.signal() }
                do {
                    let client = try listener.accept(remoteIP: "127.0.0.1")
                    defer { client.close() }
                    let reader = YadeaProtocol.ReplyReader()
                    func readCommand() throws -> UInt8 {
                        while true {
                            if let reply = reader.poll() { return reply.command }
                            reader.append(try client.readSome(maxBytes: 4096, timeout: 3))
                        }
                    }
                    try expect(try readCommand() == 0x1F, "expected startup heartbeat 0x1F")
                    try expect(try readCommand() == 0x10, "expected startup start 0x10")
                    try client.write(startReply)
                    try expect(try readCommand() == 0x13, "expected teardown end 0x13")
                    try client.write(endReply)
                } catch {
                    serverError = error
                }
            }

            let connection = YadeaConnection(log: { _ in })
            let display = try connection.start(local: "127.0.0.1", target: "127.0.0.1",
                                               tcpPort: tcpPort, udpPort: udpPort)
            expect(display == YadeaDisplay(width: 1024, height: 600, fps: 25, negotiated: true,
                                           imageFormat: 0, capabilities: 0xF6),
                   "loopback negotiated display mismatch")
            let image = Data((0..<1500).map { UInt8(truncatingIfNeeded: $0) })
            try connection.sendJPEG(image, capturedAtMs: 100)

            var reassembled = Data()
            for _ in 0..<2 {
                var packet = [UInt8](repeating: 0, count: 1600)
                let count = Darwin.recv(udpFD, &packet, packet.count, 0)
                expect(count > 35, "expected UDP image datagram, got \(count)")
                expect(packet[7] == 0x12, "expected 0x12 image command")
                reassembled.append(contentsOf: packet[32..<(count - 3)])
            }
            expect(reassembled == image, "UDP reassembled image mismatch")
            try connection.checkHealth()
            connection.finish()
            expect(serverDone.wait(timeout: .now() + 3) == .success, "loopback peer timed out")
            if let serverError { throw serverError }
        }
    }

    private static func testLoopbackNRCFailure() throws {
        let nrcReply = hex("59 44 4C 00 00 00 09 F1 00 00 00 01 05 4C 4B 4A")
        let listener = try TailingSocket.listening(localIP: "127.0.0.1", port: 0)
        defer { listener.close() }
        let tcpPort = try listener.localPort
        let (udpFD, udpPort) = try bindLoopbackUDP()
        defer { Darwin.close(udpFD) }

        DispatchQueue.global().async {
            if let client = try? listener.accept(remoteIP: "127.0.0.1") {
                defer { client.close() }
                _ = try? client.readSome(maxBytes: 4096, timeout: 2)
                try? client.write(nrcReply)
                Thread.sleep(forTimeInterval: 0.2)
            }
        }

        let connection = YadeaConnection(log: { _ in })
        var threwNRC = false
        do {
            _ = try connection.start(local: "127.0.0.1", target: "127.0.0.1",
                                     tcpPort: tcpPort, udpPort: udpPort, startTimeout: 2)
        } catch {
            threwNRC = error.localizedDescription.contains("0x05")
        }
        expect(threwNRC, "expected NRC 0x05 error on 0xF1 reply")
    }

    private static func testLoopbackFallbackDisplayOnStartTimeout() throws {
        let listener = try TailingSocket.listening(localIP: "127.0.0.1", port: 0)
        defer { listener.close() }
        let tcpPort = try listener.localPort
        let (udpFD, udpPort) = try bindLoopbackUDP()
        defer { Darwin.close(udpFD) }

        let done = DispatchSemaphore(value: 0)
        DispatchQueue.global().async {
            defer { done.signal() }
            if let client = try? listener.accept(remoteIP: "127.0.0.1") {
                defer { client.close() }
                _ = try? client.readSome(maxBytes: 4096, timeout: 2)
                Thread.sleep(forTimeInterval: 0.6)
            }
        }

        let connection = YadeaConnection(log: { _ in })
        let display = try connection.start(local: "127.0.0.1", target: "127.0.0.1",
                                           tcpPort: tcpPort, udpPort: udpPort, startTimeout: 0.25)
        expect(display == .fallback, "expected fallback display when 0x20 reply times out")
        connection.close()
        _ = done.wait(timeout: .now() + 2)
    }

    private static func testCRC16TableMatchesReference() {
        func referenceCRC(_ data: Data) -> UInt16 {
            var crc: UInt16 = 0xFFFF
            for byte in data {
                crc ^= UInt16(byte)
                for _ in 0..<8 {
                    crc = (crc & 1) == 1 ? ((crc >> 1) ^ 0xA001) : (crc >> 1)
                }
            }
            return crc
        }
        expect(YadeaProtocol.imageCRC(Data("123456789".utf8)) == 0x4B37, "standard Modbus CRC-16 check vector")
        expect(YadeaProtocol.imageCRC(Data()) == 0xFFFF, "empty Modbus CRC-16 check vector")
        let payload = Data((0..<81_920).map { UInt8(truncatingIfNeeded: ($0 &* 37) ^ ($0 >> 3)) })
        expect(YadeaProtocol.imageCRC(payload) == referenceCRC(payload), "table CRC-16 must match bit-by-bit reference on 80 KiB payload")
    }

    private static func testAutoStartProbeAndNonBlockingEOF() throws {
        let listener = try TailingSocket.listening(localIP: "127.0.0.1", port: 0)
        let tcpPort = try listener.localPort
        let acceptDone = DispatchSemaphore(value: 0)
        DispatchQueue.global().async {
            defer { acceptDone.signal() }
            if let client = try? listener.accept(remoteIP: "127.0.0.1") {
                client.close()
            }
        }
        expect(YadeaConnection.probe(local: "127.0.0.1", target: "127.0.0.1", tcpPort: tcpPort, timeout: 1),
               "probe should succeed against listening loopback TCP port")
        _ = acceptDone.wait(timeout: .now() + 2)
        listener.close()
        expect(!YadeaConnection.probe(local: "127.0.0.1", target: "127.0.0.1", tcpPort: tcpPort, timeout: 0.3),
               "probe should return false once port is closed")

        // Verify checkHealth() is non-blocking on a quiet socket and detects peer EOF immediately.
        let eofListener = try TailingSocket.listening(localIP: "127.0.0.1", port: 0)
        defer { eofListener.close() }
        let eofPort = try eofListener.localPort
        let (udpFD, udpPort) = try bindLoopbackUDP()
        defer { Darwin.close(udpFD) }

        let closePeer = DispatchSemaphore(value: 0)
        let peerClosed = DispatchSemaphore(value: 0)
        DispatchQueue.global().async {
            defer { peerClosed.signal() }
            if let client = try? eofListener.accept(remoteIP: "127.0.0.1") {
                _ = try? client.readSome(maxBytes: 4096, timeout: 2)
                let startReply = hex("59 44 4C 00 00 00 10 20 00 00 00 08 03 20 01 E0 00 00 02 0A 8B 4B 4A")
                try? client.write(startReply)
                _ = closePeer.wait(timeout: .now() + 2)
                client.close()
            }
        }
        let conn = YadeaConnection(log: { _ in })
        let display = try conn.start(local: "127.0.0.1", target: "127.0.0.1", tcpPort: eofPort, udpPort: udpPort, startTimeout: 2)
        expect(display.width == 800 && display.height == 480 && display.fps == 10, "expected 800x480@10")
        let t0 = ProcessInfo.processInfo.systemUptime
        try conn.checkHealth()
        let elapsed = ProcessInfo.processInfo.systemUptime - t0
        expect(elapsed < 0.05, "non-blocking checkHealth() should return immediately on quiet socket")

        closePeer.signal()
        _ = peerClosed.wait(timeout: .now() + 2)
        Thread.sleep(forTimeInterval: 0.05)
        var detectedEOF = false
        do {
            try conn.checkHealth()
        } catch {
            detectedEOF = true
        }
        expect(detectedEOF, "checkHealth() must detect peer EOF immediately")
        conn.close()
    }
}
