// SPDX-FileCopyrightText: 2026 OpenXPlay.org
// SPDX-License-Identifier: AGPL-3.0-only
// 根据 OpenXPlay 的 ble.rs / att.rs 移植为 Swift；修改：采用 Codable 校验和 iOS 无关的数据接口。
import Foundation

/// 握手错误只包含稳定错误码，不附带原始 JSON，防止热点口令进入诊断报告。
public enum BootstrapError: String, Error {
    case invalidRequest, requestTooLarge, invalidReply, receiveLimit, invalidFraming, alreadyFinished
}

/// 协议层手机身份；address 是请求字段，不得把 CoreBluetooth 的 UUID 当成 MAC 地址。
public struct CarLinkPhoneIdentity {
    /// 本安装的逻辑标识，最多 128 个 UTF-8 字节；由应用持有，不是 Apple 设备标识。
    public let identifier: String
    /// 发给车机的应用显示名，最多 128 个 UTF-8 字节，不读取用户的手机名称。
    public let name: String
    /// 发给车机的设备类别文本，最多 128 个 UTF-8 字节，不据此宣称原生手机认证。
    public let model: String
    /// 6 段十六进制地址。实际车机是否要求实体 Wi-Fi MAC，必须实测确认。
    public let address: String

    public init(identifier: String, name: String, model: String, address: String) {
        self.identifier = identifier
        self.name = name
        self.model = model
        self.address = address
    }

    /// 生成单个完整 GATT 请求值；1002 请求热点模式，1001 留作车机兼容性试验。
    /// 不自动重试另一种类型，避免把对端拒绝、用户取消误当作临时错误。
    public func request(kind: Int = 1002) throws -> Data {
        guard [identifier, name, model].allSatisfy({ validText($0, maximum: 128) }),
              validAddress(address), (1001...1002).contains(kind) else {
            throw BootstrapError.invalidRequest
        }
        // 按已公开实现的字段顺序生成 JSON；JSONEncoder 负责字符串转义。
        func quoted(_ value: String) throws -> String {
            String(decoding: try JSONEncoder().encode(value), as: UTF8.self)
        }
        let json = try "{\"id\":\(quoted(identifier)),\"name\":\(quoted(name)),\"model\":\(quoted(model)),\"band\":1,\"mac\":\(quoted(address.lowercased())),\"type\":\(kind)}"
        let data = Data(json.utf8)
        guard data.count <= 512 else { throw BootstrapError.requestTooLarge }
        return data
    }
}

/// 车机返回的临时 Wi-Fi 参数。只在当前握手内存中使用，不实现 Codable 编码或持久化。
public struct CarLinkNetworkBootstrap: Decodable, CustomStringConvertible, CustomDebugStringConvertible {
    /// 热点名称，最多 32 个 UTF-8 字节；不写入诊断日志。
    public let ssid: String
    /// 临时热点口令，8～64 个 UTF-8 字节；64 字节值是否为十六进制密钥由连接后端判断。
    public let passphrase: String
    /// 车机声明的无线频率，单位 MHz；0 表示没有提供有效频率，不能推断频段。
    public let frequencyMHz: Int
    /// 车机声明的端口；0 是上游允许的特殊值，不能直接当作可连接 TCP 端口。
    public let port: Int
    /// 1001/1002 是对端返回的引导类型，不是已经成功加入网络的证据。
    public let kind: Int
    /// 真正用于 TCP 配对的端口；上游允许的 0 表示采用默认 57209，非零值必须原样保留。
    public var pairingPort: UInt16 { UInt16(port == 0 ? 57209 : port) }

    /// 现有本机 CarPlay 配置使用的 2.4/5 GHz 信道；未知频率、非 5 MHz 步进及 6 GHz 返回 nil。
    /// 只做频率换算，不据此宣称该信道在所在地区允许使用或设备支持。
    public var compatibleWiFiChannel: UInt8? {
        if frequencyMHz == 2484 { return 14 }
        if (2412...2472).contains(frequencyMHz), (frequencyMHz - 2407) % 5 == 0 {
            return UInt8((frequencyMHz - 2407) / 5)
        }
        if (5005...5900).contains(frequencyMHz), frequencyMHz % 5 == 0 {
            return UInt8((frequencyMHz - 5000) / 5)
        }
        return nil
    }
    public var description: String { "CarLinkNetworkBootstrap(<credentials redacted>)" }
    public var debugDescription: String { description }

    private enum CodingKeys: String, CodingKey {
        case ssid, passphrase = "psk", frequencyMHz = "freq", port, kind = "type", name, mac
    }

    public init(from decoder: Decoder) throws {
        let values = try decoder.container(keyedBy: CodingKeys.self)
        ssid = try values.decode(String.self, forKey: .ssid)
        passphrase = try values.decode(String.self, forKey: .passphrase)
        frequencyMHz = try values.decode(Int.self, forKey: .frequencyMHz)
        port = try values.decode(Int.self, forKey: .port)
        kind = try values.decode(Int.self, forKey: .kind)
        let name = try values.decode(String.self, forKey: .name)
        let mac = try values.decode(String.self, forKey: .mac)
        guard validText(ssid, maximum: 32), validText(passphrase, maximum: 64),
              passphrase.utf8.count >= 8, validText(name, maximum: 256, allowEmpty: true),
              validAddress(mac), (0...7125).contains(frequencyMHz),
              (0...65535).contains(port), (1001...1002).contains(kind) else {
            throw BootstrapError.invalidReply
        }
    }
}

/// 汇集同一握手的 GATT 通知值；保留 UTF-8 字节直到 JSON 完整，允许汉字跨通知分片。
/// 最多接收 4096 字节、128 片、16 层嵌套；失败或完成后不能复用，重新握手需新建实例。
public struct CarLinkBootstrapCollector {
    private var bytes = Data()
    /// JSON 容器栈，存储左花括号或左方括号的 ASCII 字节；空栈表示尚未开始或已完成。
    private var containers: [UInt8] = []
    private var fragments = 0
    private var insideString = false
    private var escaped = false
    private var started = false
    private var terminal = false

    public init() {}

    /// 输入一条通知的特征值；未齐返回 nil，完整且通过校验才返回网络参数。
    /// 不接受尾随第二个 JSON 对象；错误仅返回 BootstrapError，不暴露口令。
    public mutating func feed(_ fragment: Data) throws -> CarLinkNetworkBootstrap? {
        guard !terminal else { throw BootstrapError.alreadyFinished }
        do {
            fragments += 1
            guard fragments <= 128, fragment.count <= 4096 - bytes.count else {
                throw BootstrapError.receiveLimit
            }
            bytes.append(fragment)
            var complete = false
            for byte in fragment {
                if complete {
                    guard whitespace(byte) else { throw BootstrapError.invalidFraming }
                } else if !started {
                    if whitespace(byte) { continue }
                    guard byte == 123 else { throw BootstrapError.invalidFraming }
                    started = true
                    containers.append(byte)
                } else if insideString {
                    if escaped { escaped = false }
                    else if byte == 92 { escaped = true }
                    else if byte == 34 { insideString = false }
                } else {
                    switch byte {
                    case 34: insideString = true
                    case 123, 91:
                        containers.append(byte)
                        guard containers.count <= 16 else { throw BootstrapError.receiveLimit }
                    case 125, 93:
                        guard containers.popLast() == (byte == 125 ? 123 : 91) else {
                            throw BootstrapError.invalidFraming
                        }
                        complete = containers.isEmpty
                    default: break
                    }
                }
            }
            guard complete else { return nil }
            terminal = true
            // 先检查键唯一性，避免重复 ssid/psk 在不同 JSON 实现中得到不同结果。
            try rejectDuplicateKeys(bytes)
            let result = try JSONDecoder().decode(CarLinkNetworkBootstrap.self, from: bytes)
            bytes.removeAll(keepingCapacity: false)
            return result
        } catch {
            terminal = true
            bytes.removeAll(keepingCapacity: false)
            throw (error as? BootstrapError) ?? BootstrapError.invalidReply
        }
    }
}

private func validText(_ text: String, maximum: Int, allowEmpty: Bool = false) -> Bool {
    (allowEmpty || !text.isEmpty) && text.utf8.count <= maximum &&
        !text.unicodeScalars.contains { CharacterSet.controlCharacters.contains($0) }
}

private func validAddress(_ address: String) -> Bool {
    let parts = address.split(separator: ":", omittingEmptySubsequences: false)
    return parts.count == 6 && parts.allSatisfy {
        $0.utf8.count == 2 && $0.utf8.allSatisfy { byte in
            (48...57).contains(byte) || (65...70).contains(byte) || (97...102).contains(byte)
        }
    }
}

private func whitespace(_ byte: UInt8) -> Bool { [9, 10, 13, 32].contains(byte) }

/// 仅检查完整 JSON 的键是否重复；最终 JSON 语法和字段类型由 JSONDecoder 校验。
private func rejectDuplicateKeys(_ data: Data) throws {
    let bytes = Array(data)
    var keys: [Set<String>?] = []
    var index = 0
    while index < bytes.count {
        switch bytes[index] {
        case 123: keys.append(Set<String>())
        case 91: keys.append(nil)
        case 125, 93:
            guard !keys.isEmpty else { throw BootstrapError.invalidFraming }
            keys.removeLast()
        case 34:
            let start = index
            index += 1
            while index < bytes.count && bytes[index] != 34 {
                if bytes[index] == 92 { index += 1 }
                index += 1
            }
            guard index < bytes.count else { throw BootstrapError.invalidFraming }
            var next = index + 1
            while next < bytes.count && whitespace(bytes[next]) { next += 1 }
            if next < bytes.count && bytes[next] == 58 {
                guard !keys.isEmpty, var current = keys[keys.count - 1] else {
                    throw BootstrapError.invalidFraming
                }
                let key = try JSONDecoder().decode(String.self, from: Data(bytes[start...index]))
                guard current.insert(key).inserted else { throw BootstrapError.invalidFraming }
                keys[keys.count - 1] = current
            }
        default: break
        }
        index += 1
    }
}
