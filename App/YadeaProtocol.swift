// SPDX-License-Identifier: GPL-3.0-or-later
// Adapted from HyperCar YadeaWire.kt & YadeaAp.kt (https://github.com/fw867/hypercar and
// https://github.com/ghhccghk/hypercar, GPL-3.0).
import Foundation

struct YadeaDisplay: Equatable {
    let width: Int
    let height: Int
    let fps: Int
    let negotiated: Bool
    let imageFormat: UInt8?
    let capabilities: UInt8?

    static let fallback = YadeaDisplay(width: 800, height: 480, fps: 10, negotiated: false,
                                       imageFormat: nil, capabilities: nil)
}

struct YadeaAPProfile: Equatable {
    let ssid: String
    let password: String
    let wifiMAC: String
}

/// Wire framing and AP credential helpers for Yadea 5/6/7-inch TFT dashboards.
/// Control channel uses TCP 8888; fragmented JPEG frames are sent over UDP 8889.
enum YadeaProtocol {
    static let defaultAddress = "192.168.7.1"
    static let controlPort: UInt16 = 8888
    static let videoPort: UInt16 = 8889

    static let startResponse: UInt8 = 0x20
    static let endResponse: UInt8 = 0x23
    static let negativeResponse: UInt8 = 0xF1

    static let chunkBytes = 1434
    static let imageHardLimit = 81_920

    private static let imageHeaderBytes = 20
    private static let frameHeaderBytes = 12
    private static let frameOverheadBytes = 15
    private static let lengthOverheadBytes = 8
    private static let maxFrameBytes = 1_048_576 + 7

    private static let magicY: UInt8 = 0x59
    private static let magicD: UInt8 = 0x44
    private static let requestMarker: UInt8 = 0x3C
    private static let responseMarker: UInt8 = 0x4C
    private static let tailK: UInt8 = 0x4B
    private static let tailJ: UInt8 = 0x4A

    static func startup(now: Date = Date(), calendar: Calendar = .current) -> Data {
        var combined = heartbeat(now: now, calendar: calendar)
        combined.append(start())
        return combined
    }

    static func startup(year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int) -> Data {
        var combined = heartbeat(year: year, month: month, day: day, hour: hour, minute: minute, second: second)
        combined.append(start())
        return combined
    }

    static func start() -> Data {
        var payload = Data(capacity: 8)
        payload.putBE16(UInt16(chunkBytes))
        payload.append(0xF0)
        payload.append(0xFF)
        payload.putBE32(UInt32(chunkBytes))
        return encode(command: 0x10, payload: payload)
    }

    static func heartbeat(now: Date = Date(), calendar: Calendar = .current) -> Data {
        let components = calendar.dateComponents([.year, .month, .day, .hour, .minute, .second], from: now)
        return heartbeat(
            year: components.year ?? 2026,
            month: components.month ?? 1,
            day: components.day ?? 1,
            hour: components.hour ?? 0,
            minute: components.minute ?? 0,
            second: components.second ?? 0
        )
    }

    static func heartbeat(year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int) -> Data {
        var payload = Data(capacity: 8)
        payload.append(UInt8(truncatingIfNeeded: year % 100))
        payload.append(UInt8(truncatingIfNeeded: month))
        payload.append(UInt8(truncatingIfNeeded: day))
        payload.append(UInt8(truncatingIfNeeded: hour))
        payload.append(UInt8(truncatingIfNeeded: minute))
        payload.append(UInt8(truncatingIfNeeded: second))
        payload.append(0xFF)
        payload.append(0xFF)
        return encode(command: 0x1F, payload: payload)
    }

    static func end() -> Data {
        var payload = Data(capacity: 8)
        payload.append(0x02)
        payload.append(contentsOf: repeatElement(UInt8(0xFF), count: 7))
        return encode(command: 0x13, payload: payload)
    }

    static func display(from payload: Data) -> YadeaDisplay? {
        guard payload.count >= 8 else { return nil }
        let rawWidth = Int(payload.be16(0))
        let rawHeight = Int(payload.be16(2))
        let imageFormat = payload.byte(4)
        let capabilities = payload.byte(6)
        let rawFPS = Int(payload.byte(7))
        let widthValid = (320...4096).contains(rawWidth)
        let heightValid = (160...2160).contains(rawHeight)
        let fpsValid = (1...30).contains(rawFPS)
        return YadeaDisplay(
            width: widthValid ? rawWidth : YadeaDisplay.fallback.width,
            height: heightValid ? rawHeight : YadeaDisplay.fallback.height,
            fps: fpsValid ? rawFPS : YadeaDisplay.fallback.fps,
            negotiated: widthValid && heightValid && fpsValid,
            imageFormat: imageFormat,
            capabilities: capabilities
        )
    }

    static func forEachImageDatagram(jpeg: Data, sequence: UInt32, capturedAtMs: Int64,
                                     _ send: (Data) throws -> Void) rethrows {
        let crc = imageCRC(jpeg)
        let totalCount = jpeg.count
        var offset = 0
        while offset < totalCount {
            let count = min(chunkBytes, totalCount - offset)
            var payload = Data(capacity: imageHeaderBytes + count)
            payload.append(UInt8(crc & 0xFF))
            payload.append(UInt8((crc >> 8) & 0xFF))
            payload.putBE16(UInt16(count))
            payload.putBE32(sequence)
            payload.putBE32(UInt32(totalCount))
            payload.putBE32(UInt32(offset))
            payload.putBE32(UInt32(truncatingIfNeeded: capturedAtMs))
            let startIndex = jpeg.index(jpeg.startIndex, offsetBy: offset)
            let endIndex = jpeg.index(startIndex, offsetBy: count)
            payload.append(jpeg[startIndex..<endIndex])
            try send(encode(command: 0x12, payload: payload))
            offset += count
        }
    }

    /// Precomputed 256-entry Modbus CRC-16 table (poly 0xA001).
    private static let crc16Table: [UInt16] = (0..<256).map { index in
        var crc = UInt16(index)
        for _ in 0..<8 {
            if (crc & 1) == 1 {
                crc = (crc >> 1) ^ 0xA001
            } else {
                crc >>= 1
            }
        }
        return crc
    }

    /// Modbus CRC-16 (poly 0xA001, init 0xFFFF).
    static func imageCRC(_ data: Data) -> UInt16 {
        data.withUnsafeBytes { raw in
            var crc: UInt16 = 0xFFFF
            for byte in raw {
                crc = (crc >> 8) ^ crc16Table[Int((crc ^ UInt16(byte)) & 0xFF)]
            }
            return crc
        }
    }

    static func encode(command: UInt8, payload: Data) -> Data {
        var frame = Data(capacity: frameOverheadBytes + payload.count)
        frame.append(magicY)
        frame.append(magicD)
        frame.append(requestMarker)
        frame.putBE32(UInt32(payload.count + lengthOverheadBytes))
        frame.append(command)
        frame.putBE32(UInt32(payload.count))
        frame.append(payload)
        let sum: UInt32 = frame.withUnsafeBytes { raw in
            var total: UInt32 = 0
            for index in 2..<raw.count {
                total &+= UInt32(raw[index])
            }
            return total
        }
        frame.append(UInt8(truncatingIfNeeded: sum))
        frame.append(tailK)
        frame.append(tailJ)
        return frame
    }

    struct Reply: Equatable {
        let command: UInt8
        let payload: Data
    }

    /// Streaming parser for Yadea TCP replies. Tolerates split/coalesced reads and peer SUM8 mismatches.
    final class ReplyReader {
        private var buffer = Data()
        private var start = 0

        func append(_ chunk: Data) {
            guard !chunk.isEmpty else { return }
            compactIfNeeded(incoming: chunk.count)
            buffer.append(chunk)
        }

        func poll() -> Reply? {
            let count = buffer.count
            while start < count {
                if buffer[start] != magicY {
                    start += 1
                    continue
                }
                if count - start < 3 {
                    compactIfNeeded(incoming: 0)
                    return nil
                }
                let marker = buffer[start + 2]
                if buffer[start + 1] != magicD || (marker != responseMarker && marker != requestMarker) {
                    start += 1
                    continue
                }
                if count - start < frameHeaderBytes {
                    compactIfNeeded(incoming: 0)
                    return nil
                }
                let outerLength = Int(readBE32(at: start + 3))
                let payloadBytes = Int(readBE32(at: start + 8))
                guard outerLength >= lengthOverheadBytes,
                      outerLength <= maxFrameBytes - 7,
                      payloadBytes == outerLength - lengthOverheadBytes else {
                    start += 1
                    continue
                }
                let frameBytes = frameOverheadBytes + payloadBytes
                if count - start < frameBytes {
                    compactIfNeeded(incoming: 0)
                    return nil
                }
                let next = start + frameBytes
                if buffer[next - 2] != tailK || buffer[next - 1] != tailJ {
                    start += 1
                    continue
                }
                let command = buffer[start + 7]
                let payload = Data(buffer[(start + frameHeaderBytes)..<(next - 3)])
                start = next
                compactIfNeeded(incoming: 0)
                return Reply(command: command, payload: payload)
            }
            compactIfNeeded(incoming: 0)
            return nil
        }

        private func readBE32(at offset: Int) -> UInt32 {
            (UInt32(buffer[offset]) << 24)
                | (UInt32(buffer[offset + 1]) << 16)
                | (UInt32(buffer[offset + 2]) << 8)
                | UInt32(buffer[offset + 3])
        }

        private func compactIfNeeded(incoming: Int) {
            if start >= buffer.count {
                buffer.removeAll(keepingCapacity: true)
                start = 0
                return
            }
            if start > 4096 || buffer.count + incoming > maxFrameBytes {
                buffer.removeSubrange(0..<start)
                start = 0
                if buffer.count > maxFrameBytes {
                    buffer.removeFirst(buffer.count - maxFrameBytes)
                }
            }
        }
    }

    // MARK: - AP Credential Helpers (YD...ICM)

    static func matchesInstrumentName(_ name: String) -> Bool {
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard trimmed.count >= 5 else { return false }
        let upper = trimmed.uppercased()
        return upper.hasPrefix("YD") && upper.hasSuffix("ICM")
    }

    /// Scan-mode AP password: "Yadea@" + ("C1" + BSSID bytes 2..5 + last 2 hex chars before "ICM").
    /// Falls back to the raw BSSID when the SSID suffix or BSSID does not match that layout.
    static func passwordFromAP(ssid: String, bssid: String) -> String {
        let trimmedSSID = ssid.trimmingCharacters(in: .whitespacesAndNewlines)
        let trimmedBSSID = bssid.trimmingCharacters(in: .whitespacesAndNewlines)
            .replacingOccurrences(of: "-", with: ":")
            .uppercased()
        let parts = trimmedBSSID.split(separator: ":", omittingEmptySubsequences: false).map(String.init)
        let last2: String = trimmedSSID.count >= 5 ? String(trimmedSSID.dropLast(3).suffix(2)).uppercased() : ""
        if last2.count == 2, last2.allSatisfy(\.isHexDigit),
           parts.count == 6, parts.allSatisfy({ $0.count == 2 && $0.allSatisfy(\.isHexDigit) }) {
            let mac = (["C1"] + Array(parts[1...4]) + [last2]).joined(separator: ":")
            return "Yadea@\(mac)"
        }
        return "Yadea@\(trimmedBSSID)"
    }

    /// BLE-derived AP profile: SSID = "YD" + last 4 BLE MAC bytes + "ICM";
    /// password = "Yadea@" + Wi-Fi MAC with the second byte incremented by 0x82 (mod 256).
    static func profileFromBLEMAC(_ bleMAC: String) -> YadeaAPProfile? {
        let normalized = bleMAC.trimmingCharacters(in: .whitespacesAndNewlines)
            .replacingOccurrences(of: "-", with: ":")
        let parts = normalized.split(separator: ":", omittingEmptySubsequences: false)
        guard parts.count == 6 else { return nil }
        var bytes: [UInt8] = []
        bytes.reserveCapacity(6)
        for part in parts {
            let token = part.trimmingCharacters(in: .whitespaces)
            guard (1...2).contains(token.count), token.allSatisfy(\.isHexDigit),
                  let value = UInt8(token, radix: 16) else { return nil }
            bytes.append(value)
        }
        var wifiBytes = bytes
        wifiBytes[1] = wifiBytes[1] &+ 0x82
        let wifiMAC = wifiBytes.map { String(format: "%02X", $0) }.joined(separator: ":")
        let suffix = bytes[2...5].map { String(format: "%02X", $0) }.joined()
        let ssid = "YD\(suffix)ICM"
        return YadeaAPProfile(ssid: ssid, password: "Yadea@\(wifiMAC)", wifiMAC: wifiMAC)
    }
}
