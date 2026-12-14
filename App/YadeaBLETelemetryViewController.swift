// SPDX-License-Identifier: GPL-3.0-or-later
import UIKit

/// Native iOS Settings-styled page for Yadea BLE scanning, offline/V2 handshake diagnostics,
/// live TtpInfo telemetry inspection, and CSV ride data export.
/// Uses cell reuse, cached switch controls, observer tokens, and throttled reloads to keep
/// CPU overhead minimal and steady-state memory completely flat.
final class YadeaBLETelemetryViewController: UITableViewController {
    private static let valueCellID = "yadea.ble.value"
    private static let subtitleCellID = "yadea.ble.subtitle"
    private static let logCellID = "yadea.ble.log"
    private static let timeFormatter: DateFormatter = {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.dateFormat = "HH:mm:ss"
        return f
    }()

    private let client: YadeaVehicleBLEClient
    private let onSaveWiFiPreset: ((YadeaAPProfile) -> Void)?
    private var observerToken: UUID?
    private var reloadWork: DispatchWorkItem?
    private var pendingReloadAfterScroll = false

    private let showAllSwitch = UISwitch()
    private let recordingSwitch = UISwitch()
    private let autoReconnectSwitch = UISwitch()

    private enum Section: Int, CaseIterable {
        case status
        case devices
        case telemetry
        case recording
        case authAndConfig
        case logs
    }

    init(client: YadeaVehicleBLEClient, onSaveWiFiPreset: ((YadeaAPProfile) -> Void)? = nil) {
        self.client = client
        self.onSaveWiFiPreset = onSaveWiFiPreset
        super.init(style: .insetGrouped)
        title = CWL("雅迪蓝牙遥测")
    }

    required init?(coder: NSCoder) { fatalError("init(coder:) is not supported") }

    deinit {
        reloadWork?.cancel()
        if let token = observerToken {
            client.removeObserver(token)
        }
    }

    override func viewDidLoad() {
        super.viewDidLoad()
        tableView.cellLayoutMarginsFollowReadableWidth = true
        tableView.estimatedRowHeight = 52
        tableView.rowHeight = UITableView.automaticDimension
        if presentingViewController != nil && navigationController?.viewControllers.first === self {
            navigationItem.rightBarButtonItem = UIBarButtonItem(barButtonSystemItem: .done, target: self, action: #selector(dismissSelf))
        }

        showAllSwitch.addAction(UIAction { [weak self] _ in
            guard let self else { return }
            self.client.showAllDevices = self.showAllSwitch.isOn
        }, for: .valueChanged)
        recordingSwitch.addAction(UIAction { [weak self] _ in
            guard let self else { return }
            self.client.recordingEnabled = self.recordingSwitch.isOn
        }, for: .valueChanged)
        autoReconnectSwitch.addAction(UIAction { [weak self] _ in
            guard let self else { return }
            self.client.autoReconnectEnabled = self.autoReconnectSwitch.isOn
        }, for: .valueChanged)

        client.refreshRecorderStats()
    }

    override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)
        if observerToken == nil {
            observerToken = client.addObserver { [weak self] in
                self?.scheduleReload()
            }
        }
        syncSwitches()
        tableView.reloadData()
    }

    override func viewWillDisappear(_ animated: Bool) {
        super.viewWillDisappear(animated)
        reloadWork?.cancel()
        reloadWork = nil
        pendingReloadAfterScroll = false
        if let token = observerToken {
            client.removeObserver(token)
            observerToken = nil
        }
    }

    @objc private func dismissSelf() {
        dismiss(animated: true)
    }

    private func syncSwitches() {
        if showAllSwitch.isOn != client.showAllDevices { showAllSwitch.isOn = client.showAllDevices }
        if recordingSwitch.isOn != client.recordingEnabled { recordingSwitch.isOn = client.recordingEnabled }
        if autoReconnectSwitch.isOn != client.autoReconnectEnabled { autoReconnectSwitch.isOn = client.autoReconnectEnabled }
    }

    private func scheduleReload() {
        if tableView.isDragging || tableView.isDecelerating {
            pendingReloadAfterScroll = true
            return
        }
        guard reloadWork == nil else { return }
        let work = DispatchWorkItem { [weak self] in
            guard let self else { return }
            self.reloadWork = nil
            if self.tableView.isDragging || self.tableView.isDecelerating {
                self.pendingReloadAfterScroll = true
                return
            }
            self.syncSwitches()
            self.tableView.reloadData()
        }
        reloadWork = work
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.45, execute: work)
    }

    override func scrollViewDidEndDragging(_ scrollView: UIScrollView, willDecelerate decelerate: Bool) {
        if !decelerate && pendingReloadAfterScroll {
            pendingReloadAfterScroll = false
            syncSwitches()
            tableView.reloadData()
        }
    }

    override func scrollViewDidEndDecelerating(_ scrollView: UIScrollView) {
        if pendingReloadAfterScroll {
            pendingReloadAfterScroll = false
            syncSwitches()
            tableView.reloadData()
        }
    }

    // MARK: - Table Data Source

    override func numberOfSections(in tableView: UITableView) -> Int {
        Section.allCases.count
    }

    override func tableView(_ tableView: UITableView, titleForHeaderInSection section: Int) -> String? {
        switch Section(rawValue: section)! {
        case .status: return CWL("蓝牙连接状态")
        case .devices: return CWL("附近雅迪车辆（点按连接）")
        case .telemetry: return CWL("实时整车遥测（TtpInfo）")
        case .recording: return CWL("遥测数据记录与导出")
        case .authAndConfig: return CWL("鉴权诊断与热点推算")
        case .logs: return CWL("蓝牙通信日志")
        }
    }

    override func tableView(_ tableView: UITableView, titleForFooterInSection section: Int) -> String? {
        switch Section(rawValue: section)! {
        case .status:
            return CWL("连接前若雅迪官方 App 正在后台连接车辆，建议先划掉官方 App 避免蓝牙占线。实测时页面会自动显示车辆的 RandKey 鉴权模式（V1 离线可用 / V2 需 dkInfo）。")
        case .devices:
            return CWL("默认过滤名称以 YD 开头或广播雅迪服务的设备；若搜不到可打开「显示全部蓝牙设备」。iOS 会自动从厂商广播中提取 6 字节蓝牙 MAC。")
        case .telemetry:
            return CWL("只读解析 0x2A / 0x7A 整车状态报文（车速、精准 SOC、电压/电流/功率、温度、剩余续航、总里程、档位、故障码），不发送改限速或刷机指令。")
        case .recording:
            return CWL("遥测数据以标准 CSV 保存在本机（含时间戳、车速、SOC、电压、电流、功率、温度、续航、里程及原始 HEX），导出后可直接用 Excel / Python 分析。")
        case .authAndConfig:
            return CWL("如果车端返回 V1 离线鉴权，无需雅迪云账号即可直接读数；如果返回 V2 云端 Token 鉴权，填入一次车辆 dkInfo 即可本地加密保存并离线复用。")
        case .logs:
            return CWL("包含服务发现、RandKey 能力标志与报文摘要（dkInfo 已脱敏）。若实车出现异常可复制日志发给开发者排查。")
        }
    }

    override func tableView(_ tableView: UITableView, numberOfRowsInSection section: Int) -> Int {
        switch Section(rawValue: section)! {
        case .status:
            if client.isConnected {
                return client.phase == .needsToken ? 5 : 3
            }
            return client.savedDeviceID != nil ? 3 : 2
        case .devices:
            return max(1, client.visibleDevices.count) + 1
        case .telemetry:
            return client.latestSample == nil ? 1 : 8
        case .recording:
            return 4
        case .authAndConfig:
            return client.derivedAPProfile != nil ? 7 : 6
        case .logs:
            return 3
        }
    }

    override func tableView(_ tableView: UITableView, cellForRowAt indexPath: IndexPath) -> UITableViewCell {
        switch Section(rawValue: indexPath.section)! {
        case .status:
            return statusCell(for: indexPath.row)
        case .devices:
            return deviceCell(for: indexPath.row)
        case .telemetry:
            return telemetryCell(for: indexPath.row)
        case .recording:
            return recordingCell(for: indexPath.row)
        case .authAndConfig:
            return authConfigCell(for: indexPath.row)
        case .logs:
            return logCell(for: indexPath.row)
        }
    }

    // MARK: - Cell Builders (Pooled / Reused)

    private func makeCell(style: UITableViewCell.CellStyle = .value1, title: String, detail: String? = nil,
                          icon: (String, UIColor)? = nil, tint: UIColor? = nil, selectable: Bool = false,
                          accessoryType: UITableViewCell.AccessoryType = .none,
                          accessoryView: UIView? = nil) -> UITableViewCell {
        let reuseID = style == .subtitle ? Self.subtitleCellID : Self.valueCellID
        let cell = tableView.dequeueReusableCell(withIdentifier: reuseID) ?? UITableViewCell(style: style, reuseIdentifier: reuseID)
        var config = style == .subtitle ? UIListContentConfiguration.subtitleCell() : UIListContentConfiguration.valueCell()
        config.text = title
        config.secondaryText = detail
        config.textProperties.numberOfLines = 0
        config.secondaryTextProperties.numberOfLines = 0
        config.secondaryTextProperties.color = .secondaryLabel
        config.textProperties.color = tint ?? .label
        config.image = icon.map { SettingsIcon.image($0.0, $0.1) }
        cell.contentConfiguration = config
        cell.selectionStyle = selectable ? .default : .none
        cell.accessoryView = accessoryView
        cell.accessoryType = accessoryView == nil ? accessoryType : .none
        return cell
    }

    private func statusCell(for row: Int) -> UITableViewCell {
        if row == 0 {
            let color: UIColor
            switch client.phase {
            case .ready: color = .systemGreen
            case .needsToken: color = .systemOrange
            case .failed: color = .systemRed
            case .scanning, .connecting, .discovering, .authenticating: color = .systemBlue
            case .idle: color = .systemGray
            }
            let title = "\(client.phase.title) · \(client.bluetoothStateText)"
            return makeCell(style: .subtitle, title: title, detail: client.statusMessage,
                            icon: ("dot.radiowaves.left.and.right", color))
        }
        if client.isConnected {
            if row == 1 {
                return makeCell(title: CWL("手动查询一次状态"), icon: ("arrow.clockwise", .systemBlue), tint: .systemBlue, selectable: true)
            }
            if client.phase == .needsToken {
                if row == 2 {
                    return makeCell(title: CWL("填入 V2 dkInfo Token 并重试"), icon: ("key.fill", .systemOrange), tint: .systemOrange, selectable: true)
                }
                if row == 3 {
                    return makeCell(title: CWL("强制尝试离线鉴权"), icon: ("bolt.shield", .systemPurple), tint: .systemPurple, selectable: true)
                }
                return makeCell(title: CWL("断开连接"), icon: ("xmark.circle.fill", .systemRed), tint: .systemRed, selectable: true)
            }
            return makeCell(title: CWL("断开连接"), icon: ("xmark.circle.fill", .systemRed), tint: .systemRed, selectable: true)
        } else {
            if row == 1 {
                let title = client.isScanning ? CWL("停止扫描") : CWL("扫描雅迪车辆蓝牙")
                let symbol = client.isScanning ? "stop.fill" : "magnifyingglass"
                let color: UIColor = client.isScanning ? .systemOrange : .systemBlue
                return makeCell(title: title, icon: (symbol, color), tint: color, selectable: true)
            }
            let savedName = client.savedDeviceName.isEmpty ? CWL("上次车辆") : client.savedDeviceName
            return makeCell(title: CWL("快速重连：\(savedName)"), detail: client.savedMACAddress.isEmpty ? nil : client.savedMACAddress,
                            icon: ("bolt.horizontal.circle.fill", .systemGreen), tint: .systemGreen, selectable: true)
        }
    }

    private func deviceCell(for row: Int) -> UITableViewCell {
        let devices = client.visibleDevices
        let toggleRow = max(1, devices.count)
        if row == toggleRow {
            showAllSwitch.isOn = client.showAllDevices
            return makeCell(title: CWL("显示全部蓝牙设备"), icon: ("line.3.horizontal.decrease.circle", .systemGray), accessoryView: showAllSwitch)
        }
        if devices.isEmpty {
            let msg = client.isScanning ? CWL("正在扫描附近蓝牙设备…") : CWL("暂无扫描结果，请点上方「扫描雅迪车辆蓝牙」")
            return makeCell(style: .subtitle, title: msg, detail: nil)
        }
        let device = devices[row]
        let isCurrent = device.id == client.connectedDeviceID
        let macLine: String
        if let best = device.macCandidates.first {
            macLine = "MAC: \(best.address)（\(best.source)）· \(device.rssi) dBm"
        } else {
            macLine = "未从广播识别 MAC（连接后可手动输入）· \(device.rssi) dBm"
        }
        return makeCell(style: .subtitle, title: device.name, detail: macLine,
                        icon: ("scooter", isCurrent ? .systemGreen : .systemOrange),
                        selectable: true,
                        accessoryType: isCurrent ? .checkmark : .disclosureIndicator)
    }

    private func telemetryCell(for row: Int) -> UITableViewCell {
        guard let s = client.latestSample else {
            return makeCell(style: .subtitle, title: CWL("等待车端上报整车遥测报文…"),
                            detail: CWL("连接并完成鉴权后，实时车速、SOC、电压、电流、续航和里程会显示在这里。"))
        }
        func fmt(_ v: Double?, _ unit: String, _ dec: Int = 1) -> String {
            guard let v else { return "--" }
            return String(format: "%.\(dec)f %@", v, unit)
        }
        switch row {
        case 0:
            return makeCell(title: CWL("车速 / 档位"),
                            detail: "\(fmt(s.speedKmh, "km/h")) · \(s.gearLabel)",
                            icon: ("speedometer", .systemBlue))
        case 1:
            var parts: [String] = [fmt(s.socPercent, "%")]
            if let p = s.primarySOCPercent { parts.append(String(format: "主 %.1f%%", p)) }
            if let sec = s.secondarySOCPercent { parts.append(String(format: "副 %.1f%%", sec)) }
            return makeCell(title: CWL("精准电量 SOC"), detail: parts.joined(separator: " / "),
                            icon: ("battery.100", .systemGreen))
        case 2:
            let detail = "\(fmt(s.effectiveVoltageV, "V")) · \(fmt(s.effectiveCurrentA, "A")) · \(fmt(s.powerW, "W", 0))"
            return makeCell(title: CWL("电压 / 电流 / 功率"), detail: detail,
                            icon: ("bolt.fill", .systemYellow))
        case 3:
            var parts: [String] = []
            if let bv = s.busbarVoltageV { parts.append(String(format: "母线 %.1f V", bv)) }
            if let ba = s.busbarCurrentA { parts.append(String(format: "%.1f A", ba)) }
            if let t = s.batteryTempC { parts.append(String(format: "电池 %.1f °C", t)) }
            return makeCell(title: CWL("母线与电池温度"), detail: parts.isEmpty ? "--" : parts.joined(separator: " · "),
                            icon: ("thermometer.medium", .systemOrange))
        case 4:
            let detail = "剩余 \(fmt(s.remainingMileageKm, "km")) · ODO \(fmt(s.odoKm, "km"))"
            return makeCell(title: CWL("剩余续航 / 总里程"), detail: detail,
                            icon: ("road.lanes", .systemTeal))
        case 5:
            var parts = [s.parkingLabel, s.chargingLabel]
            if let minLeft = s.fullChargeRemainingMin, minLeft > 0 { parts.append("充满余 \(minLeft) 分") }
            if let side = s.sideBraceStatus { parts.append(side == 1 ? "边撑放下" : "边撑收起") }
            if let maxSpd = s.maxSpeedCurrentKmh { parts.append("限速 \(maxSpd) km/h") }
            return makeCell(title: CWL("车辆与充电状态"), detail: parts.joined(separator: " · "),
                            icon: ("lock.shield", .systemIndigo))
        case 6:
            return makeCell(title: CWL("故障码诊断"), detail: s.faultSummary,
                            icon: ("exclamationmark.triangle.fill", s.faultCodes.isEmpty ? .systemGreen : .systemRed))
        default:
            let detail = "\(s.packetType) · \(Self.timeFormatter.string(from: s.timestamp)) · \(s.rawHex.count / 2)B（点按复制 HEX）"
            return makeCell(title: CWL("最新原始报文"), detail: detail,
                            icon: ("doc.plaintext", .systemGray), selectable: true)
        }
    }

    private func recordingCell(for row: Int) -> UITableViewCell {
        switch row {
        case 0:
            recordingSwitch.isOn = client.recordingEnabled
            return makeCell(title: CWL("连接后自动记录 CSV"), icon: ("record.circle", .systemRed), accessoryView: recordingSwitch)
        case 1:
            let kb = Double(client.recordedTotalBytes) / 1024.0
            let detail = String(format: "%d 条（收包 %d 帧 · %.1f KB · %d 个文件）",
                                client.recordedRowCount, client.receivedPacketCount, kb, client.recordedFileCount)
            return makeCell(title: CWL("已采集遥测数据"), detail: detail, icon: ("chart.xyaxis.line", .systemTeal))
        case 2:
            return makeCell(title: CWL("导出遥测 CSV（分析用）"), icon: ("square.and.arrow.up", .systemBlue), tint: .systemBlue, selectable: true)
        default:
            return makeCell(title: CWL("清空本地遥测记录"), icon: ("trash.fill", .systemRed), tint: .systemRed, selectable: true)
        }
    }

    private func authConfigCell(for row: Int) -> UITableViewCell {
        switch row {
        case 0:
            let mac = client.savedMACAddress.isEmpty ? CWL("未设置（点按输入）") : client.savedMACAddress
            return makeCell(title: CWL("车辆蓝牙 MAC"), detail: mac,
                            icon: ("antenna.radiowaves.left.and.right", .systemOrange),
                            selectable: true, accessoryType: .disclosureIndicator)
        case 1:
            let hasToken = !client.savedDKInfo.isEmpty
            let detail = hasToken ? CWL("已保存（Keychain 加密，点按修改）") : CWL("未设置（仅 V2 车机需要）")
            return makeCell(title: CWL("V2 云端 Token（dkInfo）"), detail: detail,
                            icon: ("key.fill", .systemPurple),
                            selectable: true, accessoryType: .disclosureIndicator)
        case 2:
            let summary = client.authProfile?.summaryText ?? CWL("连接车辆后自动读取 RandKey 判定")
            return makeCell(style: .subtitle, title: CWL("RandKey 鉴权能力"), detail: summary, icon: ("checkmark.seal", .systemBlue))
        case 3:
            let info = client.deviceInfo
            let parts = [
                info.manufacturer.map { "厂商 \($0)" },
                info.firmwareVersion.map { "固件 \($0)" },
                info.hardwareVersion.map { "硬件 \($0)" }
            ].compactMap { $0 }
            return makeCell(style: .subtitle, title: CWL("车机蓝牙信息（180A）"),
                            detail: parts.isEmpty ? CWL("连接后自动读取") : parts.joined(separator: " · "),
                            icon: ("cpu", .systemGray))
        case 4:
            autoReconnectSwitch.isOn = client.autoReconnectEnabled
            return makeCell(title: CWL("断线自动重连"), icon: ("arrow.triangle.2.circlepath", .systemGreen), accessoryView: autoReconnectSwitch)
        case 5:
            if let ap = client.derivedAPProfile {
                return makeCell(style: .subtitle,
                                title: CWL("一键保存推算的仪表热点（\(ap.ssid)）"),
                                detail: "Wi-Fi 密码：\(ap.password)（点按保存预设并复制密码）",
                                icon: ("wifi", .systemOrange), tint: .systemOrange, selectable: true)
            }
            return makeCell(title: CWL("手动重试鉴权"), icon: ("arrow.clockwise.circle", .systemBlue), tint: .systemBlue, selectable: true)
        default:
            return makeCell(title: CWL("手动重试鉴权"), icon: ("arrow.clockwise.circle", .systemBlue), tint: .systemBlue, selectable: true)
        }
    }

    private func logCell(for row: Int) -> UITableViewCell {
        switch row {
        case 0:
            let cell = tableView.dequeueReusableCell(withIdentifier: Self.logCellID) ?? {
                let c = UITableViewCell(style: .default, reuseIdentifier: Self.logCellID)
                c.selectionStyle = .none
                let label = UILabel()
                label.tag = 9001
                label.font = .monospacedSystemFont(ofSize: 11.5, weight: .regular)
                label.textColor = .secondaryLabel
                label.numberOfLines = 0
                label.translatesAutoresizingMaskIntoConstraints = false
                c.contentView.addSubview(label)
                NSLayoutConstraint.activate([
                    label.leadingAnchor.constraint(equalTo: c.contentView.layoutMarginsGuide.leadingAnchor),
                    label.trailingAnchor.constraint(equalTo: c.contentView.layoutMarginsGuide.trailingAnchor),
                    label.topAnchor.constraint(equalTo: c.contentView.topAnchor, constant: 10),
                    label.bottomAnchor.constraint(equalTo: c.contentView.bottomAnchor, constant: -10)
                ])
                return c
            }()
            if let label = cell.contentView.viewWithTag(9001) as? UILabel {
                let tail = client.eventLogs.suffix(25)
                label.text = tail.isEmpty ? CWL("暂无蓝牙事件日志。") : tail.joined(separator: "\n")
            }
            return cell
        case 1:
            return makeCell(title: CWL("复制蓝牙诊断日志"), icon: ("doc.on.doc", .systemBlue), tint: .systemBlue, selectable: true)
        default:
            return makeCell(title: CWL("复制 RandKey 与最新报文"), icon: ("curlybraces", .systemBlue), tint: .systemBlue, selectable: true)
        }
    }

    // MARK: - Actions

    override func tableView(_ tableView: UITableView, didSelectRowAt indexPath: IndexPath) {
        tableView.deselectRow(at: indexPath, animated: true)
        switch Section(rawValue: indexPath.section)! {
        case .status:
            if client.isConnected {
                if indexPath.row == 1 {
                    client.queryStatusNow()
                } else if client.phase == .needsToken && indexPath.row == 2 {
                    promptDKInfo()
                } else if client.phase == .needsToken && indexPath.row == 3 {
                    client.retryAuthentication(forceOffline: true)
                } else {
                    client.disconnect()
                }
            } else {
                if indexPath.row == 1 {
                    client.isScanning ? client.stopScan() : client.startScan()
                } else if indexPath.row == 2 {
                    client.reconnectSaved()
                }
            }
        case .devices:
            let devices = client.visibleDevices
            guard indexPath.row < devices.count else { return }
            let device = devices[indexPath.row]
            client.connect(to: device.id, explicitMAC: device.bestMAC)
        case .telemetry:
            if indexPath.row == 7, let hex = client.latestSample?.rawHex {
                UIPasteboard.general.string = hex
                showAlert(title: CWL("已复制原始报文"), message: "\(hex.count / 2) 字节 HEX 已复制到剪贴板。")
            }
        case .recording:
            if indexPath.row == 2 {
                exportCSV(from: tableView.cellForRow(at: indexPath))
            } else if indexPath.row == 3 {
                confirmClearRecords()
            }
        case .authAndConfig:
            switch indexPath.row {
            case 0: promptMACAddress()
            case 1: promptDKInfo()
            case 5:
                if let ap = client.derivedAPProfile {
                    UIPasteboard.general.string = ap.password
                    onSaveWiFiPreset?(ap)
                    showAlert(title: CWL("已保存热点预设"),
                              message: "热点：\(ap.ssid)\n密码：\(ap.password)\n密码已复制到剪贴板。")
                } else {
                    client.retryAuthentication(forceOffline: false)
                }
            case 6:
                client.retryAuthentication(forceOffline: false)
            default:
                break
            }
        case .logs:
            if indexPath.row == 1 {
                UIPasteboard.general.string = client.eventLogs.joined(separator: "\n")
                showAlert(title: CWL("已复制"), message: CWL("蓝牙诊断日志已复制到剪贴板。"))
            } else if indexPath.row == 2 {
                var lines: [String] = []
                if let mac = client.savedMACAddress.isEmpty ? nil : client.savedMACAddress { lines.append("MAC: \(mac)") }
                if let rk = client.randKeyHex { lines.append("RandKey: \(rk)") }
                if let p = client.authProfile { lines.append("AuthProfile: \(p.summaryText)") }
                if let raw = client.latestSample?.rawHex { lines.append("LatestTTP: \(raw)") }
                UIPasteboard.general.string = lines.isEmpty ? CWL("暂无数据") : lines.joined(separator: "\n")
                showAlert(title: CWL("已复制"), message: lines.isEmpty ? CWL("当前还没有读取到 RandKey 或报文。") : CWL("RandKey 与最新报文已复制到剪贴板。"))
            }
        }
    }

    private func promptMACAddress() {
        let alert = UIAlertController(
            title: CWL("车辆蓝牙 MAC 地址"),
            message: CWL("用于雅迪 BLE 离线/V2 鉴权及推算仪表热点密码（6 段十六进制，例如 C1:28:5C:03:46:43）。"),
            preferredStyle: .alert
        )
        alert.addTextField { field in
            field.text = self.client.savedMACAddress
            field.placeholder = "C1:28:5C:03:46:43"
            field.autocapitalizationType = .allCharacters
            field.autocorrectionType = .no
        }
        alert.addAction(UIAlertAction(title: CWL("取消"), style: .cancel))
        alert.addAction(UIAlertAction(title: CWL("保存"), style: .default) { [weak self] _ in
            guard let self else { return }
            let raw = (alert.textFields?.first?.text ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            if raw.isEmpty {
                self.client.savedMACAddress = ""
                return
            }
            guard let normalized = YadeaBLEMACExtractor.normalizedMAC(raw) else {
                self.showAlert(title: CWL("格式错误"), message: CWL("请输入 12 位十六进制 MAC 地址，例如 C1:28:5C:03:46:43。"))
                return
            }
            self.client.savedMACAddress = normalized
            if self.client.isConnected {
                self.client.retryAuthentication(forceOffline: false)
            }
        })
        present(alert, animated: true)
    }

    private func promptDKInfo() {
        let alert = UIAlertController(
            title: CWL("V2 云端 Token（dkInfo）"),
            message: CWL("仅当车端 RandKey 提示「V2 云端 Token 鉴权」时需要。输入十六进制 dkInfo 会保存在系统 Keychain 中，留空保存可清除。"),
            preferredStyle: .alert
        )
        alert.addTextField { field in
            field.placeholder = CWL("输入十六进制 dkInfo（留空清除）")
            field.autocapitalizationType = .allCharacters
            field.autocorrectionType = .no
            field.isSecureTextEntry = true
        }
        alert.addAction(UIAlertAction(title: CWL("取消"), style: .cancel))
        alert.addAction(UIAlertAction(title: CWL("保存并重试"), style: .default) { [weak self] _ in
            guard let self else { return }
            let raw = (alert.textFields?.first?.text ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            if !raw.isEmpty, YadeaBLEMACExtractor.parseHex(raw) == nil {
                self.showAlert(title: CWL("格式错误"), message: CWL("dkInfo 必须是偶数位十六进制字符。"))
                return
            }
            self.client.savedDKInfo = raw
            if self.client.isConnected {
                self.client.retryAuthentication(forceOffline: false)
            }
        })
        present(alert, animated: true)
    }

    private func exportCSV(from sourceView: UIView?) {
        client.exportTelemetryCSV { [weak self] url in
            guard let self else { return }
            guard let url else {
                self.showAlert(title: CWL("暂无可导出数据"), message: CWL("请先连接雅迪车辆蓝牙并采集到遥测报文后再导出。"))
                return
            }
            let sheet = UIActivityViewController(activityItems: [url], applicationActivities: nil)
            sheet.popoverPresentationController?.sourceView = sourceView ?? self.view
            sheet.popoverPresentationController?.sourceRect = sourceView?.bounds ?? CGRect(x: self.view.bounds.midX, y: self.view.bounds.midY, width: 1, height: 1)
            self.present(sheet, animated: true)
        }
    }

    private func confirmClearRecords() {
        let alert = UIAlertController(
            title: CWL("清空本地遥测记录？"),
            message: CWL("将删除尚未导出的所有本地 CSV 遥测文件，此操作不可撤销。"),
            preferredStyle: .alert
        )
        alert.addAction(UIAlertAction(title: CWL("取消"), style: .cancel))
        alert.addAction(UIAlertAction(title: CWL("清空"), style: .destructive) { [weak self] _ in
            self?.client.clearTelemetryRecords {}
        })
        present(alert, animated: true)
    }

    private func showAlert(title: String, message: String) {
        let alert = UIAlertController(title: title, message: message, preferredStyle: .alert)
        alert.addAction(UIAlertAction(title: CWL("好"), style: .default))
        present(alert, animated: true)
    }
}
