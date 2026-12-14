// SPDX-License-Identifier: GPL-3.0-or-later
// Protocol framing, offline/V2 BLE handshake, and TtpInfo telemetry parsing
// adapted from YuRong (https://github.com/ghhccghk/YuRong) and
// yd-ebike-helper (https://github.com/CBDT-JWT/yd-ebike-helper).
import CommonCrypto
import Foundation

// MARK: - GATT UUIDs

enum YadeaVehicleBLEUUID {
    static let authService = "E7810B92-73AE-499D-8C15-FAA9AEF0C3F2"
    static let authRandKeyChar = "BEF8E7E0-9C21-4C9E-B632-BD58C1009F9F"
    static let authNotifyChar = "BEF8E7E1-9C21-4C9E-B632-BD58C1009F9F"

    static let statusServiceV1 = "E7810BD2-73AE-499D-8C15-FAA9AEF0C3F2"
    static let statusNotifyV1 = "BEF8E820-9C21-4C9E-B632-BD58C1009F9F"
    static let statusWriteV1 = "BEF8E821-9C21-4C9E-B632-BD58C1009F9F"

    static let statusServiceLegacy = "E7810B82-73AE-499D-8C15-FAA9AEF0C3F2"
    static let statusNotifyLegacy = "BEF8E7DB-9C21-4C9E-B632-BD58C1009F9F"
    static let statusWriteLegacy = "BEF8E7DA-9C21-4C9E-B632-BD58C1009F9F"

    static let mainService = "0000B360-D6D8-C7EC-BDF0-EAB1BFC6BCBC"
    static let mainChar = "0000B362-D6D8-C7EC-BDF0-EAB1BFC6BCBC"

    static let deviceInfoService = "0000180A-0000-1000-8000-00805F9B34FB"
    static let manufacturerChar = "00002A29-0000-1000-8000-00805F9B34FB"
    static let firmwareChar = "00002A26-0000-1000-8000-00805F9B34FB"
    static let hardwareChar = "00002A27-0000-1000-8000-00805F9B34FB"
    static let softwareChar = "00002A28-0000-1000-8000-00805F9B34FB"
}

// MARK: - MAC Normalization & Advertisement Extraction

enum YadeaMACCandidateConfidence: Int, Comparable {
    case low = 0
    case medium = 1
    case high = 2

    static func < (lhs: Self, rhs: Self) -> Bool { lhs.rawValue < rhs.rawValue }
}

struct YadeaMACCandidate: Equatable {
    let address: String
    let source: String
    let confidence: YadeaMACCandidateConfidence
}

enum YadeaBLEMACExtractor {
    static func normalizedMAC(_ value: String) -> String? {
        let hex = value.uppercased().filter(\.isHexDigit)
        guard hex.count == 12 else { return nil }
        var parts: [String] = []
        parts.reserveCapacity(6)
        var index = hex.startIndex
        for _ in 0..<6 {
            let next = hex.index(index, offsetBy: 2)
            parts.append(String(hex[index..<next]))
            index = next
        }
        return parts.joined(separator: ":")
    }

    static func parseHex(_ input: String) -> Data? {
        let compact = input
            .replacingOccurrences(of: "0x", with: "", options: .caseInsensitive)
            .filter { !$0.isWhitespace && $0 != ":" && $0 != "-" && $0 != "," }
        guard !compact.isEmpty, compact.count.isMultiple(of: 2) else { return nil }
        var result = Data(capacity: compact.count / 2)
        var index = compact.startIndex
        while index < compact.endIndex {
            let next = compact.index(index, offsetBy: 2)
            guard let byte = UInt8(compact[index..<next], radix: 16) else { return nil }
            result.append(byte)
            index = next
        }
        return result
    }

    static func hexString(_ data: Data, separator: String = "") -> String {
        data.map { String(format: "%02X", $0) }.joined(separator: separator)
    }

    static func candidates(localName: String?, manufacturerData: Data?, serviceData: [String: Data] = [:]) -> [YadeaMACCandidate] {
        var result: [YadeaMACCandidate] = []
        var seen = Set<String>()

        func appendBytes(_ bytes: [UInt8], source: String, confidence: YadeaMACCandidateConfidence, includeReversed: Bool) {
            guard bytes.count == 6 else { return }
            func add(_ raw: [UInt8], src: String, conf: YadeaMACCandidateConfidence) {
                guard !raw.allSatisfy({ $0 == 0x00 }), !raw.allSatisfy({ $0 == 0xFF }) else { return }
                let addr = raw.map { String(format: "%02X", $0) }.joined(separator: ":")
                guard seen.insert(addr).inserted else { return }
                result.append(YadeaMACCandidate(address: addr, source: src, confidence: conf))
            }
            add(bytes, src: source, conf: confidence)
            if includeReversed {
                add(Array(bytes.reversed()), src: "\(source)（逆序）", conf: .low)
            }
        }

        if let localName, let manufacturerData, let suffix = ydNameSuffixBytes(localName) {
            let bytes = [UInt8](manufacturerData)
            if bytes.count >= 6 {
                for index in 2...(bytes.count - 4) {
                    if Array(bytes[index..<(index + 4)]) == suffix {
                        appendBytes(Array(bytes[(index - 2)..<(index + 4)]),
                                    source: "YD 名称后缀匹配厂商广播",
                                    confidence: .high,
                                    includeReversed: true)
                    }
                }
            }
        }

        if let localName, let embedded = addressEmbeddedInName(localName) {
            appendBytes(embedded, source: "设备名", confidence: .high, includeReversed: false)
        }

        if let manufacturerData {
            let bytes = [UInt8](manufacturerData)
            if bytes.count == 6 {
                appendBytes(bytes, source: "厂商数据前 6 字节", confidence: .medium, includeReversed: true)
            } else if bytes.count >= 8 {
                appendBytes(Array(bytes[2..<8]), source: "厂商数据（跳过 2B 厂商 ID）", confidence: .medium, includeReversed: true)
                if bytes.count > 8 {
                    appendBytes(Array(bytes.suffix(6)), source: "厂商数据末 6 字节", confidence: .low, includeReversed: true)
                }
            }
        }

        for (uuid, data) in serviceData.sorted(by: { $0.key < $1.key }) {
            let bytes = [UInt8](data)
            guard bytes.count >= 6 else { continue }
            appendBytes(Array(bytes.prefix(6)), source: "Service \(uuid) 前 6 字节", confidence: .low, includeReversed: true)
            if bytes.count > 6 {
                appendBytes(Array(bytes.suffix(6)), source: "Service \(uuid) 末 6 字节", confidence: .low, includeReversed: true)
            }
        }

        return result.sorted {
            if $0.confidence != $1.confidence { return $0.confidence > $1.confidence }
            return $0.address < $1.address
        }
    }

    private static func ydNameSuffixBytes(_ name: String) -> [UInt8]? {
        let upper = name.uppercased().trimmingCharacters(in: .whitespacesAndNewlines)
        guard upper.hasPrefix("YD"), upper.count == 10 else { return nil }
        let suffix = String(upper.dropFirst(2))
        guard suffix.count == 8, suffix.allSatisfy(\.isHexDigit), let data = parseHex(suffix) else { return nil }
        return [UInt8](data)
    }

    private static let macInNameRegex: NSRegularExpression? = try? NSRegularExpression(
        pattern: #"(?i)(?:[0-9A-F]{2}[:-]){5}[0-9A-F]{2}|[0-9A-F]{12}$"#
    )

    private static func addressEmbeddedInName(_ name: String) -> [UInt8]? {
        guard let regex = macInNameRegex,
              let match = regex.firstMatch(in: name, range: NSRange(name.startIndex..., in: name)),
              let range = Range(match.range, in: name),
              let data = parseHex(String(name[range])),
              data.count == 6 else { return nil }
        return [UInt8](data)
    }
}

// MARK: - RandKey Capability & Handshake

struct YadeaBLEAuthProfile: Equatable {
    let tokenAuth: Bool
    let requiresFlashKey: Bool
    let authVersion2: Bool
    let authVersion: Int
    let rawFlags: UInt8
    let randKeyLength: Int

    var supportsV2TokenHandshake: Bool {
        tokenAuth && authVersion2 && !requiresFlashKey
    }

    var summaryText: String {
        if randKeyLength < 14 {
            return "短 RandKey（\(randKeyLength)B）· 离线兼容模式"
        }
        if !authVersion2 {
            return "V1 离线鉴权（无需云端 Token，flags=0x\(String(format: "%02X", rawFlags))）"
        }
        if supportsV2TokenHandshake {
            return "V2 云端 Token 鉴权（需 dkInfo，flags=0x\(String(format: "%02X", rawFlags))）"
        }
        return "需刷写 SecretKey（flags=0x\(String(format: "%02X", rawFlags))）"
    }

    static func parse(randomKey: Data) -> YadeaBLEAuthProfile {
        let bytes = [UInt8](randomKey)
        guard bytes.count >= 14 else {
            return YadeaBLEAuthProfile(
                tokenAuth: false,
                requiresFlashKey: false,
                authVersion2: false,
                authVersion: -1,
                rawFlags: 0,
                randKeyLength: bytes.count
            )
        }
        let flags = bytes[13]
        return YadeaBLEAuthProfile(
            tokenAuth: (flags & 0x08) != 0,
            requiresFlashKey: (flags & 0x40) == 0,
            authVersion2: ((flags >> 4) & 0x03) == 0x01,
            authVersion: Int((flags >> 2) & 0x0F),
            rawFlags: flags,
            randKeyLength: bytes.count
        )
    }
}

struct YadeaBLEAuthResponse: Equatable {
    let result: Int
    let remainingUses: Int
    var success: Bool { result == 0 }

    static func parse(_ data: Data) -> YadeaBLEAuthResponse? {
        let bytes = [UInt8](data)
        guard bytes.count >= 5 else { return nil }
        return YadeaBLEAuthResponse(result: Int(bytes[4]), remainingUses: Int(bytes[2]))
    }
}

enum YadeaBLEHandshake {
    static let defaultProtocolPrefix = "01000101"

    static func resolveLegacyProtocolVersion(randomKey: Data) -> Int {
        let bytes = [UInt8](randomKey)
        guard bytes.count > 10 else { return 0xF1 }
        let b9 = bytes[9]
        let b10 = bytes[10]
        if b9 == 0xFF || b10 == 0xFF { return 0xF1 }
        if b9 == 0x41 && b10 == 0x05 { return 0xF1 }
        return 1
    }

    /// Offline legacy challenge-response authentication packet (proven on iOS by yd-ebike-helper).
    /// Produces 14 bytes for protocol v1 (`combined(3B) + key1(3B) + key2(3B) + 41 05 01 10 55`)
    /// or 9 bytes for older protocol (`0xF1`).
    static func buildLegacyAuthPacket(
        challenge: Data,
        macAddress: String,
        hour: Int,
        minute: Int,
        second: Int,
        protocolVersion: Int = 1,
        mode: UInt8 = 0x10
    ) -> Data? {
        guard challenge.count >= 3,
              let normalized = YadeaBLEMACExtractor.normalizedMAC(macAddress) else { return nil }
        let compact = normalized.replacingOccurrences(of: ":", with: "")
        guard let firstHalf = Int(compact.prefix(6), radix: 16),
              let secondHalf = Int(compact.suffix(6), radix: 16) else { return nil }

        let challengeBytes = [UInt8](challenge)
        let challengeValue = (Int(challengeBytes[0]) << 16) | (Int(challengeBytes[1]) << 8) | Int(challengeBytes[2])
        let timeValue = ((hour & 0xFF) << 16) | ((minute & 0xFF) << 8) | (second & 0xFF)
        let combined = challengeValue | timeValue
        let firstKey = combined ^ firstHalf
        let secondKey = combined ^ secondHalf

        var out = Data(capacity: protocolVersion == 1 ? 14 : 9)
        out.append(contentsOf: bytes24(combined))
        out.append(contentsOf: bytes24(firstKey))
        out.append(contentsOf: bytes24(secondKey))
        if protocolVersion == 1 {
            out.append(contentsOf: [0x41, 0x05, 0x01, mode, 0x45 ^ mode])
        }
        return out
    }

    static func buildLegacyAuthPacket(
        challenge: Data,
        macAddress: String,
        date: Date = Date(),
        calendar: Calendar = .current,
        protocolVersion: Int = 1
    ) -> Data? {
        let comps = calendar.dateComponents([.hour, .minute, .second], from: date)
        return buildLegacyAuthPacket(
            challenge: challenge,
            macAddress: macAddress,
            hour: comps.hour ?? 0,
            minute: comps.minute ?? 0,
            second: comps.second ?? 0,
            protocolVersion: protocolVersion
        )
    }

    /// V2 Token handshake plaintext (32 bytes, byte[31] = XOR fold of bytes[0..<31])
    /// encrypted with AES-128-CBC/NoPadding reset per 16-byte block using `randomKey` as both key & IV.
    static func buildV2TokenPlaintext(
        dkInfoHex: String,
        randomKey: Data,
        macAddress: String,
        hour: Int,
        minute: Int,
        second: Int,
        protocolVersion: Int = 1,
        networkAvailable: Bool = true,
        mode: UInt8 = 0x10
    ) -> Data? {
        guard randomKey.count >= 16,
              let tokenData = YadeaBLEMACExtractor.parseHex(dkInfoHex),
              let normalized = YadeaBLEMACExtractor.normalizedMAC(macAddress) else { return nil }
        let compact = normalized.replacingOccurrences(of: ":", with: "")
        guard Int(compact.prefix(6), radix: 16) != nil,
              let secondHalf = Int(compact.suffix(6), radix: 16) else { return nil }

        let rkBytes = [UInt8](randomKey)
        let challengeValue = (Int(rkBytes[0]) << 16) | (Int(rkBytes[1]) << 8) | Int(rkBytes[2])
        let timeValue = ((min(max(hour, 0), 23)) << 16) | ((min(max(minute, 0), 59)) << 8) | min(max(second, 0), 59)
        let common = challengeValue | timeValue
        let secondKey = secondHalf ^ common

        let tailByte: UInt8 = networkAvailable ? 0xFE : 0xFF
        let modeMask: UInt8 = [0x10, 0x20, 0x30, 0x40].contains(mode) ? mode : 0x00
        let b0: UInt8 = 0xF1 & modeMask

        var raw = Data(capacity: 32)
        raw.append(tokenData)
        raw.append(contentsOf: [0x59, 0x44, 0xFF, 0xFF, 0xFF, 0xFF])
        raw.append(tailByte)
        raw.append(b0)
        raw.append(contentsOf: bytes24(secondKey))
        raw.append(contentsOf: [0xFF, 0xFF, 0xFF, 0xFF])

        var frame = Data(repeating: 0, count: 32)
        let copyCount = min(raw.count, 32)
        frame.replaceSubrange(0..<copyCount, with: raw.prefix(copyCount))
        var xorAcc: UInt8 = 0
        for i in 0..<31 { xorAcc ^= frame[i] }
        frame[31] = xorAcc
        return frame
    }

    static func buildV2TokenEncryptedPacket(
        dkInfoHex: String,
        randomKey: Data,
        macAddress: String,
        date: Date = Date(),
        calendar: Calendar = .current,
        protocolVersion: Int = 1
    ) -> Data? {
        let comps = calendar.dateComponents([.hour, .minute, .second], from: date)
        guard let plain = buildV2TokenPlaintext(
            dkInfoHex: dkInfoHex,
            randomKey: randomKey,
            macAddress: macAddress,
            hour: comps.hour ?? 0,
            minute: comps.minute ?? 0,
            second: comps.second ?? 0,
            protocolVersion: protocolVersion
        ) else { return nil }
        return aes128CbcNoPaddingResetPerBlock(key: randomKey.prefix(16), iv: randomKey.prefix(16), plaintext: plain)
    }

    /// Matches Yadea `BleAesCipher.encrypt`: AES-128/CBC/NoPadding where every 16-byte block resets IV.
    static func aes128CbcNoPaddingResetPerBlock(key: Data, iv: Data, plaintext: Data) -> Data? {
        guard key.count == kCCKeySizeAES128,
              iv.count == kCCBlockSizeAES128,
              !plaintext.isEmpty,
              plaintext.count.isMultiple(of: kCCBlockSizeAES128) else { return nil }
        var output = Data(capacity: plaintext.count)
        let keyBytes = [UInt8](key)
        let ivBytes = [UInt8](iv)
        let plainBytes = [UInt8](plaintext)
        var offset = 0
        while offset < plainBytes.count {
            let block = Array(plainBytes[offset..<(offset + kCCBlockSizeAES128)])
            var encrypted = [UInt8](repeating: 0, count: kCCBlockSizeAES128)
            var outLen: size_t = 0
            let status = CCCrypt(
                CCOperation(kCCEncrypt),
                CCAlgorithm(kCCAlgorithmAES),
                CCOptions(0), // CBC + NoPadding
                keyBytes, kCCKeySizeAES128,
                ivBytes,
                block, kCCBlockSizeAES128,
                &encrypted, encrypted.count,
                &outLen
            )
            guard status == kCCSuccess, outLen == kCCBlockSizeAES128 else { return nil }
            output.append(contentsOf: encrypted)
            offset += kCCBlockSizeAES128
        }
        return output
    }

    private static func bytes24(_ value: Int) -> [UInt8] {
        [
            UInt8((value >> 16) & 0xFF),
            UInt8((value >> 8) & 0xFF),
            UInt8(value & 0xFF)
        ]
    }
}

// MARK: - Vehicle BLE Control / Status Query Framing (5944 3E ... 4B4A)

enum YadeaVehicleBLEFrame {
    static func build(orderID: UInt8 = 0x3E, payload: Data) -> Data {
        var frame = Data(capacity: 7 + payload.count)
        frame.append(contentsOf: [0x59, 0x44, orderID, UInt8(truncatingIfNeeded: payload.count)])
        frame.append(payload)
        var sum: UInt8 = 0
        for byte in frame.dropFirst(2) { sum &+= byte }
        frame.append(sum)
        frame.append(contentsOf: [0x4B, 0x4A])
        return frame
    }

    static func statusQuery(protocolVersion: Int = 1, bondTypeHex: String = "C8") -> Data {
        guard protocolVersion == 1 else { return Data([0xFF]) }
        let bond = YadeaBLEMACExtractor.parseHex(bondTypeHex).flatMap { $0.count == 1 ? $0[0] : nil } ?? 0xC8
        var payload = Data([0x01, 0x00, 0x01, 0x01, bond])
        payload.append(Data(repeating: 0xFF, count: 25))
        return build(orderID: 0x3E, payload: payload)
    }

    static func activation0x34(protocolVersion: Int = 1, bondTypeHex: String = "C8") -> Data? {
        guard protocolVersion == 1 else { return nil }
        let bond = YadeaBLEMACExtractor.parseHex(bondTypeHex).flatMap { $0.count == 1 ? $0[0] : nil } ?? 0xC8
        var payload = Data([0x01, 0x00, 0x01, 0x01, bond, 0xFF, 0xFF, 0x0D])
        payload.append(Data(repeating: 0xFF, count: 22))
        return build(orderID: 0x3E, payload: payload)
    }
}

// MARK: - TtpInfo Telemetry Parser

struct YadeaTelemetrySample: Equatable {
    let timestamp: Date
    let uptime: TimeInterval
    let packetType: String
    let protocolVersion: Int

    let speedKmh: Double?
    let socPercent: Double?
    let primarySOCPercent: Double?
    let secondarySOCPercent: Double?
    let totalSOCRaw: Int?

    let batteryVoltageV: Double?
    let batteryCurrentA: Double?
    let busbarVoltageV: Double?
    let busbarCurrentA: Double?
    let powerW: Double?
    let batteryTempC: Double?

    let remainingMileageKm: Double?
    let odoKm: Double?
    let tripKm: Double?

    let speedGear: Int?
    let parkingStatus: Int?
    let readyP: Int?
    let onOffStatus: Int?
    let sideBraceStatus: Int?
    let chargingStatus: Int?
    let fullChargeRemainingMin: Int?
    let maxSpeedCurrentKmh: Int?
    let cruiseControl: Int?
    let wifiStatusNew: Int?

    let faultCodes: [Int]
    let rawHex: String

    var effectiveVoltageV: Double? { batteryVoltageV ?? busbarVoltageV }
    var effectiveCurrentA: Double? { batteryCurrentA ?? busbarCurrentA }

    var gearLabel: String {
        if readyP == 1 { return "P" }
        guard let speedGear else { return "--" }
        return "\(speedGear) 档"
    }

    var parkingLabel: String {
        switch parkingStatus {
        case 0: return "已锁车"
        case 1: return "已解锁"
        default: return "--"
        }
    }

    var chargingLabel: String {
        switch chargingStatus {
        case 0: return "未充电"
        case 1: return "充电中"
        case 2: return "已充满"
        case let v?: return "状态 \(v)"
        case nil: return "--"
        }
    }

    var faultSummary: String {
        guard !faultCodes.isEmpty else { return "无故障" }
        return faultCodes.map { String(format: "0x%04X", $0) }.joined(separator: ", ")
    }

    var compactSummary: String {
        var parts: [String] = []
        if let soc = socPercent { parts.append(String(format: "电量 %.1f%%", soc)) }
        if let v = effectiveVoltageV { parts.append(String(format: "%.1fV", v)) }
        if let speed = speedKmh { parts.append(String(format: "%.1f km/h", speed)) }
        if let rem = remainingMileageKm { parts.append(String(format: "续航 %.1f km", rem)) }
        return parts.isEmpty ? "已收到报文（\(packetType)）" : parts.joined(separator: " · ")
    }

    static let csvHeader = [
        "timestamp_iso", "uptime_s", "packet_type", "protocol_ver",
        "speed_kmh", "soc_pct", "primary_soc_pct", "secondary_soc_pct", "total_soc_raw",
        "battery_voltage_v", "battery_current_a", "busbar_voltage_v", "busbar_current_a", "power_w",
        "battery_temp_c", "remaining_km", "odo_km", "trip_km",
        "gear", "parking", "ready_p", "on_off", "side_brace",
        "charging", "full_charge_min", "max_speed_kmh", "cruise", "wifi_status",
        "fault_count", "fault_codes", "raw_hex"
    ].joined(separator: ",")

    func csvRow(isoFormatter: ISO8601DateFormatter) -> String {
        func fmt(_ v: Double?, decimals: Int = 2) -> String {
            guard let v else { return "" }
            return String(format: "%.\(decimals)f", v)
        }
        func fmtInt(_ v: Int?) -> String { v.map(String.init) ?? "" }
        let faults = faultCodes.map { String(format: "0x%04X", $0) }.joined(separator: ";")
        return [
            isoFormatter.string(from: timestamp),
            String(format: "%.3f", uptime),
            packetType,
            String(protocolVersion),
            fmt(speedKmh, decimals: 1),
            fmt(socPercent, decimals: 1),
            fmt(primarySOCPercent, decimals: 1),
            fmt(secondarySOCPercent, decimals: 1),
            fmtInt(totalSOCRaw),
            fmt(batteryVoltageV, decimals: 1),
            fmt(batteryCurrentA, decimals: 1),
            fmt(busbarVoltageV, decimals: 1),
            fmt(busbarCurrentA, decimals: 1),
            fmt(powerW, decimals: 1),
            fmt(batteryTempC, decimals: 1),
            fmt(remainingMileageKm, decimals: 1),
            fmt(odoKm, decimals: 1),
            fmt(tripKm, decimals: 1),
            fmtInt(speedGear),
            fmtInt(parkingStatus),
            fmtInt(readyP),
            fmtInt(onOffStatus),
            fmtInt(sideBraceStatus),
            fmtInt(chargingStatus),
            fmtInt(fullChargeRemainingMin),
            fmtInt(maxSpeedCurrentKmh),
            fmtInt(cruiseControl),
            fmtInt(wifiStatusNew),
            String(faultCodes.count),
            faults,
            rawHex
        ].joined(separator: ",")
    }
}

enum YadeaTtpParser {
    static func protocolVersion(of data: Data) -> Int {
        let b = [UInt8](data)
        guard b.count > 10 else { return 0xF1 }
        if b.count == 14 && b[9] == 0x41 && b[10] == 0x05 { return 0xF1 }
        return (b[9] < 0xFF && b[10] < 0xFF) ? 1 : 0xF1
    }

    static func parse(_ data: Data, timestamp: Date = Date(), uptime: TimeInterval = ProcessInfo.processInfo.systemUptime) -> YadeaTelemetrySample? {
        let b = [UInt8](data)
        guard b.count > 2 else { return nil }
        let cmd = b[2]
        let proto = protocolVersion(of: data)
        let hex = YadeaBLEMACExtractor.hexString(data)

        if cmd == 0x2A || cmd == 0x7A {
            return parseFullTtp(b, packetType: String(format: "0x%02X", cmd), protocolVersion: proto, timestamp: timestamp, uptime: uptime, rawHex: hex)
        }
        if proto != 1, b.count >= 4, b[0] == 0x04, b[1] == 0x01 {
            return YadeaTelemetrySample(
                timestamp: timestamp, uptime: uptime, packetType: "legacy_0401", protocolVersion: proto,
                speedKmh: Double(b[2]), socPercent: nil, primarySOCPercent: nil, secondarySOCPercent: nil, totalSOCRaw: nil,
                batteryVoltageV: Double(b[3]), batteryCurrentA: nil, busbarVoltageV: nil, busbarCurrentA: nil, powerW: nil,
                batteryTempC: nil, remainingMileageKm: nil, odoKm: nil, tripKm: nil,
                speedGear: nil, parkingStatus: nil, readyP: nil, onOffStatus: nil, sideBraceStatus: nil,
                chargingStatus: nil, fullChargeRemainingMin: nil, maxSpeedCurrentKmh: nil, cruiseControl: nil, wifiStatusNew: nil,
                faultCodes: [], rawHex: hex
            )
        }
        return nil
    }

    private static func parseFullTtp(
        _ d: [UInt8],
        packetType: String,
        protocolVersion: Int,
        timestamp: Date,
        uptime: TimeInterval,
        rawHex: String
    ) -> YadeaTelemetrySample {
        func m(_ off: Int) -> Int? {
            guard off >= 0, off < d.count else { return nil }
            let v = Int(d[off])
            return v == 0xFF ? nil : v
        }
        func bits(_ off: Int, _ shift: Int, _ mask: Int) -> Int? {
            guard off >= 0, off < d.count, (0...7).contains(shift) else { return nil }
            let v = (Int(d[off]) >> shift) & mask
            return v == mask ? nil : v
        }
        func G(_ off: Int, _ shift: Int) -> Int? { bits(off, shift, 0x03) }
        func C(_ off: Int, _ shift: Int) -> Int? { bits(off, shift, 0x07) }
        func c(_ off: Int, _ shift: Int) -> Int? { bits(off, shift, 0x1F) }
        func H(_ o0: Int, _ o1: Int) -> Int? {
            guard min(o0, o1) >= 0, max(o0, o1) < d.count else { return nil }
            let v = Int(d[o0]) | (Int(d[o1]) << 8)
            return v == 0xFFFF ? nil : v
        }
        func e(_ o0: Int, _ o1: Int, _ o2: Int, _ o3: Int) -> UInt32? {
            guard min(o0, o1, o2, o3) >= 0, max(o0, o1, o2, o3) < d.count else { return nil }
            let v = UInt32(d[o0]) | (UInt32(d[o1]) << 8) | (UInt32(d[o2]) << 16) | (UInt32(d[o3]) << 24)
            return v == 0xFFFF_FFFF ? nil : v
        }
        func J(_ o0: Int, _ o1: Int) -> Int? {
            guard min(o0, o1) >= 0, max(o0, o1) < d.count else { return nil }
            return (Int(d[o0]) << 8) | Int(d[o1])
        }
        func tenths(_ raw: Int?) -> Double? { raw.map { Double($0) * 0.1 } }
        func soc(_ off: Int) -> Double? {
            guard let raw = m(off), raw <= 200 else { return nil }
            return Double(raw) * 0.5
        }

        let primarySOC = soc(0x57)
        let secondarySOC = soc(0x58)
        let totalSOCRaw = m(0x49).flatMap { $0 <= 100 ? $0 : nil }
        let bestSOC: Double? = primarySOC ?? secondarySOC ?? totalSOCRaw.map(Double.init)

        let batteryV = tenths(H(0x50, 0x51))
        let batteryA = H(0x52, 0x53).map { Double($0) * 0.1 - 1000.0 }
        let busbarV = tenths(H(0x28, 0x29))
        let busbarA = H(0x2A, 0x2B).map { Double($0) * 0.1 - 500.0 }
        let effV = batteryV ?? busbarV
        let effA = batteryA ?? busbarA
        let powerW: Double? = (effV != nil && effA != nil) ? (effV! * effA!) : nil
        let batteryTemp = H(0x9B, 0x9C).map { Double($0) * 0.1 - 100.0 }

        let remainingKm = tenths(H(0x43, 0x44))
        let odoKm = e(0x45, 0x46, 0x47, 0x48).map { Double($0) * 0.1 }
        let tripKm = tenths(H(0x49, 0x4A))
        let speedKmh = tenths(H(0x4B, 0x4C))

        var faults: [Int] = []
        if m(0x5A) == 0xF2, let amount = c(0x59, 0), amount > 0 {
            for idx in 0..<8 {
                let offset = 0x5B + idx * 2
                if let code = J(offset, offset + 1), code != 0, code != 0xFFFF {
                    faults.append(code)
                }
            }
        }

        return YadeaTelemetrySample(
            timestamp: timestamp,
            uptime: uptime,
            packetType: packetType,
            protocolVersion: protocolVersion,
            speedKmh: speedKmh,
            socPercent: bestSOC,
            primarySOCPercent: primarySOC,
            secondarySOCPercent: secondarySOC,
            totalSOCRaw: totalSOCRaw,
            batteryVoltageV: batteryV,
            batteryCurrentA: batteryA,
            busbarVoltageV: busbarV,
            busbarCurrentA: busbarA,
            powerW: powerW,
            batteryTempC: batteryTemp,
            remainingMileageKm: remainingKm,
            odoKm: odoKm,
            tripKm: tripKm,
            speedGear: C(0x4D, 2),
            parkingStatus: C(0x08, 0),
            readyP: G(0x32, 6),
            onOffStatus: c(0x4E, 0),
            sideBraceStatus: G(0x25, 0),
            chargingStatus: C(0x54, 4),
            fullChargeRemainingMin: H(0x55, 0x56),
            maxSpeedCurrentKmh: m(0x22),
            cruiseControl: G(0x8F, 0),
            wifiStatusNew: G(0x1D, 5),
            faultCodes: faults,
            rawHex: rawHex
        )
    }
}

/// Reassembles Yadea BLE status notifications (`59 44 ... 4B 4A`) that may arrive split across MTU chunks.
final class YadeaBLEFrameAssembler {
    private var buffer: [UInt8] = []
    private var startedAt: TimeInterval = 0
    private let maxBytes = 512
    private let timeout: TimeInterval = 1.0

    func reset() {
        buffer.removeAll(keepingCapacity: false)
        startedAt = 0
    }

    func feed(_ chunk: Data, now: TimeInterval = ProcessInfo.processInfo.systemUptime) -> [Data] {
        guard !chunk.isEmpty else { return [] }
        let bytes = [UInt8](chunk)
        // Fast path: complete single-notification frame.
        if buffer.isEmpty {
            if isCompleteYDFrame(bytes) {
                return [Data(bytes)]
            }
            // Legacy 0x04 notifications do not use 5944...4B4A framing.
            if bytes.count >= 4, bytes[0] == 0x04, (bytes[1] == 0x01 || bytes[1] == 0x02) {
                return [Data(bytes)]
            }
        } else if now - startedAt > timeout {
            buffer.removeAll(keepingCapacity: true)
        }

        if buffer.isEmpty {
            startedAt = now
        }
        buffer.append(contentsOf: bytes)
        if buffer.count > maxBytes {
            buffer.removeFirst(buffer.count - maxBytes)
        }

        var frames: [Data] = []
        while buffer.count >= 6 {
            guard let head = findHeader(in: buffer) else {
                // Keep last byte in case it's 0x59.
                if buffer.last == 0x59 {
                    buffer = [0x59]
                } else {
                    buffer.removeAll(keepingCapacity: true)
                }
                break
            }
            if head > 0 {
                buffer.removeFirst(head)
            }
            guard buffer.count >= 6 else { break }
            // Check declared length first (`59 44 <cmd> <len> <payload:len> <sum> 4B 4A`).
            let declaredLen = Int(buffer[3])
            let expectedTotal = 7 + declaredLen
            if expectedTotal >= 7, expectedTotal <= maxBytes, buffer.count >= expectedTotal,
               buffer[expectedTotal - 2] == 0x4B, buffer[expectedTotal - 1] == 0x4A {
                frames.append(Data(buffer[0..<expectedTotal]))
                buffer.removeFirst(expectedTotal)
                startedAt = now
                continue
            }
            // Fallback: scan for 4B 4A tail when vehicle uses non-standard length byte.
            if let tailEnd = findTailEnd(in: buffer, from: 4) {
                frames.append(Data(buffer[0..<tailEnd]))
                buffer.removeFirst(tailEnd)
                startedAt = now
                continue
            }
            break
        }
        return frames
    }

    private func isCompleteYDFrame(_ data: [UInt8]) -> Bool {
        guard data.count >= 7, data[0] == 0x59, data[1] == 0x44,
              data[data.count - 2] == 0x4B, data[data.count - 1] == 0x4A else { return false }
        return true
    }

    private func findHeader(in data: [UInt8]) -> Int? {
        guard data.count >= 2 else { return nil }
        for i in 0..<(data.count - 1) {
            if data[i] == 0x59 && data[i + 1] == 0x44 { return i }
        }
        return nil
    }

    private func findTailEnd(in data: [UInt8], from start: Int) -> Int? {
        guard data.count >= start + 2 else { return nil }
        for i in start..<(data.count - 1) {
            if data[i] == 0x4B && data[i + 1] == 0x4A { return i + 2 }
        }
        return nil
    }
}
