import Foundation
import Network

final class CarLinkVehicle {
    static let isAvailable: Bool = {
        #if CARLINK_VEHICLE
        true
        #else
        false
        #endif
    }()

    /// 旧 Rust 会话尚未退出时为 true；只读查询不会启动新连接。
    static var isRetiring: Bool {
        #if CARLINK_VEHICLE
        cw_vehicle_is_retiring()
        #else
        false
        #endif
    }

    enum PairingRequest: Equatable {
        case pin
        case replace
    }

    var onState: ((String) -> Void)?
    var onFailure: ((String) -> Void)?
    /// 串行协议队列输出网络诊断，不改 UI 连接状态；调用方接入原有日志，不输出凭据。
    var onDiagnostic: ((String) -> Void)?
    var onPairing: ((PairingRequest, UUID) -> Void)?
    var onPairingEnded: (() -> Void)?
    /// 车机侧 CarLink 身份／连接码已验证；不是 Apple MFi 认证，也不代表收到任何画面。
    /// 与其他协议回调一样，在本对象的串行队列调用；UI 调用者须切回主队列。
    var onAuthenticated: (() -> Void)?
    /// 启动前地址校验失败，或停止／协议结束已释放句柄时调用；在串行队列调用，不表示认证成功。
    var onTerminated: (() -> Void)?
    var onTouches: (([TouchPoint]) -> Void)?
    var onControl: ((CarPlayControl) -> Void)?
    var onKeyframe: (() -> Void)?

    private let queue: DispatchQueue
    #if CARLINK_VEHICLE
    private var session: OpaquePointer?
    private var timer: DispatchSourceTimer?
    private var pollBuffer = [UInt8](repeating: 0, count: 4096)
    private var pairingID: UUID?
    private var parameterSets = VideoParameterSets(codec: .h264)
    private var sentFormat = false
    private var waitingForKeyframe = true
    private var loggedFirstVideo = false
    private var failed = false
    private var openingPairingChannel = true
    private var headUnitAddress = ""
    /// 随本轮会话初始化的配对端口，用于连接及准确报告失败端点。
    private var authPort: UInt16 = 57209
    private var fps = 30
    private var networkMonitor: NWPathMonitor?
    private var networkLease: CarLinkNetworkLease? // 本轮固定本机地址；不同地址不会自动套用到旧会话。
    private var networkGeneration = UUID()         // 隔离 stop 后迟到的路由回调，每次开始与停止都更换。
    private var nextNetworkCheck: TimeInterval = 0 // systemUptime 下一次轮询秒数，最密每 0.5 秒一次。
    private var localAddress = ""
    private var routeSummary = "尚未收到 Wi-Fi 路由回调"
    private var lastNetworkDiagnostic = ""
    private var protocolPhase = "未启动"
    private var sessionLabel = ""
    private var sessionStartedAt: TimeInterval = 0
    private let compatibleVideo = CarLinkH264Video()
    #endif

    init(queue: DispatchQueue) { self.queue = queue }

    deinit {
        #if CARLINK_VEHICLE
        networkMonitor?.cancel()
        timer?.cancel()
        if let session { cw_vehicle_close(session) }
        #endif
    }

    /// 在网络建链完成后连接现有车机；authPort 必须为非零配对端口，失败通过 onState 返回。
    func start(headUnit: String, localIP: String, fps: Int, authPort: UInt16 = 57209) {
        stop()
        #if CARLINK_VEHICLE
        compatibleVideo.onDiagnostic = { [weak self] in self?.emitDiagnostic($0) }
        compatibleVideo.onNeedsKeyframe = { [weak self] in self?.onKeyframe?() }
        guard !Self.isRetiring else {
            onFailure?("上一轮 CarLink 尚在退出，请等待资源释放后重试。")
            return
        }
        guard ReceiverConfiguration.wifiIPv4Address() == localIP else {
            let message = "CarLink 未启动：本机 Wi-Fi 地址已改变，需重新建链。原地址 \(localIP)，当前 \(ReceiverConfiguration.wifiIPv4Address() ?? "无")。"
            onState?(message); onFailure?(message)
            onTerminated?()
            return
        }
        guard let support = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first else {
            onState?(CWL("无法打开 CarLink 配对存储。"))
            onFailure?(CWL("无法打开 CarLink 配对存储。"))
            return
        }
        let root = support.appendingPathComponent("CarLinkDirect", isDirectory: true)
        let vehicle = UserDefaults.standard.string(forKey: "cwVehicleLinkVehicleID").flatMap(UUID.init(uuidString:))
        let directory: URL
        do { directory = try CarLinkPairingStore.directory(root: root, vehicleID: vehicle) }
        catch { onFailure?("无法准备车机配对记录，请导出日志。"); return }
        emitDiagnostic("[CarLink 配对存储] 使用稳定车机索引=\(vehicle != nil)；未记录标识、密钥或连接码")
        guard authPort != 0, let handle = cw_vehicle_open(headUnit, localIP, directory.path, authPort) else {
            onState?(CWL("CarLink 直连启动失败。"))
            onFailure?(CWL("CarLink 直连启动失败。"))
            return
        }
        session = handle
        headUnitAddress = headUnit
        self.authPort = authPort
        self.fps = fps
        localAddress = localIP
        sessionLabel = String(UUID().uuidString.prefix(8))
        sessionStartedAt = ProcessInfo.processInfo.systemUptime
        networkLease = CarLinkNetworkLease(expectedAddress: localIP, missingGraceSeconds: 12)
        let generation = networkGeneration
        let monitor = NWPathMonitor(requiredInterfaceType: .wifi)
        networkMonitor = monitor
        monitor.pathUpdateHandler = { [weak self] path in
            guard let self, self.networkGeneration == generation, self.session != nil else { return }
            let gateway = path.gateways.map { String(describing: $0) }.joined(separator: ",")
            self.routeSummary = "path=\(path.status)，网关=[\(gateway)]，昂贵=\(path.isExpensive)，受限=\(path.isConstrained)"
            self.checkNetwork(force: true)
        }
        monitor.start(queue: queue)
        recordNetwork(context: "会话开始", force: true)
        let timer = DispatchSource.makeTimerSource(queue: queue)
        timer.schedule(deadline: .now(), repeating: .milliseconds(16), leeway: .milliseconds(4))
        timer.setEventHandler { [weak self] in self?.poll() }
        self.timer = timer
        timer.resume()
        #else
        onState?(CWL("当前构建未包含 CarLink 直连组件。"))
        onFailure?(CWL("当前构建未包含 CarLink 直连组件。"))
        #endif
    }

    func stop() {
        #if CARLINK_VEHICLE
        compatibleVideo.reset()
        networkGeneration = UUID()
        networkMonitor?.cancel()
        networkMonitor = nil
        networkLease = nil
        timer?.cancel()
        timer = nil
        if let session {
            let closingAt = ProcessInfo.processInfo.systemUptime
            emitDiagnostic("[CarLink 收尾 \(sessionLabel)] 开始停止媒体并等待协议生命周期退出")
            cw_vehicle_begin_close(session)
            let closed = cw_vehicle_wait_closed(session, 3000)
            // 关闭期间只导出诊断，不能把预期的 Ended 回调当成新失败并重入 stop。
            for _ in 0..<128 {
                let size = pollBuffer.withUnsafeMutableBufferPointer { cw_vehicle_poll(session, $0.baseAddress, $0.count) }
                guard size > 0 else { break }
                if let event = (try? JSONSerialization.jsonObject(with: Data(pollBuffer.prefix(size)))) as? [String: Any],
                   event["type"] as? String == "diagnostic", let message = event["message"] as? String {
                    emitDiagnostic("[CarLink 收尾 \(sessionLabel)] \(message)")
                }
            }
            cw_vehicle_close(session)
            emitDiagnostic("[CarLink 收尾 \(sessionLabel)] 生命周期已退出=\(closed)，等待耗时=\(Int((ProcessInfo.processInfo.systemUptime - closingAt) * 1000))ms；未退出时保留退役句柄并禁止新建链")
            onTouches?([])
            if pairingID != nil { onPairingEnded?() }
            onTerminated?()
        }
        session = nil
        pairingID = nil
        parameterSets = VideoParameterSets(codec: .h264)
        waitingForKeyframe = true
        loggedFirstVideo = false
        sentFormat = false
        failed = false
        openingPairingChannel = true
        headUnitAddress = ""
        localAddress = ""
        protocolPhase = "未启动"
        sessionLabel = ""
        sessionStartedAt = 0
        nextNetworkCheck = 0
        lastNetworkDiagnostic = ""
        routeSummary = "尚未收到 Wi-Fi 路由回调"
        #endif
    }

    func reply(_ value: String, to request: UUID) {
        #if CARLINK_VEHICLE
        guard let session, pairingID == request else { return }
        pairingID = nil
        cw_vehicle_reply(session, value)
        #endif
    }

    func append(_ unit: Data, codec: VideoCodec) {
        #if CARLINK_VEHICLE
        guard session != nil, codec == .h264, unit.count <= 2 * 1024 * 1024 else { return }
        do {
            if let data = try compatibleVideo.convert(unit) { appendCompatible(data) }
        } catch {
            let message = "CarLink 视频转换失败：\(error.localizedDescription)"
            onState?(message); onFailure?(message); stop()
        }
        #endif
    }

    #if CARLINK_VEHICLE
    private func appendCompatible(_ unit: Data) {
        guard let session, let nals = try? AnnexB.units(in: unit) else { return }
        var picture: [Data] = []
        var keyframe = false
        for nal in nals {
            if VideoCodec.h264.parameterSet(nal) != nil {
                if parameterSets.absorb(nal) {
                    sentFormat = false
                    waitingForKeyframe = true
                }
            } else {
                // 与 OpenXPlay 的无 AUD 封装保持一致；输入中已有的分隔符也不能挡在切片前。
                if VideoCodec.h264.nalType(nal) == 9 { continue }
                picture.append(nal)
                keyframe = keyframe || VideoCodec.h264.isRandomAccess(nal)
            }
        }
        if !sentFormat, parameterSets.isComplete,
           let config = try? parameterSets.decoderConfigurationRecord() {
            sentFormat = config.withUnsafeBytes { bytes in
                cw_vehicle_format(session, bytes.bindMemory(to: UInt8.self).baseAddress, bytes.count, UInt32(fps))
            }
        }
        guard sentFormat, !picture.isEmpty, !waitingForKeyframe || keyframe,
              let bytes = try? AnnexB.lengthPrefixed(picture) else { return }
        let pts = Int64(DispatchTime.now().uptimeNanoseconds / 1_000)
        bytes.withUnsafeBytes { data in
            cw_vehicle_video(session, data.bindMemory(to: UInt8.self).baseAddress, data.count, pts, keyframe)
        }
        waitingForKeyframe = false
        if !loggedFirstVideo {
            loggedFirstVideo = true
            onDiagnostic?("CarLink：首个实际 H.264 访问单元已交给媒体发送端，\(bytes.count) 字节，关键帧=\(keyframe)。")
        }
    }
    private func poll() {
        guard let session else { return }
        compatibleVideo.retryIfNeeded()
        for _ in 0..<32 {
            let size = pollBuffer.withUnsafeMutableBufferPointer { buffer in
                cw_vehicle_poll(session, buffer.baseAddress, buffer.count)
            }
            guard size > 0 else { break }
            guard let json = (try? JSONSerialization.jsonObject(with: Data(pollBuffer.prefix(size)))) as? [String: Any]
            else { continue }
            handle(json)
            guard self.session == session else { return }
        }
        checkNetwork()
    }

    private func handle(_ event: [String: Any]) {
        switch event["type"] as? String {
        case "diagnostic":
            if let message = event["message"] as? String {
                emitDiagnostic("[CarLink 会话 \(sessionLabel)] \(message)")
            }
        case "keyframe":
            compatibleVideo.requestKeyframe()
            waitingForKeyframe = true
            onKeyframe?()
        case "touch":
            guard let points = event["points"] as? [[Double]] else { return }
            onTouches?(points.compactMap { point in
                guard point.count == 3 else { return nil }
                return TouchPoint(id: Int(point[0]), x: point[1], y: point[2])
            })
        case "key":
            let keys: [CarPlayControl] = [.home, .back, .select, .knobPrevious, .knobNext, .knobPrevious,
                                           .knobNext, .playPause, .next, .previous, .siri]
            if let code = event["code"] as? Int, keys.indices.contains(code) { onControl?(keys[code]) }
        case "pin", "confirm":
            let id = UUID()
            pairingID = id
            onPairing?((event["type"] as? String) == "pin" ? .pin : .replace, id)
        case "pin-incorrect":
            failed = true
            onState?(CWL("CarLink 配对码不正确。"))
            onFailure?(CWL("CarLink 配对码不正确，请重新建链。"))
            stop()
        case "error":
            guard !failed else { return }
            failed = true
            recordNetwork(context: "协议错误发生时", force: true)
            let message = event["message"] as? String ?? "未知协议错误"
            var status = "CarLink 直连失败：\(message)"
            if openingPairingChannel, message.contains("(os error \(ECONNREFUSED))") {
                    status = "CarLink 配对端口被拒绝（\(headUnitAddress):\(authPort)，错误 61）。请确认已完成蓝牙建链并加入车机协商出的网络。"
                } else if openingPairingChannel, message == "connect timeout" {
                    status = "连接 CarLink 超时（\(headUnitAddress):\(authPort)）。请核对当前车机网络和 IP。"
                } else if message == "auth_version_unsupported" {
                    status = "CarLink 认证回复版本未被当前库接受，请导出认证回复摘要。"
                }
            onState?(status); onFailure?(status); stop()
        case "state":
            protocolPhase = event["value"] as? String ?? "未知"
            recordNetwork(context: "协议阶段变化", force: true)
            switch event["value"] as? String {
            case "Connecting": onState?(CWL("正在连接 CarLink 车机…"))
            case "Authenticating":
                onState?("正在连接 CarLink 配对端口（\(headUnitAddress):\(authPort)）…")
            case "Negotiating":
                openingPairingChannel = false
                onAuthenticated?()
                onState?(CWL("正在协商 CarLink 投屏…"))
            case "Playing":
                waitingForKeyframe = true
                compatibleVideo.requestKeyframe()
                onKeyframe?()
                onState?("CarLink 传输会话已连接，等待车机显示画面。")
            case "Ended":
                if !failed { onState?(CWL("CarLink 会话已结束。")); onFailure?(CWL("车机 CarLink 会话已结束，请重新建链。")) }
                stop()
            default: break
            }
        default: break
        }
    }

    /// 路由通知和轮询均在协议队列；无互联网不能单独判为断网，只按本机 IPv4 的有效性结束旧会话。
    private func checkNetwork(force: Bool = false) {
        guard session != nil else { return }
        let now = ProcessInfo.processInfo.systemUptime
        guard force || now >= nextNetworkCheck else { return }
        nextNetworkCheck = now + 0.5
        let current = ReceiverConfiguration.wifiIPv4Address()
        let state = networkLease?.observe(currentAddress: current, now: now)
        recordNetwork(context: "持续观察", force: false)
        guard state == .invalidated else { return }
        let reason = current == nil ? "本轮 Wi-Fi IPv4 连续丢失超过 12 秒" : "本轮 Wi-Fi IPv4 已改变"
        let message = "CarLink 已停止：\(reason)。启动地址 \(localAddress)，当前 \(current ?? "无 Wi-Fi IPv4")；请重新建链。此提示不表示检测到了旧 Wi-Fi 名称。"
        recordNetwork(context: "本轮网络地址失效", force: true)
        onState?(message)
        onFailure?(message)
        stop()
    }

    /// 只保存端点、阶段与路由；同样快照不重复刷文件，协议错误时强制保存一份当前值。
    private func recordNetwork(context: String, force: Bool) {
        let snapshot = "阶段=\(protocolPhase)，启动本机=\(localAddress)，当前本机=\(ReceiverConfiguration.wifiIPv4Address() ?? "无")，车机候选=\(headUnitAddress):\(authPort)，\(routeSummary)"
        guard force || snapshot != lastNetworkDiagnostic else { return }
        lastNetworkDiagnostic = snapshot
        let elapsed = ProcessInfo.processInfo.systemUptime - sessionStartedAt
        emitDiagnostic("[CarLink 网络监测 \(sessionLabel) +\(String(format: "%.2f", elapsed))s] \(context)：\(snapshot)")
    }

    private func emitDiagnostic(_ message: String) {
        if let onDiagnostic { onDiagnostic(message) } else { LocalDiagnosticLog.append(message) }
    }
    #endif
}
