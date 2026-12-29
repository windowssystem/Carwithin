import Foundation
import AVFoundation
import VideoToolbox

final class CarLinkH264Video {
    private var parameters = VideoParameterSets(codec: .h264)
    private var configuration: Data?
    private var decoder: TailingH264Decoder?
    private var encoder: H264Encoder?
    private let lock = NSLock()
    private var decoded: CVPixelBuffer?
    private var encoded: Result<H264EncodedFrame, Error>?
    private var decodeError: Error?
    private var forceKeyframe = true
    private var firstOutput = true
    var onDiagnostic: ((String) -> Void)?
    var onNeedsKeyframe: (() -> Void)? // 接收串行队列调用，只请求源关键帧，不重建 CarLink 配对。
    private var recovering = false
    private var nextRecoveryAt: TimeInterval = 0 // systemUptime 秒；连续故障最多每秒尝试一次。
    private var lastRecoveryRequest: TimeInterval = -.infinity
    private var recoveryCount = 0 // 本轮恢复次数，reset 时清零；日志前 3 次及其后每 10 次保留。

    func requestKeyframe() { forceKeyframe = true }

    func reset() {
        decoder?.invalidate(); decoder = nil
        encoder?.invalidate(); encoder = nil
        configuration = nil
        parameters = VideoParameterSets(codec: .h264)
        lock.lock(); decoded = nil; encoded = nil; decodeError = nil; lock.unlock()
        forceKeyframe = true; firstOutput = true
        recovering = false; nextRecoveryAt = 0; lastRecoveryRequest = -.infinity; recoveryCount = 0
    }

    func convert(_ data: Data) throws -> Data? {
        guard !recovering || ProcessInfo.processInfo.systemUptime >= nextRecoveryAt else { return nil }
        do { return try convertFrame(data) }
        catch {
            guard recoverAfterVideoFailure(error) else { throw error }
            return nil
        }
    }

    /// 媒体提交／回调错误统一进入恢复；返回 false 表示错误不在可恢复范围，调用方仍须报告失败。
    @discardableResult
    func recoverAfterVideoFailure(_ error: Error) -> Bool {
        var recoverable = false
        if let error = error as? TailingH264DecoderError {
            switch error {
            case .decode, .invalidated: recoverable = true
            // 相机仍占用资源时，重建也可能暂时失败；继续退避，不能在第二次创建时又断开网络。
            case .create(let code): recoverable = [-12903,-12911,-12913].contains(code)
            default: break
            }
        }
        if let error = error as? H264EncoderError {
            switch error { case .encode, .compression, .invalidated: recoverable = true
            case .create(let code), .prepare(let code): recoverable = [-12903,-12911,-12912,-12913,-12915].contains(code)
            default: break }
        }
        guard recoverable else { return false }
        // 相机／后台切换可能撤销 VT 资源；保留网络会话及参数集，等新关键帧重建媒体组件。
        decoder?.invalidate(); decoder = nil; encoder?.invalidate(); encoder = nil; configuration = nil
        lock.lock(); decoded = nil; encoded = nil; decodeError = nil; lock.unlock()
        forceKeyframe = true; firstOutput = true; recovering = true; recoveryCount += 1
        nextRecoveryAt = ProcessInfo.processInfo.systemUptime + 1
        if recoveryCount <= 3 || recoveryCount % 10 == 0 {
            onDiagnostic?("[CarLink 视频恢复] 第 \(recoveryCount) 次：\(error.localizedDescription)；保留已配对连接，等待关键帧重建，不重新输入连接码")
        }
        retryIfNeeded()
        return true
    }

    /// poll 定期调用，即使暂时没有源视频也能有界请求恢复；不保证系统在相机占用期间提供 VT 资源。
    func retryIfNeeded() {
        let now = ProcessInfo.processInfo.systemUptime
        guard recovering, now - lastRecoveryRequest >= 1 else { return }
        lastRecoveryRequest = now
        onNeedsKeyframe?()
    }

    private func convertFrame(_ data: Data) throws -> Data? {
        let units = try AnnexB.units(in: data)
        var picture: [Data] = []
        var keyframe = false
        for unit in units {
            if VideoCodec.h264.parameterSet(unit) != nil { _ = parameters.absorb(unit) }
            else { picture.append(unit); keyframe = keyframe || VideoCodec.h264.isRandomAccess(unit) }
        }
        guard parameters.isComplete, !picture.isEmpty else { return nil }
        let config = try parameters.decoderConfigurationRecord()
        if configuration != config {
            guard keyframe else { return nil }
            decoder?.invalidate(); encoder?.invalidate(); encoder = nil
            decoder = try TailingH264Decoder(configuration: config, output: { [weak self] image in
                guard let self else { return }
                self.lock.lock(); self.decoded = image; self.lock.unlock()
            }, failure: { [weak self] error in
                guard let self else { return }
                self.lock.lock(); self.decodeError = error; self.lock.unlock()
            })
            configuration = config
            forceKeyframe = true
            onDiagnostic?("[CarLink 视频转换] 输入 H.264 profile=\(config.count > 1 ? Int(config[1]) : -1)，level=\(config.count > 3 ? Int(config[3]) : -1)；解码后端=\(decoder?.backendDescription ?? "未知")；请求受限 Baseline、Level ≤ 3.1，30 FPS")
        }
        guard let decoder else { return nil }
        let now = ProcessInfo.processInfo.systemUptime
        try decoder.decode(AnnexB.lengthPrefixed(picture), presentationTimeMicroseconds: Int64(now * 1_000_000), isKeyframe: keyframe)
        decoder.waitForFrames()
        lock.lock()
        let image = decoded; let failure = decodeError
        decoded = nil; decodeError = nil
        lock.unlock()
        if let failure { throw failure }
        guard let image else { return nil }
        let width = CVPixelBufferGetWidth(image), height = CVPixelBufferGetHeight(image)
        guard width == 1280, [640,720].contains(height) else {
            throw ConfigurationError("CarLink 视频源尺寸不在本版协商范围内，请导出日志。")
        }
        if encoder == nil {
            encoder = try H264Encoder(width: width, height: height, fps: 30, bitrate: 8_000_000,
                profileLevel: kVTProfileLevel_H264_ConstrainedBaseline_AutoLevel) { [weak self] result in
                    guard let self else { return }
                    self.lock.lock(); self.encoded = result; self.lock.unlock()
                }
        }
        guard let encoder else { return nil }
        try encoder.encode(image, presentationTime: CMTime(seconds: now, preferredTimescale: 1_000_000), forceKeyframe: forceKeyframe)
        encoder.complete()
        lock.lock(); let result = encoded; encoded = nil; lock.unlock()
        do {
            guard let frame = try result?.get() else { return nil }
            // 校验实际 SPS，不能把配置编码器成功当成已经输出车机协商的受限 Baseline。
            let outputUnits = try AnnexB.units(in: frame.data)
            if let sps = outputUnits.first(where: { VideoCodec.h264.parameterSet($0) == .sps }) {
                guard sps.count >= 4, sps[1] == 66, sps[2] & 0x40 != 0, sps[3] <= 31 else {
                    throw ConfigurationError("CarLink 编码器未输出受限 Baseline、Level ≤ 3.1；已停止发送不兼容码流。")
                }
            }
            forceKeyframe = false
            if recovering {
                recovering = false
                onDiagnostic?("[CarLink 视频恢复] 已恢复编码输出，\(width)×\(height)；CarLink 会话未重建")
            }
            if firstOutput {
                firstOutput = false
                let types = outputUnits.compactMap { VideoCodec.h264.nalType($0) }.map(String.init).joined(separator: ",")
                onDiagnostic?("[CarLink 视频转换] 首个受限 Baseline 编码帧已产生，关键帧=\(frame.isKeyframe)，字节数=\(frame.data.count)，NAL 类型=[\(types)]；未记录视频内容")
            }
            return frame.data
        } catch H264EncoderError.frameDropped { return nil }
    }
}
