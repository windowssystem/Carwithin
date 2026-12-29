import UIKit
import Combine
import Network
import NetworkExtension
import AVFAudio

/// 本次已完成的网络准备结果；由调用页面接管，再用于现有 CarPlay/CarLink 会话。
/// 成功仅指 Wi-Fi 地址已取得，不等于连接码验证、车机出画或触控已通过。
struct CarLinkPreparedNetwork {
    let bootstrap: CarLinkNetworkBootstrap  // 当前车机返回的网络参数，包含口令，不可写入日志。
    let localAddress: String               // 当前 iPhone Wi-Fi 接口的 IPv4 地址。
    let headUnitAddress: String            // 新网络的 IPv4 网关；仍需由 CarLink 配对验证。
    let port: UInt16                       // BLE 返回的配对端口；返回 0 时使用协议默认端口。
    let bootstrapConnection: CarLinkDiscovery // 主队列交接 BLE 所有权；上层在配对完成、新建链或保留期届满时释放。
    let pendingPIN: CarLinkPendingPIN?       // 仅交给同一轮配对；不进入连接信息、设置或诊断报告。
}

/// 在同一个 iPhone App 内完成车机发现与网络引导，不依赖 MFi 身份即可打开。
/// 所有 UI、BLE 观察和会话状态都在主队列；只连接用户点击的候选车机。
final class CarLinkSetupViewController: UITableViewController {
    /// 准备结果只回调一次；调用方负责接入已有 CarLink 会话，不在此页面启动另一套媒体栈。
    var onPrepared: ((CarLinkPreparedNetwork) -> Void)?
    var onNetworkReceived: ((CarLinkNetworkBootstrap) -> Void)?
    var onCancelled: (() -> Void)? // 用户取消后通知上层抑制自动重开页面，不改变配对记录。
    private let discovery: CarLinkDiscovery
    private var observations = Set<AnyCancellable>()  // 页面持有订阅，销毁时取消，不跨页面回调。
    /// 表格当前显示的候选快照；行数、内容与点击均使用它，避免广播更新改变正在点击的行。
    private var displayedDevices: [CarLinkCandidate] = []
    /// 主队列合并刷新任务；触摸或滚动期间延后，关闭页面时取消，不用广播频率驱动整表重载。
    private var refreshTask: DispatchWorkItem?
    private var network: CarLinkNetworkBootstrap?     // 本轮 BLE 参数；取消／过期时清除。
    private var credentialDeadline: TimeInterval = 0 // 单调时钟截止时刻，不代表车机承诺的口令有效期。
    private var message = "打开车机 ICCOA CarLink 配对页，再扫描并选择你的车机。"
    private var pathMonitor: NWPathMonitor?
    private var handoffMonitor: NWPathMonitor?
    private var handoffGeneration = UUID()
    private var handoffSnapshot = ""
    private var lastPathSummary: String?              // 本轮取址已记录的路由摘要，只在摘要改变时追加，开始新取址时清空。
    private var networkTimeout: DispatchWorkItem?
    private var attempt = UUID()                     // 隔离上次加入网络的迟到系统回调。
    private var joining = false                      // 从申请加入到取址完成期间禁止重复发起。
    private var autoJoinAttempted = false              // 每组已交付参数仅自动申请一次，系统失败后允许手动重试。
    /// 本机描述文件是否允许自动入网；nil 表示未知，false 时不调用必然缺少授权的系统配置接口。
    private var provisioningAllowsAutoJoin: Bool?
    private var finished = false                     // 网络结果最多交付一次，返回上层后停止所有监听。
    private var exporting = false                    // 从请求导出到收到文件回调期间为 true，防止重复生成分享界面。
    private var autoScanStarted = false              // 每次用户打开此页只自动扫描一次。
    private var autoConnectAttempted = false         // 只自动选择上次选过的同一 BLE 标识，不重试其他设备。
    private var expiryTimer: Timer?
    private var pendingPIN: CarLinkPendingPIN? // 开始 BLE 前取得；取消／换设备清除，成功取址后转交主界面。
    private let requestControl = UISegmentedControl(items: ["热点请求", "直连试验"]) // 仅改变下一轮 BLE 请求，不重发当前请求。

    /// 日志沿用主界面的设置与文件导出入口；从管理器创建起就记录，避免遗漏首个蓝牙回调。
    init(onLog: @escaping (String) -> Void) {
        discovery = CarLinkDiscovery(onLog: onLog)
        super.init(style: .insetGrouped)
    }
    required init?(coder: NSCoder) { fatalError("请使用 init(onLog:)") }

    override func viewDidLoad() {
        super.viewDidLoad()
        title = "发现并连接车机"
        navigationItem.leftBarButtonItem = UIBarButtonItem(barButtonSystemItem: .cancel, target: self, action: #selector(close))
        navigationItem.rightBarButtonItem = UIBarButtonItem(title: "导出日志", style: .plain, target: self, action: #selector(exportLog))
        if let url = Bundle.main.url(forResource: "embedded", withExtension: "mobileprovision"),
           let profile = try? Data(contentsOf: url) {
            provisioningAllowsAutoJoin = CarLinkWiFiProvisioning.allowsHotspotConfiguration(profile: profile)
        }
        let capability = provisioningAllowsAutoJoin.map { $0 ? "描述文件允许" : "描述文件未授予，使用手动入网" } ?? "未能确定，由系统 API 返回结果判断"
        discovery.recordNetworkStep("自动 Wi-Fi 配置权限：\(capability)；不记录描述文件其他内容")
        requestControl.selectedSegmentIndex = 0
        requestControl.addTarget(self, action: #selector(requestChanged), for: .valueChanged)
        discovery.requestBeforeSubscription = true
        discovery.recordNetworkStep("A07 固定使用先请求顺序；本页保留热点请求与直连试验供单独测试")
        // @Published 在赋值前通知；下一轮主队列读取，避免表格显示旧状态。
        discovery.$status.sink { [weak self] _ in self?.refreshSoon() }.store(in: &observations)
        // RSSI 重复广播不改变可选设备，避免 reloadData 取消正在进行的行点击。
        discovery.$devices.removeDuplicates(by: { previous, current in
            previous.map(\.id) == current.map(\.id) && previous.map(\.name) == current.map(\.name)
        }).sink { [weak self] _ in
            self?.refreshSoon()
            DispatchQueue.main.async { self?.connectRememberedVehicle() }
        }.store(in: &observations)
        discovery.$bluetoothReady.sink { [weak self] ready in
            guard ready else { return }
            DispatchQueue.main.async {
                guard let self, !self.finished, !self.autoScanStarted, !self.discovery.busy else { return }
                self.autoScanStarted = true
                self.discovery.recordNetworkStep("用户打开建链页，自动开始一次扫描；仅尝试上次选中的车机")
                self.discovery.startScan()
            }
        }.store(in: &observations)
        discovery.$busy.sink { [weak self] _ in self?.refreshSoon() }.store(in: &observations)
        discovery.$networkBootstrap.sink { [weak self] parameters in
            guard let self, !self.finished, let parameters else { return }
            self.network = parameters
            self.onNetworkReceived?(parameters)
            self.credentialDeadline = ProcessInfo.processInfo.systemUptime + 90
            self.message = "已收到网络参数，正在准备加入车机网络；系统无法自动加入时可手动连接。"
            self.startHandoffObservation(replyKind: parameters.kind)
            // 下一轮主队列再申请加入，等待 @Published 赋值及 BLE 门控交付收尾；不在发布回调中重入管理器。
            DispatchQueue.main.async { [weak self] in
                guard let self, !self.finished, !self.joining, !self.autoJoinAttempted,
                      UIApplication.shared.applicationState == .active, self.network != nil else { return }
                self.autoJoinAttempted = true
                self.discovery.recordNetworkStep("有效参数已交付，准备按签名权限加入协商网络；BLE 保持中=\(self.discovery.isHoldingNetworkConnection)")
                self.join(parameters)
            }
            self.refreshSoon()
        }.store(in: &observations)
        expiryTimer = Timer.scheduledTimer(withTimeInterval: 1, repeats: true) { [weak self] _ in self?.expireCredentials() }
        NotificationCenter.default.addObserver(self, selector: #selector(enteredBackground), name: UIApplication.didEnterBackgroundNotification, object: nil)
        NotificationCenter.default.addObserver(self, selector: #selector(returnedToForeground), name: UIApplication.didBecomeActiveNotification, object: nil)
        NotificationCenter.default.addObserver(self, selector: #selector(becameInactive), name: UIApplication.willResignActiveNotification, object: nil)
    }

    deinit {
        pendingPIN?.clear()
        expiryTimer?.invalidate()
        refreshTask?.cancel()
        pathMonitor?.cancel()
        handoffMonitor?.cancel()
        networkTimeout?.cancel()
        NotificationCenter.default.removeObserver(self)
    }

    /// 关闭页面只取消本次 BLE 与取址操作，不移除用户的系统 Wi-Fi 或车机配对记录。
    @objc private func close() {
        onCancelled?()
        discovery.recordNetworkStep("用户关闭建链页；已保存的诊断记录不清空")
        finished = true
        stopHandoffObservation()
        refreshTask?.cancel()
        attempt = UUID()
        discovery.stop()
        discovery.clearNetworkInformation()
        network = nil
        pendingPIN?.clear()
        pendingPIN = nil
        pathMonitor?.cancel()
        networkTimeout?.cancel()
        expiryTimer?.invalidate()
        dismiss(animated: true)
    }

    /// 不申请后台蓝牙扫描；去系统设置手动联网时，保留未过期的参数供返回后确认。
    @objc private func enteredBackground() {
        discovery.recordNetworkStep("应用进入后台，暂停当前建链操作")
        if handoffMonitor != nil {
            discovery.recordNetworkStep("保留网络交接观察；iOS 可能挂起后台 App，回调时间不等同于车机实际关闭热点时间")
        }
        discovery.pauseForBackground()
        attempt = UUID()
        joining = false
        pathMonitor?.cancel()
        networkTimeout?.cancel()
        message = network == nil ? "扫描或连接已暂停，请返回后重新扫描。" : "手动加入协商出的网络后，请返回确认。"
        refreshSoon()
    }

    /// 返回前台只更新提示，不在用户未点击时自动重发车机请求。
    @objc private func returnedToForeground() {
        discovery.recordNetworkStep("应用回到前台；未自动重发连接请求")
        discovery.checkTimeouts()
        if let monitor = handoffMonitor { recordHandoff(monitor.currentPath, context: "回到前台采样", force: true) }
        refreshSoon()
    }

    /// 用户打开此页才允许自动重连；只使用此前主动选择的标识，实际身份仍需 CarLink 公钥校验。
    private func connectRememberedVehicle() {
        guard !finished, !autoConnectAttempted, !discovery.busy, network == nil,
              presentedViewController == nil, UIApplication.shared.applicationState == .active,
              let saved = UserDefaults.standard.string(forKey: "cwVehicleLinkVehicleID"),
              let id = UUID(uuidString: saved), let device = discovery.devices.first(where: { $0.id == id }) else { return }
        autoConnectAttempted = true
        discovery.recordNetworkStep("扫描到上次选中的车机，先准备本轮配对输入；未跳过配对验证")
        prepareConnection(device)
    }

    /// 车机进入 CarLink 页即显示连接码；先取得输入，再消耗 BLE／热点的建链等待时间。
    private func prepareConnection(_ device: CarLinkCandidate) {
        guard !finished, !discovery.busy, presentedViewController == nil else { return }
        pendingPIN?.clear()
        pendingPIN = nil
        let root = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first?
            .appendingPathComponent("CarLinkDirect", isDirectory: true)
        if let root, CarLinkPairingStore.hasStoredPeer(root: root, vehicleID: device.id) {
            discovery.recordNetworkStep("已有本地车机信任候选，先尝试协议快速认证；若对端要求连接码仍弹窗输入")
            discovery.requestNetwork(device)
            return
        }
        discovery.stopScan()
        let alert = UIAlertController(title: "准备 CarLink 连接码",
            message: "输入车机 CarLink 页面当前显示的六位数字，再开始连接。连接码仅用于本轮，不会保存。", preferredStyle: .alert)
        let connect = UIAlertAction(title: "开始连接", style: .default) { [weak self, weak alert] _ in
            guard let self, !self.finished, !self.discovery.busy,
                  let value = alert?.textFields?.first?.text,
                  let input = CarLinkPendingPIN(value, vehicleID: device.id, now: ProcessInfo.processInfo.systemUptime) else { return }
            alert?.textFields?.first?.text = nil
            self.pendingPIN = input
            self.discovery.recordNetworkStep("用户已在 BLE 建链前准备本轮连接码；只保留内存，不记录内容")
            self.discovery.requestNetwork(device)
        }
        connect.isEnabled = false
        alert.addTextField { field in
            field.keyboardType = .numberPad
            field.isSecureTextEntry = true
            field.addAction(UIAction { [weak field, weak connect] _ in
                let bytes = field?.text?.utf8 ?? "".utf8
                connect?.isEnabled = bytes.count == 6 && bytes.allSatisfy { (48...57).contains($0) }
            }, for: .editingChanged)
        }
        alert.addAction(connect)
        alert.addAction(UIAlertAction(title: "稍后输入", style: .default) { [weak self] _ in
            guard let self, !self.finished, !self.discovery.busy else { return }
            self.discovery.recordNetworkStep("用户选择配对时再输入连接码；未预存输入")
            self.discovery.requestNetwork(device)
        })
        alert.addAction(UIAlertAction(title: "取消", style: .cancel))
        present(alert, animated: true)
    }

    /// 临时失去活跃状态只记录，不据此猜测出现了蓝牙配对弹窗，也不重启等待期限。
    @objc private func becameInactive() {
        discovery.recordNetworkStep("应用即将失去活跃状态；applicationState=\(UIApplication.shared.applicationState.rawValue)，低电量模式=\(ProcessInfo.processInfo.isLowPowerModeEnabled)")
    }

    /// 复用设置页的本地日志导出；同一串行写入队列先完成已有追加，再生成此次分享的文件。
    @objc private func exportLog() {
        guard !exporting, presentedViewController == nil else { return }
        exporting = true
        navigationItem.rightBarButtonItem?.isEnabled = false
        discovery.recordNetworkStep("用户导出诊断日志")
        LocalDiagnosticLog.export { [weak self] url in
            guard let self, !self.finished else { return }
            self.exporting = false
            self.navigationItem.rightBarButtonItem?.isEnabled = true
            guard let url else {
                let alert = UIAlertController(title: "导出失败", message: "本地日志暂时无法导出，请稍后重试。", preferredStyle: .alert)
                alert.addAction(UIAlertAction(title: "好", style: .default))
                self.present(alert, animated: true)
                return
            }
            let sheet = UIActivityViewController(activityItems: [url], applicationActivities: nil)
            sheet.popoverPresentationController?.barButtonItem = self.navigationItem.rightBarButtonItem
            self.present(sheet, animated: true)
        }
    }

    @objc private func requestChanged() {
        guard !discovery.busy, !joining else { return }
        pendingPIN?.clear()
        pendingPIN = nil
        discovery.requestKind = requestControl.selectedSegmentIndex == 0 ? 1002 : 1001
        stopHandoffObservation()
        discovery.recordNetworkStep("用户选择网络请求 type=\(discovery.requestKind)；未重发当前请求")
        network = nil
        discovery.clearNetworkInformation()
        message = "已切换请求方式，请选择车机；尚未收到网络参数。"
        refreshSoon()
    }

    /// 合并同一批状态变化；保持手指按下期间的行视图和候选快照稳定。
    private func refreshSoon() {
        guard !finished, refreshTask == nil else { return }
        let task = DispatchWorkItem { [weak self] in
            guard let self, !self.finished else { return }
            self.refreshTask = nil
            guard !self.tableView.isTracking, !self.tableView.isDragging,
                  !self.tableView.isDecelerating,
                  !self.tableView.visibleCells.contains(where: { $0.isHighlighted }) else {
                self.refreshSoon()
                return
            }
            self.displayedDevices = self.discovery.devices
            self.requestControl.isEnabled = !self.discovery.busy && !self.joining
            self.tableView.reloadData()
        }
        refreshTask = task
        DispatchQueue.main.asyncAfter(deadline: .now() + .milliseconds(100), execute: task)
    }

    /// 仅当前内存中的口令在 90 秒内可用于新操作；过期会使未完成的取址失效。
    private func expireCredentials() {
        discovery.expireNetworkInformation()
        guard network != nil, ProcessInfo.processInfo.systemUptime >= credentialDeadline else { return }
        network = nil
        pendingPIN?.clear()
        pendingPIN = nil
        attempt = UUID()
        stopHandoffObservation()
        joining = false
        pathMonitor?.cancel()
        networkTimeout?.cancel()
        message = "本轮网络参数已过期，请重新扫描并选择车机。"
        discovery.recordNetworkStep("本轮网络参数在应用内保留期已届满")
        refreshSoon()
    }

    override func numberOfSections(in tableView: UITableView) -> Int { 3 }
    override func tableView(_ tableView: UITableView, numberOfRowsInSection section: Int) -> Int {
        switch section {
        case 0: return 3
        case 1: return max(displayedDevices.count, 1)
        default: return network == nil ? 1 : 5
        }
    }
    override func tableView(_ tableView: UITableView, titleForHeaderInSection section: Int) -> String? {
        ["连接方式", "选择你的车机", "加入协商出的网络"][section]
    }
    override func tableView(_ tableView: UITableView, titleForFooterInSection section: Int) -> String? {
        switch section {
        case 0: return nil
        case 1: return "打开车机 CarLink 页面后，选择新出现的候选设备。音频蓝牙名称仅供参考，不代表已确认它与候选设备相同。"
        default: return "首次请复制密码，在系统 Wi-Fi 加入这里显示的网络，再返回确认。同一车机、同名网络已记住后，返回应用可自动继续；网络变更仍需确认。随后自动尝试已保存的配对记录，车机要求时才输入连接码。Powered by OpenXPlay."
        }
    }

    override func tableView(_ tableView: UITableView, cellForRowAt indexPath: IndexPath) -> UITableViewCell {
        let cell = UITableViewCell(style: .subtitle, reuseIdentifier: nil)
        cell.textLabel?.numberOfLines = 0
        cell.detailTextLabel?.numberOfLines = 0
        if indexPath.section == 0 {
            switch indexPath.row {
            case 0: cell.textLabel?.text = "网络请求"; cell.accessoryView = requestControl
            case 1: cell.textLabel?.text = discovery.scanning ? "停止扫描" : "扫描车机"; cell.textLabel?.textColor = .systemBlue
            case 2: cell.textLabel?.text = discovery.status
            default: break
            }
        } else if indexPath.section == 1 {
            if displayedDevices.isEmpty { cell.textLabel?.text = "尚未发现车机" }
            else {
                let candidate = displayedDevices[indexPath.row]
                cell.textLabel?.text = candidate.name
                cell.detailTextLabel?.text = "信号 \(candidate.rssi) dBm · 点击请求连接"
                if let name = currentAudioBluetoothName {
                    cell.detailTextLabel?.text?.append("\n当前音频蓝牙：\(name)（辅助信息）")
                }
            }
        } else if let network {
            switch indexPath.row {
            case 0:
                cell.textLabel?.text = network.ssid
                cell.detailTextLabel?.text = "车机回应类型 \(network.kind) · \(network.frequencyMHz) MHz · 配对端口 \(network.port == 0 ? 57209 : network.port)"
            case 1: cell.textLabel?.text = provisioningAllowsAutoJoin == false ? "当前签名需手动加入 Wi-Fi" : "申请加入车机网络"
            case 2: cell.textLabel?.text = "复制连接密码"
            case 3: cell.textLabel?.text = "确认已加入本页 Wi-Fi 并继续"
            default: cell.textLabel?.text = message
            }
            if (1...3).contains(indexPath.row) { cell.textLabel?.textColor = indexPath.row == 1 && provisioningAllowsAutoJoin == false ? .secondaryLabel : .systemBlue }
        } else { cell.textLabel?.text = message }
        return cell
    }

    override func tableView(_ tableView: UITableView, didSelectRowAt indexPath: IndexPath) {
        tableView.deselectRow(at: indexPath, animated: true)
        expireCredentials()
        guard !finished, !joining else { return }
        if indexPath.section == 0 && indexPath.row == 1 {
            guard !discovery.busy else { return }
            stopHandoffObservation()
            network = nil
            pendingPIN?.clear()
            pendingPIN = nil
            autoJoinAttempted = false
            if discovery.scanning {
                discovery.stopScan()
                message = "扫描已停止，可点击列表中的车机；尚未收到网络参数。"
            } else {
                message = "正在发现车机。出现设备后请点击该行，发起蓝牙连接。"
                discovery.startScan()
            }
        } else if indexPath.section == 1 && displayedDevices.indices.contains(indexPath.row) {
            guard !discovery.busy else {
                discovery.recordNetworkStep("忽略重复设备点击：上一轮仍在连接或保持 BLE，保留本轮 Wi-Fi 参数和网络观察")
                refreshSoon()
                return
            }
            stopHandoffObservation()
            network = nil
            autoJoinAttempted = false
            autoConnectAttempted = true
            message = "已点击设备，正在准备蓝牙连接；网络参数尚未取得。"
            prepareConnection(displayedDevices[indexPath.row])
        } else if indexPath.section == 2, let network {
            switch indexPath.row {
            case 1: if provisioningAllowsAutoJoin != false { join(network) }
            case 2:
                if let monitor = handoffMonitor { recordHandoff(monitor.currentPath, context: "复制密码前采样", force: true) }
                discovery.recordNetworkStep("用户复制临时 Wi-Fi 口令；未记录口令内容")
                // 仅在用户点击时复制口令，并限制为当前设备和 60 秒，防止通用剪贴板传播。
                UIPasteboard.general.setItems([[UIPasteboard.typeAutomatic: network.passphrase]], options: [
                    .localOnly: true, .expirationDate: Date().addingTimeInterval(60)
                ])
                message = "密码已复制，请在系统 Wi-Fi 中连接 \(network.ssid)。"
            case 3: confirmManualJoin(network)
            default: break
            }
        }
        refreshSoon()
    }

    /// 用户发起的系统热点加入请求；不打印 NSError 描述，避免第三方错误中包含口令。
    private func join(_ network: CarLinkNetworkBootstrap) {
        guard provisioningAllowsAutoJoin != false else {
            discovery.recordNetworkStep("未发起自动入网：签名描述文件未授予 Hotspot Configuration；等待手动加入协商网络")
            message = "当前签名没有自动加入权限。请复制密码，手动加入本页 Wi-Fi，返回后立即点击“确认已加入本页 Wi-Fi 并继续”。"
            refreshSoon()
            return
        }
        discovery.recordNetworkStep("用户申请系统加入车机协商出的网络；未记录 SSID 或口令")
        let token = UUID()
        attempt = token
        joining = true
        message = "正在请求系统加入车机网络，请处理 iOS 的连接提示。"
        let configuration = NEHotspotConfiguration(ssid: network.ssid, passphrase: network.passphrase, isWEP: false)
        // 去系统设置或暂时后台时也保留已加入的网络；临时加入在后台超过 15 秒后会断开。
        // 改为系统保存一天的配置，不因本 App 退到后台而触发该临时连接清理规则。
        configuration.joinOnce = false
        configuration.lifeTimeInDays = 1
        NEHotspotConfigurationManager.shared.apply(configuration) { [weak self] error in
            DispatchQueue.main.async {
                guard let self, self.attempt == token, !self.finished else { return }
                let failure = error as NSError?
                if let failure, !(failure.domain == NEHotspotConfigurationErrorDomain && failure.code == NEHotspotConfigurationError.alreadyAssociated.rawValue) {
                    let domain = failure.domain == NEHotspotConfigurationErrorDomain ? "NEHotspotConfigurationErrorDomain" : "其他系统错误域"
                    self.discovery.recordNetworkStep("系统加入网络未完成；错误域=\(domain)，错误码=\(failure.code)")
                    self.joining = false
                    self.message = "系统未完成加入（错误码 \(failure.code)）。请手动加入本页协商出的网络，返回后立即确认；该错误本身不能确定是权限还是系统配置原因。"
                    self.refreshSoon()
                    return
                }
                self.readNetwork(network, token: token)
            }
        }
        refreshSoon()
    }

    private func confirmManualJoin(_ network: CarLinkNetworkBootstrap) {
        expireCredentials()
        guard self.network != nil, !finished else { return }
        attempt = UUID()
        joining = true
        discovery.recordNetworkStep("用户点击确认已加入本页 Wi-Fi 并继续；无法读取 SSID 时依赖本次用户确认")
        if let monitor = handoffMonitor { recordHandoff(monitor.currentPath, context: "确认加入时采样", force: true) }
        readNetwork(network, token: attempt)
    }

    private func startHandoffObservation(replyKind: Int) {
        stopHandoffObservation()
        let generation = handoffGeneration
        let monitor = NWPathMonitor(requiredInterfaceType: .wifi)
        handoffMonitor = monitor
        discovery.recordNetworkStep("开始网络交接观察；本轮请求类型=\(discovery.requestKind)，回复类型=\(replyKind)；不自动加入或确认网络")
        monitor.pathUpdateHandler = { [weak self] path in
            guard let self, !self.finished, self.handoffGeneration == generation else { return }
            self.recordHandoff(path, context: "路由回调", force: false)
        }
        monitor.start(queue: .main)
    }

    private func stopHandoffObservation() {
        handoffGeneration = UUID()
        handoffMonitor?.cancel()
        handoffMonitor = nil
        handoffSnapshot = ""
    }

    private func recordHandoff(_ path: Network.NWPath, context: String, force: Bool) {
        let gateways = path.gateways.map { String(describing: $0) }.joined(separator: ",")
        let snapshot = "path=\(path.status)，本机IPv4=\(ReceiverConfiguration.wifiIPv4Address() ?? "无")，网关=[\(gateways)]，DNS=\(path.supportsDNS)，IPv4可用=\(path.supportsIPv4)，IPv6可用=\(path.supportsIPv6)，昂贵=\(path.isExpensive)，受限=\(path.isConstrained)，App状态=\(UIApplication.shared.applicationState.rawValue)，BLE仍保持=\(discovery.isHoldingNetworkConnection)"
        guard force || snapshot != handoffSnapshot else { return }
        handoffSnapshot = snapshot
        discovery.recordNetworkStep("[网络交接观察] \(context)：\(snapshot)；路由为系统观察值，不单独证明车机热点关闭原因")
    }

    /// 在加入完成后新建 Wi-Fi 路由监听，避免沿用旧热点的缓存网关；超时使用单调时钟。
    private func readNetwork(_ network: CarLinkNetworkBootstrap, token: UUID) {
        pathMonitor?.cancel()
        networkTimeout?.cancel()
        let monitor = NWPathMonitor(requiredInterfaceType: .wifi)
        pathMonitor = monitor
        lastPathSummary = nil
        message = "等待新网络分配 IPv4 地址。"
        discovery.recordNetworkStep("开始读取当前 Wi-Fi 的 IPv4 地址与网关")
        monitor.pathUpdateHandler = { [weak self] path in
            guard let self, self.attempt == token, !self.finished else { return }
            let interfaces = path.availableInterfaces.map { "\($0.name):\($0.type)" }.joined(separator: ",")
            let summary = "Wi-Fi 路由状态=\(path.status)，接口=[\(interfaces)]，昂贵网络=\(path.isExpensive)，受限网络=\(path.isConstrained)，DNS=\(path.supportsDNS)，IPv4=\(ReceiverConfiguration.wifiIPv4Address() ?? "无")"
            if self.lastPathSummary != summary {
                self.lastPathSummary = summary
                self.discovery.recordNetworkStep(summary)
            }
            guard path.status == .satisfied, let local = ReceiverConfiguration.wifiIPv4Address() else { return }
            let gateway = path.gateways.compactMap { endpoint -> String? in
                if case .hostPort(host: .ipv4(let address), port: _) = endpoint { return String(describing: address) }
                return nil
            }.first
            self.discovery.recordNetworkStep("当前取址网关=\(gateway ?? "无 IPv4 网关")；本机 IPv4=\(local)")
            guard let gateway, gateway != local, ReceiverConfiguration.validCarLinkAddress(gateway) else { return }
            // 保留短暂二次核对，避免旧地址交接；不再固定等待 1.5 秒消耗实车观察到的约 20 秒建链窗口。
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.25) { [weak self] in
                guard let self, self.attempt == token, !self.finished,
                      ReceiverConfiguration.wifiIPv4Address() == local,
                      monitor.currentPath.status == .satisfied,
                      monitor.currentPath.gateways.contains(where: { endpoint in
                          if case .hostPort(host: .ipv4(let address), port: _) = endpoint { return String(describing: address) == gateway }
                          return false
                      }) else { return }
                self.discovery.recordNetworkStep("网络取址完成；尚未验证 CarLink 配对、MFi 或画面")
                self.finished = true
                self.stopHandoffObservation()
                monitor.cancel()
                self.networkTimeout?.cancel()
                self.expiryTimer?.invalidate()
                // Wi-Fi 已取址仍不等于 CarLink 配对完成；把 BLE 管理器交给主界面，避免随建链页销毁断开。
                self.discovery.recordNetworkStep("网络取址结果交接给主界面；BLE 保持中=\(self.discovery.isHoldingNetworkConnection)，尚未主动取消")
                self.network = nil
                let result = CarLinkPreparedNetwork(bootstrap: network, localAddress: local,
                    headUnitAddress: gateway, port: network.pairingPort, bootstrapConnection: self.discovery,
                    pendingPIN: self.pendingPIN)
                self.pendingPIN = nil
                // 先结束当前模态转场，再把结果交回本 App 主界面，避免在关闭中的导航控制器上呈现。
                let completion = self.onPrepared
                self.dismiss(animated: true) { completion?(result) }
            }
        }
        monitor.start(queue: .main)
        let timeout = DispatchWorkItem { [weak self] in
            guard let self, self.attempt == token, !self.finished else { return }
            monitor.cancel()
            self.joining = false
            self.discovery.recordNetworkStep("读取网络地址超时：15 秒内未取得有效 IPv4 网关")
            self.message = "15 秒内未取得有效 IPv4 网关，尚未进入 CarLink 配对。请核对系统 Wi-Fi 或重新发起蓝牙建链。"
            self.refreshSoon()
        }
        networkTimeout = timeout
        DispatchQueue.main.asyncAfter(deadline: .now() + 15, execute: timeout)
        refreshSoon()
    }

    /// 只读当前音频路由，不改变音频会话；名称不能作为 BLE 外设或 CarLink 身份的认证依据。
    private var currentAudioBluetoothName: String? {
        let types: Set<AVAudioSession.Port> = [.bluetoothA2DP, .bluetoothHFP, .bluetoothLE]
        return AVAudioSession.sharedInstance().currentRoute.outputs.first { types.contains($0.portType) }?.portName
    }
}
