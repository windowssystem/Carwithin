import Foundation

/// App-wide diagnostic log store backed by `Documents/Diagnostics`.
/// Keeps a short rolling log and retains more history in Debug Mode. Excluded from backups.
enum LocalDiagnosticLog {
    private static let store = DiagnosticLogStore(
        directory: FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("Diagnostics", isDirectory: true),
        keepsBasicLog: true
    )

    static var isDebugModeEnabled: Bool {
        get { store.isDebugModeEnabled }
        set { store.isDebugModeEnabled = newValue }
    }

    static func append(_ line: String, completion: (() -> Void)? = nil) {
        store.append(line, completion: completion)
    }

    static func storageSummary() -> DiagnosticLogStore.StorageSummary {
        store.storageSummary()
    }

    static func listFiles() -> [DiagnosticLogStore.LogFile] {
        store.listFiles()
    }

    static func readPreview(of fileURL: URL, completion: @escaping (DiagnosticLogStore.ContentPreview?) -> Void) {
        store.readPreview(of: fileURL, completion: completion)
    }

    // Hardware identifier only. The user's device name and serial number are private.
    static let environment: String = {
        var system = utsname()
        uname(&system)
        let hardware = withUnsafeBytes(of: &system.machine) {
            String(decoding: $0.prefix { $0 != 0 }, as: UTF8.self)
        }
        let version = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "?"
        let build = Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? "?"
        let platform = hardware.hasPrefix("iPad") ? "iPadOS" : "iOS"
        return "CarWithin \(version)（构建 \(build)） · 设备型号 \(hardware) · \(platform) \(ProcessInfo.processInfo.operatingSystemVersionString)"
    }()
    static var environmentHeader: String {
        "===== 导出时的设备信息 =====\n" + environment + "\n" + ISO8601DateFormatter().string(from: Date()) + "\n\n"
    }

    static var header: String { environmentHeader + ProjectionJournal.exportSummary() }

    static func export(only file: URL? = nil, completion: @escaping (URL?) -> Void) {
        store.exportForSharing(only: file, header: file == nil ? header : environmentHeader, completion: completion)
    }

    static func exportTransientLines(_ lines: [String], completion: @escaping (URL?) -> Void) {
        store.exportTransientLines(lines, header: header, completion: completion)
    }

    static func clear(_ completion: (() -> Void)? = nil) {
        store.clear(completion: completion)
    }
}
