import Foundation
import CoreBluetooth
import Combine


/// 当前扫描会话内的候选设备；外设对象由 CarLinkDiscovery 持有，开始新扫描时清除。
struct CarLinkCandidate: Identifiable {
    /// CoreBluetooth 给本 App 的外设标识；用于本机去重和记录索引，不是 MAC 或认证凭据。
    let id: UUID
    /// 本轮广播或系统缓存中的名称，仅供用户辨认，不作为协议认证依据。
    let name: String
    /// 最近一次广播的 RSSI，单位 dBm；系统值 127 代表不可用，不能用于距离计算。
    let rssi: Int
    /// 身份解析失败时为 nil；有服务广播也可能是 CarLink 候选。
    let identity: CarLinkIdentity?
}

/// 扫描、GATT 检查和 BLE 网络引导；由建链页面连接网络，再交回本机 CarPlay 输出。
/// 管理器在主队列创建，所有代理回调、发布状态和超时处理均在主队列执行。
final class CarLinkDiscovery: NSObject, ObservableObject {
    /// 当前连接已释放时在主队列回调；true 只表示取得网络参数，供用户发起的有限对比测试使用。
    var onAttemptEnded: ((Bool) -> Void)?
    /// 最近的阶段说明或终止结果；停止后保留结果供分享，不代表媒体会话状态。
    @Published private(set) var status = "等待蓝牙初始化"
    /// 本轮最多 64 项，顺序为首次发现顺序；重复广播仅更新对应项。
    @Published private(set) var devices: [CarLinkCandidate] = []
    /// 本 App 是否已发起且尚未停止扫描，由扫描入口和停止入口修改。
    @Published private(set) var scanning = false
    /// 从发起连接直到取消／失败／断开回调完成期间为 true，用来禁止重入。
    @Published private(set) var busy = false
    /// 最近一次系统蓝牙状态是否为 poweredOn，由管理器代理回调更新。
    @Published private(set) var bluetoothReady = false
    /// 当前页面会话的脱敏事件，最多保留 120 条；扫描和连接追加记录，不清除上一轮失败原因。
    @Published private(set) var events: [String] = []

    /// 关闭筛选时列出附近所有 BLE 外设，仅供排查广播缺失；不自动连接任何设备。
    @Published var showAllDevices = false
    /// 用户可修改的请求逻辑地址；默认是本安装生成的本地单播标识，不声称为硬件 MAC。
    @Published var protocolAddress: String
    /// 用户明确选择的引导类型；1002 请求热点，1001 为直连兼容试验，不自动切换重发。
    var requestKind = 1002
    /// A07 使用先请求；false 仅保留给内部订阅兼容性排查，不作为本车型的标准要求。
    var requestBeforeSubscription = true
    private var bleConnectedAt: TimeInterval = 0
    /// 当前收到的临时网络参数；新操作、用户清除和本地保留期限届满时清除，不落盘。
    @Published private(set) var networkBootstrap: CarLinkNetworkBootstrap?
    /// 仅用于 UI 的本地保留期限，采用 systemUptime 单调时钟；不是车机热点失效时间。
    private var bootstrapExpiresAt: TimeInterval = 0
    /// 主队列保留本进程上一轮已交付的名称，只比较是否复用；不落盘、不写入日志，不代表系统当前 SSID。
    private static var previousDeliveredSSID: String?
    /// 本安装的逻辑身份，由 UserDefaults 初始化并持有，不使用 Apple 硬件标识。
    private let clientIdentifier: String
    /// 实验性网络引导与原有只读诊断共享同一个 BLE 会话，避免两个管理器争用外设。
    private enum Operation: Equatable { case inspect, bootstrap }
    private var operation: Operation = .inspect
    /// 对应当前 GATT 会话，开始检查或释放选择时清除，不能跨重连复用。
    private var requestCharacteristic: CBCharacteristic?
    private var replyCharacteristic: CBCharacteristic?
    /// 每次主动握手重新创建；输入仅限本次回复特征的通知，不拼接不同设备的字节。
    private var collector = CarLinkBootstrapCollector()
    /// 已开始写请求且正在等待网络参数；试验顺序可先于订阅成功，不能单独作为完成依据。
    private var awaitingBootstrap = false
    /// 本轮异步确认与已校验回复的唯一门控；日志直接读取它的确认状态，避免另存一套标志。
    private var delivery = CarLinkBootstrapGate(allowsReplyEvidence: false)
    /// 收到有效参数后保持当前 BLE，不在 Wi-Fi 交接前主动断开；最多保留到参数的本地期限。
    private var holdingNetwork = false
    /// 主队列查询当前 BLE 是否仍连接且未取消；不表示 Wi-Fi、CarLink 配对或媒体会话有效。
    var isHoldingNetworkConnection: Bool { holdingNetwork && selected?.state == .connected && !disconnecting }
    /// 已经生成且验证过的完整请求值，发出一次后清除；不按任意字节边界伪造分包。
    private var pendingRequest: Data?
    private var central: CBCentralManager!
    /// 当前扫描最多持有 64 个外设；用户选中连接前必须仍在此会话内。
    private var peripherals: [UUID: CBPeripheral] = [:]
    /// 当前连接或待取消的外设；收到断开回调后才释放，避免重入旧会话。
    private var selected: CBPeripheral?
    /// 主队列的一次性操作截止任务；完成、取消或蓝牙失效时撤销。
    private var deadline: DispatchWorkItem?
    /// 主队列 common 模式观察定时器；补充检查单调时钟截止点，恢复活跃时也主动核对。
    private var watchdog: Timer?
    /// 整轮与订阅步骤的 systemUptime 截止秒数；0 表示未启用，终止时同时清零。
    private var operationExpiresAt: TimeInterval = 0
    private var subscriptionExpiresAt: TimeInterval = 0
    /// 当前已请求但尚未返回特征列表的服务 UUID；连接开始、释放时清空。
    private var pendingServices: Set<CBUUID> = []
    /// 本轮特征检查发现了可写的请求特征；每次 inspect 初始化为 false。
    private var foundPhone = false
    /// 本轮特征检查发现了可读或可通知的回复特征；不表示已收到业务回复。
    private var foundHeadUnit = false
    /// 本轮任一特征发现发生错误时置位，禁止给出完整检查的结论。
    private var inspectionFailed = false
    /// 已向系统发出取消但还在等待终止回调，避免重复取消和覆盖终止结果。
    private var disconnecting = false
    /// 当前 BLE 操作阶段；连接开始时设置，终止回调释放选择时清空，用于准确报告超时位置。
    private var phase = "未发起连接"
    /// 本轮回复片数与字节数；开始握手时清零，仅作脱敏诊断，不保存原始通知内容。
    private var replyFragments = 0
    private var replyBytes = 0
    /// 当前页面会话创建时的单调时钟秒数；日志只记录相对此刻的耗时，不依赖系统日期。
    private let eventOrigin = ProcessInfo.processInfo.systemUptime
    /// 诊断会话随机短标记，不是车辆／手机身份；重新打开建链页时生成，用于区分历史记录。
    private let logSession = String(UUID().uuidString.prefix(8))
    /// 本页扫描、实际连接尝试及点击的累计次数；新页面从零开始，重复点击也单独编号。
    private var scanNumber = 0
    private var connectionNumber = 0
    private var clickNumber = 0
    /// 本轮连接的单调开始秒数与结论标记；开始连接时重置，防止主动取消与断开回调重复记结论。
    private var operationStartedAt: TimeInterval = 0
    private var outcomeRecorded = false
    /// 主队列调用现有主界面日志入口，同时更新设置页与 LocalDiagnosticLog；不重复直写文件。
    private let logSink: (String) -> Void
    /// 前台扫描持续时间，单位秒；从 startScan 发起扫描计时。
    private static let scanSeconds: Double = 18
    /// 整轮连接及服务检查的总持续时间，单位秒；从 inspect 发起连接计时。
    private static let inspectionSeconds: Double = 15
    /// 主动 BLE 引导的总时间上限，单位秒；超时后只取消当前尝试，不自动重试。
    private static let bootstrapSeconds: Double = 30
    /// 本地订阅观察期限，单位秒；不是 CarLink 规范超时，超时只终止本次试验，不重发请求。
    private static let subscriptionSeconds: Double = 12
    /// 临时热点信息在应用内最多保留 90 秒，不等同于对端承诺的有效期。
    private static let credentialRetentionSeconds: Double = 90

    /// onLog 接收已脱敏的事件，调用者接入现有日志入口；不得在回调中反向启动 BLE 操作。
    init(onLog: @escaping (String) -> Void) {
        logSink = onLog
        let defaults = UserDefaults.standard
        let identifier = defaults.string(forKey: "a07link.clientID") ?? UUID().uuidString
        let random = Array(UUID().uuidString.replacingOccurrences(of: "-", with: "").prefix(10))
        let address = "02:" + stride(from: 0, to: 10, by: 2).map {
            String(random[$0...($0 + 1)])
        }.joined(separator: ":").lowercased()
        let storedAddress = defaults.string(forKey: "a07link.logicalAddress") ?? address
        clientIdentifier = identifier
        protocolAddress = storedAddress
        defaults.set(identifier, forKey: "a07link.clientID")
        defaults.set(storedAddress, forKey: "a07link.logicalAddress")
        super.init()
        let version = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "未知"
        let build = Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? "未知"
        record("创建建链会话；\(ISO8601DateFormatter().string(from: Date()))；版本 \(version) (\(build))；\(ProcessInfo.processInfo.operatingSystemVersionString)")
        central = CBCentralManager(delegate: self, queue: .main)
    }

    deinit {
        watchdog?.invalidate()
        deadline?.cancel()
    }

    /// 开始一轮前台扫描；清空旧候选但保留本页诊断，不把旧广播当作当前设备状态。
    func startScan() {
        guard bluetoothReady else {
            status = "蓝牙尚不可用，请允许蓝牙并稍后重试"
            record(status)
            return
        }
        guard !busy else { record("扫描未开始：上一轮连接或取消尚未结束"); return }
        stopScan()
        devices.removeAll()
        peripherals.removeAll()
        clearNetworkInformation()
        scanNumber += 1
        scanning = true
        status = "正在扫描，请让车机停在 CarLink 等待连接页面"
        record("开始 BLE 扫描；未发送配对或连接请求")
        central.scanForPeripherals(withServices: nil, options: [
            CBCentralManagerScanOptionAllowDuplicatesKey: true
        ])
        scheduleDeadline(after: Self.scanSeconds) { [weak self] in self?.stopScan() }
    }

    /// 停止广播扫描；保留本轮结果供用户选择，未连接设备不会被主动访问。
    func stopScan() {
        guard scanning else { return }
        central.stopScan()
        scanning = false
        clearDeadline()
        status = "扫描结束：\(devices.count) 个候选设备"
        record("扫描结束")
    }

    /// 用户明确选中外设后才连接；连接成功仅开始 GATT 检查，不代表 CarLink 配对成功。
    func inspect(_ device: CarLinkCandidate) {
        start(device, operation: .inspect)
    }

    /// 用户点击设备后按选定方式请求网络参数；入口记录点击，不宣称配对或投屏完成。
    func requestNetwork(_ device: CarLinkCandidate) {
        if bluetoothReady, !busy {
            // 保存用户选择供本机重连和记录索引；不是信任声明，不输出标识。
            UserDefaults.standard.set(device.id.uuidString, forKey: "cwVehicleLinkVehicleID")
        }
        start(device, operation: .bootstrap)
    }

    private func start(_ device: CarLinkCandidate, operation: Operation) {
        clickNumber += 1
        record("收到设备连接请求 #\(clickNumber)；请求操作=\(operation == .bootstrap ? "网络引导" : "只读检查")")
        guard bluetoothReady else {
            status = "点击已收到，但蓝牙尚不可用，请稍后重试"
            record(status)
            return
        }
        guard !busy else {
            record("本次点击未重发：上一轮连接或取消尚未结束")
            return
        }
        guard let peripheral = peripherals[device.id] else {
            status = "点击已收到，但候选设备已过期，请重新扫描"
            record(status)
            return
        }
        stopScan()
        clearNetworkInformation()
        self.operation = operation
        pendingRequest = nil
        if operation == .bootstrap {
            do {
                pendingRequest = try CarLinkPhoneIdentity(
                    identifier: clientIdentifier, name: "CarWithin", model: "iPhone", address: protocolAddress
                ).request(kind: requestKind)
            } catch {
                status = "请求地址或身份格式无效，未连接外设"
                record(status)
                return
            }
        }
        connectionNumber += 1
        operationStartedAt = ProcessInfo.processInfo.systemUptime
        outcomeRecorded = false
        collector = CarLinkBootstrapCollector()
        replyFragments = 0
        replyBytes = 0
        awaitingBootstrap = false
        delivery = CarLinkBootstrapGate(allowsReplyEvidence: requestBeforeSubscription)
        holdingNetwork = false
        requestCharacteristic = nil
        replyCharacteristic = nil
        selected = peripheral
        peripheral.delegate = self
        busy = true
        disconnecting = false
        foundPhone = false
        foundHeadUnit = false
        inspectionFailed = false
        pendingServices.removeAll()
        let timeout = operation == .inspect ? Self.inspectionSeconds : Self.bootstrapSeconds
        operationExpiresAt = ProcessInfo.processInfo.systemUptime + timeout
        let timer = Timer(timeInterval: 0.5, repeats: true) { [weak self] _ in self?.checkTimeouts() }
        watchdog = timer
        RunLoop.main.add(timer, forMode: .common)
        phase = "建立 BLE 连接"
        status = "已点击设备，正在建立 BLE 连接（本轮最长 \(Int(timeout)) 秒）"
        record("向系统发起 BLE 连接；外设状态=\(peripheral.state.rawValue)")
        record("GATT 顺序：\(requestBeforeSubscription ? "先写请求再订阅（A07 默认）" : "先订阅再写请求（内部排查）")")
        record("开始连接时 Wi-Fi IPv4=\(ReceiverConfiguration.wifiIPv4Address() ?? "无")；请求类型=\(requestKind)")
        bleConnectedAt = 0
        record("本轮网络模式=\(requestKind == 1002 ? "热点请求" : "直连试验")；请求类型=\(requestKind)")
        record("BLE 请求参数：band=1，设备类别=iPhone，名称=CarWithin；MAC 字段为本安装生成的逻辑地址，不是 Wi-Fi 硬件地址；未记录身份标识和地址内容")
        central.connect(peripheral)
        scheduleDeadline(after: timeout) { [weak self] in
            guard let self else { return }
            self.finish("蓝牙操作超时：\(self.phase)；尚未取得可用网络连接")
        }
    }

    /// 主动结束所有无线操作；应用进入后台时也调用，不申请后台蓝牙运行权限。
    func stop() {
        stopScan()
        if selected != nil { finish("已停止检查") }
    }

    /// 手动去 Wi-Fi 设置时只暂停扫描；已收到参数的 BLE 暂不取消，回来后仍核对保留期限。
    func pauseForBackground() {
        if holdingNetwork {
            stopScan()
            record("已有网络参数，后台暂不主动取消 BLE；系统是否保留连接仍待验证")
        } else { stop() }
    }

    /// 报告仅包含运行环境、协议 UUID 和事件；不包含外设名称、设备标识及原始广播。
    var report: String {
        let version = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "未知"
        let build = Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? "未知"
        return (["CarWithin 车机建链 \(version) (\(build))", "状态：\(status)",
          "系统：\(ProcessInfo.processInfo.operatingSystemVersionString)",
          "扫描=\(scanning)，连接处理中=\(busy)，蓝牙可用=\(bluetoothReady)，候选数=\(devices.count)",
          "本记录只包含 BLE/GATT 和网络引导；CarPlay 与媒体会话状态以主界面为准。"] + events)
            .joined(separator: "\n")
    }

    private func record(_ message: String) {
        if events.count >= 120 { events.removeFirst() }
        let elapsed = ProcessInfo.processInfo.systemUptime - eventOrigin
        let line = "[CarLink 建链 \(logSession) 扫描\(scanNumber) 连接\(connectionNumber)] " + String(format: "+%.2fs ", elapsed) + message
        events.append(line)
        // 页面最近事件的条数限制不影响本地文件：每条事件均交给现有追加日志入口。
        logSink(line)
    }

    /// 建链页补充网络与生命周期步骤；只传固定阶段说明或错误码，不传含 SSID／口令的 UI 文案。
    func recordNetworkStep(_ message: String) {
        let age = bleConnectedAt > 0 ? String(format: "；距本轮 BLE 连接 %.2f 秒", ProcessInfo.processInfo.systemUptime - bleConnectedAt) : ""
        record(message + age)
    }

    /// 只记录已知系统错误域与整数错误码；不导出可能包含设备名称或口令的描述及 userInfo。
    private func recordError(_ error: Error?, context: String) {
        guard let failure = error as NSError? else { record("\(context)：系统未提供错误"); return }
        let knownDomains = ["CBErrorDomain", "CBATTErrorDomain", "NSPOSIXErrorDomain", "NSCocoaErrorDomain"]
        let domain = knownDomains.contains(failure.domain) ? failure.domain : "其他系统错误域"
        record("\(context)：\(domain)，错误码=\(failure.code)")
    }

    /// 超时使用 Dispatch 主队列的单调时钟；每个会话只保留一个截止任务。
    private func scheduleDeadline(after seconds: Double, action: @escaping () -> Void) {
        clearDeadline()
        let work = DispatchWorkItem(block: action)
        deadline = work
        DispatchQueue.main.asyncAfter(deadline: .now() + seconds, execute: work)
    }

    private func clearDeadline() {
        deadline?.cancel()
        deadline = nil
    }

    /// 所有调用均在主队列；不依赖特征回调才能超时，也不把回到前台视为新的等待周期。
    func checkTimeouts() {
        guard selected != nil, busy, !disconnecting else { return }
        let now = ProcessInfo.processInfo.systemUptime
        if holdingNetwork {
            if bootstrapExpiresAt > 0, now >= bootstrapExpiresAt {
                finish("网络交接保留期届满，释放 BLE；尚未收到 CarLink 配对完成确认")
                clearNetworkInformation()
            }
            return
        }
        if subscriptionExpiresAt > 0, now >= subscriptionExpiresAt {
            finish("订阅回复特征超时：\(Int(Self.subscriptionSeconds)) 秒内未收到 iOS 订阅结果；网络引导未完成")
        } else if operationExpiresAt > 0, now >= operationExpiresAt {
            finish("蓝牙操作超时：\(phase)；尚未取得可用网络连接")
        }
    }

    /// 在业务结束及释放选择时撤销所有观察，防止上一轮定时器影响下一轮。
    private func clearWatchdog() {
        watchdog?.invalidate()
        watchdog = nil
        operationExpiresAt = 0
        subscriptionExpiresAt = 0
    }

    /// 发起取消后仍保持 busy，直到 didDisconnect/didFailToConnect 回调结束旧会话。
    private func finish(_ message: String) {
        guard let peripheral = selected, !disconnecting else { return }
        clearDeadline()
        clearWatchdog()
        status = message
        record(message)
        recordOutcome(message)
        disconnecting = true
        record("已请求取消 BLE，等待系统终止回调")
        central.cancelPeripheralConnection(peripheral)
    }

    private func releaseSelection() {
        let hadSelection = selected != nil
        let receivedNetwork = networkBootstrap != nil
        clearDeadline()
        clearWatchdog()
        selected?.delegate = nil
        selected = nil
        pendingServices.removeAll()
        requestCharacteristic = nil
        replyCharacteristic = nil
        pendingRequest = nil
        awaitingBootstrap = false
        delivery.cancel()
        holdingNetwork = false
        collector = CarLinkBootstrapCollector()
        disconnecting = false
        phase = "未发起连接"
        busy = false
        if hadSelection { onAttemptEnded?(receivedNetwork) }
    }

    /// 一次尝试只生成一条结论；只记录阶段、耗时与确认标志，不输出网络参数对象。
    private func recordOutcome(_ reason: String) {
        guard selected != nil, !outcomeRecorded else { return }
        outcomeRecorded = true
        let elapsed = ProcessInfo.processInfo.systemUptime - operationStartedAt
        record("本轮结论：\(reason)；阶段=\(phase)，耗时=\(String(format: "%.2f", elapsed)) 秒，订阅确认=\(delivery.subscriptionAcknowledged)，写响应=\(delivery.writeAcknowledged)，回复片数=\(replyFragments)，回复字节数=\(replyBytes)，已取得网络参数=\(networkBootstrap != nil)")
    }

    /// 在本地主动删除临时口令；不会删除或修改用户在系统中保存的 Wi-Fi 配置。
    func clearNetworkInformation() {
        networkBootstrap = nil
        bootstrapExpiresAt = 0
    }

    /// 由视图定时器和重新回到前台时调用；后台暂停不会延长口令的本地保留时间。
    func expireNetworkInformation() {
        if networkBootstrap != nil && ProcessInfo.processInfo.systemUptime >= bootstrapExpiresAt {
            if holdingNetwork { finish("网络参数本地保留期届满，释放 BLE") }
            clearNetworkInformation()
        }
    }
}

extension CarLinkDiscovery: CBCentralManagerDelegate {
    func centralManagerDidUpdateState(_ central: CBCentralManager) {
        record("系统蓝牙状态=\(central.state.rawValue)，授权状态=\(CBManager.authorization.rawValue)")
        bluetoothReady = central.state == .poweredOn
        guard !bluetoothReady else {
            status = "蓝牙可用，请先打开车机 CarLink"
            return
        }
        stopScan()
        recordOutcome("系统蓝牙失效")
        releaseSelection()
        clearNetworkInformation()
        // 蓝牙失效使旧广播失去参考意义，恢复后需要重新扫描再选择设备。
        peripherals.removeAll()
        devices.removeAll()
        switch central.state {
        case .unauthorized: status = "请在系统设置中允许本 App 使用蓝牙"
        case .poweredOff: status = "请打开蓝牙"
        case .unsupported: status = "当前环境不支持 BLE，请使用真实 iPhone"
        default: status = "蓝牙暂不可用，等待系统恢复"
        }
        record("蓝牙状态变化，已清除当前连接")
    }

    func centralManager(_ central: CBCentralManager, didDiscover peripheral: CBPeripheral,
                        advertisementData: [String: Any], rssi RSSI: NSNumber) {
        guard scanning else { return }
        let serviceData = advertisementData[CBAdvertisementDataServiceDataKey] as? [CBUUID: Data] ?? [:]
        let services = advertisementData[CBAdvertisementDataServiceUUIDsKey] as? [CBUUID] ?? []
        let identityData = serviceData[CBUUID(string: CarLinkUUID.identity)]
        let candidate = services.contains(CBUUID(string: CarLinkUUID.advertisement)) || identityData != nil
        guard candidate || showAllDevices else { return }
        guard peripherals[peripheral.identifier] != nil || peripherals.count < 64 else { return }
        peripherals[peripheral.identifier] = peripheral
        let device = CarLinkCandidate(
            id: peripheral.identifier,
            name: [advertisementData[CBAdvertisementDataLocalNameKey] as? String, peripheral.name]
                .compactMap { $0?.trimmingCharacters(in: .whitespacesAndNewlines) }.first { !$0.isEmpty }
                ?? "CarLink 候选车机（未广播名称）",
            rssi: RSSI.intValue,
            identity: identityData.flatMap { CarLinkIdentity(advertisement: $0) }
        )
        if let index = devices.firstIndex(where: { $0.id == device.id }) {
            devices[index] = device
        } else {
            record("发现候选广播：CarLink 标志=\(candidate)，身份字段可解析=\(device.identity != nil)")
            let connectable = (advertisementData[CBAdvertisementDataIsConnectable] as? NSNumber).map { String($0.boolValue) } ?? "未提供"
            let serviceSummary = services.prefix(16).map(\.uuidString).joined(separator: ",")
            let dataSummary = serviceData.sorted { $0.key.uuidString < $1.key.uuidString }.prefix(16)
                .map { "\($0.key.uuidString):\($0.value.count)字节" }.joined(separator: ",")
            record("广播结构：RSSI=\(RSSI.intValue)dBm，可连接=\(connectable)，服务 UUID=[\(serviceSummary)]，服务数据长度=[\(dataSummary)]；未记录原始广播")
            devices.append(device)
        }
    }

    func centralManager(_ central: CBCentralManager, didConnect peripheral: CBPeripheral) {
        guard selected?.identifier == peripheral.identifier, !disconnecting else {
            central.cancelPeripheralConnection(peripheral)
            return
        }
        bleConnectedAt = ProcessInfo.processInfo.systemUptime
        record("BLE 已连接；开始发现服务，不代表 CarLink 已配对")
        phase = "发现 CarLink GATT 服务"
        status = "BLE 已连接，正在发现 CarLink 服务"
        peripheral.discoverServices([CBUUID(string: CarLinkUUID.gatt)])
    }

    func centralManager(_ central: CBCentralManager, didFailToConnect peripheral: CBPeripheral, error: Error?) {
        guard selected?.identifier == peripheral.identifier else { return }
        if !disconnecting {
            status = "BLE 连接失败"
            recordError(error, context: "BLE 连接失败")
        }
        record("已收到连接终止回调")
        recordOutcome("BLE 连接未建立")
        releaseSelection()
    }

    func centralManager(_ central: CBCentralManager, didDisconnectPeripheral peripheral: CBPeripheral, error: Error?) {
        guard selected?.identifier == peripheral.identifier else { return }
        if !disconnecting {
            if bleConnectedAt > 0 { record("BLE 实际连接持续 \(String(format: "%.2f", ProcessInfo.processInfo.systemUptime - bleConnectedAt)) 秒；未由 App 主动取消") }
            status = holdingNetwork ? "BLE 在网络交接期间断开，已收到的参数暂时保留" : "BLE 连接中断，检查未完成"
            recordError(error, context: "BLE 意外断开，阶段=\(phase)")
        }
        record("已收到外设断开回调")
        recordOutcome("BLE 已断开")
        releaseSelection()
    }
}

extension CarLinkDiscovery: CBPeripheralDelegate {
    func peripheral(_ peripheral: CBPeripheral, didModifyServices invalidatedServices: [CBService]) {
        record("收到服务变化事件：UUID=[\(invalidatedServices.prefix(16).map { $0.uuid.uuidString }.joined(separator: ","))]，当前设备匹配=\(selected?.identifier == peripheral.identifier)，取消中=\(disconnecting)")
        guard selected?.identifier == peripheral.identifier, !disconnecting else { return }
        if invalidatedServices.contains(where: { $0.uuid == CBUUID(string: CarLinkUUID.gatt) }) {
            finish("车机引导服务已变化，需重新扫描；未自动重试连接请求")
        }
    }

    func peripheral(_ peripheral: CBPeripheral, didDiscoverServices error: Error?) {
        guard selected?.identifier == peripheral.identifier, !disconnecting else { return }
        guard error == nil else {
            recordError(error, context: "GATT 服务发现失败")
            finish("GATT 服务发现失败")
            return
        }
        let services = peripheral.services ?? []
        guard !services.isEmpty else { finish("未发现预期 CarLink GATT 服务"); return }
        phase = "发现请求与回复特征"
        status = "已发现 CarLink 服务，正在检查请求与回复特征"
        pendingServices = Set(services.map(\.uuid))
        for service in services {
            record("发现服务 \(service.uuid.uuidString)")
            peripheral.discoverCharacteristics(nil, for: service)
        }
    }

    func peripheral(_ peripheral: CBPeripheral, didDiscoverCharacteristicsFor service: CBService, error: Error?) {
        guard selected?.identifier == peripheral.identifier, !disconnecting else { return }
        if error != nil {
            inspectionFailed = true
            recordError(error, context: "GATT 特征发现失败")
            record("特征发现失败；服务 \(service.uuid.uuidString)")
        } else {
            for characteristic in service.characteristics ?? [] {
                let properties = characteristic.properties
                record("特征 \(characteristic.uuid.uuidString) 属性位=\(properties.rawValue)")
                record("特征能力：read=\(properties.contains(.read))，write=\(properties.contains(.write))，writeWithoutResponse=\(properties.contains(.writeWithoutResponse))，notify=\(properties.contains(.notify))，indicate=\(properties.contains(.indicate))，isNotifying=\(characteristic.isNotifying)")
                // UUID 相同仍不够：至少确认请求特征可写、回复特征可读或可通知。
                if characteristic.uuid == CBUUID(string: CarLinkUUID.phone) {
                    foundPhone = properties.contains(.write) || properties.contains(.writeWithoutResponse)
                    requestCharacteristic = characteristic
                }
                if characteristic.uuid == CBUUID(string: CarLinkUUID.headUnit) {
                    foundHeadUnit = properties.contains(.notify) || properties.contains(.indicate) || properties.contains(.read)
                    replyCharacteristic = characteristic
                }
            }
        }
        pendingServices.remove(service.uuid)
        guard pendingServices.isEmpty else { return }
        if inspectionFailed {
            finish("GATT 检查不完整；不能判断协议兼容性")
        } else if foundPhone && foundHeadUnit {
            if operation == .inspect {
                finish("发现预期请求／回复特征；尚未验证 CarLink 配对和投屏")
            } else {
                guard let request = requestCharacteristic, let reply = replyCharacteristic,
                      request.properties.contains(.write),
                      reply.properties.contains(.notify) || reply.properties.contains(.indicate) else {
                    finish("当前特征不支持带响应写入和通知，停止本次试验")
                    return
                }
                // 试验模式只改变两个公开 GATT 操作的排队顺序，不跳过订阅成功或写响应校验。
                if requestBeforeSubscription { writeNetworkRequest(peripheral) }
                guard !disconnecting else { return }
                subscribeToReply(peripheral, characteristic: reply)
            }
        } else {
            finish("未发现完整的预期特征，需要核对车机版本")
        }
    }

    func peripheral(_ peripheral: CBPeripheral, didUpdateNotificationStateFor characteristic: CBCharacteristic, error: Error?) {
        record("订阅回调到达：特征=\(characteristic.uuid.uuidString)，当前设备匹配=\(selected?.identifier == peripheral.identifier)，当前回复特征匹配=\(characteristic === replyCharacteristic)，取消中=\(disconnecting)")
        guard selected?.identifier == peripheral.identifier, !disconnecting,
              operation == .bootstrap, characteristic === replyCharacteristic else { return }
        if holdingNetwork {
            record("已凭有效业务回复交付参数；迟到订阅回调仅记录，不因此取消网络交接")
            if error != nil { recordError(error, context: "网络交接期间的迟到订阅结果") }
            return
        }
        if error != nil { recordError(error, context: "回复通知订阅失败") }
        record("收到订阅回调；isNotifying=\(characteristic.isNotifying)")
        guard error == nil, characteristic.isNotifying else {
            finish("车机回复订阅失败，停止本次网络引导")
            return
        }
        subscriptionExpiresAt = 0
        if let parameters = delivery.confirmSubscription() { acceptNetwork(parameters) }
        if pendingRequest != nil { writeNetworkRequest(peripheral) }
        else if !holdingNetwork {
            phase = delivery.writeAcknowledged ? "等待车机网络参数" : "等待 GATT 请求写响应"
            status = "回复订阅已确认，等待请求写响应与网络参数"
        }
    }

    /// 标准模式订阅后写，试验模式写后订阅；每轮仅消费一次 pendingRequest，不分包重发。
    private func writeNetworkRequest(_ peripheral: CBPeripheral) {
        guard let target = requestCharacteristic, let request = pendingRequest else { return }
        let capacity = peripheral.maximumWriteValueLength(for: .withResponse)
        record("准备写请求；请求字节数=\(request.count)，带响应写容量=\(capacity)，订阅已确认=\(delivery.subscriptionAcknowledged)")
        record("GATT 写容量：withResponse=\(capacity) 字节，withoutResponse=\(peripheral.maximumWriteValueLength(for: .withoutResponse)) 字节；不据此假定对端支持长写入")
        guard request.count <= capacity else {
            finish("本机 GATT 写入容量不足；未发送截断请求")
            return
        }
        // CoreBluetooth 管理 ATT 长写入；不把任意分段的 JSON 当成多条协议请求。
        pendingRequest = nil
        awaitingBootstrap = true
        phase = "等待 GATT 请求写响应"
        status = "已发送建链请求，等待车机返回网络参数"
        record("发送一次 type=\(requestKind) 网络引导请求；逻辑地址接受情况待验证")
        peripheral.writeValue(request, for: target, type: .withResponse)
    }

    /// CoreBluetooth 的 setNotifyValue 同时支持 notify 与 indicate；不直接写系统管理的 CCCD。
    private func subscribeToReply(_ peripheral: CBPeripheral, characteristic: CBCharacteristic) {
        subscriptionExpiresAt = ProcessInfo.processInfo.systemUptime + Self.subscriptionSeconds
        status = "订阅车机网络引导回复（最多等待 \(Int(Self.subscriptionSeconds)) 秒）"
        phase = "订阅网络引导回复"
        record("请求订阅回复特征；notify=\(characteristic.properties.contains(.notify))，indicate=\(characteristic.properties.contains(.indicate))，当前已订阅=\(characteristic.isNotifying)")
        let descriptorSummary = characteristic.descriptors.map { $0.prefix(16).map { $0.uuid.uuidString }.joined(separator: ",") } ?? "尚未读取"
        record("回复特征的描述符缓存=[\(descriptorSummary)]；未额外读取描述符，不把空缓存当作缺少 CCCD")
        peripheral.setNotifyValue(true, for: characteristic)
    }

    func peripheral(_ peripheral: CBPeripheral, didWriteValueFor characteristic: CBCharacteristic, error: Error?) {
        record("写响应回调到达：特征=\(characteristic.uuid.uuidString)，当前设备匹配=\(selected?.identifier == peripheral.identifier)，当前请求特征匹配=\(characteristic === requestCharacteristic)，取消中=\(disconnecting)")
        guard selected?.identifier == peripheral.identifier, !disconnecting,
              characteristic === requestCharacteristic, awaitingBootstrap else { return }
        if error != nil {
            recordError(error, context: "GATT 请求写入失败")
            finish("GATT 请求写入失败；未建立网络连接")
        } else {
            record("收到 GATT 写响应；仍需等待有效业务回复")
            if let parameters = delivery.confirmWrite() { acceptNetwork(parameters) }
            else {
                phase = delivery.subscriptionAcknowledged ? "等待车机网络参数" : "订阅网络引导回复"
                status = "请求写入已确认，等待有效网络参数"
            }
        }
    }

    func peripheral(_ peripheral: CBPeripheral, didUpdateValueFor characteristic: CBCharacteristic, error: Error?) {
        record("值更新回调到达：特征=\(characteristic.uuid.uuidString)，字节数=\(characteristic.value?.count ?? 0)，当前回复特征匹配=\(characteristic === replyCharacteristic)，等待业务回复=\(awaitingBootstrap)，取消中=\(disconnecting)")
        guard selected?.identifier == peripheral.identifier, !disconnecting,
              operation == .bootstrap, awaitingBootstrap,
              !delivery.hasCompleteReply,
              characteristic === replyCharacteristic else { return }
        guard error == nil, let value = characteristic.value else {
            recordError(error, context: "读取网络引导通知失败")
            finish("读取网络引导通知失败")
            return
        }
        do {
            replyFragments += 1
            replyBytes += value.count
            record("收到回复第 \(replyFragments) 片：\(value.count) 字节，累计 \(replyBytes) 字节")
            guard let parameters = try collector.feed(value) else { return }
            record("网络参数解析完成；已收到请求写响应=\(delivery.writeAcknowledged)")
            record("网络参数摘要：type=\(parameters.kind)，频率=\(parameters.frequencyMHz)MHz，声明端口=\(parameters.port)，实际配对端口=\(parameters.pairingPort)；SSID 与口令不记日志")
            // A07 已实测在没有订阅状态回调时发送完整回复；先请求模式据此撤销订阅观察期限。
            if requestBeforeSubscription { subscriptionExpiresAt = 0 }
            if let ready = delivery.receive(parameters) { acceptNetwork(ready) }
        } catch {
            // 不输出 error.localizedDescription，解码错误上下文可能包含临时口令。
            let code = (error as? BootstrapError)?.rawValue ?? "decodeError"
            record("网络参数解析失败：\(code)，累计 \(replyBytes) 字节")
            finish("车机回复格式无效或超过限制，停止本次试验")
        }
    }

    /// 只有门控交付的已校验参数可进入网络阶段；保持 BLE，避免网络尚未接上就主动终止车机引导。
    private func acceptNetwork(_ parameters: CarLinkNetworkBootstrap) {
        let reused = Self.previousDeliveredSSID.map { $0 == parameters.ssid ? "相同" : "不同" } ?? "无上轮记录"
        record("本轮 BLE 回复的 Wi-Fi 名称与上轮=\(reused)；请求 type=\(requestKind)，回复 type=\(parameters.kind)；仅比较车机回复，不证明系统连着哪个 Wi-Fi")
        Self.previousDeliveredSSID = parameters.ssid
        bootstrapExpiresAt = ProcessInfo.processInfo.systemUptime + Self.credentialRetentionSeconds
        holdingNetwork = true
        awaitingBootstrap = false
        clearDeadline()
        operationExpiresAt = 0
        subscriptionExpiresAt = 0
        phase = "保持 BLE，准备车机 Wi-Fi"
        status = "已取得网络参数，保持 BLE 并准备加入车机网络"
        record("网络引导参数已交付：订阅状态回调=\(delivery.subscriptionAcknowledged)，有效回复可作为先请求模式的接收依据；未主动取消 BLE")
        networkBootstrap = parameters
        recordOutcome("已取得网络参数，保持 BLE 等待 Wi-Fi／CarLink 交接；不代表已配对或出画")
    }
}
