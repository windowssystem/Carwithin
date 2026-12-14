// SPDX-License-Identifier: GPL-3.0-or-later
import CoreBluetooth
import Foundation
import Security

// MARK: - Keychain Storage for Optional V2 dkInfo Token

enum YadeaBLETokenStore {
    private static let service = "CarWithin.yadea.ble.dkInfo"
    private static let account = "default"

    static func load() -> String {
        let query: [CFString: Any] = [
            kSecClass: kSecClassGenericPassword,
            kSecAttrService: service,
            kSecAttrAccount: account,
            kSecReturnData: true,
            kSecMatchLimit: kSecMatchLimitOne
        ]
        var result: AnyObject?
        guard SecItemCopyMatching(query as CFDictionary, &result) == errSecSuccess,
              let data = result as? Data else { return "" }
        return String(decoding: data, as: UTF8.self)
    }

    static func save(_ token: String) {
        let trimmed = token.trimmingCharacters(in: .whitespacesAndNewlines)
        let query: [CFString: Any] = [
            kSecClass: kSecClassGenericPassword,
            kSecAttrService: service,
            kSecAttrAccount: account
        ]
        SecItemDelete(query as CFDictionary)
        guard !trimmed.isEmpty else { return }
        var item = query
        item[kSecValueData] = Data(trimmed.utf8)
        item[kSecAttrAccessible] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        SecItemAdd(item as CFDictionary, nil)
    }
}

// MARK: - Persistent CSV Telemetry Recorder

final class YadeaTelemetryRecorder {
    private let queue = DispatchQueue(label: "CarWithin.yadea-telemetry-io", qos: .utility)
    private let baseDirectory: URL
    private let maxSessionFiles = 20
    private let maxTotalBytes: Int64 = 10 * 1024 * 1024
    private let isoFormatter: ISO8601DateFormatter = {
        let f = ISO8601DateFormatter()
        f.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return f
    }()
    private let fileNameFormatter: DateFormatter = {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.dateFormat = "yyyyMMdd-HHmmss"
        return f
    }()
    private var activeFileURL: URL?
    private var sessionCounter = 0
    private var lastRawHex = ""
    private var lastWriteUptime: TimeInterval?
    private(set) var recordedCount: Int = 0
    private(set) var activeBytes: Int64 = 0

    static var defaultDirectory: URL {
        FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("YadeaTelemetry", isDirectory: true)
    }

    init(directory: URL = YadeaTelemetryRecorder.defaultDirectory) {
        self.baseDirectory = directory
    }

    func startNewSession() {
        queue.async {
            self.activeFileURL = nil
            self.lastRawHex = ""
            self.lastWriteUptime = nil
        }
    }

    func record(_ sample: YadeaTelemetrySample, onUpdate: ((Int, Int64) -> Void)? = nil) {
        queue.async {
            autoreleasepool {
                let now = sample.uptime
                // Deduplicate identical frames within 1 second; cap burst writes to ~5 Hz.
                if let last = self.lastWriteUptime {
                    if sample.rawHex == self.lastRawHex, now - last < 1.0 {
                        return
                    }
                    if now - last < 0.18 {
                        return
                    }
                }
                self.lastRawHex = sample.rawHex
                self.lastWriteUptime = now

                do {
                    let file = try self.ensureActiveFile()
                    let row = sample.csvRow(isoFormatter: self.isoFormatter) + "\n"
                    let data = Data(row.utf8)
                    let handle = try FileHandle(forWritingTo: file)
                    defer { try? handle.close() }
                    try handle.seekToEnd()
                    try handle.write(contentsOf: data)
                    self.recordedCount += 1
                    self.activeBytes += Int64(data.count)
                    let count = self.recordedCount
                    let bytes = self.activeBytes
                    if let onUpdate {
                        DispatchQueue.main.async { onUpdate(count, bytes) }
                    }
                } catch {
                    // Recording failures must never disturb BLE telemetry or projection.
                }
            }
        }
    }

    func refreshStats(_ completion: @escaping (Int, Int64, Int) -> Void) {
        queue.async {
            autoreleasepool {
                let files = self.listSessionFiles()
                let totalBytes = files.reduce(Int64(0)) { sum, url in
                    sum + Int64((try? url.resourceValues(forKeys: [.fileSizeKey]))?.fileSize ?? 0)
                }
                let count = self.recordedCount
                let fileCount = files.count
                DispatchQueue.main.async { completion(count, totalBytes, fileCount) }
            }
        }
    }

    /// Streams saved session CSVs into a temporary combined CSV file without loading all files into RAM.
    func exportCSV(completionQueue: DispatchQueue = .main, _ completion: @escaping (URL?) -> Void) {
        queue.async {
            let resultURL: URL? = autoreleasepool {
                let files = self.listSessionFiles()
                guard !files.isEmpty else { return nil }
                let outURL = FileManager.default.temporaryDirectory
                    .appendingPathComponent("CarWithin-yadea-telemetry-\(self.fileNameFormatter.string(from: Date())).csv")
                do {
                    try? FileManager.default.removeItem(at: outURL)
                    if files.count == 1 {
                        try FileManager.default.copyItem(at: files[0], to: outURL)
                        return outURL
                    }
                    let headerData = Data((YadeaTelemetrySample.csvHeader + "\n").utf8)
                    try headerData.write(to: outURL, options: .atomic)
                    let writer = try FileHandle(forWritingTo: outURL)
                    defer { try? writer.close() }
                    try writer.seekToEnd()

                    let chunkSize = 32 * 1024
                    for file in files {
                        guard let reader = try? FileHandle(forReadingFrom: file) else { continue }
                        defer { try? reader.close() }
                        var skippedHeader = false
                        while true {
                            let chunk = autoreleasepool { reader.readData(ofLength: chunkSize) }
                            if chunk.isEmpty { break }
                            if !skippedHeader {
                                skippedHeader = true
                                if let newlineIdx = chunk.firstIndex(of: 0x0A) {
                                    let firstLine = String(decoding: chunk[..<newlineIdx], as: UTF8.self)
                                    if firstLine.hasPrefix("timestamp_iso,") {
                                        let restStart = chunk.index(after: newlineIdx)
                                        if restStart < chunk.endIndex {
                                            try writer.write(contentsOf: chunk[restStart...])
                                        }
                                        continue
                                    }
                                }
                            }
                            try writer.write(contentsOf: chunk)
                        }
                    }
                    return outURL
                } catch {
                    try? FileManager.default.removeItem(at: outURL)
                    return nil
                }
            }
            completionQueue.async { completion(resultURL) }
        }
    }

    func clearAll(_ completion: @escaping () -> Void) {
        queue.async {
            autoreleasepool {
                for file in self.listSessionFiles() {
                    try? FileManager.default.removeItem(at: file)
                }
                self.activeFileURL = nil
                self.recordedCount = 0
                self.activeBytes = 0
                self.lastRawHex = ""
                self.lastWriteUptime = nil
            }
            DispatchQueue.main.async { completion() }
        }
    }

    private func ensureActiveFile() throws -> URL {
        if let existing = activeFileURL, FileManager.default.fileExists(atPath: existing.path) {
            return existing
        }
        var folder = baseDirectory
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try? folder.setResourceValues(values)
        pruneOldFiles()

        sessionCounter += 1
        let file = folder.appendingPathComponent("telemetry-\(fileNameFormatter.string(from: Date()))-\(sessionCounter).csv")
        let header = Data((YadeaTelemetrySample.csvHeader + "\n").utf8)
        try header.write(to: file, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
        activeFileURL = file
        activeBytes = Int64(header.count)
        return file
    }

    private func listSessionFiles() -> [URL] {
        guard let urls = try? FileManager.default.contentsOfDirectory(
            at: baseDirectory,
            includingPropertiesForKeys: [.fileSizeKey],
            options: [.skipsHiddenFiles]
        ) else { return [] }
        return urls
            .filter { $0.pathExtension.lowercased() == "csv" }
            .sorted { $0.lastPathComponent < $1.lastPathComponent }
    }

    private func pruneOldFiles() {
        var files = listSessionFiles()
        var total = files.reduce(Int64(0)) { sum, url in
            sum + Int64((try? url.resourceValues(forKeys: [.fileSizeKey]))?.fileSize ?? 0)
        }
        while files.count >= maxSessionFiles || total > maxTotalBytes {
            guard let oldest = files.first else { break }
            let sz = Int64((try? oldest.resourceValues(forKeys: [.fileSizeKey]))?.fileSize ?? 0)
            try? FileManager.default.removeItem(at: oldest)
            files.removeFirst()
            total = max(0, total - sz)
        }
    }
}

// MARK: - CoreBluetooth Client

final class YadeaVehicleBLEClient: NSObject, CBCentralManagerDelegate, CBPeripheralDelegate {
    enum Phase: String {
        case idle
        case scanning
        case connecting
        case discovering
        case authenticating
        case needsToken
        case ready
        case failed

        var title: String {
            switch self {
            case .idle: return "未连接"
            case .scanning: return "扫描中…"
            case .connecting: return "连接中…"
            case .discovering: return "发现服务中…"
            case .authenticating: return "鉴权中…"
            case .needsToken: return "需要 V2 dkInfo"
            case .ready: return "已连接 · 遥测中"
            case .failed: return "连接失败"
            }
        }
    }

    struct DiscoveredDevice {
        let id: UUID
        var name: String
        var rssi: Int
        var lastSeen: Date
        var manufacturerData: Data?
        var advertisedServices: [String]
        var macCandidates: [YadeaMACCandidate]

        var bestMAC: String? { macCandidates.first?.address }
        var derivedAP: YadeaAPProfile? { bestMAC.flatMap(YadeaProtocol.profileFromBLEMAC) }
    }

    struct DeviceInfo {
        var manufacturer: String?
        var firmwareVersion: String?
        var hardwareVersion: String?
        var softwareVersion: String?
    }

    private static let eventTimeFormatter: DateFormatter = {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.dateFormat = "HH:mm:ss"
        return f
    }()
    private static let yadeaAdvertisedServices: Set<String> = [
        YadeaVehicleBLEUUID.authService,
        YadeaVehicleBLEUUID.statusServiceV1,
        YadeaVehicleBLEUUID.statusServiceLegacy,
        YadeaVehicleBLEUUID.mainService
    ]
    private static let maxCachedDevices = 40

    private let defaults: UserDefaults
    private let recorder = YadeaTelemetryRecorder()
    private let assembler = YadeaBLEFrameAssembler()

    private var central: CBCentralManager?
    private var peripherals: [UUID: CBPeripheral] = [:]
    private var found: [UUID: DiscoveredDevice] = [:]
    private var activePeripheral: CBPeripheral?
    private var scanTimer: DispatchWorkItem?
    private var scanNotifyWork: DispatchWorkItem?
    private var pollTimer: Timer?
    private var reconnectWork: DispatchWorkItem?
    private var authReadWork: DispatchWorkItem?
    private var observers: [UUID: () -> Void] = [:]

    private var authRandKeyChar: CBCharacteristic?
    private var authNotifyChar: CBCharacteristic?
    private var statusNotifyChar: CBCharacteristic?
    private var statusWriteChar: CBCharacteristic?
    private var mainChar: CBCharacteristic?
    private var detectedProtocolVersion = 1

    private var pendingScan = false
    private var pendingConnectID: UUID?
    private var userInitiatedDisconnect = false
    private var authStarted = false
    private var activeHandshakeUsesV2 = false
    private var legacyRetryWithoutResponse = false
    private var authCompleted = false
    private var lastRandKey: Data?
    private var discoveredServiceUUIDs: [String] = []
    private var activeMACAddress: String?

    private(set) var phase: Phase = .idle
    private(set) var statusMessage = "未连接雅迪车辆蓝牙"
    private(set) var bluetoothStateText = "蓝牙待初始化"
    private(set) var connectedDeviceID: UUID?
    private(set) var connectedDeviceName: String?
    private(set) var authProfile: YadeaBLEAuthProfile?
    private(set) var authResponse: YadeaBLEAuthResponse?
    private(set) var randKeyHex: String?
    private(set) var deviceInfo = DeviceInfo()
    private(set) var latestSample: YadeaTelemetrySample?
    private(set) var receivedPacketCount = 0
    private(set) var recordedRowCount = 0
    private(set) var recordedTotalBytes: Int64 = 0
    private(set) var recordedFileCount = 0
    private(set) var eventLogs: [String] = []

    var showAllDevices: Bool {
        get { defaults.bool(forKey: "yadeaBLEShowAll") }
        set { defaults.set(newValue, forKey: "yadeaBLEShowAll"); notifyChange() }
    }
    var recordingEnabled: Bool {
        get { defaults.object(forKey: "yadeaBLERecording") as? Bool ?? true }
        set { defaults.set(newValue, forKey: "yadeaBLERecording"); notifyChange() }
    }
    var autoReconnectEnabled: Bool {
        get { defaults.object(forKey: "yadeaBLEAutoReconnect") as? Bool ?? true }
        set { defaults.set(newValue, forKey: "yadeaBLEAutoReconnect"); notifyChange() }
    }
    var savedDeviceID: UUID? {
        defaults.string(forKey: "yadeaBLEPeripheralID").flatMap(UUID.init(uuidString:))
    }
    var savedDeviceName: String {
        defaults.string(forKey: "yadeaBLEPeripheralName") ?? ""
    }
    var savedMACAddress: String {
        get { defaults.string(forKey: "yadeaBLEMAC") ?? "" }
        set {
            let trimmed = newValue.trimmingCharacters(in: .whitespacesAndNewlines)
            if trimmed.isEmpty {
                defaults.removeObject(forKey: "yadeaBLEMAC")
            } else {
                defaults.set(YadeaBLEMACExtractor.normalizedMAC(trimmed) ?? trimmed.uppercased(), forKey: "yadeaBLEMAC")
            }
            notifyChange()
        }
    }
    var savedDKInfo: String {
        get { YadeaBLETokenStore.load() }
        set { YadeaBLETokenStore.save(newValue); notifyChange() }
    }

    var onLog: ((String) -> Void)?

    var isScanning: Bool { central?.isScanning == true }
    var isConnected: Bool { activePeripheral?.state == .connected }

    var visibleDevices: [DiscoveredDevice] {
        found.values.filter { device in
            if showAllDevices { return true }
            if device.name.uppercased().hasPrefix("YD") { return true }
            return !Set(device.advertisedServices.map { $0.uppercased() }).isDisjoint(with: Self.yadeaAdvertisedServices)
        }.sorted { lhs, rhs in
            if lhs.id == connectedDeviceID { return true }
            if rhs.id == connectedDeviceID { return false }
            if lhs.id == savedDeviceID { return true }
            if rhs.id == savedDeviceID { return false }
            return lhs.rssi > rhs.rssi
        }
    }

    var derivedAPProfile: YadeaAPProfile? {
        let mac = activeMACAddress ?? (savedMACAddress.isEmpty ? nil : savedMACAddress)
        return mac.flatMap(YadeaProtocol.profileFromBLEMAC)
    }

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        super.init()
        refreshRecorderStats()
    }

    deinit {
        stopPolling()
        scanTimer?.cancel()
        scanNotifyWork?.cancel()
        reconnectWork?.cancel()
        authReadWork?.cancel()
        if central?.isScanning == true {
            central?.stopScan()
        }
        if let peripheral = activePeripheral {
            central?.cancelPeripheralConnection(peripheral)
        }
        observers.removeAll()
    }

    @discardableResult
    func addObserver(_ block: @escaping () -> Void) -> UUID {
        let token = UUID()
        observers[token] = block
        return token
    }

    func removeObserver(_ token: UUID) {
        observers.removeValue(forKey: token)
    }

    private func ensureCentral() -> CBCentralManager {
        if let central { return central }
        let manager = CBCentralManager(delegate: self, queue: .main)
        central = manager
        return manager
    }

    func startScan() {
        let manager = ensureCentral()
        reconnectWork?.cancel()
        reconnectWork = nil
        guard manager.state == .poweredOn else {
            pendingScan = true
            statusMessage = "等待蓝牙开启…"
            notifyChange()
            return
        }
        pendingScan = false
        found = found.filter { $0.key == connectedDeviceID }
        peripherals = peripherals.filter { $0.key == connectedDeviceID }
        scanTimer?.cancel()
        phase = isConnected ? phase : .scanning
        statusMessage = "正在扫描附近雅迪车辆蓝牙…"
        appendEvent("开始扫描 BLE 设备（12 秒）")
        manager.scanForPeripherals(withServices: nil, options: [CBCentralManagerScanOptionAllowDuplicatesKey: true])
        let work = DispatchWorkItem { [weak self] in
            self?.stopScan()
        }
        scanTimer = work
        DispatchQueue.main.asyncAfter(deadline: .now() + 12, execute: work)
        notifyChange()
    }

    func stopScan() {
        scanTimer?.cancel()
        scanTimer = nil
        scanNotifyWork?.cancel()
        scanNotifyWork = nil
        if central?.isScanning == true {
            central?.stopScan()
            appendEvent("扫描结束，发现 \(visibleDevices.count) 台匹配设备（缓存 \(found.count) 台）")
        }
        let keepIDs = Set(found.keys).union(connectedDeviceID.map { [$0] } ?? [])
        peripherals = peripherals.filter { keepIDs.contains($0.key) }
        if phase == .scanning {
            phase = .idle
            statusMessage = visibleDevices.isEmpty ? "未发现 YD 蓝牙设备，可开启「显示全部设备」重试" : "请选择车辆连接"
        }
        notifyChange()
    }

    func connect(to id: UUID, explicitMAC: String? = nil) {
        let manager = ensureCentral()
        userInitiatedDisconnect = false
        reconnectWork?.cancel()
        reconnectWork = nil

        let candidateMAC = explicitMAC?.trimmingCharacters(in: .whitespacesAndNewlines)
        let resolvedMAC = [candidateMAC, found[id]?.bestMAC, savedMACAddress]
            .compactMap { $0 }
            .compactMap(YadeaBLEMACExtractor.normalizedMAC)
            .first
        activeMACAddress = resolvedMAC
        if let resolvedMAC {
            savedMACAddress = resolvedMAC
        }

        if let name = found[id]?.name {
            defaults.set(id.uuidString, forKey: "yadeaBLEPeripheralID")
            defaults.set(name, forKey: "yadeaBLEPeripheralName")
            connectedDeviceName = name
        } else if id == savedDeviceID {
            connectedDeviceName = savedDeviceName
        }

        guard manager.state == .poweredOn else {
            pendingConnectID = id
            statusMessage = "等待蓝牙开启后连接…"
            notifyChange()
            return
        }

        let targetPeripheral: CBPeripheral?
        if let p = peripherals[id] {
            targetPeripheral = p
        } else if let retrieved = manager.retrievePeripherals(withIdentifiers: [id]).first {
            peripherals[id] = retrieved
            targetPeripheral = retrieved
        } else {
            targetPeripheral = nil
        }

        guard let peripheral = targetPeripheral else {
            phase = .failed
            statusMessage = "未找到该蓝牙设备，请先重新扫描"
            appendEvent("连接失败：未缓存该设备句柄，请先扫描")
            notifyChange()
            return
        }

        stopScan()
        resetSessionState(clearTelemetry: false)
        activePeripheral = peripheral
        connectedDeviceID = id
        phase = .connecting
        statusMessage = "正在连接 \(connectedDeviceName ?? peripheral.name ?? "雅迪车辆")…"
        appendEvent("发起连接：\(connectedDeviceName ?? peripheral.name ?? id.uuidString)，MAC=\(resolvedMAC ?? "未知")")
        recorder.startNewSession()
        manager.connect(peripheral, options: nil)
        notifyChange()
    }

    func reconnectSaved() {
        guard let id = savedDeviceID else {
            startScan()
            return
        }
        connect(to: id)
    }

    func disconnect() {
        userInitiatedDisconnect = true
        pendingConnectID = nil
        pendingScan = false
        reconnectWork?.cancel()
        reconnectWork = nil
        stopPolling()
        if let peripheral = activePeripheral, let central {
            appendEvent("主动断开 \(connectedDeviceName ?? peripheral.name ?? "雅迪车辆")")
            central.cancelPeripheralConnection(peripheral)
        }
        activePeripheral = nil
        connectedDeviceID = nil
        resetSessionState(clearTelemetry: false)
        phase = .idle
        statusMessage = "已断开车辆蓝牙"
        notifyChange()
    }

    func retryAuthentication(forceOffline: Bool = false) {
        guard let peripheral = activePeripheral, peripheral.state == .connected else {
            statusMessage = "请先连接车辆蓝牙"
            notifyChange()
            return
        }
        if let randKey = lastRandKey {
            performHandshake(peripheral: peripheral, randomKey: randKey, forceOffline: forceOffline)
        } else if let char = authRandKeyChar {
            appendEvent("重新读取 RandKey…")
            peripheral.readValue(for: char)
        } else {
            appendEvent("未找到鉴权特征，直接发送状态查询")
            beginTelemetryPolling(peripheral: peripheral)
        }
    }

    func queryStatusNow() {
        guard let peripheral = activePeripheral, peripheral.state == .connected else { return }
        sendStatusQuery(peripheral: peripheral, logPacket: true)
    }

    func exportTelemetryCSV(_ completion: @escaping (URL?) -> Void) {
        recorder.exportCSV(completion)
    }

    func clearTelemetryRecords(_ completion: @escaping () -> Void) {
        recorder.clearAll { [weak self] in
            self?.recordedRowCount = 0
            self?.recordedTotalBytes = 0
            self?.recordedFileCount = 0
            self?.appendEvent("已清空本地遥测 CSV 记录")
            self?.notifyChange()
            completion()
        }
    }

    func refreshRecorderStats() {
        recorder.refreshStats { [weak self] rows, bytes, files in
            guard let self else { return }
            self.recordedRowCount = rows
            self.recordedTotalBytes = bytes
            self.recordedFileCount = files
            self.notifyChange()
        }
    }

    // MARK: - Private Connection & Handshake Logic

    private func resetSessionState(clearTelemetry: Bool) {
        stopPolling()
        authReadWork?.cancel()
        authReadWork = nil
        authRandKeyChar = nil
        authNotifyChar = nil
        statusNotifyChar = nil
        statusWriteChar = nil
        mainChar = nil
        detectedProtocolVersion = 1
        authStarted = false
        activeHandshakeUsesV2 = false
        legacyRetryWithoutResponse = false
        authCompleted = false
        lastRandKey = nil
        discoveredServiceUUIDs = []
        authProfile = nil
        authResponse = nil
        randKeyHex = nil
        deviceInfo = DeviceInfo()
        assembler.reset()
        if clearTelemetry {
            latestSample = nil
            receivedPacketCount = 0
        }
    }

    private func beginAuthenticationIfReady() {
        guard !authStarted,
              let peripheral = activePeripheral,
              peripheral.state == .connected else { return }

        if let notify = statusNotifyChar, !notify.isNotifying,
           notify.properties.contains(.notify) || notify.properties.contains(.indicate) {
            peripheral.setNotifyValue(true, for: notify)
        }
        if let main = mainChar, !main.isNotifying,
           main.properties.contains(.notify) || main.properties.contains(.indicate) {
            peripheral.setNotifyValue(true, for: main)
        }

        guard let randChar = authRandKeyChar else {
            if statusNotifyChar != nil || statusWriteChar != nil {
                authStarted = true
                appendEvent("未发现 E7810B92 鉴权服务，尝试直接订阅并查询状态")
                beginTelemetryPolling(peripheral: peripheral)
            }
            return
        }

        authStarted = true
        phase = .authenticating
        statusMessage = "正在读取车端鉴权能力（RandKey）…"
        notifyChange()

        if let authNotify = authNotifyChar, !authNotify.isNotifying,
           authNotify.properties.contains(.notify) || authNotify.properties.contains(.indicate) {
            peripheral.setNotifyValue(true, for: authNotify)
        }

        authReadWork?.cancel()
        let work = DispatchWorkItem { [weak self, weak peripheral] in
            guard let self, let peripheral, self.activePeripheral === peripheral else { return }
            self.appendEvent("读取 RandKey (BEF8E7E0)…")
            peripheral.readValue(for: randChar)
        }
        authReadWork = work
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.45, execute: work)
    }

    private func performHandshake(peripheral: CBPeripheral, randomKey: Data, forceOffline: Bool = false) {
        lastRandKey = randomKey
        randKeyHex = YadeaBLEMACExtractor.hexString(randomKey, separator: " ")
        let profile = YadeaBLEAuthProfile.parse(randomKey: randomKey)
        authProfile = profile
        appendEvent("RandKey (\(randomKey.count)B): \(randKeyHex ?? "")")
        appendEvent("鉴权能力解析：\(profile.summaryText)")

        let mac = activeMACAddress ?? (savedMACAddress.isEmpty ? nil : savedMACAddress)
        guard let mac, YadeaBLEMACExtractor.normalizedMAC(mac) != nil else {
            phase = .failed
            statusMessage = "缺少车辆蓝牙 MAC 地址，请在下方手动输入后点「重试鉴权」"
            appendEvent("鉴权暂停：未识别出 12 位蓝牙 MAC 地址")
            notifyChange()
            return
        }
        activeMACAddress = YadeaBLEMACExtractor.normalizedMAC(mac)

        guard let randChar = authRandKeyChar else { return }

        if profile.authVersion2 && !forceOffline {
            if !profile.supportsV2TokenHandshake {
                activeHandshakeUsesV2 = false
                phase = .needsToken
                statusMessage = "车端要求刷写 SecretKey（flags=0x\(String(format: "%02X", profile.rawFlags))）"
                appendEvent("车端要求 SecretKey 刷写流程，已尝试直接监听状态通知")
                beginTelemetryPolling(peripheral: peripheral, markReady: false)
                notifyChange()
                return
            }

            let dkInfo = savedDKInfo.trimmingCharacters(in: .whitespacesAndNewlines)
            if dkInfo.isEmpty {
                activeHandshakeUsesV2 = false
                phase = .needsToken
                statusMessage = "车端要求 V2 云端 Token (dkInfo)；可填入 dkInfo 或点「强制尝试离线鉴权」"
                appendEvent("检测到 V2 Token 鉴权（未填写 dkInfo），先尝试静默查询状态以验证是否开放读取")
                beginTelemetryPolling(peripheral: peripheral, markReady: false)
                notifyChange()
                return
            }

            guard let encrypted = YadeaBLEHandshake.buildV2TokenEncryptedPacket(
                dkInfoHex: dkInfo,
                randomKey: randomKey,
                macAddress: mac,
                protocolVersion: detectedProtocolVersion
            ) else {
                activeHandshakeUsesV2 = false
                phase = .failed
                statusMessage = "V2 dkInfo 格式无效（需偶数位十六进制）"
                appendEvent("V2 握手帧构造失败：请检查 dkInfo 十六进制格式")
                notifyChange()
                return
            }
            activeHandshakeUsesV2 = true
            phase = .authenticating
            statusMessage = "正在写入 V2 Token 加密握手帧…"
            appendEvent("发送 V2 加密握手帧（32B，dkInfo 已脱敏）")
            writeData(encrypted, to: randChar, on: peripheral, preferResponse: true)
            notifyChange()
            return
        }

        // Offline Legacy Handshake (V1 / yd-ebike-helper)
        activeHandshakeUsesV2 = false
        let legacyProto = YadeaBLEHandshake.resolveLegacyProtocolVersion(randomKey: randomKey)
        guard let packet = YadeaBLEHandshake.buildLegacyAuthPacket(
            challenge: randomKey,
            macAddress: mac,
            protocolVersion: legacyProto
        ) else {
            phase = .failed
            statusMessage = "离线鉴权包构造失败"
            notifyChange()
            return
        }
        phase = .authenticating
        statusMessage = forceOffline ? "强制尝试离线鉴权中…" : "正在执行 V1 离线鉴权…"
        let preferResponse = !legacyRetryWithoutResponse
        appendEvent("发送离线鉴权帧（proto=\(legacyProto), \(packet.count)B, response=\(preferResponse)）：\(YadeaBLEMACExtractor.hexString(packet, separator: " "))")
        writeData(packet, to: randChar, on: peripheral, preferResponse: preferResponse)
        if !preferResponse || !randChar.properties.contains(.write) {
            completeAuthentication(peripheral: peripheral, note: "离线鉴权已写入（无回执模式）")
        }
        notifyChange()
    }

    private func completeAuthentication(peripheral: CBPeripheral, note: String) {
        authCompleted = true
        phase = .ready
        statusMessage = note
        appendEvent(note)
        beginTelemetryPolling(peripheral: peripheral, markReady: true)
        notifyChange()
    }

    private func beginTelemetryPolling(peripheral: CBPeripheral, markReady: Bool = true) {
        stopPolling()
        if markReady {
            phase = .ready
        }
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.25) { [weak self, weak peripheral] in
            guard let self, let peripheral, self.activePeripheral === peripheral, peripheral.state == .connected else { return }
            if let act = YadeaVehicleBLEFrame.activation0x34(protocolVersion: self.detectedProtocolVersion),
               let writeChar = self.statusWriteChar {
                self.appendEvent("发送初始化激活帧 (0x34, \(act.count)B)")
                self.writeData(act, to: writeChar, on: peripheral, preferResponse: false)
            }
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.25) { [weak self, weak peripheral] in
                guard let self, let peripheral, self.activePeripheral === peripheral, peripheral.state == .connected else { return }
                self.sendStatusQuery(peripheral: peripheral, logPacket: true)
            }
        }

        pollTimer = Timer.scheduledTimer(withTimeInterval: 2.0, repeats: true) { [weak self] _ in
            guard let self, let p = self.activePeripheral, p.state == .connected else { return }
            self.sendStatusQuery(peripheral: p, logPacket: false)
        }
    }

    private func stopPolling() {
        pollTimer?.invalidate()
        pollTimer = nil
    }

    private func sendStatusQuery(peripheral: CBPeripheral, logPacket: Bool) {
        guard let writeChar = statusWriteChar else { return }
        let frame = YadeaVehicleBLEFrame.statusQuery(protocolVersion: detectedProtocolVersion)
        if logPacket {
            appendEvent("查询整车状态（proto=\(detectedProtocolVersion), \(frame.count)B）")
        }
        writeData(frame, to: writeChar, on: peripheral, preferResponse: false)
    }

    private func writeData(_ data: Data, to characteristic: CBCharacteristic, on peripheral: CBPeripheral, preferResponse: Bool) {
        let canResponse = characteristic.properties.contains(.write)
        let canNoResponse = characteristic.properties.contains(.writeWithoutResponse)
        let type: CBCharacteristicWriteType
        if preferResponse && canResponse {
            type = .withResponse
        } else if canNoResponse {
            type = .withoutResponse
        } else {
            type = .withResponse
        }
        let maxLen = peripheral.maximumWriteValueLength(for: type)
        if data.count > maxLen {
            appendEvent("警告：写入 \(data.count)B 超过链路上限 \(maxLen)B")
        }
        peripheral.writeValue(data, for: characteristic, type: type)
    }

    private func handleTelemetryNotification(_ data: Data, characteristicUUID: String) {
        autoreleasepool {
            let frames = assembler.feed(data)
            guard !frames.isEmpty else { return }
            for frame in frames {
                receivedPacketCount += 1
                if receivedPacketCount <= 3 || receivedPacketCount % 50 == 0 {
                    let preview = YadeaBLEMACExtractor.hexString(frame.prefix(24), separator: " ")
                    appendEvent("RX #\(receivedPacketCount) (\(frame.count)B, \(characteristicUUID.prefix(8))): \(preview)…")
                }
                if let sample = YadeaTtpParser.parse(frame) {
                    latestSample = sample
                    if phase != .ready {
                        phase = .ready
                    }
                    statusMessage = sample.compactSummary
                    if recordingEnabled {
                        recorder.record(sample) { [weak self] rows, bytes in
                            guard let self else { return }
                            self.recordedRowCount = rows
                            self.recordedTotalBytes = max(self.recordedTotalBytes, bytes)
                            self.notifyChange()
                        }
                    }
                }
            }
            notifyChange()
        }
    }

    private func scheduleReconnectIfNeeded() {
        guard autoReconnectEnabled, !userInitiatedDisconnect, let id = savedDeviceID else { return }
        reconnectWork?.cancel()
        let work = DispatchWorkItem { [weak self] in
            guard let self, !self.userInitiatedDisconnect, !self.isConnected else { return }
            self.appendEvent("尝试自动重连上次雅迪车辆…")
            self.connect(to: id)
        }
        reconnectWork = work
        DispatchQueue.main.asyncAfter(deadline: .now() + 4.0, execute: work)
    }

    private func scheduleScanNotify() {
        guard scanNotifyWork == nil else { return }
        let work = DispatchWorkItem { [weak self] in
            guard let self else { return }
            self.scanNotifyWork = nil
            self.notifyChange()
        }
        scanNotifyWork = work
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.35, execute: work)
    }

    private func appendEvent(_ message: String) {
        let line = "[\(Self.eventTimeFormatter.string(from: Date()))] \(message)"
        eventLogs.append(line)
        if eventLogs.count > 120 {
            eventLogs.removeFirst(eventLogs.count - 120)
        }
        onLog?("[Yadea BLE] \(message)")
    }

    private func notifyChange() {
        for observer in observers.values {
            observer()
        }
    }

    // MARK: - CBCentralManagerDelegate

    func centralManagerDidUpdateState(_ central: CBCentralManager) {
        switch central.state {
        case .poweredOn:
            bluetoothStateText = "蓝牙已开启"
            if let target = pendingConnectID {
                pendingConnectID = nil
                connect(to: target)
            } else if pendingScan {
                pendingScan = false
                startScan()
            }
        case .poweredOff:
            bluetoothStateText = "蓝牙已关闭"
            statusMessage = "请先在系统打开蓝牙"
            phase = .idle
        case .unauthorized:
            bluetoothStateText = "未授权蓝牙权限"
            statusMessage = "请在系统「设置 → 隐私与安全性 → 蓝牙」允许 CarWithin"
            phase = .failed
        case .unsupported:
            bluetoothStateText = "设备不支持 BLE"
            statusMessage = "当前设备不支持低功耗蓝牙"
            phase = .failed
        case .resetting:
            bluetoothStateText = "蓝牙重置中"
        case .unknown:
            bluetoothStateText = "蓝牙状态未知"
        @unknown default:
            bluetoothStateText = "蓝牙状态未知"
        }
        notifyChange()
    }

    func centralManager(
        _ central: CBCentralManager,
        didDiscover peripheral: CBPeripheral,
        advertisementData: [String: Any],
        rssi RSSI: NSNumber
    ) {
        let rssiValue = RSSI.intValue
        guard rssiValue != 127 else { return }
        let localName = advertisementData[CBAdvertisementDataLocalNameKey] as? String
        let name = localName ?? peripheral.name ?? "未命名设备"
        let services = (advertisementData[CBAdvertisementDataServiceUUIDsKey] as? [CBUUID] ?? []).map(\.uuidString)

        // Early-exit non-matching beacons when filtered, preventing unnecessary heap/CBPeripheral retention.
        let isYadeaCandidate = name.uppercased().hasPrefix("YD")
            || services.contains { Self.yadeaAdvertisedServices.contains($0.uppercased()) }
            || peripheral.identifier == connectedDeviceID
            || peripheral.identifier == savedDeviceID
        guard showAllDevices || isYadeaCandidate else { return }

        let mfg = advertisementData[CBAdvertisementDataManufacturerDataKey] as? Data
        let serviceData = (advertisementData[CBAdvertisementDataServiceDataKey] as? [CBUUID: Data] ?? [:]).reduce(into: [String: Data]()) {
            $0[$1.key.uuidString] = $1.value
        }

        peripherals[peripheral.identifier] = peripheral
        let prev = found[peripheral.identifier]
        let mergedMfg = mfg ?? prev?.manufacturerData
        let mergedServices = Array(Set((prev?.advertisedServices ?? []) + services)).sorted()
        let candidates = YadeaBLEMACExtractor.candidates(
            localName: localName ?? prev?.name,
            manufacturerData: mergedMfg,
            serviceData: serviceData
        )
        found[peripheral.identifier] = DiscoveredDevice(
            id: peripheral.identifier,
            name: name,
            rssi: rssiValue,
            lastSeen: Date(),
            manufacturerData: mergedMfg,
            advertisedServices: mergedServices,
            macCandidates: candidates
        )
        if found.count > Self.maxCachedDevices {
            if let weakest = found.values
                .filter({ $0.id != connectedDeviceID && $0.id != savedDeviceID })
                .min(by: { $0.rssi < $1.rssi }) {
                found.removeValue(forKey: weakest.id)
                peripherals.removeValue(forKey: weakest.id)
            }
        }
        scheduleScanNotify()
    }

    func centralManager(_ central: CBCentralManager, didConnect peripheral: CBPeripheral) {
        phase = .discovering
        statusMessage = "已连接，正在发现 GATT 服务…"
        appendEvent("GATT 已连接：\(peripheral.name ?? peripheral.identifier.uuidString)")
        peripheral.delegate = self
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.4) { [weak self, weak peripheral] in
            guard let self, let peripheral, self.activePeripheral === peripheral, peripheral.state == .connected else { return }
            peripheral.discoverServices(nil)
        }
        notifyChange()
    }

    func centralManager(_ central: CBCentralManager, didFailToConnect peripheral: CBPeripheral, error: Error?) {
        phase = .failed
        statusMessage = "连接失败：\(error?.localizedDescription ?? "请确认车辆已上电且靠近车辆")"
        appendEvent("连接失败：\(error?.localizedDescription ?? "unknown")")
        activePeripheral = nil
        connectedDeviceID = nil
        notifyChange()
        scheduleReconnectIfNeeded()
    }

    func centralManager(_ central: CBCentralManager, didDisconnectPeripheral peripheral: CBPeripheral, error: Error?) {
        let wasAuthenticating = authStarted && !authCompleted
        stopPolling()
        let msg = error.map { "连接中断：\($0.localizedDescription)" } ?? "已断开连接"
        appendEvent(msg)
        if wasAuthenticating {
            appendEvent("提示：鉴权完成前被车端断开。若雅迪官方 App 正在后台占线，请先完全划掉官方 App 再重试。")
        }
        activePeripheral = nil
        connectedDeviceID = nil
        resetSessionState(clearTelemetry: false)
        phase = .idle
        statusMessage = msg
        refreshRecorderStats()
        notifyChange()
        scheduleReconnectIfNeeded()
    }

    // MARK: - CBPeripheralDelegate

    func peripheral(_ peripheral: CBPeripheral, didDiscoverServices error: Error?) {
        if let error {
            phase = .failed
            statusMessage = "发现服务失败：\(error.localizedDescription)"
            appendEvent("发现服务失败：\(error.localizedDescription)")
            notifyChange()
            return
        }
        let services = peripheral.services ?? []
        discoveredServiceUUIDs = services.map { $0.uuid.uuidString.uppercased() }
        appendEvent("发现 \(services.count) 个服务：\(discoveredServiceUUIDs.joined(separator: ", "))")

        if discoveredServiceUUIDs.contains(YadeaVehicleBLEUUID.statusServiceV1) {
            detectedProtocolVersion = 1
        } else if discoveredServiceUUIDs.contains(YadeaVehicleBLEUUID.statusServiceLegacy) {
            detectedProtocolVersion = 0xF1
        }

        let interesting = Set([
            YadeaVehicleBLEUUID.authService,
            YadeaVehicleBLEUUID.statusServiceV1,
            YadeaVehicleBLEUUID.statusServiceLegacy,
            YadeaVehicleBLEUUID.mainService,
            YadeaVehicleBLEUUID.deviceInfoService,
            "180A"
        ])
        for service in services {
            let uuid = service.uuid.uuidString.uppercased()
            if interesting.contains(uuid) {
                peripheral.discoverCharacteristics(nil, for: service)
            }
        }
    }

    func peripheral(_ peripheral: CBPeripheral, didDiscoverCharacteristicsFor service: CBService, error: Error?) {
        if let error {
            appendEvent("发现特征失败 (\(service.uuid.uuidString))：\(error.localizedDescription)")
            return
        }
        let svcUUID = service.uuid.uuidString.uppercased()
        for char in service.characteristics ?? [] {
            let uuid = char.uuid.uuidString.uppercased()
            switch uuid {
            case YadeaVehicleBLEUUID.authRandKeyChar:
                authRandKeyChar = char
            case YadeaVehicleBLEUUID.authNotifyChar:
                authNotifyChar = char
            case YadeaVehicleBLEUUID.statusNotifyV1, YadeaVehicleBLEUUID.statusNotifyLegacy:
                statusNotifyChar = char
            case YadeaVehicleBLEUUID.statusWriteV1, YadeaVehicleBLEUUID.statusWriteLegacy:
                statusWriteChar = char
            case YadeaVehicleBLEUUID.mainChar:
                mainChar = char
            case YadeaVehicleBLEUUID.manufacturerChar, "2A29",
                 YadeaVehicleBLEUUID.firmwareChar, "2A26",
                 YadeaVehicleBLEUUID.hardwareChar, "2A27",
                 YadeaVehicleBLEUUID.softwareChar, "2A28":
                if char.properties.contains(.read) {
                    peripheral.readValue(for: char)
                }
            default:
                break
            }
        }
        appendEvent("服务 \(svcUUID) 特征就绪（\((service.characteristics ?? []).count) 个）")
        if authRandKeyChar != nil && (statusNotifyChar != nil || statusWriteChar != nil) {
            beginAuthenticationIfReady()
        } else if !discoveredServiceUUIDs.contains(YadeaVehicleBLEUUID.authService),
                  (statusNotifyChar != nil || statusWriteChar != nil) {
            beginAuthenticationIfReady()
        }
    }

    func peripheral(_ peripheral: CBPeripheral, didUpdateValueFor characteristic: CBCharacteristic, error: Error?) {
        let uuid = characteristic.uuid.uuidString.uppercased()
        if let error {
            appendEvent("读取/通知错误 (\(uuid.prefix(8)))：\(error.localizedDescription)")
            return
        }
        guard let data = characteristic.value, !data.isEmpty else { return }

        switch uuid {
        case YadeaVehicleBLEUUID.manufacturerChar, "2A29":
            deviceInfo.manufacturer = String(decoding: data, as: UTF8.self).trimmingCharacters(in: .controlCharacters.union(.whitespaces))
            notifyChange()
        case YadeaVehicleBLEUUID.firmwareChar, "2A26":
            deviceInfo.firmwareVersion = String(decoding: data, as: UTF8.self).trimmingCharacters(in: .controlCharacters.union(.whitespaces))
            notifyChange()
        case YadeaVehicleBLEUUID.hardwareChar, "2A27":
            deviceInfo.hardwareVersion = String(decoding: data, as: UTF8.self).trimmingCharacters(in: .controlCharacters.union(.whitespaces))
            notifyChange()
        case YadeaVehicleBLEUUID.softwareChar, "2A28":
            deviceInfo.softwareVersion = String(decoding: data, as: UTF8.self).trimmingCharacters(in: .controlCharacters.union(.whitespaces))
            notifyChange()
        case YadeaVehicleBLEUUID.authRandKeyChar:
            performHandshake(peripheral: peripheral, randomKey: data)
        case YadeaVehicleBLEUUID.authNotifyChar:
            let hex = YadeaBLEMACExtractor.hexString(data, separator: " ")
            appendEvent("收到鉴权结果通知 (BEF8E7E1)：\(hex)")
            if let resp = YadeaBLEAuthResponse.parse(data) {
                authResponse = resp
                if resp.success {
                    completeAuthentication(peripheral: peripheral, note: "V2 鉴权通过（剩余次数 \(resp.remainingUses)）")
                } else {
                    phase = .needsToken
                    statusMessage = "车端拒绝鉴权（result=\(resp.result)），请检查 MAC 或 dkInfo"
                    notifyChange()
                }
            }
        case YadeaVehicleBLEUUID.statusNotifyV1, YadeaVehicleBLEUUID.statusNotifyLegacy, YadeaVehicleBLEUUID.mainChar:
            handleTelemetryNotification(data, characteristicUUID: uuid)
        default:
            break
        }
    }

    func peripheral(_ peripheral: CBPeripheral, didWriteValueFor characteristic: CBCharacteristic, error: Error?) {
        let uuid = characteristic.uuid.uuidString.uppercased()
        if uuid == YadeaVehicleBLEUUID.authRandKeyChar {
            if let error {
                appendEvent("鉴权帧写入失败：\(error.localizedDescription)")
                if !legacyRetryWithoutResponse, !activeHandshakeUsesV2, let randKey = lastRandKey {
                    legacyRetryWithoutResponse = true
                    appendEvent("改用 Write Without Response 重试离线鉴权…")
                    performHandshake(peripheral: peripheral, randomKey: randKey)
                } else {
                    phase = .failed
                    statusMessage = "鉴权写入失败：\(error.localizedDescription)"
                    notifyChange()
                }
                return
            }
            if activeHandshakeUsesV2 && phase == .authenticating {
                appendEvent("V2 加密握手帧写入成功，等待车端 BEF8E7E1 鉴权回执…")
            } else {
                completeAuthentication(peripheral: peripheral, note: "离线鉴权写入成功，正在读取整车遥测…")
            }
        }
    }
}
