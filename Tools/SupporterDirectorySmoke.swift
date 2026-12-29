import Foundation

@main struct SupporterDirectorySmoke {
    static func main() throws {
        let root = URL(fileURLWithPath: FileManager.default.currentDirectoryPath)
        let data = try Data(contentsOf: root.appendingPathComponent("App/Support/supporters.json"))
        let directory = try SupporterDirectory.decode(data)
        precondition(directory.appContributors.map(\.name).prefix(4) == ["yiquchangge1", "武汉", "Boos4721", "扫毒单位"])
        precondition(directory.appContributors.first { $0.name == "武汉" }?.github == "yuliang-shuji")
        for login in ["ZaNgVVB", "Margele"] {
            precondition(directory.appContributors.filter { $0.github == login }.count == 1)
        }
        precondition(directory.supporters.count == 331)
        precondition(directory.revision == 2026122501)
        precondition(directory.supporters.first { $0.name == "出了名的好孩子" }?.color == .green)
        precondition(directory.supporters.first { $0.name == "橘纸柚" }?.color == .blue)
        precondition(directory.supporters.first { $0.id == "s0098" }?.name == "少睡觉")
        precondition(directory.supporters.first { $0.name == "少睡觉" }?.color == .purple)
        precondition(!directory.supporters.contains { $0.name == "你好难哄" })
        precondition(directory.supporters.first { $0.name == "正美旅行🤿海岛潜水 Ryan" }?.color == .green)
        precondition(directory.supporters.filter { $0.name == "**栋" }.count == 2)
        precondition(Set(directory.supporters.map(\.color)) == Set(SupporterDirectory.Supporter.Color.allCasesForTest))
        var object = try JSONSerialization.jsonObject(with: data) as! [String: Any]
        let people = object["supporters"] as! [[String: Any]]
        precondition(people.allSatisfy { Set($0.keys) == ["id", "name", "color"] }, "Public records must not contain payment evidence or amounts")
        precondition(!String(decoding: data, as: UTF8.self).contains("amount"))
        let ember = directory.supporters.filter { directory.displayTier(for: $0) == 6 }
        precondition(ember.count == 5 && ember.allSatisfy { $0.color == .gold })
        let legacy = try JSONDecoder().decode(LegacyDirectory.self, from: data)
        let legacyGoldIDs = Set(legacy.supporters.filter { $0.color == .gold }.map(\.id))
        precondition(legacy.supporters.count == people.count && Set(ember.map(\.id)).isSubset(of: legacyGoldIDs))
        let styleIDs = object.removeValue(forKey: "ember_supporter_ids")
        let withoutStyles = try SupporterDirectory.decode(JSONSerialization.data(withJSONObject: object))
        precondition(withoutStyles.supporters.allSatisfy { withoutStyles.displayTier(for: $0) <= 5 })
        object["ember_supporter_ids"] = styleIDs

        object["future_optional_field"] = "ignored"
        _ = try SupporterDirectory.decode(JSONSerialization.data(withJSONObject: object))
        object["supporters"] = people + [people[0]]
        do { _ = try SupporterDirectory.decode(JSONSerialization.data(withJSONObject: object)); fatalError("Accepted duplicate identifiers") }
        catch SupporterDirectory.DirectoryError.invalid { }
        object["supporters"] = people
        object["schema_version"] = 1
        do { _ = try SupporterDirectory.decode(JSONSerialization.data(withJSONObject: object)); fatalError("Accepted legacy monetary schema") }
        catch SupporterDirectory.DirectoryError.invalid { }
        print("Supporter directory: public fields, colors, duplicate handling and schema compatibility passed.")
    }
}

private extension SupporterDirectory.Supporter.Color {
    static let allCasesForTest: [Self] = [.standard, .green, .blue, .purple, .gold]
}

private struct LegacyDirectory: Decodable {
    struct Supporter: Decodable {
        enum Color: String, Decodable { case standard, green, blue, purple, gold }
        let id: String
        let name: String
        let color: Color
    }
    let supporters: [Supporter]
}
