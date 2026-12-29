import Foundation

/// Chinese is the fallback for unsupported languages and non-app test hosts.
public enum CarWithinLanguage {
    static let argumentPattern = try! NSRegularExpression(pattern: #"\{([0-9]+)\}"#)

    private static let preferredLanguage = Bundle.main.preferredLocalizations.first
    private static let englishBundle = Bundle.main.path(forResource: "en", ofType: "lproj").flatMap(Bundle.init(path:))

    public static var isEnglish: Bool {
        // The receiver page and release summaries currently have English and Simplified Chinese editions.
        ["en", "it", "ja"].contains { preferredLanguage?.hasPrefix($0) == true }
    }

    static func localizedFormat(_ key: String) -> String {
        let value = Bundle.main.localizedString(forKey: key, value: key, table: nil)
        guard preferredLanguage?.hasPrefix("ja") == true, value == key else { return value }
        return englishBundle?.localizedString(forKey: key, value: key, table: nil) ?? key
    }
}

/// Expand numbered arguments in one pass so user content containing {1} stays intact.
public func CWL(_ key: String, _ arguments: [String] = []) -> String {
    let format = CarWithinLanguage.localizedFormat(key)
    guard !arguments.isEmpty else { return format }
    let expression = CarWithinLanguage.argumentPattern
    var result = format
    for match in expression.matches(in: format, range: NSRange(format.startIndex..., in: format)).reversed() {
        guard let range = Range(match.range(at: 1), in: format),
              let index = Int(format[range]), arguments.indices.contains(index - 1),
              let whole = Range(match.range, in: result) else { continue }
        result.replaceSubrange(whole, with: arguments[index - 1])
    }
    return result
}
