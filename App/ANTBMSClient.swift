import CoreBluetooth
import Foundation
import UIKit

/// Read-only multibrand telemetry. Main-queue owned, explicit device and family selection.
/// Existing ANT preference keys and the callback model remain compatible with older builds.
final class ANTBMSClient: NSObject, CBCentralManagerDelegate, CBPeripheralDelegate {
    private struct Selection { let id: UUID; let name: String; let family: BMSFamily }
    private var pendingSelection: Selection?
    private var lastReadingUptime: TimeInterval?
    private(set) var phase: BMSConnectionPhase = .idle
    var isConfirmingSelection: Bool { pendingSelection != nil }
    var isScanning: Bool { central?.isScanning == true }
    var savedID: UUID? { defaults.string(forKey: "antBMSPeripheral").flatMap(UUID.init(uuidString:)) }
    var savedName: String { defaults.string(forKey: "antBMSName") ?? "未选择" }
    var savedFamily: BMSFamily? { savedID.flatMap { rememberedFamily(for: $0) } }
    private struct Link {
        let priority: Int
        let writer: CBCharacteristic
        let reader: CBCharacteristic
    }
    private static let supportedServices = Set(BMSFamily.allCases.flatMap { $0.channels.map { CBUUID(string: $0.service) } })
    private let defaults: UserDefaults
    private var central: CBCentralManager?
    private var peripheral: CBPeripheral?
    private var discovered: [UUID: CBPeripheral] = [:]
    private(set) var found = BMSScanResults()
    private var links: [Link] = []
    private var linkIndex = -1
    private var remainingServices = 0
    private var writer: CBCharacteristic?
    private var reader: CBCharacteristic?
    private var parser = BMSReadOnlyProtocol(family: .ant)
    private var timer: Timer?
    private var reconnectWork: DispatchWorkItem?
    private var scanTimeout: DispatchWorkItem?
    private var enabled = false
    private var automaticReconnect = true
    private var scanRequested = false
    private var writePending = false
    private var sendQueue: [Data] = []
    private var queuedAt = 0.0
    private var connectedAt: TimeInterval?
    private var channelAt: TimeInterval?
    private var lastValidAt: TimeInterval?
    private var retryDelay: TimeInterval = 2
    private var disconnecting: [UUID: TimeInterval] = [:]
    private var reconnectPolicy = BMSReconnectPolicy()
    private var watchdog = BMSLinkWatchdog()
    private var lastNotificationAt: TimeInterval?
    private var foregroundObserver: NSObjectProtocol?
    private var backgroundObserver: NSObjectProtocol?
    private var inBackground = false
    private var access: BMSAccessStore.Access?
    private(set) var status = "未连接 BMS"
    private(set) var sample: ANTBMSSample?
    var onChange: (() -> Void)?
    var onLog: ((String) -> Void)?
    func suggestedFamily(for id: UUID) -> BMSFamily? {
        if let pendingSelection, pendingSelection.id == id { return pendingSelection.family }
        return BMSSelectionPolicy.family(saved: defaults.string(forKey: "bmsFamily." + id.uuidString),
                                         inferred: found[id]?.family)
    }
    var selectedID: UUID? { pendingSelection?.id ?? savedID }
    var selectedName: String { pendingSelection?.name ?? savedName }
    func rememberedFamily(for id: UUID) -> BMSFamily? {
        if let raw = defaults.string(forKey: "bmsFamily." + id.uuidString) { return BMSFamily(rawValue: raw) }
        return savedID == id ? .ant : nil // Legacy ANT selections had no family field.
    }
    var presentation: BMSConnectionPresentation {
        BMSConnectionPresentation(enabled: enabled, hasSelection: selectedID != nil, family: selectedFamily,
            phase: phase, hasFreshData: freshReading != nil,
            lastReadingAge: lastReadingUptime.map { ProcessInfo.processInfo.systemUptime - $0 }, reason: status)
    }
    var selectedFamily: BMSFamily {
        pendingSelection?.family ?? savedFamily ?? .ant
    }
    var freshReading: ANTBMSReading? {
        guard let sample, sample.isFresh(at: ProcessInfo.processInfo.systemUptime) else { return nil }
        return sample.reading
    }
    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        // Move the former isolated YY entry into the unified client once; preserve ANT choices.
        if !defaults.bool(forKey: "bmsUnifiedYYMigration") {
            if let raw = defaults.string(forKey: "experimentalYYBMSPeripheral"), let id = UUID(uuidString: raw) {
                let familyKey = "bmsFamily." + id.uuidString
                let activeANT = defaults.bool(forKey: "antBMSEnabled") && defaults.string(forKey: "antBMSPeripheral") == raw
                if defaults.string(forKey: familyKey) == nil, !activeANT {
                    defaults.set(BMSFamily.yanyang.rawValue, forKey: familyKey)
                }
                if defaults.bool(forKey: "experimentalYYBMSEnabled"), !defaults.bool(forKey: "antBMSEnabled") {
                    defaults.set(raw, forKey: "antBMSPeripheral")
                    defaults.set(defaults.string(forKey: "experimentalYYBMSName") ?? "彦阳保护板", forKey: "antBMSName")
                    defaults.set(true, forKey: "antBMSEnabled")
                }
            }
            defaults.set(false, forKey: "experimentalYYBMSEnabled")
            defaults.set(true, forKey: "bmsUnifiedYYMigration")
        }
        super.init()
        clearUnsupportedSelection()
    }
    @discardableResult
    private func clearUnsupportedSelection() -> Bool {
        guard let id = selectedID,
              let raw = defaults.string(forKey: "bmsFamily." + id.uuidString),
              BMSFamily(rawValue: raw) == nil else { return false }
        defaults.removeObject(forKey: "antBMSPeripheral")
        defaults.removeObject(forKey: "antBMSName")
        sample = nil
        update("原板型已不再支持，请重新选择设备与板型", phase: .needsFamily)
        return true
    }
    deinit {
        timer?.invalidate(); reconnectWork?.cancel(); scanTimeout?.cancel()
        if let foregroundObserver { NotificationCenter.default.removeObserver(foregroundObserver) }
        if let backgroundObserver { NotificationCenter.default.removeObserver(backgroundObserver) }
    }
    func start() {
        guard !enabled else { return }
        enabled = true
        automaticReconnect = true
        inBackground = UIApplication.shared.applicationState == .background
        if foregroundObserver == nil {
            backgroundObserver = NotificationCenter.default.addObserver(
                forName: UIApplication.didEnterBackgroundNotification, object: nil, queue: .main
            ) { [weak self] _ in self?.handleBackground() }
            foregroundObserver = NotificationCenter.default.addObserver(
                forName: UIApplication.willEnterForegroundNotification, object: nil, queue: .main
            ) { [weak self] _ in
                self?.handleForeground()
            }
        }
        if central == nil { central = CBCentralManager(delegate:self,queue:.main) }
        else if central?.state == .poweredOn { connectRememberedOrScan() }
        else { update("等待蓝牙可用", phase: .bluetoothUnavailable) }
        let timer = Timer(timeInterval:0.25,repeats:true) { [weak self] _ in self?.tick() }
        self.timer=timer;RunLoop.main.add(timer,forMode:.common)
    }
    private func logLink(_ event: String) {
        guard selectedID != nil else { return }
        let now = ProcessInfo.processInfo.systemUptime
        func age(_ instant: TimeInterval?) -> String {
            instant.map { "\(Int(max(0, now - $0)))秒前" } ?? "无"
        }
        onLog?("\(selectedFamily.shortName) \(event) · \(inBackground ? "后台" : "前台") · \(phase) · 最近通知 \(age(lastNotificationAt)) · 有效读数 \(age(lastValidAt))")
    }

    private func handleBackground() {
        inBackground = true
        guard enabled, automaticReconnect, selectedID != nil else { return }
        logLink("进入后台")
        if peripheral?.state == .connecting { watchdog.beginConnect(background: true) }
        // A scheduled retry may never run while suspended. Hand the reconnect to
        // CoreBluetooth while the app still has execution time.
        if peripheral == nil, reconnectWork != nil, selectedFamily.supportsGATT {
            reconnectWork?.cancel(); reconnectWork = nil
            connectRememberedOrScan()
        } else {
            poll()
        }
    }

    private func handleForeground() {
        inBackground = false
        if watchdog.pendingBackgroundConnect, peripheral?.state == .connecting {
            // Give the outstanding system request its normal foreground timeout.
            connectedAt = ProcessInfo.processInfo.systemUptime
        }
        watchdog.foregrounded()
        guard enabled, automaticReconnect, selectedID != nil, central?.state == .poweredOn else { return }
        logLink("回到前台")
        if let item = peripheral {
            if item.state == .disconnected {
                disconnected(item, "回到前台时蓝牙已断开")
            } else {
                tick()
            }
            return
        }
        if selectedFamily == .xiaoha {
            central?.stopScan()
            connectRememberedOrScan()
            return
        }
        // Leave manual discovery and access/protocol failures alone.
        guard !scanRequested, phase != .needsAccess else { return }
        reconnectWork?.cancel(); reconnectWork = nil
        retryDelay = 2
        connectRememberedOrScan()
    }
    func stop() {
        enabled=false;scanRequested=false;timer?.invalidate();timer=nil
        reconnectWork?.cancel();reconnectWork=nil;scanTimeout?.cancel();scanTimeout=nil
        if let foregroundObserver { NotificationCenter.default.removeObserver(foregroundObserver); self.foregroundObserver = nil }
        if let backgroundObserver { NotificationCenter.default.removeObserver(backgroundObserver); self.backgroundObserver = nil }
        central?.stopScan();pendingSelection=nil;lastReadingUptime=nil;disconnecting.removeAll();clearConnection();update("未连接 BMS", phase: .idle)
    }
    func scan() {
        guard enabled else { return }
        scanRequested = true
        found = BMSScanResults()
        discovered.removeAll()
        beginScan()
    }
    @discardableResult
    func select(_ id:UUID, family: BMSFamily? = nil, requiresConfirmation: Bool = false) -> Bool {
        guard enabled, let device = found[id],
              let family = family ?? rememberedFamily(for: id) ?? device.family else { return false }
        automaticReconnect = true
        sample=nil;lastReadingUptime=nil
        let selection = Selection(id: id, name: device.name ?? "未命名设备", family: family)
        if requiresConfirmation || family.requiresTrial { pendingSelection = selection }
        else { pendingSelection = nil; persist(selection) }
        reconnectWork?.cancel();reconnectWork=nil;scanTimeout?.cancel();scanTimeout=nil
        central?.stopScan();scanRequested=false;clearConnection();retryDelay=2
        connectRememberedOrScan()
        return true
    }
    private func persist(_ selection: Selection) {
        defaults.set(selection.id.uuidString, forKey: "antBMSPeripheral")
        defaults.set(selection.name, forKey: "antBMSName")
        defaults.set(selection.family.rawValue, forKey: "bmsFamily." + selection.id.uuidString)
    }
    @discardableResult
    func confirmSelection() -> Bool {
        guard let pendingSelection, freshReading != nil else { return false }
        persist(pendingSelection); self.pendingSelection = nil; onChange?(); return true
    }
    func cancelSelection() {
        guard pendingSelection != nil else { return }
        pendingSelection=nil;lastReadingUptime=nil
        reconnectWork?.cancel();reconnectWork=nil;scanTimeout?.cancel();central?.stopScan();clearConnection()
        automaticReconnect=true
        if enabled { connectRememberedOrScan() }
        else { update("已取消添加电池", phase: .idle) }
    }
    func retry() {
        guard enabled else { start(); return }
        automaticReconnect=true;retryDelay=2
        reconnectWork?.cancel();reconnectWork=nil;scanTimeout?.cancel();central?.stopScan();clearConnection()
        connectRememberedOrScan()
    }
    func cancelConnection() {
        automaticReconnect=false;scanRequested=false
        reconnectWork?.cancel();reconnectWork=nil;scanTimeout?.cancel();central?.stopScan();clearConnection()
        update("连接已暂停，可手动重试", phase: .idle)
    }
    func setFamily(_ family:BMSFamily) {
        guard let id=selectedID else { return }
        automaticReconnect = true
        if let pendingSelection { self.pendingSelection = Selection(id: id, name: pendingSelection.name, family: family) }
        else if family.requiresTrial {
            pendingSelection = Selection(id: id, name: selectedName, family: family)
        } else { defaults.set(family.rawValue,forKey:"bmsFamily."+id.uuidString) }
        sample = nil
        lastReadingUptime=nil
        reconnectWork?.cancel();reconnectWork=nil;scanTimeout?.cancel();scanTimeout=nil;central?.stopScan();clearConnection()
        if enabled { connectRememberedOrScan() } else { update(family.supportDescription) }
    }
    func saveAccess(password:String,mac:String) throws {
        guard let id=selectedID else { return }
        let password=password.trimmingCharacters(in:.whitespacesAndNewlines)
        let mac=mac.trimmingCharacters(in:.whitespacesAndNewlines)
        if !password.isEmpty {
            let valid = selectedFamily == .jbd
                ? password.utf8.count==6 && password.utf8.allSatisfy { (32...126).contains($0) }
                : password.range(of:"^[0-9]{6}$|^[0-9A-Fa-f]{12}$",options:.regularExpression) != nil
            guard valid else { throw AccessError.invalidPassword }
        }
        guard mac.isEmpty || mac.range(of:"^([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}$",options:.regularExpression) != nil else { throw AccessError.invalidMAC }
        try BMSAccessStore.save(.init(password:password,mac:mac),id:id)
        setFamily(selectedFamily)
    }
    enum AccessError: LocalizedError {
        case invalidPassword, invalidMAC
        var errorDescription:String? {
            self == .invalidMAC ? "请输入真实的六字节 MAC，例如 AA:BB:CC:DD:EE:FF；不清楚可留空。" : "JBD 密码需六位可打印字符；蓝宝匹配码需六位数字或十二位十六进制。"
        }
    }
    func forget() {
        let id=selectedID
        pendingSelection=nil;lastReadingUptime=nil
        central?.stopScan();scanTimeout?.cancel();clearConnection();reconnectWork?.cancel();reconnectWork=nil
        reconnectPolicy = BMSReconnectPolicy()
        if let id { BMSAccessStore.remove(id);defaults.removeObject(forKey:"bmsFamily."+id.uuidString) }
        defaults.removeObject(forKey:"antBMSPeripheral");defaults.removeObject(forKey:"antBMSName")
        if enabled { scan() } else { update("未选择 BMS") }
    }
    func restoreSelection(id:UUID?,name:String?,family:String? = nil) {
        automaticReconnect = true
        pendingSelection=nil;lastReadingUptime=nil
        clearConnection();reconnectWork?.cancel();reconnectWork=nil
        central?.stopScan();scanTimeout?.cancel()
        if let id {
            defaults.set(id.uuidString,forKey:"antBMSPeripheral");defaults.set(name ?? "BMS",forKey:"antBMSName")
            if let family { defaults.set(family,forKey:"bmsFamily."+id.uuidString) }
        } else { defaults.removeObject(forKey:"antBMSPeripheral");defaults.removeObject(forKey:"antBMSName") }
        if clearUnsupportedSelection() { return }
        if enabled { connectRememberedOrScan() } else { update("已恢复车辆 BMS 配置") }
    }
    func centralManagerDidUpdateState(_ central:CBCentralManager) {
        guard enabled else { return }
        if central.state == .poweredOn {
            if scanRequested {beginScan()}else{connectRememberedOrScan()}
        } else {
            reconnectWork?.cancel();reconnectWork=nil;scanTimeout?.cancel();scanTimeout=nil
            clearConnection();disconnecting.removeAll()
            switch central.state {
            case .unauthorized:update("蓝牙权限未允许，请在系统设置中开启", phase: .bluetoothUnavailable)
            case .poweredOff:update("蓝牙已关闭，请在系统设置中开启", phase: .bluetoothUnavailable)
            case .unsupported:update("此设备不支持 BMS 蓝牙读取", phase: .bluetoothUnavailable)
            default:update("等待蓝牙可用", phase: .bluetoothUnavailable)
            }
        }
    }
    private func connectRememberedOrScan() {
        guard enabled,automaticReconnect,let central,central.state == .poweredOn,peripheral==nil else{return}
        guard let id=selectedID else{scan();return}
        let family=selectedFamily
        if !family.supportsGATT {
            parser=BMSReadOnlyProtocol(family:family)
            scanRequested=true;beginScan()
            return
        }
        let now = ProcessInfo.processInfo.systemUptime
        let known = discovered[id] ?? central.retrievePeripherals(withIdentifiers: [id]).first
        let action = reconnectPolicy.action(id: id, family: family, disconnectAge: disconnecting[id].map { now - $0 },
                                            background: inBackground, knownPeripheral: known != nil)
        if action == .waitForDisconnect { scheduleReconnect(); return }
        if disconnecting[id] != nil { logLink("未收到断开回调，重新检查已选设备") }
        disconnecting.removeValue(forKey: id)
        if action == .rescan {
            scanRequested = true
            beginScan()
            return
        }
        do {access=try BMSAccessStore.load(id)} catch {update(error.localizedDescription, phase: .needsAccess);return}
        let serviceUUIDs = Array(Set(family.channels.map(\.service))).map(CBUUID.init(string:))
        let systemConnected = family == .ant ? central.retrieveConnectedPeripherals(withServices: serviceUUIDs).first { $0.identifier == id } : nil
        if let target = systemConnected ?? known {
            scanRequested = false
            reconnectWork?.cancel(); reconnectWork = nil
            central.stopScan();scanTimeout?.cancel();peripheral=target;target.delegate=self
            parser=BMSReadOnlyProtocol(family:family,password:access?.password,mac:access?.mac)
            watchdog.beginConnect(background: inBackground)
            connectedAt=now
            update("正在连接 \(selectedName)（\(family.shortName)）…", phase: .connecting);central.connect(target)
        } else {scanRequested=true;beginScan()}
    }
    private func beginScan() {
        guard enabled,let central,central.state == .poweredOn else{return}
        scanTimeout?.cancel()
        let services = Array(Self.supportedServices)
        central.scanForPeripherals(withServices:UIApplication.shared.applicationState == .active || selectedFamily == .xiaoha ? nil:services,
            options:[CBCentralManagerScanOptionAllowDuplicatesKey:true])
        update(selectedFamily == .xiaoha && selectedID != nil ? "正在监听小哈广播电量…":"正在扫描 BMS 与电量计…", phase: .scanning)
        // A selected broadcast-only battery needs continuous listening, not GATT reconnect backoff.
        // iOS may still suppress duplicate/name advertisements while the app is in the background.
        if selectedFamily == .xiaoha, selectedID != nil { return }
        let timeout=DispatchWorkItem { [weak self] in
            guard let self,self.enabled else{return}
            self.central?.stopScan();self.scanRequested=false
            if self.peripheral == nil, self.automaticReconnect, let id = self.selectedID,
               self.reconnectPolicy.finishScan(id: id, family: self.selectedFamily) {
                // Background scans may not receive a service advertisement. Try the saved UUID once.
                self.onLog?("陆行重扫超时，尝试按已保存的设备标识连接")
                self.connectRememberedOrScan()
                return
            }
            if self.peripheral==nil {
                self.update(self.found.devices.isEmpty ? "未找到 BMS，请确认蓝牙模块已开启":"请选择自己的设备与板型", phase: self.selectedID == nil ? .idle : .reconnecting)
                if self.selectedID != nil {self.scheduleReconnect()}
            }
        }
        scanTimeout=timeout;DispatchQueue.main.asyncAfter(deadline:.now()+15,execute:timeout)
    }
    func centralManager(_ central:CBCentralManager,didDiscover item:CBPeripheral,advertisementData:[String:Any],rssi RSSI:NSNumber) {
        guard enabled else{return}
        let advertisedName = (advertisementData[CBAdvertisementDataLocalNameKey] as? String).flatMap { $0.isEmpty ? nil : $0 }
        let name = advertisedName ?? found[item.identifier]?.name ?? item.name ?? ""
        let services=((advertisementData[CBAdvertisementDataServiceUUIDsKey] as? [CBUUID] ?? [])+(advertisementData[CBAdvertisementDataOverflowServiceUUIDsKey] as? [CBUUID] ?? [])).map(\.uuidString)
        let manufacturer=advertisementData[CBAdvertisementDataManufacturerDataKey] as? Data
        let company=manufacturer.flatMap { data -> UInt16? in guard data.count>=2 else{return nil};let b=[UInt8](data);return UInt16(b[0])|UInt16(b[1])<<8 }
        let family=BMSFamily.identify(name:name,services:services,manufacturerID:company,manufacturerData:manufacturer)
        let relevant = family != nil || item.identifier == selectedID ||
            services.contains { Self.supportedServices.contains(CBUUID(string: $0)) }
        guard relevant,!name.uppercased().hasPrefix("CJ01"),found[item.identifier] != nil || item.identifier==selectedID || found.count<100 else{return}
        discovered[item.identifier]=item
        // The existing 250 ms UI tick batches discovery. Telemetry and reconnects below stay immediate.
        found.record(id: item.identifier, name: name, family: family, rssi: RSSI.intValue)
        if automaticReconnect, scanRequested, item.identifier == selectedID,
           reconnectPolicy.finishScan(id: item.identifier, family: selectedFamily) {
            onLog?("已重新发现已选择的 \(selectedName)，准备建立新的蓝牙连接")
        }
        let now=ProcessInfo.processInfo.systemUptime
        if let broadcast=BMSXiaohaAdvertisement.sample(name:advertisementData[CBAdvertisementDataLocalNameKey] as? String ?? "", deviceID:item.identifier,
            selectedID:selectedID, family:selectedFamily, acceptingUpdates:automaticReconnect, uptime:now) {
            sample=broadcast;lastReadingUptime=now;retryDelay=2
            update("小哈广播电量已更新；仅提供电量", phase: .receiving)
        } else if automaticReconnect, selectedID == item.identifier, peripheral == nil, selectedFamily.supportsGATT {
            connectRememberedOrScan()
        }
    }
    func centralManager(_ central:CBCentralManager,didConnect item:CBPeripheral) {
        guard enabled,item === peripheral else{return}
        watchdog.connected(now: ProcessInfo.processInfo.systemUptime)
        connectedAt=ProcessInfo.processInfo.systemUptime
        update("已连接蓝牙，正在发现 \(selectedFamily.shortName) 通道…", phase: .discovering)
        item.discoverServices(Array(Set(selectedFamily.channels.map(\.service))).map(CBUUID.init(string:)))
    }
    func centralManager(_ central:CBCentralManager,didFailToConnect item:CBPeripheral,error:Error?) {disconnected(item,"BMS 连接失败", error: error)}
    func centralManager(_ central:CBCentralManager,didDisconnectPeripheral item:CBPeripheral,error:Error?) {disconnected(item,"BMS 已断开", error: error)}
    private func disconnected(_ item: CBPeripheral, _ reason: String, error: Error? = nil) {
        if disconnecting.removeValue(forKey: item.identifier) != nil {
            if enabled, peripheral == nil, item.identifier == selectedID { scheduleReconnect() }
            return
        }
        // A late cancellation from the previous attempt can reference the same CBPeripheral.
        guard item === peripheral, item.state == .disconnected else { return }
        let code = error.map { " (\(($0 as NSError).code))" } ?? ""
        logLink(reason + code)
        if parser.halted { tick(); return }
        let resume = inBackground && lastValidAt != nil && automaticReconnect
        clearConnection()
        guard enabled, automaticReconnect else { return }
        update(reason + "，等待重连", phase: .reconnecting)
        if resume, item.identifier == selectedID, central?.state == .poweredOn {
            // Only a link that actually delivered valid samples gets an immediate
            // attempt. A failed connection still uses the normal retry backoff.
            discovered[item.identifier] = item
            connectRememberedOrScan()
        } else {
            scheduleReconnect()
        }
    }
    func peripheral(_ item:CBPeripheral,didDiscoverServices error:Error?) {
        guard enabled,item === peripheral else{return}
        let wanted=selectedFamily.channels.map{CBUUID(string:$0.service)}
        let services=(item.services ?? []).filter{wanted.contains($0.uuid)}
        guard error==nil,!services.isEmpty else{failConnection("未找到所选板型的服务，请核对板型", phase: .needsFamily);return}
        links=[];remainingServices=services.count
        for service in services {item.discoverCharacteristics(nil,for:service)}
    }
    func peripheral(_ item:CBPeripheral,didDiscoverCharacteristicsFor service:CBService,error:Error?) {
        guard enabled,item === peripheral else{return}
        if error==nil {
            let characteristics = service.characteristics ?? []
            let properties = characteristics.map { item in
                (uuid: item.uuid, canWrite: item.properties.contains(.write) || item.properties.contains(.writeWithoutResponse),
                 canNotify: item.properties.contains(.notify) || item.properties.contains(.indicate))
            }
            let endpoints = selectedFamily.candidateEndpoints(service: service.uuid, characteristics: properties, uuid: CBUUID.init(string:))
            for endpoint in endpoints {
                let writer = characteristics[endpoint.write], reader = characteristics[endpoint.notify]
                guard selectedFamily == .ant || links.count < 24 else { break }
                if !links.contains(where: { $0.writer === writer && $0.reader === reader }) {
                    links.append(Link(priority: endpoint.priority, writer: writer, reader: reader))
                }
            }
        }
        remainingServices-=1
        if remainingServices == 0 {
            if selectedFamily == .ant {
                links = Array(links.sorted { $0.priority < $1.priority }.prefix(24))
            }
            nextChannel()
        }
    }
    private func nextChannel() {
        guard let item=peripheral,item.state == .connected else{return}
        linkIndex += 1
        guard links.indices.contains(linkIndex) else{failConnection("所有候选通道均未收到有效 \(selectedFamily.shortName) 数据，请核对板型、登录信息或结束其他 App 连接", phase: .needsFamily);return}
        let next = links[linkIndex]
        if let reader, reader !== next.reader, reader.isNotifying {
            item.setNotifyValue(false, for: reader)
        }
        writer = next.writer
        reader = next.reader
        sendQueue=[];writePending=false;sample=nil;lastValidAt=nil
        parser=BMSReadOnlyProtocol(family:selectedFamily,password:access?.password,mac:access?.mac)
        channelAt=ProcessInfo.processInfo.systemUptime
        update("正在订阅 \(selectedFamily.shortName) 候选通道 \(linkIndex+1)/\(links.count)…", phase: .subscribing)
        if next.reader.isNotifying {
            update("等待校验有效的 \(selectedFamily.shortName) 实时数据…", phase: .waitingForData)
            poll()
        } else {
            item.setNotifyValue(true, for: next.reader)
        }
    }
    func peripheral(_ item:CBPeripheral,didUpdateNotificationStateFor characteristic:CBCharacteristic,error:Error?) {
        guard enabled,item === peripheral,characteristic === reader else{return}
        guard error==nil,characteristic.isNotifying else{nextChannel();return}
        update("等待校验有效的 \(selectedFamily.shortName) 实时数据…", phase: .waitingForData);poll()
    }
    func peripheral(_ item:CBPeripheral,didUpdateValueFor characteristic:CBCharacteristic,error:Error?) {
        guard enabled,item === peripheral,characteristic === reader,error==nil,let data=characteristic.value else{return}
        let now=ProcessInfo.processInfo.systemUptime
        lastNotificationAt = now
        for reading in parser.append(data,now:now) {
            watchdog.connected(now: now)
            sample=ANTBMSSample(reading:reading,uptime:now);lastValidAt=now;lastReadingUptime=now;retryDelay=2
            update("\(selectedFamily.shortName) 实时数据已连接", phase: .receiving)
        }
        poll()
    }
    func peripheral(_ item:CBPeripheral,didWriteValueFor characteristic:CBCharacteristic,error:Error?) {
        guard item === peripheral,characteristic === writer else{return}
        writePending=false
        if error != nil {
            handleWriteFailure("BMS 读取请求发送失败")
        } else {
            pumpWrites()
        }
    }
    private func handleWriteFailure(_ reason: String) {
        if selectedFamily == .ant, lastValidAt == nil, links.indices.contains(linkIndex + 1) {
            nextChannel()
        } else {
            failConnection(reason)
        }
    }
    func peripheralIsReady(toSendWriteWithoutResponse item:CBPeripheral) {if item === peripheral{pumpWrites()}}
    private func tick() {
        guard enabled else{return}
        let now=ProcessInfo.processInfo.systemUptime
        if parser.halted {
            let message = parser.error ?? "所选板型协议不兼容，请核对配置后重试"
            automaticReconnect = false
            clearConnection(); update(message, phase: selectedFamily == .jbd ? .needsAccess : .needsFamily)
            return
        }
        if selectedFamily == .xiaoha {
            if sample != nil,freshReading==nil {update("小哈广播电量已过期，等待新广播")}
            onChange?();return
        }
        if sample != nil,freshReading==nil{update("BMS 数据已过期，等待恢复")}
        if let item = peripheral, item.state == .disconnected, phase != .connecting {
            disconnected(item, "轮询时发现蓝牙已断开")
            return
        }
        if peripheral?.state == .connected {
            if watchdog.tick(now: now, lastValid: lastValidAt) {
                logLink("轮询间隔过长，先恢复读取")
            }
            if watchdog.waitingForResponse(now: now) {
                poll(); onChange?(); return
            }
        }
        if !sendQueue.isEmpty || writePending {
            if now - queuedAt > 8 { handleWriteFailure("BMS 发送超时"); return }
        }
        if let channelAt {
            let firstTimeout=selectedFamily == .yanyang ? 30.0:selectedFamily == .jbd ? 25.0:12.0
            if now-(lastValidAt ?? channelAt)>(lastValidAt == nil ? firstTimeout:12){
                logLink("蓝牙通道读取超时")
                if let error=parser.error{onLog?(error)}
                if selectedFamily == .ant, lastValidAt != nil {
                    failConnection(CWL("蚂蚁 BMS 实时数据中断，正在重连已选设备"))
                } else {
                    nextChannel()
                }
                return
            }
        } else if let connectedAt, watchdog.connectionTimedOut(now: now, started: connectedAt,
                                                                connecting: peripheral?.state == .connecting) {
            failConnection("BMS 服务发现或连接超时"); return
        }
        poll();onChange?()
    }
    private func poll() {
        guard enabled,let item=peripheral,item.state == .connected,reader?.isNotifying==true,let writer,
              sendQueue.isEmpty,!writePending else{return}
        let now=ProcessInfo.processInfo.systemUptime
        guard let frame=parser.nextRequest(now:now) else{return}
        guard parser.permitsRequest(frame) else{failConnection("已阻止非读取命令");return}
        let type: CBCharacteristicWriteType = writer.properties.contains(.write) ? .withResponse : .withoutResponse
        let maximum=item.maximumWriteValueLength(for:type)
        guard maximum>0 else{failConnection("BMS 写入长度不可用");return}
        sendQueue=stride(from:0,to:frame.count,by:maximum).map{frame.subdata(in:$0..<min($0+maximum,frame.count))}
        queuedAt=now;pumpWrites()
    }
    private func pumpWrites() {
        guard enabled,let item=peripheral,item.state == .connected,let writer,!writePending else{return}
        let type: CBCharacteristicWriteType = writer.properties.contains(.write) ? .withResponse : .withoutResponse
        while !sendQueue.isEmpty {
            if type == .withoutResponse && !item.canSendWriteWithoutResponse{return}
            let part=sendQueue.removeFirst();writePending=type == .withResponse
            item.writeValue(part,for:writer,type:type)
            if writePending{return}
        }
    }
    private func failConnection(_ message:String, phase: BMSConnectionPhase = .reconnecting){clearConnection();update(message, phase: phase);scheduleReconnect()}
    private func clearConnection() {
        watchdog = BMSLinkWatchdog()
        lastNotificationAt = nil
        let previous=peripheral
        if let previous, previous.identifier == selectedID, selectedFamily == .luxing {
            reconnectPolicy.disconnected(id: previous.identifier, family: .luxing)
            discovered.removeValue(forKey: previous.identifier)
            onLog?("陆行连接已清理，前台重连优先重新扫描已选设备")
        }
        peripheral=nil;writer=nil;reader=nil;sample=nil;connectedAt=nil;channelAt=nil;lastValidAt=nil
        links=[];linkIndex = -1;remainingServices=0;writePending=false;sendQueue=[];access=nil
        parser=BMSReadOnlyProtocol(family:.ant)
        previous?.delegate=nil
        if let previous,previous.state != .disconnected {
            disconnecting[previous.identifier] = ProcessInfo.processInfo.systemUptime
            central?.cancelPeripheralConnection(previous)
        }
    }
    private func scheduleReconnect(){
        guard enabled,automaticReconnect,selectedID != nil,reconnectWork==nil,central?.state == .poweredOn else{return}
        let retry=DispatchWorkItem{[weak self] in guard let self else{return};self.reconnectWork=nil;self.connectRememberedOrScan()}
        reconnectWork=retry;DispatchQueue.main.asyncAfter(deadline:.now()+retryDelay,execute:retry);retryDelay=min(30,retryDelay*2)
    }
    private func update(_ message:String, phase: BMSConnectionPhase? = nil) {
        if let phase { self.phase = phase }
        if message != status { status=message;onLog?(message) }
        onChange?()
    }
}
