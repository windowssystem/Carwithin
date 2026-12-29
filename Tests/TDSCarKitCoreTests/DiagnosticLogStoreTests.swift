import XCTest
@testable import TDSCarKitCore

final class DiagnosticLogStoreTests: XCTestCase {
    private var tempRoot: URL!
    private var logDirectory: URL!
    private var suiteName: String!
    private var defaults: UserDefaults!
    private var store: DiagnosticLogStore!

    override func setUp() {
        super.setUp()
        tempRoot = FileManager.default.temporaryDirectory.appendingPathComponent("DiagnosticLogStoreTests-\(UUID().uuidString)", isDirectory: true)
        logDirectory = tempRoot.appendingPathComponent("Diagnostics", isDirectory: true)
        suiteName = "DiagnosticLogStoreTests.\(UUID().uuidString)"
        defaults = UserDefaults(suiteName: suiteName)!
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(secondsFromGMT: 0)!
        store = DiagnosticLogStore(directory: logDirectory, userDefaults: defaults, calendar: calendar)
    }

    override func tearDown() {
        defaults.removePersistentDomain(forName: suiteName)
        try? FileManager.default.removeItem(at: tempRoot)
        super.tearDown()
    }

    func testDisabledDebugModeDoesNotPersistLogsToStorage() {
        XCTAssertFalse(store.isDebugModeEnabled)
        let done = expectation(description: "append skipped")
        store.append("should not be stored") {
            done.fulfill()
        }
        wait(for: [done], timeout: 2)

        XCTAssertFalse(FileManager.default.fileExists(atPath: logDirectory.path))
        XCTAssertEqual(store.storageSummary(), .init(totalBytes: 0, fileCount: 0))
        XCTAssertTrue(store.listFiles().isEmpty)
        XCTAssertEqual(DiagnosticLogStore.formatByteCount(0), "0 字节")
    }

    func testEnabledDebugModeRetainsCompleteEntriesWithinQuota() throws {
        store.isDebugModeEnabled = true
        let day1 = Date(timeIntervalSince1970: 1_796_256_000) // 2026-12-03T00:00:00Z
        let longPayload = String(repeating: "A", count: 12_000)
        let largeBlock = String(repeating: "B", count: 600_000)

        let write1 = expectation(description: "write1")
        let write2 = expectation(description: "write2")
        let write3 = expectation(description: "write3")
        store.append(#"first line password=secret123 {"pairingKey":"space secret"}"#, date: day1) { write1.fulfill() }
        store.append(longPayload, date: day1) { write2.fulfill() }
        store.append(largeBlock, date: day1) { write3.fulfill() }
        wait(for: [write1, write2, write3], timeout: 5)

        let summary = store.storageSummary()
        XCTAssertEqual(summary.fileCount, 1)
        XCTAssertGreaterThan(summary.totalBytes, 600_000)

        let files = store.listFiles()
        XCTAssertEqual(files.count, 1)
        XCTAssertEqual(files[0].name, "CarWithin-2026-12-03.txt")

        let content = try String(contentsOf: files[0].url, encoding: .utf8)
        XCTAssertTrue(content.contains("first line password=<redacted>"))
        XCTAssertFalse(content.contains("secret123"))
        XCTAssertFalse(content.contains("space secret"))
        XCTAssertTrue(content.contains(longPayload))
        XCTAssertTrue(content.contains(largeBlock))

        let previewExp = expectation(description: "readPreview")
        store.readPreview(of: files[0].url, maxBytes: 16_384) { preview in
            XCTAssertNotNil(preview)
            XCTAssertTrue(preview?.isTruncated == true)
            XCTAssertEqual(preview?.totalBytes, summary.totalBytes)
            XCTAssertFalse(preview?.text.isEmpty ?? true)
            previewExp.fulfill()
        }
        wait(for: [previewExp], timeout: 2)
    }

    func testDebugRetentionKeepsRecentEntriesAndFourDailyFiles() throws {
        store.isDebugModeEnabled = true
        let firstDay = Date(timeIntervalSince1970: 1_796_256_000)
        for day in 0..<5 {
            store.append("day \(day)", date: firstDay.addingTimeInterval(Double(day) * 86_400))
        }
        let today = firstDay.addingTimeInterval(4 * 86_400)
        let payload = String(repeating: "測", count: 340_000)
        for index in 0..<6 {
            store.append("entry \(index): " + payload, date: today)
        }
        let files = store.listFiles()
        XCTAssertEqual(files.count, 4)
        XCTAssertFalse(files.contains { $0.name == DiagnosticLogStore.fileName(for: firstDay) })
        let latest = try XCTUnwrap(files.first)
        XCTAssertLessThanOrEqual(latest.sizeBytes, 4 * 1024 * 1024)
        let contents = try String(contentsOf: latest.url, encoding: .utf8)
        XCTAssertTrue(contents.hasPrefix("entry "))
        XCTAssertTrue(contents.contains("entry 5: " + payload))
    }

    func testBasicRollingLogRemainsAvailableAfterDebugModeIsDisabled() {
        let basicStore = DiagnosticLogStore(directory: logDirectory, userDefaults: defaults, keepsBasicLog: true)
        basicStore.append("retained before debug mode")
        XCTAssertEqual(basicStore.listFiles().map(\.name), ["current.log"])
        basicStore.isDebugModeEnabled = true
        basicStore.append("debug entry")
        basicStore.isDebugModeEnabled = false
        basicStore.append("retained after debug mode")
        XCTAssertEqual(basicStore.storageSummary().fileCount, 2)
    }

    func testDisablingDebugModeStopsWritingWhilePreservingExistingUntilCleared() {
        store.isDebugModeEnabled = true
        let day1 = Date(timeIntervalSince1970: 1_796_256_000)

        let write1 = expectation(description: "write1")
        store.append("captured while enabled", date: day1) { write1.fulfill() }
        wait(for: [write1], timeout: 2)
        let initialBytes = store.storageSummary().totalBytes
        XCTAssertGreaterThan(initialBytes, 0)

        store.isDebugModeEnabled = false
        let write2 = expectation(description: "write2")
        store.append("must not be saved after disabling", date: day1) { write2.fulfill() }
        wait(for: [write2], timeout: 2)
        XCTAssertEqual(store.storageSummary().totalBytes, initialBytes)

        let clearExp = expectation(description: "clear")
        store.clear { clearExp.fulfill() }
        wait(for: [clearExp], timeout: 2)
        XCTAssertEqual(store.storageSummary(), .init(totalBytes: 0, fileCount: 0))
        XCTAssertFalse(FileManager.default.fileExists(atPath: logDirectory.path))
    }

    func testExportForSharingSingleAndMultipleFiles() throws {
        store.isDebugModeEnabled = true
        let day1 = Date(timeIntervalSince1970: 1_796_169_600) // 2026-12-02
        let day2 = Date(timeIntervalSince1970: 1_796_256_000) // 2026-12-03

        let w1 = expectation(description: "w1")
        store.append("day one entry", date: day1) { w1.fulfill() }
        wait(for: [w1], timeout: 2)

        let exportOne = expectation(description: "exportOne")
        store.exportForSharing(temporaryDirectory: tempRoot) { url in
            XCTAssertEqual(url?.lastPathComponent, "CarWithin-2026-12-02.txt")
            exportOne.fulfill()
        }
        wait(for: [exportOne], timeout: 2)

        let header = "CarWithin 1.3.0 (31) · iPhone18,2 · iOS 27.2.1\n"
        let withHeader = expectation(description: "export with metadata")
        store.exportForSharing(header: header, temporaryDirectory: tempRoot) { url in
            XCTAssertTrue(url.flatMap { try? String(contentsOf: $0) }?.hasPrefix(header) == true)
            withHeader.fulfill()
        }
        wait(for: [withHeader], timeout: 2)
        let transient = expectation(description: "transient metadata")
        store.exportTransientLines(["fallback"], header: header, temporaryDirectory: tempRoot) { url in
            XCTAssertEqual(url.flatMap { try? String(contentsOf: $0) }, header + "fallback\n")
            transient.fulfill()
        }
        wait(for: [transient], timeout: 2)
        let w2 = expectation(description: "w2")
        store.append("day two entry", date: day2) { w2.fulfill() }
        wait(for: [w2], timeout: 2)

        let firstFile = store.directory.appendingPathComponent("CarWithin-2026-12-02.txt")
        let selected = expectation(description: "one selected day with environment")
        store.exportForSharing(only: firstFile, header: header, temporaryDirectory: tempRoot) { url in
            let text = url.flatMap { try? String(contentsOf: $0) } ?? ""
            XCTAssertTrue(text.hasPrefix(header))
            XCTAssertTrue(text.contains("day one entry"))
            XCTAssertFalse(text.contains("day two entry"))
            XCTAssertFalse((try? String(contentsOf: firstFile))?.contains(header) ?? true)
            selected.fulfill()
        }
        wait(for: [selected], timeout: 2)
        let missing = expectation(description: "never substitute all files for a missing day")
        store.exportForSharing(only: tempRoot.appendingPathComponent("missing.log"), header: header) { url in
            XCTAssertNil(url)
            missing.fulfill()
        }
        wait(for: [missing], timeout: 2)

        let exportAll = expectation(description: "exportAll")
        var exportedURL: URL?
        store.exportForSharing(header: header, temporaryDirectory: tempRoot) { url in
            exportedURL = url
            exportAll.fulfill()
        }
        wait(for: [exportAll], timeout: 2)

        let combined = try String(contentsOf: XCTUnwrap(exportedURL), encoding: .utf8)
        XCTAssertTrue(combined.hasPrefix(header))
        XCTAssertEqual(combined.components(separatedBy: header).count, 2)
        let firstIdx = try XCTUnwrap(combined.range(of: "day one entry")).lowerBound
        let secondIdx = try XCTUnwrap(combined.range(of: "day two entry")).lowerBound
        XCTAssertLessThan(firstIdx, secondIdx)
    }
}
