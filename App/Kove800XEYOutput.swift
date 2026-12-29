// SPDX-License-Identifier: AGPL-3.0-only
// Adapted from xxjtong/carwithin-kove v1.0.7.3 (e4c86510ca153a6c58661fb8ad434fca511242ac).
import Foundation
import Network
#if SWIFT_PACKAGE
import TDSCarKitCore
#endif

final class Kove800XEYOutput {
    private let queue = DispatchQueue(label: "CarWithin.kove800xEY", qos: .userInitiated)
    private var control: NWConnection?
    private var video: NWConnection?
    private var controlBuffer = Data()
    private var videoBuffer = Data()
    private var target = ""
    private var running = false
    private var videoReady = false
    private var opening = H264OpeningFrame()
    private var awaitingKeyframe = true
    private var pendingVideoBytes = 0
    private let maximumVideoBacklog = 512 * 1024
    private var frameCount = 0
    private var startedAt = DispatchTime.now()
    private var onState: ((String) -> Void)?
    private var onLog: ((String) -> Void)?
    private var requestKeyframe: (() -> Void)?
    private var lastHeartbeatLog = DispatchTime.now()
    private var canvasWidth = 592
    private var canvasHeight = 800

    func start(targetAddress: String, width: Int = 592, height: Int = 800,
               onState: @escaping (String) -> Void, onLog: @escaping (String) -> Void, requestKeyframe: @escaping () -> Void) {
        queue.async { [weak self] in
            guard let self else { return }
            self.stopLocked(notify: false)
            self.target = targetAddress
            self.canvasWidth = max(320, width & ~1)
            self.canvasHeight = max(320, height & ~1)
            self.onState = onState
            self.onLog = onLog
            self.requestKeyframe = requestKeyframe
            self.running = true
            self.log("凯越：连接 \(targetAddress):11113/11111；启动后在仪表按 ESC 切到导航页")
            self.startControl()
            self.startVideo()
        }
    }

    func append(_ data: Data, codec: VideoCodec, keyframe: Bool) {
        guard codec == .h264, !data.isEmpty else { return }
        queue.async { [weak self] in
            guard let self, self.running else { return }
            if self.frameCount == 0 {
                let first = self.opening.accept(data)
                guard self.videoReady else { return }
                guard let first else {
                    self.requestKeyframe?()
                    return
                }
                self.awaitingKeyframe = false
                self.sendVideo(first)
                return
            }
            guard self.videoReady else { return }
            guard self.pendingVideoBytes <= self.maximumVideoBacklog else {
                self.awaitingKeyframe = true
                return
            }
            if self.awaitingKeyframe {
                guard keyframe else { self.requestKeyframe?(); return }
                self.awaitingKeyframe = false
            }
            self.sendVideo(data)
        }
    }


    func stop() {
        queue.async { [weak self] in self?.stopLocked(notify: true) }
    }

    private func stopLocked(notify: Bool) {
        running = false
        frameCount = 0
        opening = H264OpeningFrame()
        videoReady = false
        awaitingKeyframe = true
        pendingVideoBytes = 0
        control?.cancel()
        video?.cancel()
        control = nil
        video = nil
        controlBuffer.removeAll(keepingCapacity: false)
        videoBuffer.removeAll(keepingCapacity: false)
        if notify { log("凯越：已停止") }
    }

    private func startControl() {
        guard control == nil else { return }
        guard let port = NWEndpoint.Port(rawValue: 11113) else { return }
        let c = NWConnection(host: NWEndpoint.Host(target), port: port, using: .tcp)
        control = c
        c.stateUpdateHandler = { [weak self, weak c] state in
            guard let self, let c, self.control === c else { return }
            switch state {
            case .ready:
                self.log("凯越：11113 控制通道已连接")
                self.sendEY(["fun": "activate", "type": "1"])
                self.receiveControl(c)
            case .failed(let error):
                self.log("凯越：11113 连接失败 \(error.localizedDescription)")
                self.control = nil
            case .cancelled:
                if self.control === c { self.control = nil }
            default:
                break
            }
        }
        c.start(queue: queue)
    }

    private func startVideo() {
        guard let port = NWEndpoint.Port(rawValue: 11111) else { return }
        let c = NWConnection(host: NWEndpoint.Host(target), port: port, using: .tcp)
        video = c
        videoReady = false
        c.stateUpdateHandler = { [weak self, weak c] state in
            guard let self, let c, self.video === c else { return }
            switch state {
            case .ready:
                self.log("凯越：11111 视频通道已连接，发送 MIRROR_START")
                self.sendStart()
                self.receiveVideo(c)
            case .failed(let error):
                self.log("凯越：11111 连接失败 \(error.localizedDescription)")
                self.report("视频连接失败，请检查仪表 Wi-Fi。")
                self.videoReady = false
                self.video = nil
            case .cancelled:
                if self.video === c { self.video = nil }
                self.videoReady = false
            default:
                break
            }
        }
        c.start(queue: queue)
    }

    private func sendStart() {
        var w = UInt16(canvasWidth).littleEndian
        var h = UInt16(canvasHeight).littleEndian
        var payload = Data(bytes: &w, count: 2)
        payload.append(Data(bytes: &h, count: 2))
        sendFrame(0x04, payload)
    }

    private func sendWH() {
        var h = UInt16(canvasHeight).littleEndian
        var w = UInt16(canvasWidth).littleEndian
        var payload = Data(bytes: &h, count: 2)
        payload.append(Data(bytes: &w, count: 2))
        sendFrame(0x06, payload)
    }

    private func sendVideo(_ data: Data) {
        let elapsed = DispatchTime.now().uptimeNanoseconds - startedAt.uptimeNanoseconds
        var timestamp = UInt32(truncatingIfNeeded: elapsed / 1_000_000).littleEndian
        var payload = Data(bytes: &timestamp, count: 4)
        payload.append(data)
        sendFrame(0x00, payload)
        frameCount += 1
        if frameCount % 30 == 0 { sendWH() }
    }

    private func sendFrame(_ function: UInt8, _ payload: Data) {
        guard let video else { return }
        var frame = Data([0xAA, 0xBB, 0xCC, function, 0x00, 0x00, 0x00, 0x00])
        var length = UInt32(payload.count).littleEndian
        frame.append(Data(bytes: &length, count: 4))
        frame.append(payload)
        let byteCount = frame.count
        pendingVideoBytes += byteCount
        video.send(content: frame, completion: .contentProcessed { [weak self, weak video] error in
            guard let self, let video, self.video === video else { return }
            self.pendingVideoBytes -= byteCount
            if let error { self.log("凯越：视频发送失败 \(error.localizedDescription)") }
        })
    }

    private func sendEY(_ object: [String: Any]) {
        guard let control else { return }
        guard let json = try? JSONSerialization.data(withJSONObject: object, options: [.sortedKeys]) else { return }
        var frame = Data("EY".utf8)
        var jsonLength = UInt32(json.count).bigEndian
        var binaryLength = UInt32(0).bigEndian
        frame.append(Data(bytes: &jsonLength, count: 4))
        frame.append(Data(bytes: &binaryLength, count: 4))
        frame.append(json)
        control.send(content: frame, completion: .contentProcessed { [weak self] error in
            if let error { self?.log("凯越：控制发送失败 \(error.localizedDescription)") }
        })
    }

    private func receiveControl(_ c: NWConnection) {
        c.receive(minimumIncompleteLength: 1, maximumLength: 65536) { [weak self, weak c] data, _, isComplete, error in
            guard let self, let c, self.control === c else { return }
            if let data {
                guard self.controlBuffer.count + data.count <= 265_546 else {
                    self.log("凯越：控制应答超出长度上限")
                    self.stopLocked(notify: false)
                    return
                }
                self.controlBuffer.append(data)
                self.parseControl()
            }
            if let error {
                self.log("凯越：11113 接收失败 \(error.localizedDescription)")
                return
            }
            if !isComplete { self.receiveControl(c) }
        }
    }

    private func parseControl() {
        while controlBuffer.count >= 10, controlBuffer[0] == 0x45, controlBuffer[1] == 0x59 {
            let jsonLength = Int(u32be(controlBuffer, 2))
            let binaryLength = Int(u32be(controlBuffer, 6))
            guard jsonLength >= 0, jsonLength < 100_000, binaryLength < 100_000,
                  controlBuffer.count >= 10 + jsonLength + binaryLength else { return }
            let json = controlBuffer.subdata(in: 10 ..< 10 + jsonLength)
            controlBuffer = Data(controlBuffer.dropFirst(10 + jsonLength + binaryLength))
            if let text = String(data: json, encoding: .utf8) {
                log("凯越：控制 \(text.prefix(180))")
            }
        }
        if controlBuffer.count > 4096 { controlBuffer = Data(controlBuffer.dropFirst()) }
    }

    private func receiveVideo(_ c: NWConnection) {
        c.receive(minimumIncompleteLength: 1, maximumLength: 65536) { [weak self, weak c] data, _, isComplete, error in
            guard let self, let c, self.video === c else { return }
            if let data {
                guard self.videoBuffer.count + data.count <= 1_065_548 else {
                    self.log("凯越：视频应答超出长度上限")
                    self.stopLocked(notify: false)
                    return
                }
                self.videoBuffer.append(data)
                self.parseVideo()
            }
            if let error {
                self.log("凯越：11111 接收失败 \(error.localizedDescription)")
                self.videoReady = false
                return
            }
            if isComplete {
                self.videoReady = false
                self.log("凯越：视频通道已关闭")
            } else {
                self.receiveVideo(c)
            }
        }
    }

    private func parseVideo() {
        while true {
            if videoBuffer.count >= 2, videoBuffer[0] == 0x4F, videoBuffer[1] == 0x4B {
                guard videoBuffer.count >= 13 else { return }
                let ok = videoBuffer.prefix(13)
                videoBuffer = Data(videoBuffer.dropFirst(13))
                handleOK(ok)
                continue
            }
            if videoBuffer.count >= 3, videoBuffer[0] == 0xAA, videoBuffer[1] == 0xBB, videoBuffer[2] == 0xCC {
                guard videoBuffer.count >= 12 else { return }
                let length = Int(u32le(videoBuffer, 8))
                guard length >= 0, length < 1_000_000, videoBuffer.count >= 12 + length else { return }
                let frame = videoBuffer.prefix(12 + length)
                let function = frame[3]
                let payload = frame.subdata(in: 12 ..< 12 + length)
                videoBuffer = Data(videoBuffer.dropFirst(12 + length))
                if function == 0x0F {
                    logHeartbeat(payload)
                } else if payload.count >= 13, payload[0] == 0x4F, payload[1] == 0x4B {
                    handleOK(payload)
                }
                continue
            }
            if videoBuffer.count > 64 { videoBuffer = Data(videoBuffer.dropFirst()) } else { return }
        }
    }

    private func handleOK(_ data: Data) {
        guard data.count >= 13 else { return }
        let width = Int(u16le(data, 2))
        let height = Int(u16le(data, 4))
        let fps = Int(data[10])
        let bitrate = Int(u16le(data, 11))
        guard width > 0, height > 0 else { return }
        if videoReady { return }
        videoReady = true
        frameCount = 0
        startedAt = DispatchTime.now()
        log("凯越：车机 OK \(width)×\(height) @\(fps)fps \(bitrate)kbps，开始推流")
        report("仪表已回应，正在发送画面。")
        requestKeyframe?()
    }

    private func logHeartbeat(_ payload: Data) {
        let now = DispatchTime.now()
        guard now.uptimeNanoseconds - lastHeartbeatLog.uptimeNanoseconds > 10_000_000_000 else { return }
        lastHeartbeatLog = now
        if let text = String(data: payload, encoding: .utf8) {
            log("凯越：心跳 \(text)")
        }
    }

    private func report(_ message: String) {
        guard let onState else { return }
        DispatchQueue.main.async { onState(message) }
    }

    private func log(_ message: String) {
        onLog?(message)
    }

    private func u16le(_ data: Data, _ offset: Int) -> UInt16 {
        UInt16(data[offset]) | (UInt16(data[offset + 1]) << 8)
    }

    private func u32le(_ data: Data, _ offset: Int) -> UInt32 {
        UInt32(data[offset]) | (UInt32(data[offset + 1]) << 8) |
        (UInt32(data[offset + 2]) << 16) | (UInt32(data[offset + 3]) << 24)
    }

    private func u32be(_ data: Data, _ offset: Int) -> UInt32 {
        (UInt32(data[offset]) << 24) | (UInt32(data[offset + 1]) << 16) |
        (UInt32(data[offset + 2]) << 8) | UInt32(data[offset + 3])
    }
}
