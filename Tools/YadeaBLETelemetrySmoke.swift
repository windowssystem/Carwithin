// SPDX-License-Identifier: GPL-3.0-or-later
import CommonCrypto
import Darwin
import Foundation

private func check(_ condition: @autoclosure () -> Bool, _ message: String) {
    if !condition() {
        fputs("FAIL: \(message)\n", stderr)
        exit(1)
    }
}

private func near(_ a: Double?, _ b: Double, tol: Double = 0.01) -> Bool {
    guard let a else { return false }
    return abs(a - b) <= tol
}

private func physFootprintMB() -> Double {
    var info = task_vm_info_data_t()
    var count = mach_msg_type_number_t(MemoryLayout<task_vm_info_data_t>.size / MemoryLayout<natural_t>.size)
    let kr = withUnsafeMutablePointer(to: &info) {
        $0.withMemoryRebound(to: integer_t.self, capacity: Int(count)) {
            task_info(mach_task_self_, task_flavor_t(TASK_VM_INFO), $0, &count)
        }
    }
    guard kr == KERN_SUCCESS else { return -1 }
    return Double(info.phys_footprint) / (1024.0 * 1024.0)
}

private func decryptResetPerBlock(key: Data, iv: Data, ciphertext: Data) -> Data? {
    var output = Data(capacity: ciphertext.count)
    let k = [UInt8](key)
    let v = [UInt8](iv)
    var offset = 0
    while offset < ciphertext.count {
        let block = [UInt8](ciphertext[offset..<(offset + 16)])
        var plain = [UInt8](repeating: 0, count: 16)
        var outLen: size_t = 0
        let status = CCCrypt(
            CCOperation(kCCDecrypt),
            CCAlgorithm(kCCAlgorithmAES),
            CCOptions(0),
            k, 16, v,
            block, 16,
            &plain, 16,
            &outLen
        )
        guard status == kCCSuccess, outLen == 16 else { return nil }
        output.append(contentsOf: plain)
        offset += 16
    }
    return output
}

// 1. MAC extraction & Wi-Fi AP derivation
@main
enum YadeaBLETelemetrySmoke {
    static func main() {
do {
    let mfg = Data([0xFF, 0xFF, 0xFF, 0xFF, 0xC1, 0x28, 0x5C, 0x03, 0x46, 0x43, 0xE0, 0x0B, 0x1B, 0x02])
    let candidates = YadeaBLEMACExtractor.candidates(localName: "YD5C034643", manufacturerData: mfg)
    check(candidates.first?.address == "C1:28:5C:03:46:43", "YD suffix match MAC")
    check(candidates.first?.confidence == .high, "high confidence")

    let profile = YadeaProtocol.profileFromBLEMAC("C1:28:5C:03:46:43")
    check(profile?.ssid == "YD5C034643ICM", "derived SSID")
    check(profile?.password == "Yadea@C1:AA:5C:03:46:43", "derived Wi-Fi password")

    let empty = YadeaBLEMACExtractor.candidates(localName: nil, manufacturerData: Data(repeating: 0, count: 6))
    check(empty.isEmpty, "reject all-zero MAC")
}

// 2. Legacy offline auth golden vector (yd-ebike-helper)
do {
    let pkt = YadeaBLEHandshake.buildLegacyAuthPacket(
        challenge: Data([0x12, 0x34, 0x56]),
        macAddress: "A1:B2:C3:D4:E5:F6",
        hour: 10, minute: 20, second: 30,
        protocolVersion: 1
    )
    let expected = Data([0x1A, 0x34, 0x5E, 0xBB, 0x86, 0x9D, 0xCE, 0xD1, 0xA8, 0x41, 0x05, 0x01, 0x10, 0x55])
    check(pkt == expected, "legacy auth golden vector")
}

// 3. RandKey auth profile capability parsing
do {
    var rkV1 = Data(repeating: 0x01, count: 16); rkV1[13] = 0x40
    let pV1 = YadeaBLEAuthProfile.parse(randomKey: rkV1)
    check(!pV1.authVersion2 && !pV1.requiresFlashKey, "V1 offline profile")

    var rkV2 = Data(repeating: 0x02, count: 16); rkV2[13] = 0x58 // bit6=1, bit4=1 (v2), bit3=1 (token)
    let pV2 = YadeaBLEAuthProfile.parse(randomKey: rkV2)
    check(pV2.authVersion2 && pV2.tokenAuth && pV2.supportsV2TokenHandshake, "V2 token profile")

    var rkFlash = Data(repeating: 0x03, count: 16); rkFlash[13] = 0x18 // bit6=0 -> flashKey required
    let pFlash = YadeaBLEAuthProfile.parse(randomKey: rkFlash)
    check(pFlash.requiresFlashKey && !pFlash.supportsV2TokenHandshake, "flash key profile")
}

// 4. V2 AES-128-CBC reset-per-block handshake round-trip
do {
    let randKey = Data([0xE1, 0xCA, 0xC4, 0x2A, 0xB3, 0xFE, 0xF8, 0xC8, 0x63, 0x00, 0x01, 0xFF, 0xFF, 0x58, 0xFF, 0xDA])
    let dkInfo = "0123456789ABCDEF0011223344556677"
    guard let plain = YadeaBLEHandshake.buildV2TokenPlaintext(
        dkInfoHex: dkInfo, randomKey: randKey, macAddress: "C1:28:5C:03:46:43",
        hour: 12, minute: 34, second: 56
    ) else { check(false, "v2 plaintext"); exit(1) }
    check(plain.count == 32, "v2 plaintext length 32")
    var xorCheck: UInt8 = 0
    for i in 0..<31 { xorCheck ^= plain[i] }
    check(plain[31] == xorCheck, "v2 XOR checksum")

    guard let cipher = YadeaBLEHandshake.aes128CbcNoPaddingResetPerBlock(key: randKey, iv: randKey, plaintext: plain),
          let decrypted = decryptResetPerBlock(key: randKey, iv: randKey, ciphertext: cipher) else {
        check(false, "v2 AES round-trip"); exit(1)
    }
    check(decrypted == plain, "v2 AES reset-per-block decrypts to exact plaintext")

    // Verify block 2 does NOT chain block 1 ciphertext (two identical blocks must encrypt identically).
    let repeated = Data(repeating: 0x42, count: 32)
    guard let repCipher = YadeaBLEHandshake.aes128CbcNoPaddingResetPerBlock(key: randKey, iv: randKey, plaintext: repeated) else {
        check(false, "repeated block encrypt"); exit(1)
    }
    check(repCipher.prefix(16) == repCipher.suffix(16), "reset-per-block IV behavior verified")
}

// 5. Status query & activation frame framing
do {
    let query = YadeaVehicleBLEFrame.statusQuery(protocolVersion: 1)
    check(query.count == 37, "status query length 37")
    check(query.prefix(4) == Data([0x59, 0x44, 0x3E, 0x1E]), "status query header")
    check(query.suffix(2) == Data([0x4B, 0x4A]), "status query tail")
    let expectedSum = query[2..<34].reduce(UInt8(0), &+)
    check(query[34] == expectedSum, "status query SUM8")

    let act = YadeaVehicleBLEFrame.activation0x34(protocolVersion: 1)
    check(act?.count == 37, "activation 0x34 length 37")
    check(act?[11] == 0x0D, "activation 0x34 marker byte")
}

// 6. TtpInfo parser golden vectors + sentinel protection
func makeSampleTtpPacket(speedTenths: UInt16 = 325, socDouble: UInt8 = 135) -> Data {
    var d = Data(repeating: 0xFF, count: 0xB4)
    d[0] = 0x59; d[1] = 0x44; d[2] = 0x2A; d[3] = 0xAD
    d[9] = 0x01; d[10] = 0x01 // protocol v1
    d[0x08] = 0x01 // parking = unlocked
    d[0x1D] = 0x40 // wifiStatusNew (bit 5..6) = 2
    d[0x22] = 25   // max speed = 25
    d[0x25] = 0x00 // sideBrace = retracted (0)
    // busbar voltage = 72.1 V (721 = 0x02D1 LE)
    d[0x28] = 0xD1; d[0x29] = 0x02
    // busbar current = -3.5 A -> raw = 4965 = 0x1365 LE
    d[0x2A] = 0x65; d[0x2B] = 0x13
    d[0x32] = 0x00 // readyP = 0
    // remaining mileage = 42.3 km (423 = 0x01A7 LE)
    d[0x43] = 0xA7; d[0x44] = 0x01
    // ODO = 1234.5 km (12345 = 0x00003039 LE)
    d[0x45] = 0x39; d[0x46] = 0x30; d[0x47] = 0x00; d[0x48] = 0x00
    // speed = speedTenths LE
    d[0x4B] = UInt8(speedTenths & 0xFF); d[0x4C] = UInt8((speedTenths >> 8) & 0xFF)
    // gear = 2 (bits 2..4 -> 2 << 2 = 8)
    d[0x4D] = 0x08
    d[0x4E] = 0x01
    // battery voltage = 72.4 V (724 = 0x02D4 LE)
    d[0x50] = 0xD4; d[0x51] = 0x02
    // battery current = 12.5 A -> raw = 10125 = 0x278D LE
    d[0x52] = 0x8D; d[0x53] = 0x27
    // charging = 0 (bits 4..6 = 0)
    d[0x54] = 0x01
    // pBElectricitySoc = socDouble * 0.5, sBElectricitySoc = 80.0% (160)
    d[0x57] = socDouble
    d[0x58] = 160
    // faults: v2 = 0xF2, amount = 2, big-endian 0x1234 & 0x00A1
    d[0x59] = 0x02; d[0x5A] = 0xF2
    d[0x5B] = 0x12; d[0x5C] = 0x34
    d[0x5D] = 0x00; d[0x5E] = 0xA1
    d[0x8F] = 0x01 // cruise = 1
    // battery temp = 26.8 C -> raw = 1268 = 0x04F4 LE
    d[0x9B] = 0xF4; d[0x9C] = 0x04
    d[0xB2] = 0x4B; d[0xB3] = 0x4A
    return d
}

do {
    var invalid = Data(repeating: 0xFF, count: 0xB4)
    invalid[0] = 0x59; invalid[1] = 0x44; invalid[2] = 0x2A; invalid[9] = 1; invalid[10] = 1
    guard let emptySample = YadeaTtpParser.parse(invalid) else { check(false, "parse all-FF"); exit(1) }
    check(emptySample.speedKmh == nil && emptySample.batteryVoltageV == nil && emptySample.socPercent == nil && emptySample.batteryTempC == nil, "sentinel 0xFF stays nil")

    let pkt = makeSampleTtpPacket()
    guard let s = YadeaTtpParser.parse(pkt) else { check(false, "parse sample packet"); exit(1) }
    check(near(s.speedKmh, 32.5), "speed 32.5")
    check(near(s.socPercent, 67.5), "soc 67.5")
    check(near(s.secondarySOCPercent, 80.0), "secondary soc 80.0")
    check(near(s.batteryVoltageV, 72.4), "battery voltage 72.4")
    check(near(s.batteryCurrentA, 12.5), "battery current 12.5")
    check(near(s.powerW, 905.0, tol: 0.5), "power 905 W")
    check(near(s.busbarVoltageV, 72.1), "busbar voltage 72.1")
    check(near(s.busbarCurrentA, -3.5), "busbar current -3.5 regen")
    check(near(s.batteryTempC, 26.8), "battery temp 26.8")
    check(near(s.remainingMileageKm, 42.3), "remaining 42.3")
    check(near(s.odoKm, 1234.5), "odo 1234.5")
    check(s.speedGear == 2 && s.parkingStatus == 1 && s.wifiStatusNew == 2, "status bitfields")
    check(s.faultCodes == [0x1234, 0x00A1], "big-endian fault codes")
}

// 7. Chunk reassembler verification
do {
    let assembler = YadeaBLEFrameAssembler()
    let pkt = makeSampleTtpPacket()
    var assembled: [Data] = []
    var offset = 0
    while offset < pkt.count {
        let end = min(offset + 20, pkt.count)
        assembled.append(contentsOf: assembler.feed(Data(pkt[offset..<end]), now: 10.0))
        offset = end
    }
    check(assembled.count == 1 && assembled[0] == pkt, "20-byte MTU chunk reassembly")
}

// 8. Performance & memory footprint stress test (5,000 packets + CSV recording & streaming export)
do {
    let tempDir = FileManager.default.temporaryDirectory.appendingPathComponent("yadea-ble-stress-\(UUID().uuidString)", isDirectory: true)
    defer { try? FileManager.default.removeItem(at: tempDir) }

    let recorder = YadeaTelemetryRecorder(directory: tempDir)
    let assembler = YadeaBLEFrameAssembler()
    let mfg = Data([0xFF, 0xFF, 0xFF, 0xFF, 0xC1, 0x28, 0x5C, 0x03, 0x46, 0x43, 0xE0, 0x0B, 0x1B, 0x02])

    // Warmup including recorder & GCD queue initialization
    for i in 0..<50 {
        autoreleasepool {
            let p = makeSampleTtpPacket(speedTenths: UInt16(i % 450), socDouble: UInt8(100 + (i % 100)))
            if let s = YadeaTtpParser.parse(p, uptime: Double(i) * 0.25) {
                recorder.record(s)
            }
            _ = YadeaBLEMACExtractor.candidates(localName: "YD5C034643", manufacturerData: mfg)
        }
    }
    let drainWarmup = DispatchSemaphore(value: 0)
    recorder.clearAll { drainWarmup.signal() }
    // Note: clearAll calls DispatchQueue.main.async; let's flush via exportCSV on global queue instead.
    let flushSem = DispatchSemaphore(value: 0)
    recorder.exportCSV(completionQueue: .global()) { _ in flushSem.signal() }
    _ = flushSem.wait(timeout: .now() + 5)

    // Use a fresh recorder for clean 2-phase leak check (phase1 = 5000 pkts, phase2 = +10000 pkts)
    let cleanDir = tempDir.appendingPathComponent("clean", isDirectory: true)
    let cleanRecorder = YadeaTelemetryRecorder(directory: cleanDir)

    let t0 = ProcessInfo.processInfo.systemUptime
    var parsedCount = 0
    for i in 0..<5000 {
        autoreleasepool {
            let p = makeSampleTtpPacket(speedTenths: UInt16(i % 450), socDouble: UInt8(100 + (i % 100)))
            var off = 0
            while off < p.count {
                let end = min(off + 20, p.count)
                let frames = assembler.feed(Data(p[off..<end]), now: Double(i) * 0.25)
                for f in frames {
                    if let s = YadeaTtpParser.parse(f, uptime: Double(i) * 0.25) {
                        parsedCount += 1
                        if i < 200 || (i >= 2500 && i < 2700) {
                            if i == 2500 { cleanRecorder.startNewSession() }
                            cleanRecorder.record(s)
                        }
                    }
                }
                off = end
            }
            _ = YadeaBLEMACExtractor.candidates(localName: "YD5C034643", manufacturerData: mfg)
        }
    }
    let phase1Ms = (ProcessInfo.processInfo.systemUptime - t0) * 1000.0
    check(parsedCount == 5000, "all 5000 chunked packets parsed")

    let sem = DispatchSemaphore(value: 0)
    var exportedURL: URL?
    cleanRecorder.exportCSV(completionQueue: .global()) { url in
        exportedURL = url
        sem.signal()
    }
    check(sem.wait(timeout: .now() + 10) == .success, "CSV export finished")
    guard let exportedURL, let csv = try? String(contentsOf: exportedURL, encoding: .utf8) else {
        check(false, "CSV readable"); exit(1)
    }
    defer { try? FileManager.default.removeItem(at: exportedURL) }
    let lines = csv.split(whereSeparator: \.isNewline)
    check(lines.first == Substring(YadeaTelemetrySample.csvHeader), "CSV header matches")
    check(lines.count == 401, "combined CSV has 401 lines (got \(lines.count))")
    check(lines.filter { $0.hasPrefix("timestamp_iso,") }.count == 1, "merged CSV has single header")

    let afterPhase1Mem = physFootprintMB()

    // Phase 2: 10,000 more packets (90,000 BLE chunks) + 500 more CSV writes -> verify flat steady-state memory!
    for i in 5000..<15000 {
        autoreleasepool {
            let p = makeSampleTtpPacket(speedTenths: UInt16(i % 450), socDouble: UInt8(100 + (i % 100)))
            var off = 0
            while off < p.count {
                let end = min(off + 20, p.count)
                let frames = assembler.feed(Data(p[off..<end]), now: Double(i) * 0.25)
                for f in frames {
                    if let s = YadeaTtpParser.parse(f, uptime: Double(i) * 0.25) {
                        parsedCount += 1
                        if i % 20 == 0 {
                            cleanRecorder.record(s)
                        }
                    }
                }
                off = end
            }
            _ = YadeaBLEMACExtractor.candidates(localName: "YD5C034643", manufacturerData: mfg)
        }
    }
    let sem2 = DispatchSemaphore(value: 0)
    cleanRecorder.exportCSV(completionQueue: .global()) { url in
        if let url { try? FileManager.default.removeItem(at: url) }
        sem2.signal()
    }
    check(sem2.wait(timeout: .now() + 10) == .success, "phase 2 drain")

    let afterPhase2Mem = physFootprintMB()
    let steadyDelta = afterPhase2Mem - afterPhase1Mem
    let avgMs = phase1Ms / 5000.0
    print(String(format: "PASS: Yadea BLE protocol, TtpInfo, V2 AES, chunk reassembly, CSV export | 15000 pkts avg=%.3f ms/pkt, steady mem %.2f MB -> %.2f MB (delta=%.2f MB)",
                 avgMs, afterPhase1Mem, afterPhase2Mem, steadyDelta))
    check(steadyDelta < 1.0, "steady-state memory growth across +10,000 packets < 1.0 MB (actual \(steadyDelta) MB)")
    check(avgMs < 0.5, "avg parse time < 0.5 ms/pkt (actual \(avgMs) ms)")
}
    }
}
