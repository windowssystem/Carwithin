import Foundation

final class CarLinkDirect {
    static let isAvailable: Bool = {
        #if CARLINK_DIRECT
        true
        #else
        false
        #endif
    }()

    enum PairingRequest: Equatable {
        case pin
        case replace
    }

    var onState: ((String) -> Void)?
    var onLog: ((String) -> Void)?
    var onPairing: ((PairingRequest, UUID) -> Void)?
    var onPairingEnded: (() -> Void)?
    var onTouches: (([TouchPoint]) -> Void)?
    var onControl: ((CarPlayControl) -> Void)?
    var onKeyframe: (() -> Void)?

    private let queue: DispatchQueue
    #if CARLINK_DIRECT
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
    private var fps = 30
    #endif

    init(queue: DispatchQueue) { self.queue = queue }

    deinit {
        #if CARLINK_DIRECT
        timer?.cancel()
        if let session { cw_clink_close(session) }
        #endif
    }

    func start(headUnit: String, localIP: String, fps: Int) {
        stop()
        #if CARLINK_DIRECT
        guard let support = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first else {
            onState?(CWL("无法打开 CarLink 配对存储。"))
            return
        }
        let directory = support.appendingPathComponent("CarLinkDirect", isDirectory: true)
        guard let handle = cw_clink_open(headUnit, localIP, directory.path) else {
            onState?(CWL("CarLink 直连启动失败。"))
            return
        }
        session = handle
        headUnitAddress = headUnit
        self.fps = fps
        let timer = DispatchSource.makeTimerSource(queue: queue)
        timer.schedule(deadline: .now(), repeating: .milliseconds(16), leeway: .milliseconds(4))
        timer.setEventHandler { [weak self] in self?.poll() }
        self.timer = timer
        timer.resume()
        #else
        onState?(CWL("当前构建未包含 CarLink 直连组件。"))
        #endif
    }

    func stop() {
        #if CARLINK_DIRECT
        timer?.cancel()
        timer = nil
        if let session {
            cw_clink_close(session)
            onTouches?([])
            if pairingID != nil { onPairingEnded?() }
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
        #endif
    }

    func reply(_ value: String, to request: UUID) {
        #if CARLINK_DIRECT
        guard let session, pairingID == request else { return }
        pairingID = nil
        cw_clink_reply(session, value)
        #endif
    }

    func append(_ unit: Data, codec: VideoCodec) {
        #if CARLINK_DIRECT
        guard let session, codec == .h264, unit.count <= 2 * 1024 * 1024,
              let nals = try? AnnexB.units(in: unit) else { return }
        var picture: [Data] = []
        var keyframe = false
        for nal in nals {
            if codec.parameterSet(nal) != nil {
                if parameterSets.absorb(nal) {
                    sentFormat = false
                    waitingForKeyframe = true
                }
            } else {
                picture.append(nal)
                keyframe = keyframe || codec.isRandomAccess(nal)
            }
        }
        if !sentFormat, parameterSets.isComplete,
           let config = try? parameterSets.decoderConfigurationRecord() {
            sentFormat = config.withUnsafeBytes { bytes in
                cw_clink_format(session, bytes.bindMemory(to: UInt8.self).baseAddress, bytes.count, UInt32(fps))
            }
        }
        guard sentFormat, !picture.isEmpty, !waitingForKeyframe || keyframe,
              let bytes = try? AnnexB.lengthPrefixed(picture) else { return }
        let pts = Int64(DispatchTime.now().uptimeNanoseconds / 1_000)
        bytes.withUnsafeBytes { data in
            cw_clink_video(session, data.bindMemory(to: UInt8.self).baseAddress, data.count, pts, keyframe)
        }
        waitingForKeyframe = false
        if !loggedFirstVideo {
            loggedFirstVideo = true
            onLog?("CarLink：首个实际 H.264 访问单元已交给媒体发送端，\(bytes.count) 字节，关键帧=\(keyframe)。")
        }
        #endif
    }

    #if CARLINK_DIRECT
    private func poll() {
        guard let session else { return }
        for _ in 0..<32 {
            let size = pollBuffer.withUnsafeMutableBufferPointer { buffer in
                cw_clink_poll(session, buffer.baseAddress, buffer.count)
            }
            guard size > 0 else { return }
            guard let json = (try? JSONSerialization.jsonObject(with: Data(pollBuffer.prefix(size)))) as? [String: Any]
            else { continue }
            handle(json)
            guard self.session == session else { return }
        }
    }

    private func handle(_ event: [String: Any]) {
        switch event["type"] as? String {
        case "keyframe":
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
        case "error":
            failed = true
            if let message = event["message"] as? String {
                if openingPairingChannel, message.contains("(os error \(ECONNREFUSED))") {
                    onState?(CWL("CarLink 配对端口被拒绝（{1}:57209，错误 61）。请确认车机已在当前 Wi-Fi 开启 CarLink。", [headUnitAddress]))
                } else if openingPairingChannel, message == "connect timeout" {
                    onState?(CWL("连接 CarLink 超时（{1}:57209）。请核对当前 Wi-Fi 和车机 IP。", [headUnitAddress]))
                } else {
                    onState?(CWL("CarLink 直连失败：{1}", [message]))
                }
            }
        case "state":
            switch event["value"] as? String {
            case "Connecting": onState?(CWL("正在连接 CarLink 车机…"))
            case "Authenticating":
                onState?(CWL("正在连接 CarLink 配对端口（{1}:57209）…", [headUnitAddress]))
            case "Negotiating":
                openingPairingChannel = false
                onState?(CWL("正在协商 CarLink 投屏…"))
            case "Playing":
                waitingForKeyframe = true
                onKeyframe?()
                onState?(CWL("CarLink 投屏会话已建立。"))
            case "Ended":
                if !failed { onState?(CWL("CarLink 会话已结束。")) }
                stop()
            default: break
            }
        default: break
        }
    }
    #endif
}
