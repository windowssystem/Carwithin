import Foundation

/// Stores bounded diagnostic logs for manual export.
public final class DiagnosticLogStore {
    public struct LogFile: Equatable {
        public let url: URL
        public let name: String
        public let sizeBytes: Int64
        public let modifiedAt: Date
    }

    public struct StorageSummary: Equatable {
        public let totalBytes: Int64
        public let fileCount: Int
    }

    public struct ContentPreview: Equatable {
        public let text: String
        public let totalBytes: Int64
        public let isTruncated: Bool
    }

    public static let debugModeDefaultsKey = "debugModeEnabled"
    public static let defaultPreviewMaxBytes = 512 * 1024
    private static let debugFileCount = 4
    private static let debugFileBytes: UInt64 = 4 * 1024 * 1024
    private static let basicFileBytes: UInt64 = 512 * 1024

    private static let redactionRegex = try! NSRegularExpression(
        pattern: #"((?:password|pwd|privateKey|pairingKey)"?\s*[=:]\s*)(?:"(?:\\.|[^"\\])*"|[^\s,}]+)"#,
        options: [.caseInsensitive]
    )

    public let directory: URL
    private let userDefaults: UserDefaults
    private let calendar: Calendar
    private let keepsBasicLog: Bool
    private let queue = DispatchQueue(label: "CarWithin.diagnostic-log", qos: .utility)
    private var lastPrunedDebugFile: URL?

    public init(directory: URL, userDefaults: UserDefaults = .standard, calendar: Calendar = .current,
                keepsBasicLog: Bool = false) {
        self.directory = directory
        self.userDefaults = userDefaults
        self.calendar = calendar
        self.keepsBasicLog = keepsBasicLog
    }

    public var isDebugModeEnabled: Bool {
        get { userDefaults.bool(forKey: Self.debugModeDefaultsKey) }
        set { userDefaults.set(newValue, forKey: Self.debugModeDefaultsKey) }
    }

    /// Appends to the daily debug log or, when configured, the smaller basic log.
    public func append(_ line: String, date: Date = Date(), completion: (() -> Void)? = nil) {
        let debug = isDebugModeEnabled
        guard debug || keepsBasicLog else {
            if let completion { DispatchQueue.main.async(execute: completion) }
            return
        }
        queue.async {
            defer {
                if let completion { DispatchQueue.main.async(execute: completion) }
            }
            do {
                var folder = self.directory
                try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
                var values = URLResourceValues()
                values.isExcludedFromBackup = true
                try? folder.setResourceValues(values)

                let name = debug ? Self.fileName(for: date, calendar: self.calendar) : "current.log"
                let file = folder.appendingPathComponent(name)
                let clean = Self.redactCredentials(in: line)
                let limit = debug ? Self.debugFileBytes : Self.basicFileBytes
                let message = debug ? clean : String(clean.prefix(8192))
                let bytes = message.utf8.count < limit ? Data((message + "\n").utf8)
                    : Data("[Diagnostic entry exceeded the file size limit]\n".utf8)
                try self.append(bytes, to: file, limit: limit)
                if debug, self.lastPrunedDebugFile != file {
                    let older = self.enumerateFiles().filter { Self.isDebugFile($0.name) && $0.name != name }
                        .sorted { $0.name > $1.name }
                    for entry in older.dropFirst(Self.debugFileCount - 1) {
                        try FileManager.default.removeItem(at: entry.url)
                    }
                    self.lastPrunedDebugFile = file
                }
            } catch {
                // Diagnostics must not interrupt a CarPlay projection session.
            }
        }
    }

    private func append(_ bytes: Data, to file: URL, limit: UInt64) throws {
        guard FileManager.default.fileExists(atPath: file.path) else {
            try Self.write(bytes, to: file)
            return
        }
        let handle = try FileHandle(forUpdating: file)
        defer { try? handle.close() }
        let size = try handle.seekToEnd()
        if size + UInt64(bytes.count) <= limit {
            try handle.write(contentsOf: bytes)
            return
        }
        let keep = min(size, min(limit / 2, limit - UInt64(bytes.count)))
        try handle.seek(toOffset: size - keep)
        var tail = try handle.read(upToCount: Int(keep)) ?? Data()
        if size > keep {
            if let newline = tail.firstIndex(of: 0x0A) {
                tail.removeSubrange(tail.startIndex...newline)
            } else {
                tail.removeAll()
            }
        }
        tail.append(bytes)
        try Self.write(tail, to: file)
    }

    private static func write(_ bytes: Data, to file: URL) throws {
        #if os(iOS)
        try bytes.write(to: file, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
        #else
        try bytes.write(to: file, options: [.atomic])
        #endif
    }

    /// Returns total disk usage and file count of stored diagnostic logs.
    public func storageSummary() -> StorageSummary {
        queue.sync {
            let files = enumerateFiles()
            let total = files.reduce(Int64(0)) { $0 + $1.sizeBytes }
            return StorageSummary(totalBytes: total, fileCount: files.count)
        }
    }

    /// Lists stored log files ordered newest first.
    public func listFiles() -> [LogFile] {
        queue.sync { enumerateFiles() }
    }

    /// Reads up to `maxBytes` from the tail of `fileURL` on the store queue for responsive UI display.
    public func readPreview(
        of fileURL: URL,
        maxBytes: Int = DiagnosticLogStore.defaultPreviewMaxBytes,
        completion: @escaping (ContentPreview?) -> Void
    ) {
        queue.async {
            let preview = self.readPreviewSync(of: fileURL, maxBytes: maxBytes)
            DispatchQueue.main.async { completion(preview) }
        }
    }

    /// A header always uses an export copy, even for one stored file.
    public func exportForSharing(
        only selectedURL: URL? = nil,
        header: String = "",
        temporaryDirectory: URL = FileManager.default.temporaryDirectory,
        completion: @escaping (URL?) -> Void
    ) {
        queue.async {
            // FileManager can return a URL relative to the enumerated directory.
            // Match its path, and only ever read files from our own listing.
            let files = self.enumerateFiles().filter { file in
                guard let selectedURL else { return true }
                return selectedURL.isFileURL && file.url.standardizedFileURL.path == selectedURL.standardizedFileURL.path
            }
            guard !files.isEmpty else {
                DispatchQueue.main.async { completion(nil) }
                return
            }
            if files.count == 1 && header.isEmpty {
                DispatchQueue.main.async { completion(files[0].url) }
                return
            }
            let chronological = files.reversed()
            let exportURL = temporaryDirectory.appendingPathComponent("CarWithin-diagnostics.txt")
            do {
                try FileManager.default.createDirectory(at: temporaryDirectory, withIntermediateDirectories: true)
                try Data().write(to: exportURL, options: .atomic)
                let output = try FileHandle(forWritingTo: exportURL)
                defer { try? output.close() }
                try output.write(contentsOf: Data(Self.redactCredentials(in: header).utf8))
                for (index, file) in chronological.enumerated() {
                    if index > 0 { try output.write(contentsOf: Data("\n".utf8)) }
                    try output.write(contentsOf: Data("===== \(file.name) =====\n".utf8))
                    try Self.streamFile(from: file.url, to: output)
                }
                DispatchQueue.main.async { completion(exportURL) }
            } catch {
                DispatchQueue.main.async { completion(nil) }
            }
        }
    }

    /// Exports transient in-memory lines to a temporary file for sharing when no stored logs exist.
    public func exportTransientLines(
        _ lines: [String],
        header: String = "",
        temporaryDirectory: URL = FileManager.default.temporaryDirectory,
        completion: @escaping (URL?) -> Void
    ) {
        queue.async {
            guard !lines.isEmpty else {
                DispatchQueue.main.async { completion(nil) }
                return
            }
            let content = Self.redactCredentials(in: header) + lines.map(Self.redactCredentials).joined(separator: "\n") + "\n"
            let url = temporaryDirectory.appendingPathComponent("CarWithin-diagnostics.txt")
            do {
                try FileManager.default.createDirectory(at: temporaryDirectory, withIntermediateDirectories: true)
                try Data(content.utf8).write(to: url, options: .atomic)
                DispatchQueue.main.async { completion(url) }
            } catch {
                DispatchQueue.main.async { completion(nil) }
            }
        }
    }

    /// Deletes all stored log files and removes the diagnostics directory.
    public func clear(completion: (() -> Void)? = nil) {
        queue.async {
            for file in self.enumerateFiles() { try? FileManager.default.removeItem(at: file.url) }
            self.lastPrunedDebugFile = nil
            if (try? FileManager.default.contentsOfDirectory(atPath: self.directory.path).isEmpty) == true {
                try? FileManager.default.removeItem(at: self.directory)
            }
            if let completion { DispatchQueue.main.async(execute: completion) }
        }
    }

    public static func formatByteCount(_ bytes: Int64) -> String {
        if bytes <= 0 { return CWL("0 字节") }
        return ByteCountFormatter.string(fromByteCount: bytes, countStyle: .file)
    }

    public static func fileName(for date: Date, calendar: Calendar = .current) -> String {
        let components = calendar.dateComponents([.year, .month, .day], from: date)
        let year = components.year ?? 1970
        let month = components.month ?? 1
        let day = components.day ?? 1
        return String(format: "CarWithin-%04d-%02d-%02d.txt", year, month, day)
    }

    private func enumerateFiles() -> [LogFile] {
        guard let urls = try? FileManager.default.contentsOfDirectory(
            at: directory,
            includingPropertiesForKeys: [.isRegularFileKey, .fileSizeKey, .contentModificationDateKey],
            options: [.skipsHiddenFiles]
        ) else {
            return []
        }
        var files: [LogFile] = []
        for url in urls {
            let name = url.lastPathComponent
            guard Self.isDebugFile(name) || name == "current.log" || name == "previous.log" else { continue }
            guard let values = try? url.resourceValues(forKeys: [.isRegularFileKey, .fileSizeKey, .contentModificationDateKey]),
                  values.isRegularFile == true else { continue }
            let size = Int64(values.fileSize ?? 0)
            let modified = values.contentModificationDate ?? .distantPast
            files.append(LogFile(url: url, name: url.lastPathComponent, sizeBytes: size, modifiedAt: modified))
        }
        return files.sorted {
            if $0.modifiedAt != $1.modifiedAt { return $0.modifiedAt > $1.modifiedAt }
            return $0.name > $1.name
        }
    }

    private static func isDebugFile(_ name: String) -> Bool {
        name.range(of: #"^CarWithin-[0-9]{4}-[0-9]{2}-[0-9]{2}\.txt$"#, options: .regularExpression) != nil
    }

    private func readPreviewSync(of fileURL: URL, maxBytes: Int) -> ContentPreview? {
        guard let handle = try? FileHandle(forReadingFrom: fileURL) else { return nil }
        defer { try? handle.close() }
        do {
            let totalOffset = try handle.seekToEnd()
            let totalBytes = Int64(totalOffset)
            let limit = UInt64(max(1, maxBytes))
            if totalOffset <= limit {
                try handle.seek(toOffset: 0)
                let data = try handle.readToEnd() ?? Data()
                return ContentPreview(text: String(decoding: data, as: UTF8.self), totalBytes: totalBytes, isTruncated: false)
            }
            try handle.seek(toOffset: totalOffset - limit)
            var data = try handle.readToEnd() ?? Data()
            if let newlineIndex = data.firstIndex(of: 0x0A), data.index(after: newlineIndex) < data.endIndex {
                data = data[data.index(after: newlineIndex)...]
            } else {
                // Drop leading UTF-8 continuation bytes (10xxxxxx) if the cut happened mid-character.
                while let first = data.first, (first & 0xC0) == 0x80 {
                    data.removeFirst()
                }
            }
            return ContentPreview(text: String(decoding: data, as: UTF8.self), totalBytes: totalBytes, isTruncated: true)
        } catch {
            return nil
        }
    }

    private static func streamFile(from sourceURL: URL, to destination: FileHandle) throws {
        let input = try FileHandle(forReadingFrom: sourceURL)
        defer { try? input.close() }
        let chunkSize = 64 * 1024
        while true {
            guard let chunk = try input.read(upToCount: chunkSize), !chunk.isEmpty else { break }
            try destination.write(contentsOf: chunk)
        }
    }

    public static func redactCredentials(in line: String) -> String {
        let range = NSRange(line.startIndex..., in: line)
        return redactionRegex.stringByReplacingMatches(in: line, range: range, withTemplate: "$1<redacted>")
    }
}
