import CoreBluetooth
import Foundation
import Network

/// ThinkerRide BLE control plus the three TCP channels used by the Kove 800X TFT.
/// Adapted from MapaX/KoveMirror (MIT), with bounded video writes and reconnect handling.
final class KoveConnection: NSObject, @unchecked Sendable {
    private let profile: Kove800XProfile
    private let localAddress: String
    private let onLog: (String) -> Void
    private let onControl: (CarPlayControl) -> Void
    private let queue = DispatchQueue(label: "CarWithin.kove.connection", qos: .userInitiated)
    private let condition = NSCondition()

    private var closed = false
    private var videoReady = false
    private var videoGeneration: UInt64 = 0
    private var videoWriteInFlight = false
    private var videoWriteSerial: UInt64 = 0
    private let listenerShutdown = DispatchGroup()
    private var listeners: [UInt16: NWListener] = [:]
    private var readyPorts = Set<UInt16>()
    private var lastVideoWrite: Double?
    private var lastHeartbeatWrite: Double?
    private var heartbeatPending = false
    private var controlConnection: NWConnection?
    private var videoConnection: NWConnection?
    private var heartbeatConnection: NWConnection?
    private var heartbeatTimer: DispatchSourceTimer?
    private var videoHeartbeatTimer: DispatchSourceTimer?
    private var bleHeartbeatTimer: DispatchSourceTimer?
    private var controlHandshakeCompleted = false
    private var controlParser = KoveControlParser()

    private var central: CBCentralManager?
    private var peripheral: CBPeripheral?
    private var writeCharacteristic: CBCharacteristic?
    private var notifyCharacteristic: CBCharacteristic?
    private var bleReady = false
    private var mirrorRequested = false
    private var mirrorSent = false
    private var stopping = false
    private var writeQueue: [Data] = []
    private var writing = false
    private var sequence: UInt16 = 0
    private var bleControlParser = KoveControlParser()
    private var lastHandlebarValue: Int?
    private var lastHandlebarAt = Date.distantPast

    private static let peripheralKey = "kove800XLastPeripheral"
    private let timeFormatter: DateFormatter = {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.calendar = Calendar(identifier: .gregorian)
        formatter.timeZone = .current
        formatter.dateFormat = "yyyy-MM-dd HH:mm:ss"
        return formatter
    }()

    init(localAddress: String, profile: Kove800XProfile,
         onLog: @escaping (String) -> Void, onControl: @escaping (CarPlayControl) -> Void) {
        self.localAddress = localAddress
        self.profile = profile
        self.onLog = onLog
        self.onControl = onControl
    }

    // A connection belongs to exactly one output session.
    func start() {
        queue.async { [self] in
            guard !stopping, !closed, central == nil else { return }
            setupListeners()
            #if DEBUG
            if InstrumentLab.current == nil { central = CBCentralManager(delegate: self, queue: queue) }
            #else
            central = CBCentralManager(delegate: self, queue: queue)
            #endif
        }
    }

    func stop() {
        // Release the old listeners before a rapid stop/start binds the same ports.
        let didStop = queue.sync { [self] in
            guard !closed, !stopping else { return false }
            condition.lock()
            stopping = true
            videoReady = false
            videoWriteInFlight = false
            videoWriteSerial &+= 1
            let previous = videoConnection
            videoConnection = nil
            condition.broadcast()
            condition.unlock()
            // This is the obsolete video stream only. Do not drain queued H.264
            // after stop. ThinkerRide immediately rebinds TCP 15456 on a preset switch.
            previous?.forceCancel()
            central?.stopScan()
            bleHeartbeatTimer?.cancel(); bleHeartbeatTimer = nil
            sendMirror(active: false)
            heartbeatTimer?.cancel(); heartbeatTimer = nil
            videoHeartbeatTimer?.cancel(); videoHeartbeatTimer = nil
            listeners.values.forEach { $0.cancel() }; listeners.removeAll()
            controlConnection?.cancel(); controlConnection = nil
            heartbeatConnection?.cancel(); heartbeatConnection = nil
            queue.asyncAfter(deadline: .now() + 0.45) { [self] in closeAfterWrites(attempt: 0) }
            return true
        }
        // NWListener.cancel() returns before the kernel releases the listening socket.
        // Wait outside its callback queue. A delayed release still has the bind retry.
        if didStop { _ = listenerShutdown.wait(timeout: .now() + 0.2) }
    }

    private func closeAfterWrites(attempt: Int) {
        guard !closed else { return }
        if (writeQueue.isEmpty && !writing) || attempt >= 20 {
            close()
        } else {
            queue.asyncAfter(deadline: .now() + 0.1) { [self] in closeAfterWrites(attempt: attempt + 1) }
        }
    }

    private func close() {
        condition.lock()
        if closed { condition.unlock(); return }
        closed = true
        videoReady = false
        videoWriteInFlight = false
        condition.broadcast()
        condition.unlock()

        central?.stopScan()
        if let peripheral { central?.cancelPeripheralConnection(peripheral) }
        central?.delegate = nil; central = nil
        peripheral?.delegate = nil; peripheral = nil
        writeCharacteristic = nil; notifyCharacteristic = nil
        bleReady = false
        mirrorSent = false
        writeQueue.removeAll(); writing = false
        bleControlParser = KoveControlParser()
    }

    func waitForVideo(timeout: TimeInterval = 6) throws -> UInt64 {
        condition.lock()
        defer { condition.unlock() }
        let deadline = Date().addingTimeInterval(timeout)
        while !closed && !stopping && !videoReady {
            if !condition.wait(until: deadline), !videoReady, !stopping, !closed {
                queue.async { [weak self] in self?.retryMirrorIfNeeded() }
                throw TailingError.timeout("等待凯越 800X 视频通道")
            }
        }
        guard !closed, !stopping else { throw TailingError.closed }
        return videoGeneration
    }

    // BLE may become usable before the TFT initiates its control connection.
    // Retry only while video is absent, and back off if the dashboard is idle.
    private var mirrorAttempts = 0
    private var nextMirrorAttempt = 0.0
    private func retryMirrorIfNeeded() {
        guard !closed, !stopping, videoConnection == nil, bleReady, !writing, writeQueue.isEmpty,
              ProcessInfo.processInfo.systemUptime >= nextMirrorAttempt else { return }
        mirrorSent = false
        sendMirror(active: true)
    }

    /// Sends one complete Annex-B access unit and waits for Network.framework to consume it.
    /// This bounds latency instead of queuing seconds of H.264 behind a slow Wi-Fi link.
    func sendH264(_ accessUnit: Data, generation: UInt64) throws {
        guard accessUnit.count > 4, accessUnit.count <= 8 * 1024 * 1024,
              accessUnit.prefix(4) == Data([0, 0, 0, 1]) else {
            throw TailingError.protocolFailure("凯越 800X H.264 Annex B 帧无效或过长")
        }
        condition.lock()
        guard !closed, !stopping, videoReady, videoGeneration == generation, let video = videoConnection else {
            condition.unlock()
            throw TailingError.closed
        }
        videoWriteSerial &+= 1
        let writeSerial = videoWriteSerial
        videoWriteInFlight = true
        condition.unlock()

        queue.async { [self] in
            guard videoConnection === video else { return }
            video.send(content: accessUnit, completion: .contentProcessed { [self] error in
                if let error {
                    markVideoDisconnected(video, reason: error.localizedDescription)
                    return
                }
                condition.lock()
                if videoWriteSerial == writeSerial {
                    lastVideoWrite = ProcessInfo.processInfo.systemUptime
                    videoWriteInFlight = false
                }
                condition.broadcast()
                condition.unlock()
            })
        }

        condition.lock()
        defer { condition.unlock() }
        var error: Error?
        let deadline = Date().addingTimeInterval(2)
        while videoWriteSerial == writeSerial && videoWriteInFlight && !closed && !stopping {
            if !condition.wait(until: deadline), videoWriteSerial == writeSerial, videoWriteInFlight {
                // A stalled write drops this video generation only; the session survives and
                // the next frame waits for a fresh VideoSize handshake and IDR.
                error = TailingError.timeout("凯越 800X 视频通道写入")
                videoReady = false
                videoWriteSerial &+= 1
                videoWriteInFlight = false
                condition.broadcast()
                queue.async { [self] in
                    markVideoDisconnected(video, reason: "写入超时")
                }
                break
            }
        }
        if let error { throw error }
        guard !stopping, !closed, videoWriteSerial == writeSerial else { throw TailingError.closed }
    }

    // MARK: - TCP listeners

    private func setupListeners() {
        setupListener(port: KoveProtocol.controlPort, name: "控制") { [weak self] in self?.acceptControl($0) }
        setupListener(port: KoveProtocol.heartbeatPort, name: "心跳") { [weak self] in self?.acceptHeartbeat($0) }
        setupListener(port: KoveProtocol.videoPort, name: "视频") { [weak self] in self?.acceptVideo($0) }
        onLog("凯越 800X 正在监听 \(localAddress):\(KoveProtocol.controlPort)/\(KoveProtocol.heartbeatPort)/\(KoveProtocol.videoPort)")
    }

    private func setupListener(port: UInt16, name: String, attempt: Int = 0,
                               handler: @escaping (NWConnection) -> Void) {
        guard !closed, !stopping, listeners[port] == nil else { return }
        let retry: (Error) -> Void = { [weak self] error in
            guard let self, !self.stopping, !self.closed else { return }
            self.readyPorts.remove(port)
            self.listeners.removeValue(forKey: port)?.cancel()
            let delay = min(5.0, 0.25 * Double(1 << min(attempt, 5)))
            if attempt < 3 || attempt % 12 == 0 {
                self.onLog("凯越 800X \(name)监听 TCP\(port) 暂不可用，\(delay) 秒后重试：\(error.localizedDescription)")
            }
            self.queue.asyncAfter(deadline: .now() + delay) { [weak self] in
                self?.setupListener(port: port, name: name, attempt: attempt + 1, handler: handler)
            }
        }
        do {
            let parameters = NWParameters.tcp
            parameters.allowLocalEndpointReuse = true
            parameters.requiredInterfaceType = .wifi
            let listener = try NWListener(using: parameters, on: NWEndpoint.Port(rawValue: port)!)
            listener.newConnectionHandler = { [weak self, weak listener] connection in
                guard let self, let listener, !self.stopping, self.listeners[port] === listener else {
                    connection.cancel()
                    return
                }
                handler(connection)
            }
            listenerShutdown.enter()
            listener.stateUpdateHandler = { [weak self, weak listener, listenerShutdown] state in
                if case .cancelled = state { listenerShutdown.leave(); return }
                guard let self, let listener, self.listeners[port] === listener else { return }
                switch state {
                case .ready:
                    self.readyPorts.insert(port)
                    self.onLog("凯越 800X \(name)通道 TCP\(port) 已就绪")
                    if self.mirrorRequested { self.sendMirror(active: true) }
                case .waiting:
                    self.readyPorts.remove(port)
                case .failed(let error):
                    retry(error)
                default:
                    break
                }
            }
            listeners[port] = listener
            listener.start(queue: queue)
        } catch { retry(error) }
    }

    private func acceptControl(_ connection: NWConnection) {
        controlConnection?.cancel()
        controlConnection = connection
        controlHandshakeCompleted = false
        controlParser = KoveControlParser()
        connection.stateUpdateHandler = { [weak self, weak connection] state in
            guard let self, let connection, self.controlConnection === connection else { return }
            switch state {
            case .ready:
                self.onLog("凯越 800X 仪表已回连控制通道")
                for packet in KoveProtocol.initialControlSequence() { self.send(connection, packet) }
                self.receiveControl(connection)
            case .failed(let error):
                self.onLog("凯越 800X 控制通道断开：\(error.localizedDescription)")
                self.controlConnection = nil
            case .cancelled:
                self.controlConnection = nil
            default:
                break
            }
        }
        connection.start(queue: queue)
    }

    private func receiveControl(_ connection: NWConnection) {
        connection.receive(minimumIncompleteLength: 1, maximumLength: 64 * 1024) {
            [weak self, weak connection] data, _, complete, error in
            guard let self, let connection, self.controlConnection === connection else { return }
            if let error {
                connection.cancel()
                self.onLog("凯越 800X 控制读取中断：\(error.localizedDescription)")
                return
            }
            if let data, !data.isEmpty {
                for event in self.controlParser.append(data) {
                    switch event {
                    case .heartbeat:
                        self.send(connection, KoveProtocol.tcpHeartbeat)
                    case .json(let json):
                        self.processIncomingJSON(json)
                    }
                }
                if !self.controlHandshakeCompleted {
                    self.controlHandshakeCompleted = true
                    self.queue.asyncAfter(deadline: .now() + 0.1) { [weak self] in
                        guard let self, !self.stopping, !self.closed,
                              self.controlConnection === connection else { return }
                        for packet in KoveProtocol.controlHandshakeSequence() { self.send(connection, packet) }
                        self.onLog("凯越 800X 控制握手完成")
                        if self.videoConnection == nil { self.sendMirror(active: true) }
                    }
                }
            }
            if complete { connection.cancel() } else { self.receiveControl(connection) }
        }
    }

    private func acceptHeartbeat(_ connection: NWConnection) {
        heartbeatConnection?.cancel()
        heartbeatConnection = connection
        heartbeatPending = false
        lastHeartbeatWrite = nil
        connection.stateUpdateHandler = { [weak self, weak connection] state in
            guard let self, let connection, self.heartbeatConnection === connection else { return }
            switch state {
            case .ready:
                self.onLog("凯越 800X 独立心跳通道已连接")
                self.startHeartbeat(connection)
            case .failed, .cancelled:
                self.heartbeatTimer?.cancel()
                self.heartbeatTimer = nil
                self.heartbeatConnection = nil
            default:
                break
            }
        }
        connection.start(queue: queue)
    }

    private func startHeartbeat(_ connection: NWConnection) {
        heartbeatTimer?.cancel()
        let timer = DispatchSource.makeTimerSource(queue: queue)
        timer.schedule(deadline: .now(), repeating: 0.2)
        timer.setEventHandler { [weak self, weak connection] in
            guard let self, let connection, self.heartbeatConnection === connection, !self.heartbeatPending else { return }
            self.heartbeatPending = true
            connection.send(content: KoveProtocol.tcpHeartbeat, completion: .contentProcessed { [weak self, weak connection] error in
                guard let self, let connection, self.heartbeatConnection === connection else { return }
                self.heartbeatPending = false
                if let error {
                    self.onLog("凯越 800X 独立心跳中断：\(error.localizedDescription)")
                    connection.cancel()
                } else {
                    self.lastHeartbeatWrite = ProcessInfo.processInfo.systemUptime
                }
            })
        }
        heartbeatTimer = timer
        timer.resume()
    }

    private func acceptVideo(_ connection: NWConnection) {
        condition.lock()
        let previous = videoConnection
        videoConnection = connection
        // Invalidate the old generation so no frame reaches the new socket before its
        // 69-byte VideoSize header completion sets videoReady again.
        videoReady = false
        videoWriteSerial &+= 1
        videoWriteInFlight = false
        condition.broadcast()
        condition.unlock()
        previous?.cancel()
        videoHeartbeatTimer?.cancel(); videoHeartbeatTimer = nil
        queue.asyncAfter(deadline: .now() + 5) { [weak self, weak connection] in
            guard let self, let connection, self.videoConnection === connection else { return }
            self.condition.lock()
            let pending = !self.videoReady
            self.condition.unlock()
            if pending { self.markVideoDisconnected(connection, reason: "视频握手超时") }
        }
        connection.stateUpdateHandler = { [weak self, weak connection] state in
            guard let self, let connection, self.videoConnection === connection else { return }
            switch state {
            case .ready:
                self.onLog("凯越 800X 视频通道已连接：\(self.profile.title) · H.264")
                let header = KoveProtocol.videoSizeHeader(width: self.profile.width, height: self.profile.height)
                connection.send(content: header, completion: .contentProcessed { [weak self, weak connection] error in
                    guard let self, let connection, self.videoConnection === connection else { return }
                    if let error {
                        self.markVideoDisconnected(connection, reason: error.localizedDescription)
                        return
                    }
                    self.lastVideoWrite = nil
                    self.mirrorSent = true
                    self.mirrorRequested = true
                    self.mirrorAttempts = 0
                    self.nextMirrorAttempt = 0
                    self.startVideoHeartbeat(connection)
                    self.watchVideoClose(connection)
                    self.condition.lock()
                    self.videoGeneration &+= 1
                    self.videoReady = true
                    self.condition.broadcast()
                    self.condition.unlock()
                })
            case .failed(let error):
                self.markVideoDisconnected(connection, reason: error.localizedDescription)
            case .cancelled:
                self.markVideoDisconnected(connection, reason: "连接已关闭")
            default:
                break
            }
        }
        connection.start(queue: queue)
    }

    private func watchVideoClose(_ connection: NWConnection) {
        connection.receive(minimumIncompleteLength: 1, maximumLength: 4096) {
            [weak self, weak connection] _, _, complete, error in
            guard let self, let connection, self.videoConnection === connection else { return }
            if complete || error != nil {
                self.markVideoDisconnected(connection, reason: error?.localizedDescription ?? "仪表关闭视频")
            } else {
                self.watchVideoClose(connection)
            }
        }
    }

    private func markVideoDisconnected(_ connection: NWConnection, reason: String) {
        guard videoConnection === connection else { return }
        condition.lock()
        videoConnection = nil
        videoReady = false
        videoWriteSerial &+= 1
        videoWriteInFlight = false
        condition.broadcast()
        condition.unlock()
        videoHeartbeatTimer?.cancel(); videoHeartbeatTimer = nil
        connection.cancel()
        mirrorSent = false
        let now = ProcessInfo.processInfo.systemUptime
        func age(_ value: Double?) -> String { value.map { String(Int((now - $0) * 1000)) } ?? "-" }
        onLog("凯越 800X 视频通道等待重连：\(reason) · 上次写入间隔(ms) 视频 \(age(lastVideoWrite)) 心跳 \(age(lastHeartbeatWrite)) · BLE \(bleReady)")
    }

    private func startVideoHeartbeat(_ connection: NWConnection) {
        videoHeartbeatTimer?.cancel()
        let timer = DispatchSource.makeTimerSource(queue: queue)
        timer.schedule(deadline: .now() + 2, repeating: 2)
        timer.setEventHandler { [weak self, weak connection] in
            guard let self, let connection, self.videoConnection === connection else { return }
            self.send(connection, KoveProtocol.tcpHeartbeat)
        }
        videoHeartbeatTimer = timer
        timer.resume()
    }

    private func send(_ connection: NWConnection, _ data: Data) {
        connection.send(content: data, completion: .contentProcessed { [weak self] error in
            guard let self, !self.stopping, let error else { return }
            if self.videoConnection === connection {
                self.markVideoDisconnected(connection, reason: error.localizedDescription)
            } else if self.heartbeatConnection === connection || self.controlConnection === connection {
                connection.cancel()
                self.onLog("凯越 800X TCP 写入异常：\(error.localizedDescription)")
            }
        })
    }

    // MARK: - BLE discovery and GATT

    private var serviceUUIDs: [CBUUID] { KoveProtocol.serviceUUIDs.map(CBUUID.init(string:)) }

    private func startScanning(servicesOnly: Bool = false) {
        guard let central, central.state == .poweredOn, !closed else { return }
        onLog("正在搜索凯越 800X 蓝牙仪表…")
        central.scanForPeripherals(withServices: servicesOnly ? serviceUUIDs : nil,
                                   options: [CBCentralManagerScanOptionAllowDuplicatesKey: false])
    }

    @discardableResult
    private func reconnectSavedPeripheral() -> Bool {
        guard let central,
              let value = UserDefaults.standard.string(forKey: Self.peripheralKey),
              let identifier = UUID(uuidString: value),
              let saved = central.retrievePeripherals(withIdentifiers: [identifier]).first else { return false }
        peripheral = saved
        saved.delegate = self
        if saved.state == .connected {
            onLog("复用已连接的凯越仪表 \(saved.name ?? "TFT")")
            saved.discoverServices(nil)
        } else {
            onLog("正在重连凯越仪表 \(saved.name ?? "TFT")…")
            central.connect(saved, options: nil)
        }
        return true
    }

    private func sendMirror(active: Bool) {
        if active {
            guard !stopping, !closed, videoConnection == nil else { return }
            mirrorRequested = true
            guard readyPorts.count == 3 else { return }
        } else {
            guard stopping else { return }
            mirrorRequested = false
        }
        guard bleReady else {
            if active { onLog("凯越 800X 等待蓝牙握手后开启投屏") }
            return
        }
        guard mirrorSent != active else { return }
        if active {
            mirrorAttempts += 1
            nextMirrorAttempt = ProcessInfo.processInfo.systemUptime + (mirrorAttempts < 3 ? 15 : 30)
        }
        mirrorSent = active
        for message in KoveProtocol.mirrorMessages(active: active) {
            sendJSON(message, allowDuringStop: !active)
        }
        onLog("凯越 800X 已发送\(active ? "开启" : "关闭")屏幕导航指令")
    }

    private func sendJSON(_ json: String, allowDuringStop: Bool = false) {
        guard bleReady, allowDuringStop || !stopping, peripheral != nil, writeCharacteristic != nil else { return }
        writeQueue.append(contentsOf: KoveProtocol.bleFrames(for: json, sequence: &sequence))
        if !writing { writing = true; drainWriteQueue() }
    }

    private func drainWriteQueue() {
        guard let peripheral, let characteristic = writeCharacteristic else { writing = false; return }
        guard !writeQueue.isEmpty else { writing = false; return }
        let type: CBCharacteristicWriteType = characteristic.properties.contains(.writeWithoutResponse) ? .withoutResponse : .withResponse
        if type == .withoutResponse && !peripheral.canSendWriteWithoutResponse {
            writing = false
            return
        }
        let data = writeQueue.removeFirst()
        let maximum = max(1, peripheral.maximumWriteValueLength(for: type))
        let count = min(maximum, data.count)
        let end = data.index(data.startIndex, offsetBy: count)
        peripheral.writeValue(data.subdata(in: data.startIndex..<end), for: characteristic, type: type)
        // One MTU slice per drain: the remaining bytes wait for the ACK callback
        // so a small MTU cannot push several chunks in a row.
        if end < data.endIndex {
            writeQueue.insert(Data(data[end...]), at: 0)
        }
        if type == .withoutResponse {
            queue.asyncAfter(deadline: .now() + 0.12) { [weak self] in self?.drainWriteQueue() }
        }
    }

    private func startBLEHeartbeat() {
        bleHeartbeatTimer?.cancel()
        sendJSON(KoveProtocol.bleHeartbeat)
        let timer = DispatchSource.makeTimerSource(queue: queue)
        timer.schedule(deadline: .now() + 5, repeating: 5)
        timer.setEventHandler { [weak self] in
            guard let self, !self.writing, self.writeQueue.isEmpty else { return }
            self.sendJSON(KoveProtocol.bleHeartbeat)
        }
        bleHeartbeatTimer = timer
        timer.resume()
    }

    private func beginBLEHandshakeIfReady() {
        guard !bleReady, !stopping, !closed,
              writeCharacteristic != nil, notifyCharacteristic?.isNotifying == true else { return }
        bleReady = true
        sequence = 0
        onLog("凯越 800X BLE 通道已就绪，开始 ThinkerRide 握手")
        for message in KoveProtocol.initialBLEMessages(time: timeFormatter.string(from: Date())) { sendJSON(message) }
        startBLEHeartbeat()
        if videoConnection != nil {
            mirrorSent = true
            onLog("凯越 800X 蓝牙已恢复，保留现有投屏")
        } else if mirrorRequested || controlHandshakeCompleted {
            sendMirror(active: true)
        }
    }

    private func processIncomingJSON(_ text: String) {
        guard let data = text.data(using: .utf8),
              let object = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else { return }
        if object["msg_id"] as? Int == 10, object["item"] as? Int == 4 {
            let tag = object["tag"] as? Int ?? 0
            sendJSON(KoveProtocol.timeMessage(timeFormatter.string(from: Date()), tag: tag))
            return
        }

        let function = (object["func"] as? String)?.uppercased() ?? ""
        let action = (object["act"] as? String)?.lowercased() ?? ""
        let candidateFunctions: Set<String> = ["MUSIC", "KEY", "MEDIA", "MOTOR_SIGNAL", "HANDLEBAR", "KEY_SIGNAL", "NAVI_KEY", "CONTROL", "BT_KEY"]
        let candidate = candidateFunctions.contains(function) || ["send_signal", "control", "key"].contains(action)
            || object["value"] != nil || object["key"] != nil || object["button"] != nil
        guard candidate else { return }
        let value = (object["value"] as? Int) ?? (object["key"] as? Int)
            ?? (object["button"] as? Int) ?? (object["status"] as? Int) ?? -1
        let pressed = (object["status"] as? Int ?? 1) == 1 || object["value"] != nil || object["key"] != nil
        guard pressed, (0...3).contains(value) else { return }
        let now = Date()
        guard lastHandlebarValue != value || now.timeIntervalSince(lastHandlebarAt) > 0.25 else { return }
        lastHandlebarValue = value; lastHandlebarAt = now
        let control: CarPlayControl
        switch value {
        case 0: control = .back
        case 1: control = .select
        case 2: control = .knobPrevious
        default: control = .knobNext
        }
        onLog("凯越车把按键 \(value) → \(control.title)")
        onControl(control)
    }
}

extension KoveConnection: CBCentralManagerDelegate {
    func centralManagerDidUpdateState(_ central: CBCentralManager) {
        guard !closed, !stopping else { return }
        // 排障：把 CoreBluetooth 的原始状态打出来（同一份代码在 1.1.0 能扫到、在我们的包扫不到时，
        // 差别就在这个状态或系统蓝牙授权上，而不是协议）。
        onLog("凯越 800X 蓝牙状态=\(central.state.rawValue)（5=poweredOn 3=unauthorized）")
        switch central.state {
        case .poweredOn:
            onLog("凯越 800X 蓝牙已就绪")
            if !reconnectSavedPeripheral() { startScanning() }
        case .poweredOff:
            onLog("请打开 iPhone 蓝牙以连接凯越 800X")
        case .unauthorized:
            onLog("请在系统设置中允许 CarWithin 使用蓝牙")
        default:
            onLog("凯越 800X 等待蓝牙状态恢复")
        }
    }

    func centralManager(_ central: CBCentralManager, didDiscover peripheral: CBPeripheral,
                        advertisementData: [String: Any], rssi RSSI: NSNumber) {
        let name = peripheral.name ?? (advertisementData[CBAdvertisementDataLocalNameKey] as? String) ?? ""
        let advertised = advertisementData[CBAdvertisementDataServiceUUIDsKey] as? [CBUUID] ?? []
        let upper = name.uppercased()
        let matched = ["CQKY", "KOVE", "THINKER", "TFT", "ZFBT"].contains(where: { upper.contains($0) })
            || advertised.contains(where: serviceUUIDs.contains)
        guard matched, !closed, !stopping else { return }
        // A second matching TFT must not steal the target while one is already connecting.
        if let current = self.peripheral, current !== peripheral,
           current.state == .connected || current.state == .connecting { return }
        guard peripheral.state == .disconnected else { return }
        onLog("发现凯越仪表 \(name.isEmpty ? "TFT" : name)，信号 \(RSSI)")
        self.peripheral = peripheral
        UserDefaults.standard.set(peripheral.identifier.uuidString, forKey: Self.peripheralKey)
        central.stopScan()
        peripheral.delegate = self
        central.connect(peripheral, options: [
            CBConnectPeripheralOptionNotifyOnConnectionKey: true,
            CBConnectPeripheralOptionNotifyOnDisconnectionKey: true,
            CBConnectPeripheralOptionNotifyOnNotificationKey: true
        ])
    }

    func centralManager(_ central: CBCentralManager, didConnect peripheral: CBPeripheral) {
        guard self.peripheral === peripheral, !closed, !stopping else { return }
        onLog("凯越 800X BLE 已连接，正在发现服务")
        writeCharacteristic = nil; notifyCharacteristic = nil
        bleReady = false
        mirrorSent = false
        writeQueue.removeAll(); writing = false
        bleControlParser = KoveControlParser()
        peripheral.delegate = self
        peripheral.discoverServices(nil)
    }

    func centralManager(_ central: CBCentralManager, didFailToConnect peripheral: CBPeripheral, error: Error?) {
        guard self.peripheral === peripheral, !closed, !stopping else { return }
        onLog("凯越 800X BLE 连接失败：\(error?.localizedDescription ?? "已取消")，重新搜索")
        self.peripheral = nil
        startScanning()
    }

    func centralManager(_ central: CBCentralManager, didDisconnectPeripheral peripheral: CBPeripheral, error: Error?) {
        guard self.peripheral === peripheral else { return }
        onLog("凯越 800X BLE 已断开：\(error?.localizedDescription ?? "连接结束")，等待重连")
        bleReady = false
        mirrorSent = false
        writeCharacteristic = nil; notifyCharacteristic = nil
        writeQueue.removeAll(); writing = false
        bleControlParser = KoveControlParser()
        bleHeartbeatTimer?.cancel(); bleHeartbeatTimer = nil
        // BLE control can time out while the separate Wi-Fi stream is still healthy.
        // Only a video socket failure or explicit stop should retire that generation.
        guard !closed, !stopping else { return }
        queue.asyncAfter(deadline: .now() + 1) { [weak self] in
            guard let self, !self.closed, !self.stopping, self.peripheral === peripheral,
                  peripheral.state == .disconnected else { return }
            central.connect(peripheral, options: nil)
            self.startScanning(servicesOnly: true)
        }
    }
}

extension KoveConnection: CBPeripheralDelegate {
    func peripheral(_ peripheral: CBPeripheral, didDiscoverServices error: Error?) {
        guard self.peripheral === peripheral, !closed, !stopping else { return }
        if let error { onLog("凯越 800X 服务发现失败：\(error.localizedDescription)"); return }
        guard let services = peripheral.services else { return }
        if let service = services.first(where: { serviceUUIDs.contains($0.uuid) }) {
            peripheral.discoverCharacteristics([
                CBUUID(string: KoveProtocol.writeCharacteristicUUID),
                CBUUID(string: KoveProtocol.notifyCharacteristicUUID)
            ], for: service)
        } else {
            for service in services { peripheral.discoverCharacteristics(nil, for: service) }
        }
    }

    func peripheral(_ peripheral: CBPeripheral, didDiscoverCharacteristicsFor service: CBService, error: Error?) {
        guard self.peripheral === peripheral, !closed, !stopping else { return }
        if let error { onLog("凯越 800X 特征发现失败：\(error.localizedDescription)"); return }
        guard let characteristics = service.characteristics else { return }
        for characteristic in characteristics {
            if characteristic.uuid.uuidString.lowercased() == KoveProtocol.writeCharacteristicUUID {
                writeCharacteristic = characteristic
            } else if writeCharacteristic == nil,
                      characteristic.properties.contains(.write) || characteristic.properties.contains(.writeWithoutResponse) {
                writeCharacteristic = characteristic
            }
            if characteristic.uuid.uuidString.lowercased() == KoveProtocol.notifyCharacteristicUUID {
                notifyCharacteristic = characteristic
            } else if notifyCharacteristic == nil,
                      characteristic.properties.contains(.notify) || characteristic.properties.contains(.indicate) {
                notifyCharacteristic = characteristic
            }
        }
        if let notifyCharacteristic, !notifyCharacteristic.isNotifying {
            peripheral.setNotifyValue(true, for: notifyCharacteristic)
        }
        beginBLEHandshakeIfReady()
    }

    func peripheral(_ peripheral: CBPeripheral, didUpdateNotificationStateFor characteristic: CBCharacteristic, error: Error?) {
        guard self.peripheral === peripheral, !closed, !stopping else { return }
        if let error { onLog("凯越 800X 订阅失败：\(error.localizedDescription)"); return }
        if characteristic.isNotifying {
            notifyCharacteristic = characteristic
            onLog("凯越 800X BLE 通知已开启")
            beginBLEHandshakeIfReady()
        }
    }

    func peripheral(_ peripheral: CBPeripheral, didUpdateValueFor characteristic: CBCharacteristic, error: Error?) {
        guard self.peripheral === peripheral, !closed, error == nil,
              characteristic.uuid == notifyCharacteristic?.uuid,
              let data = characteristic.value, !data.isEmpty else { return }
        for event in bleControlParser.append(data) {
            if case .json(let json) = event { processIncomingJSON(json) }
        }
    }

    func peripheral(_ peripheral: CBPeripheral, didWriteValueFor characteristic: CBCharacteristic, error: Error?) {
        guard self.peripheral === peripheral, characteristic === writeCharacteristic, !closed else { return }
        if let error { onLog("凯越 800X BLE 写入异常：\(error.localizedDescription)") }
        queue.asyncAfter(deadline: .now() + 0.05) { [weak self] in self?.drainWriteQueue() }
    }

    func peripheralIsReady(toSendWriteWithoutResponse peripheral: CBPeripheral) {
        guard self.peripheral === peripheral, !closed else { return }
        if !writing { writing = true; drainWriteQueue() }
    }
}
