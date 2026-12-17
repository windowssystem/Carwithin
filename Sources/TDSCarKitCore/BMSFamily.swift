import Foundation

/// Selected support levels follow maibms 6bbb5d6 (2026-11-20); identification is not protocol validation.
public enum BMSFamily: String, CaseIterable, Codable {
    case ant, yanyang, jikong, lanbao, jbd, luxing, dl, xiaoha, daly, tianpower
    public var requiresTrial: Bool { self == .daly || self == .tianpower }
    public enum Category: String, CaseIterable {
        case protectionBoard, meter
        public var title: String { self == .protectionBoard ? CWL("保护板") : CWL("电量计") }
        public var families: [BMSFamily] {
            switch self {
            case .protectionBoard: [.ant, .jikong, .yanyang, .jbd, .daly, .tianpower, .xiaoha]
            case .meter: [.lanbao, .luxing, .dl]
            }
        }
    }
    public var category: Category {
        switch self {
        case .lanbao, .luxing, .dl: .meter
        default: .protectionBoard
        }
    }
    public var title: String {
        switch self {
        case .ant: return CWL("蚂蚁保护板")
        case .yanyang: return CWL("彦阳保护板")
        case .jikong: return CWL("极空保护板")
        case .lanbao: return CWL("蓝宝电量计")
        case .luxing: return CWL("陆行电量计")
        case .dl: return CWL("电岭电量计")
        case .jbd: return CWL("嘉佰达保护板")
        case .daly: return CWL("达锂 / 百衡保护板（实验）")
        case .tianpower: return CWL("天邦达保护板（实验）")
        case .xiaoha: return CWL("小哈锂电（广播电量）")
        }
    }
    public var shortName: String {
        switch self {
        case .ant: CWL("蚂蚁")
        case .yanyang: CWL("彦阳")
        case .jikong: CWL("极空")
        case .lanbao: CWL("蓝宝")
        case .luxing: CWL("陆行")
        case .dl: CWL("电岭")
        case .jbd: CWL("嘉佰达")
        case .daly: CWL("达锂")
        case .tianpower: CWL("天邦达")
        case .xiaoha: CWL("小哈")
        }
    }
    public var protocolDescription: String {
        switch self {
        case .ant: "ANT · FFE0/FFE1 · FFE2/FFE3 · FFE4/FFE5"
        case .yanyang: "YYBMS B / 旧 A"
        case .jikong: "JK02 24S / 32S、JK04"
        case .lanbao: "FA50 双表"
        case .luxing: "EM2APP / EM02 · FC03"
        case .dl: "DL-BMS · 本地握手 / FC17"
        case .jbd: "JBD 经典 BLE / DD"
        case .daly: "Daly / 100Balance · D2 / 81 / A5"
        case .tianpower: "TianPower · FF00 / 83 / 84"
        case .xiaoha: "HBB 名称广播电量"
        }
    }
    public var supportsGATT: Bool { self != .xiaoha }
    public var supportDescription: String {
        switch self {
        case .ant: return CWL("依次尝试 ANT 蓝牙通道，收到校验有效的实时帧后显示读数。")
        case .yanyang: return CWL("B 代与旧 A 基础布局；旧 A 的电流方向和 SOC 未确认，隐藏相关值。")
        case .jikong: return CWL("JK02 24S / 32S；JK04 仅单体、总压和均衡，不提供电流或 SOC。")
        case .lanbao: return CWL("FA50 双表及中继信息；没有逐串网格、MOS 或 SOH。匹配码可在本机配置。")
        case .luxing: return CWL("EM2APP / EM02 只读：自测总压、电流、功率、SOC、最多 30 串、有效温度和中继信息。剩余容量按 SOC × 额定容量计算；不提供保护控制或 SOH。待真机验证。")
        case .dl: return CWL("电岭电量计（DL-BMS）只读：本地加密握手、总压、电流、功率、电量、容量、最多 32 串、温度及压差；循环信息随设备布局提供。具体电岭型号待真机验证，不提供参数或保护控制。")
        case .daly: return CWL("只读实验档。依次尝试达锂 D2、81 和经典 A5，读取总压、电流和电量。单体与温度依协议提供。请与原厂 App 核对后再保存。")
        case .tianpower: return CWL("只读实验档。读取天邦达电量、电压、电流、温度和容量。与嘉佰达共用蓝牙服务，请按实际板型选择并核对读数。")
        case .xiaoha: return CWL("仅 HBB…SOCxxx 广播电量；没有已确认的 GATT 直连协议。仅显示电量，不提供总压、电流、容量、温度或单体。后台广播更新受 iOS 限制，超时清空旧值。")
        case .jbd: return CWL("经典 DD 只读；需要登录的模块可填写自己的密码与真实 MAC，不修改设备密码。")
        }
    }
    public struct Channel: Equatable {
        public let service: String
        public let write: String
        public let notify: String
        public init(_ service: String, _ write: String, _ notify: String) {
            self.service = service; self.write = write; self.notify = notify
        }
    }
    public var channels: [Channel] {
        switch self {
        case .ant:
            return [
                .init("FFE0", "FFE1", "FFE1"),
                .init("FFE2", "FFE3", "FFE3"), .init("FFE4", "FFE5", "FFE5"),
                .init("FFE0", "FFE2", "FFE3"), .init("FFE0", "FFE3", "FFE2"),
                .init("FFE0", "FFE4", "FFE5"), .init("FFE0", "FFE5", "FFE4")
            ]
        case .jikong: return [.init("FFE0", "FFE1", "FFE1")]
        case .yanyang: return [.init("FFE0", "FFE2", "FFE1"), .init("FFE0", "FFE1", "FFE1"),
            .init("FEE9", "D44BC439-ABFD-45A2-B575-925416129600", "FEE1"),
            .init("FEE9", "8EC90001-F315-4F60-9FB8-838830DAEA50", "8EC90002-F315-4F60-9FB8-838830DAEA50")]
        case .daly: return [.init("FFF0", "FFF2", "FFF1"), .init("FFE0", "FFE1", "FFE1")]
        case .tianpower: return [.init("FF00", "FF02", "FF01")]
        case .xiaoha: return []
        case .dl: return [.init("FFE0", "FFE1", "FFE2")]
        case .lanbao, .luxing: return [.init("FFE0", "FFE2", "FFE1")]
        case .jbd: return [.init("FF00", "FF02", "FF01"), .init("FFE0", "FFE1", "FFE1")]
        }
    }
    /// Return indexes into one service's characteristics. Equal UUIDs can still be distinct GATT handles.
    public func candidateEndpoints<ID: Equatable>(
        service: ID, characteristics: [(uuid: ID, canWrite: Bool, canNotify: Bool)], uuid: (String) -> ID
    ) -> [(priority: Int, write: Int, notify: Int)] {
        var endpoints: [(priority: Int, write: Int, notify: Int)] = []
        for (priority, channel) in channels.enumerated() where uuid(channel.service) == service {
            let writers = characteristics.indices.filter {
                characteristics[$0].canWrite && (channel.write.isEmpty || characteristics[$0].uuid == uuid(channel.write))
            }
            let readers = characteristics.indices.filter {
                characteristics[$0].canNotify && (channel.notify.isEmpty || characteristics[$0].uuid == uuid(channel.notify))
            }
            for write in writers {
                for notify in readers where !endpoints.contains(where: { $0.write == write && $0.notify == notify }) {
                    endpoints.append((priority, write, notify))
                    if endpoints.count == 24 { return endpoints }
                }
            }
        }
        return endpoints
    }

    public static func advertisedSOC(_ name: String) -> Int? {
        let n = name.trimmingCharacters(in: .whitespacesAndNewlines).uppercased()
        guard n.range(of: "^HBB[0-9]+SOC[0-9]{3}$", options: .regularExpression) != nil,
              let value = Int(n.suffix(3)), value <= 100 else { return nil }
        return value
    }
    public static func identify(name: String, services: [String] = [], manufacturerID: UInt16? = nil, manufacturerData: Data? = nil) -> Self? {
        let n = name.trimmingCharacters(in: .whitespacesAndNewlines).uppercased()
        guard !n.hasPrefix("CJ01") else { return nil }
        if n.range(of: "^BT[0-9]+$", options: .regularExpression) != nil { return .yanyang }
        let prefixes: [(Self, [String])] = [(.ant,["ANT"]),(.yanyang,["YYBMS","YY-","彦阳"]),
            (.jikong,["JK-","JK_","极空"]),(.jbd,["JBD","SP","DB","嘉佰达","XIAOXIANG","DP04S","GJ-"]),
            (.luxing,["EM2APP"]),(.lanbao,["BLUEBABE","BLUE","LB"]) ]
        if let match = prefixes.first(where: { $0.1.contains { n.hasPrefix($0) } }) { return match.0 }
        if n.range(of: "^AP2[0-9]S", options: .regularExpression) != nil { return .jbd }
        let services = services.map { $0.uppercased().replacingOccurrences(of: "0000-1000-8000-00805F9B34FB", with: "") }
        func has(_ s: String) -> Bool { services.contains { $0 == s || $0 == "0000" + s + "-" } }
        // Discovery hints only. Generic FF00/FFE0 and DL-BMS are not unique to these boards.
        if n.hasPrefix("TP_") || n.hasPrefix("TIANPWR") || n.hasPrefix("TIANPOWER") { return .tianpower }
        if n.hasPrefix("DALY") || n.hasPrefix("100BALANCE") || (has("FFF0") && n.hasPrefix("DL-") && !n.hasPrefix("DL-BMS")) { return .daly }
        if has("FF00") { return .jbd }
        if has("FEE9") { return .yanyang }
        if has("FFE0"), (manufacturerID == 0x0b65 || manufacturerID == 0x4b4a) { return .jikong }
        // Existing name and service classifications take precedence over DL advertisement matching.
        if n.hasPrefix("DL-BMS") { return .dl }
        // iOS data includes the two-byte company ID; never identify from FFE0 alone.
        if manufacturerID == 0x6c64, let manufacturerData,
           Array(manufacturerData.prefix(6)) == [0x64, 0x6c, 0x6b, 0x6a, 0x6d, 0x6b] { return .dl }
        if advertisedSOC(n) != nil || n.hasPrefix("小哈锂电") || n.hasPrefix("小哈智电") { return .xiaoha }
        return nil // FFE0 and Nordic UART alone never select a protocol.
    }
}

/// Optional values stay optional until mapped to the existing renderer, which uses availability.
struct BMSBytes {
    let b: [UInt8]
    init(_ b: [UInt8]) { self.b = b }
    func u8(_ i: Int) -> Int { Int(b[i]) }
    func le16(_ i: Int) -> Int { u8(i) | u8(i + 1) << 8 }
    func be16(_ i: Int) -> Int { u8(i) << 8 | u8(i + 1) }
    func le32(_ i: Int) -> UInt32 { UInt32(le16(i)) | UInt32(le16(i + 2)) << 16 }
    func be32(_ i: Int) -> UInt32 { UInt32(be16(i)) << 16 | UInt32(be16(i + 2)) }
    func li16(_ i: Int) -> Int { Int(Int16(bitPattern: UInt16(le16(i)))) }
    func bi16(_ i: Int) -> Int { Int(Int16(bitPattern: UInt16(be16(i)))) }
    func li32(_ i: Int) -> Int { Int(Int32(bitPattern: le32(i))) }
    func bi32(_ i: Int) -> Int { Int(Int32(bitPattern: be32(i))) }
    func float(_ i: Int) -> Double { Double(Float(bitPattern: le32(i))) }
    func text(_ i: Int, _ count: Int) -> String {
        String(bytes: b[i..<min(b.count, i + count)].prefix { $0 != 0 }.filter { (32...126).contains($0) }, encoding: .ascii)?.trimmingCharacters(in: .whitespaces) ?? ""
    }
}

struct BMSValues {
    var voltage: Double?
    var current: Double?
    var soc: Int?
    var power: Int?
    var capacity: Double?
    var remaining: Double?
    var soh: Int?
    var cells: [Double?] = []
    var temperatures: [Double?] = []
    var mos: Double?
    var protection: UInt64?
    var warnings: UInt64?
    var delta: Double?
    var state: Int?
    var details: [String: String] = [:]
    func reading(_ family: BMSFamily) -> ANTBMSReading {
        var value = ANTBMSReading(voltage: voltage ?? 0, current: current ?? 0, power: power ?? 0,
            stateOfCharge: soc ?? 0, stateOfHealth: soh, stateCode: state ?? 0, capacityAh: capacity ?? 0,
            remainingAh: remaining ?? 0, cells: cells, temperatures: temperatures, mosTemperature: mos,
            protectionBits: protection ?? 0, warningBits: warnings ?? 0)
        value.family = family
        value.available = Set([voltage != nil ? "voltage" : nil, current != nil ? "current" : nil,
            soc != nil ? "charge" : nil, power != nil ? "power" : nil, capacity != nil ? "capacity" : nil,
            remaining != nil ? "remaining" : nil, state != nil ? "state" : nil,
            protection != nil ? "protection" : nil, warnings != nil ? "warnings" : nil].compactMap { $0 })
        value.reportedCellDelta = delta
        value.extraDetails = details
        return value
    }
}
