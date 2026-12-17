import Foundation

/// Capabilities accumulate validated fields for one device/protocol variant. Missing frames never shrink layout.
public struct BMSFieldCapabilities: Equatable {
    public typealias Field = ANTBMSCardConfiguration.Field
    public enum Availability: Equatable {
        case available, temporarilyMissing, waiting, notProvided
        public var title: String {
            switch self {
            case .available: "当前可读取"
            case .temporarilyMissing: "暂未读到"
            case .waiting: "等待确认"
            case .notProvided: "当前协议未提供"
            }
        }
    }
    public let family: BMSFamily
    public private(set) var observed: Set<Field> = []
    public private(set) var unsupported: Set<Field> = []
    public private(set) var variant: String?
    public init(family: BMSFamily) {
        self.family = family
        unsupported = Self.excluded(family: family, variant: nil)
    }
    public static func fields(in reading: ANTBMSReading) -> Set<Field> {
        var fields = Set<Field>()
        for field in [Field.charge, .voltage, .current, .power, .capacity, .remaining] where reading.available.contains(field.rawValue) {
            fields.insert(field)
        }
        if reading.maximumTemperature != nil { fields.insert(.temperature) }
        if reading.reportedCellDelta != nil || reading.cells.compactMap({ $0 }).count >= 2 { fields.insert(.cellDelta) }
        // Capacity is only reported when the protocol supplies both values;
        // otherwise the card shows --/--A instead of a misleading zero.
        // 只有协议同时提供总容量和剩余容量时才认为该字段可用，
        // 否则卡片显示 --/--A，不会把缺失值当成 0。
        if reading.available.contains("capacity"), reading.available.contains("remaining") {
            fields.insert(.capacitySummary)
        }
        return fields
    }
    public mutating func observe(_ reading: ANTBMSReading) {
        guard reading.family == family else { return }
        let nextVariant: String
        switch family {
        case .daly: nextVariant = reading.extraDetails["协议"] ?? family.rawValue
        case .jikong: nextVariant = reading.extraDetails["协议"] == "JK04" ? "JK04" : "JK02"
        case .yanyang: nextVariant = reading.extraDetails["协议"]?.contains("旧 A") == true ? "旧 A" : "B"
        default: nextVariant = family.rawValue
        }
        if let variant, variant != nextVariant { observed.removeAll() }
        variant = nextVariant
        unsupported = Self.excluded(family: family, variant: variant)
        observed.formUnion(Self.fields(in: reading).subtracting(unsupported))
    }
    private static func excluded(family: BMSFamily, variant: String?) -> Set<Field> {
        switch family {
        case .daly where variant == "A5": return [.capacity, .capacitySummary, .remaining, .temperature, .cellDelta]
        case .daly where variant == "81": return [.capacity, .capacitySummary, .remaining]
        case .daly: return [.capacity, .capacitySummary]
        case .tianpower: return [.cellDelta]
        case .xiaoha: return Set(Field.allCases).subtracting([.charge])
        case .jikong where variant == "JK04": return [.charge, .current, .power, .temperature, .capacity, .remaining]
        case .yanyang where variant == "旧 A": return [.charge, .current, .power, .capacity, .remaining]
        default: return []
        }
    }
    public func availability(of field: Field, reading: ANTBMSReading?) -> Availability {
        if unsupported.contains(field) { return .notProvided }
        if let reading, reading.family == family, Self.fields(in: reading).contains(field) { return .available }
        return observed.contains(field) ? .temporarilyMissing : .waiting
    }
    public func explanation(of field: Field, reading: ANTBMSReading?) -> String {
        switch availability(of: field, reading: reading) {
        case .available:
            if field == .capacity { return "设备提供的额定或配置容量，不代表实测健康容量" }
            if field == .remaining { return reading?.extraDetails["剩余容量来源"] ?? "设备报告的剩余容量" }
            if field == .cellDelta {
                return reading?.reportedCellDelta != nil ? "设备报告压差" : "按有效逐串电压计算"
            }
            return "已收到有效数据"
        case .temporarilyMissing: return "曾读取到此字段，等待有效数据恢复；显示 --"
        case .waiting: return "尚未确认此设备是否提供；不填充为零"
        case .notProvided: return "当前接入协议未提供此字段"
        }
    }
    public var recommendedFields: [Field] {
        let order: [Field] = [.charge, .voltage, .current, .temperature, .cellDelta, .power, .capacity, .remaining]
        if !observed.isEmpty { return Array(order.filter { observed.contains($0) }.prefix(4)) }
        if family == .xiaoha { return [.charge] }
        if family == .jikong { return [.voltage, .cellDelta] }
        return Array(order.filter { !unsupported.contains($0) }.prefix(4))
    }
}
