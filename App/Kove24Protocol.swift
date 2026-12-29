import Foundation

/// Kove 800X / ThinkerRide wire constants and packet framing.
/// Adapted from MapaX/KoveMirror (MIT): https://github.com/MapaX/KoveMirror
struct KoveFrameLayout: Equatable, Sendable {
    let scale: Double
    let x: Double
    let y: Double
    let width: Double
    let height: Double
}

struct Kove800XProfile: Equatable, Sendable {
    static let travel24 = Kove800XProfile()
    static let largeIconWidthMM = 125

    // The TFT accepts 600x1024 H.264. Keep the top of its 600x800 window
    // fixed and let CarPlay lay out the dock above the clipped bottom edge.
    let width = 600
    let height = 1024
    let viewportWidth = 600
    private let windowHeight = 800
    private let dockClearance = 16
    var viewportTop: Int { (height - windowHeight) / 2 }
    var viewportHeight: Int { windowHeight - dockClearance }
    let fps = 30
    let bitrate = 600 * 1024 * 3

    var title: String { "\(width)×\(height)" }

    /// Coordinates use Core Image's bottom-left origin.
    func contentLayout(sourceWidth: Int, sourceHeight: Int) -> KoveFrameLayout {
        precondition(sourceWidth > 0 && sourceHeight > 0)
        let scale = min(Double(viewportWidth) / Double(sourceWidth), Double(viewportHeight) / Double(sourceHeight))
        let contentWidth = Double(sourceWidth) * scale
        let contentHeight = Double(sourceHeight) * scale
        return KoveFrameLayout(scale: scale,
                               x: (Double(width) - contentWidth) / 2,
                               y: Double(height - viewportTop - viewportHeight) + (Double(viewportHeight) - contentHeight) / 2,
                               width: contentWidth, height: contentHeight)
    }
}

enum KoveProtocol {
    static let videoPort: UInt16 = 15456
    static let heartbeatPort: UInt16 = 15457
    static let controlPort: UInt16 = 17818
    static let tcpHeartbeat = Data([0x02, 0x01, 0x00, 0x00, 0x00, 0x00])

    static let serviceUUIDs = [
        "0000e0ff-3c17-d293-8e48-14fe2e4da212",
        "0000e0ff-3c17-d293-8e48-14fe2e4da213",
        "0000e0ff-3e17-d293-8e48-14fe2e4da212",
        "0000e0ff-4017-d293-8e48-14fe2e4da212"
    ]
    static let writeCharacteristicUUID = "0000ffe1-0000-1000-8000-00805f9b34fb"
    static let notifyCharacteristicUUID = "0000ffe2-0000-1000-8000-00805f9b34fb"

    static func videoSizeHeader(width: Int = 600, height: Int = 1024) -> Data {
        precondition((0...65535).contains(width) && (0...65535).contains(height))
        var header = Data(repeating: 0, count: 69)
        let name = Data("android".utf8)
        header.replaceSubrange(1..<(1 + name.count), with: name)
        header[65] = UInt8((width >> 8) & 0xff)
        header[66] = UInt8(width & 0xff)
        header[67] = UInt8((height >> 8) & 0xff)
        header[68] = UInt8(height & 0xff)
        return header
    }

    static func framedControlJSON(_ json: String) -> Data {
        let payload = Data(json.utf8)
        var length = UInt32(payload.count).bigEndian
        var frame = Data([0xee, 0xfd])
        withUnsafeBytes(of: &length) { frame.append(contentsOf: $0) }
        frame.append(payload)
        frame.append(0xff)
        return frame
    }

    /// Sent immediately after the TFT connects to TCP 17818.
    static func initialControlSequence() -> [Data] {
        [
            Data([0x01, 0x01, 0x00, 0x00, 0x00, 0x00]),
            Data([0x01, 0x11, 0x00, 0x00, 0x00, 0x00]),
            framedControlJSON("{\"msg_id\":27,\"func\":\"INSIDENAVI\",\"query\":1}"),
            framedControlJSON("{\"msg_id\":27,\"func\":\"INSIDENAVI\",\"query\":2}"),
            framedControlJSON("{\"msg_id\":27,\"func\":\"CAR_INFO\",\"act\":\"get_car_info\"}"),
            framedControlJSON("{\"msg_id\":27,\"func\":\"TUC\",\"act\":\"GET\"}")
        ]
    }

    /// Sent after the first packet arrives on TCP 17818.
    static func controlHandshakeSequence() -> [Data] {
        var email = Data("yahoo@yahoo.com".utf8)
        email.append(Data(repeating: 0, count: 256 - email.count))
        var binary = Data()
        binary.append(Data([0x01, 0x01, 0x00, 0x00, 0x00, 0x00]))
        binary.append(Data([0x01, 0x17, 0x00, 0x00, 0x00, 0x04, 0x00, 0x00, 0x00, 0x02]))
        binary.append(Data([0x01, 0x12, 0x00, 0x00, 0x01, 0x00]))
        binary.append(email)
        binary.append(Data([0x01, 0x0e, 0x00, 0x00, 0x00, 0x00]))
        binary.append(Data([0x01, 0x11, 0x00, 0x00, 0x00, 0x00]))
        return [
            binary,
            framedControlJSON("{\"msg_id\":27,\"func\":\"INSIDENAVI\",\"query\":2}"),
            framedControlJSON("{\"msg_id\":27,\"func\":\"INSIDENAVI\",\"query\":1}")
        ]
    }

    /// BLE payload: JSON + two nibble checksum bytes + NUL, split into fixed 104-byte frames.
    static func bleFrames(for json: String, sequence: inout UInt16) -> [Data] {
        let bytes = Array(json.utf8)
        guard !bytes.isEmpty else { return [] }
        let sum = bytes.reduce(0) { ($0 + Int($1)) & 0xff }
        let checksum = [UInt8(((sum >> 4) & 0x0f) | 0x80), UInt8((sum & 0x0f) | 0x80)]
        let payload = bytes + checksum + [0]
        var frames: [Data] = []
        var offset = 0
        while offset < payload.count {
            let count = min(100, payload.count - offset)
            var frame = [UInt8](repeating: 0, count: 104)
            frame[0] = 0xfe
            frame[1] = UInt8(sequence >> 8)
            frame[2] = UInt8(sequence & 0xff)
            frame.replaceSubrange(3..<(3 + count), with: payload[offset..<(offset + count)])
            frame[count + 3] = 0xff
            frames.append(Data(frame))
            sequence &+= 1
            offset += count
        }
        return frames
    }

    // Reconnecting BLE can occur mid-stream. Never include the type 23/21
    // mirror-off pair in discovery. Those commands belong only to explicit stop.
    static func initialBLEMessages(time: String) -> [String] {
        [
            "{\"msg_id\":27,\"func\":\"PAIR\",\"act\":\"get_pairinfo\"}",
            "{\"msg_id\":13}",
            "{\"msg_id\":25,\"msg_type\":18,\"msg_source\":2,\"language\":2}",
            "{\"msg_id\":11,\"time\":\"\(time)\",\"tag\":-1}",
            "{\"msg_id\":10,\"item\":2}"
        ]
    }

    static let bleHeartbeat = "{\"msg_id\":25,\"msg_type\":24,\"msg_source\":2,\"status\":1}"

    static func mirrorMessages(active: Bool) -> [String] {
        let status = active ? 1 : 0
        return [
            "{\"msg_id\":25,\"msg_type\":23,\"msg_source\":2,\"status\":\(status)}",
            "{\"msg_id\":25,\"msg_type\":21,\"msg_source\":2,\"status\":\(status)}"
        ]
    }

    static func timeMessage(_ time: String, tag: Int) -> String {
        "{\"msg_id\":11,\"time\":\"\(time)\",\"tag\":\(tag)}"
    }

    /// Extracts the flat JSON objects used by ThinkerRide from a mixed TCP/BLE chunk.
    static func jsonStrings(in text: String) -> [String] {
        guard let regex = try? NSRegularExpression(pattern: "\\{[^{}]*\\}") else { return [] }
        let source = text as NSString
        return regex.matches(in: text, range: NSRange(location: 0, length: source.length)).map {
            source.substring(with: $0.range)
        }
    }
}

enum KoveControlEvent: Equatable {
    case heartbeat
    case json(String)
}

/// Incremental TCP 17818 parser: handles split/coalesced heartbeat, framed JSON and raw JSON.
struct KoveControlParser {
    private var buffer = Data()

    mutating func append(_ data: Data) -> [KoveControlEvent] {
        buffer.append(data)
        if buffer.count > 256 * 1024 { buffer.removeAll(); return [] }
        var events: [KoveControlEvent] = []
        let magic = Data([0xee, 0xfd])
        while !buffer.isEmpty {
            if buffer.count < KoveProtocol.tcpHeartbeat.count,
               KoveProtocol.tcpHeartbeat.starts(with: buffer) { break }
            if buffer.count < magic.count, magic.starts(with: buffer) { break }
            if buffer.prefix(6) == KoveProtocol.tcpHeartbeat {
                events.append(.heartbeat)
                buffer.removeFirst(6)
                continue
            }
            if buffer.starts(with: magic) {
                guard buffer.count >= 6 else { break }
                let base = buffer.startIndex
                let length = Int(buffer[base + 2]) << 24 | Int(buffer[base + 3]) << 16
                    | Int(buffer[base + 4]) << 8 | Int(buffer[base + 5])
                guard length <= 128 * 1024 else { buffer.removeAll(); break }
                let total = 7 + length
                guard buffer.count >= total else { break }
                guard buffer[base + total - 1] == 0xff else {
                    buffer.removeFirst(2)
                    continue
                }
                let payload = buffer.subdata(in: (base + 6)..<(base + 6 + length))
                events.append(.json(String(decoding: payload, as: UTF8.self)))
                buffer.removeFirst(total)
                continue
            }
            if buffer.first == 0x7b {
                guard let end = buffer.firstIndex(of: 0x7d) else { break }
                let payload = buffer.subdata(in: buffer.startIndex..<buffer.index(after: end))
                events.append(.json(String(decoding: payload, as: UTF8.self)))
                buffer.removeFirst(end - buffer.startIndex + 1)
                continue
            }
            // Firmware/MAC replies and other binary bytes are not needed by the output state machine.
            buffer.removeFirst()
        }
        return events
    }
}
