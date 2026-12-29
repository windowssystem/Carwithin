import Foundation
import AVFoundation
import VideoToolbox

struct ConfigurationError: LocalizedError {
    let message: String
    init(_ message: String) { self.message = message }
    var errorDescription: String? { message }
}

/// 同步等候 VT 回调后取走本帧结果；只在云构建生成合成素材，不读取屏幕或身份资源。
final class FrameMailbox<T> {
    private let lock = NSLock()
    private var value: T?
    func store(_ value: T) { lock.lock(); self.value = value; lock.unlock() }
    func take() -> T? { lock.lock(); defer { lock.unlock() }; defer { value = nil }; return value }
}

@main
struct CarLinkPlaceholder {
    static func main() throws {
        guard CommandLine.arguments.count == 3 else { throw ConfigurationError("Expected placeholder and live fixture paths") }
        try clip(path: CommandLine.arguments[1], color: (24,24,24), bitrate: 1_000_000)
        try clip(path: CommandLine.arguments[2], color: (30,180,70), bitrate: 8_000_000)
    }

    /// 生成与协商画布相同的 1280×640、30 FPS、30 帧 Annex B；AUD 只用于素材帧边界。
    static func clip(path: String, color: (UInt8,UInt8,UInt8), bitrate: Int) throws {
        var allocated: CVPixelBuffer?
        guard CVPixelBufferCreate(kCFAllocatorDefault,1280,640,kCVPixelFormatType_32BGRA,
            [kCVPixelBufferIOSurfacePropertiesKey: [:]] as CFDictionary,&allocated) == kCVReturnSuccess,
            let buffer = allocated else { throw ConfigurationError("Cannot allocate placeholder image") }
        CVPixelBufferLockBaseAddress(buffer, [])
        let bytes = CVPixelBufferGetBaseAddress(buffer)!.assumingMemoryBound(to: UInt8.self)
        let stride = CVPixelBufferGetBytesPerRow(buffer)
        for y in 0..<640 {
            for x in 0..<1280 {
                let offset = y * stride + x * 4
                bytes[offset] = color.0; bytes[offset+1] = color.1; bytes[offset+2] = color.2; bytes[offset+3] = 255
            }
        }
        CVPixelBufferUnlockBaseAddress(buffer, [])
        let compressed = FrameMailbox<Result<H264EncodedFrame,Error>>()
        let decoded = FrameMailbox<CVPixelBuffer>()
        let failure = FrameMailbox<Error>()
        let encoder = try H264Encoder(width:1280,height:640,fps:30,bitrate:bitrate,
            profileLevel:kVTProfileLevel_H264_ConstrainedBaseline_AutoLevel,output:compressed.store)
        var decoder: TailingH264Decoder?
        var parameters = VideoParameterSets(codec: .h264)
        var result = Data()
        defer { encoder.invalidate(); decoder?.invalidate() }
        for index in 0..<30 {
            try encoder.encode(buffer,presentationTime:CMTime(value:Int64(index),timescale:30),forceKeyframe:index == 0)
            encoder.complete()
            guard let frame = try compressed.take()?.get(), index != 0 || frame.isKeyframe else {
                throw ConfigurationError("Missing placeholder frame or initial IDR")
            }
            let units = try AnnexB.units(in: frame.data)
            for unit in units { _ = parameters.absorb(unit) }
            let config = try parameters.decoderConfigurationRecord()
            guard config[1] == 66, config[2] & 0x40 != 0, config[3] <= 31 else {
                throw ConfigurationError("Placeholder is not constrained Baseline Level <= 3.1")
            }
            if decoder == nil { decoder = try TailingH264Decoder(configuration:config,output:decoded.store,failure:failure.store) }
            try decoder!.decode(AnnexB.lengthPrefixed(units.filter { VideoCodec.h264.parameterSet($0) == nil }),
                presentationTimeMicroseconds:Int64(index)*33_333,isKeyframe:frame.isKeyframe)
            decoder!.waitForFrames()
            if let error = failure.take() { throw error }
            guard let image = decoded.take(),CVPixelBufferGetWidth(image) == 1280,CVPixelBufferGetHeight(image) == 640 else {
                throw ConfigurationError("Placeholder decoded dimensions differ from negotiated canvas")
            }
            CVPixelBufferLockBaseAddress(image,.readOnly)
            let decodedColor = CVPixelBufferGetBaseAddress(image)!.assumingMemoryBound(to:UInt8.self)
            let matches = abs(Int(decodedColor[0])-Int(color.0)) < 25 && abs(Int(decodedColor[1])-Int(color.1)) < 25 && abs(Int(decodedColor[2])-Int(color.2)) < 25
            CVPixelBufferUnlockBaseAddress(image,.readOnly)
            guard matches else { throw ConfigurationError("Generated frame did not decode to the synthetic source color") }
            result.append(contentsOf:[0,0,0,1,9,0xf0])
            result.append(frame.data)
        }
        let url = URL(fileURLWithPath:path)
        try FileManager.default.createDirectory(at:url.deletingLastPathComponent(),withIntermediateDirectories:true)
        try result.write(to:url,options:.atomic)
        print("Generated and decoded 30 frames at 1280x640@30: \(url.lastPathComponent), \(result.count) bytes")
    }
}
