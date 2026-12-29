import Foundation
import AVFoundation
import VideoToolbox
import ImageIO
import CoreImage

private final class MediaBox<Value>: @unchecked Sendable {
    private let lock = NSLock()
    private var value: Value
    init(_ value: Value) { self.value = value }
    func set(_ value: Value) { lock.lock(); self.value = value; lock.unlock() }
    func get() -> Value { lock.lock(); defer { lock.unlock() }; return value }
}
private struct MediaSmokeError: Error { let message: String }
private func require(_ value: Bool, _ message: String) throws {
    if !value { throw MediaSmokeError(message: message) }
}

private func encodeKeyframe(width: Int, height: Int) throws -> Data {
    let encoded = MediaBox<Data?>(nil)
    var encoder: VTCompressionSession?
    let status = VTCompressionSessionCreate(allocator: nil, width: Int32(width), height: Int32(height),
        codecType: kCMVideoCodecType_H264, encoderSpecification: nil, imageBufferAttributes: nil,
        compressedDataAllocator: nil, outputCallback: { ref, _, status, _, sample in
            guard let ref, status == noErr, let sample, let format = CMSampleBufferGetFormatDescription(sample),
                  let block = CMSampleBufferGetDataBuffer(sample) else { return }
            let box = Unmanaged<MediaBox<Data?>>.fromOpaque(ref).takeUnretainedValue()
            var output = Data()
            for index in 0..<2 {
                var pointer: UnsafePointer<UInt8>?
                var count = 0
                if CMVideoFormatDescriptionGetH264ParameterSetAtIndex(format, parameterSetIndex: index,
                    parameterSetPointerOut: &pointer, parameterSetSizeOut: &count,
                    parameterSetCountOut: nil, nalUnitHeaderLengthOut: nil) == noErr, let pointer {
                    output.append(contentsOf: [0, 0, 0, 1]); output.append(pointer, count: count)
                }
            }
            var data = Data(count: CMBlockBufferGetDataLength(block))
            let size = data.count
            let copied = data.withUnsafeMutableBytes { CMBlockBufferCopyDataBytes(block,
                atOffset: 0, dataLength: size, destination: $0.baseAddress!) }
            guard copied == noErr else { return }
            var offset = 0
            while offset + 4 <= data.count {
                let length = (offset..<offset + 4).reduce(0) { ($0 << 8) | Int(data[$1]) }
                offset += 4
                guard length > 0, offset + length <= data.count else { return }
                output.append(contentsOf: [0, 0, 0, 1]); output.append(data[offset..<offset + length])
                offset += length
            }
            box.set(output)
        }, refcon: Unmanaged.passUnretained(encoded).toOpaque(), compressionSessionOut: &encoder)
    guard status == noErr, let encoder else { throw MediaSmokeError(message: "创建真实 H.264 编码器") }
    defer { VTCompressionSessionInvalidate(encoder) }
    VTSessionSetProperty(encoder, key: kVTCompressionPropertyKey_RealTime, value: kCFBooleanTrue)
    var buffer: CVPixelBuffer?
    try require(CVPixelBufferCreate(nil, width, height, kCVPixelFormatType_32BGRA,
        [kCVPixelBufferIOSurfacePropertiesKey: [:]] as CFDictionary, &buffer) == kCVReturnSuccess, "创建测试画面")
    guard let buffer else { throw MediaSmokeError(message: "未创建测试画面") }
    CVPixelBufferLockBaseAddress(buffer, [])
    let stride = CVPixelBufferGetBytesPerRow(buffer)
    let base = CVPixelBufferGetBaseAddress(buffer)!.assumingMemoryBound(to: UInt8.self)
    for y in 0..<height {
        for x in 0..<width {
            let offset = y * stride + x * 4
            base[offset] = x < width / 2 ? 0 : 255
            base[offset + 1] = 0; base[offset + 2] = x < width / 2 ? 255 : 0; base[offset + 3] = 255
        }
    }
    CVPixelBufferUnlockBaseAddress(buffer, [])
    try require(VTCompressionSessionEncodeFrame(encoder, imageBuffer: buffer, presentationTimeStamp: .zero,
        duration: CMTime(value: 1, timescale: 30), frameProperties: nil, sourceFrameRefcon: nil,
        infoFlagsOut: nil) == noErr, "编码 H.264 首帧")
    VTCompressionSessionCompleteFrames(encoder, untilPresentationTimeStamp: .invalid)
    guard let accessUnit = encoded.get() else { throw MediaSmokeError(message: "未生成 H.264 数据") }
    return accessUnit
}

/// Real VT H.264 → decoder → Core Image JPEG → pull-frame socket round trip on loopback.
func tailingMediaSmoke() throws {
    let accessUnit = try encodeKeyframe(width: 960, height: 544)
    let failure = MediaBox<Error?>(nil)
    let announcement = try TailingSocket.listening(localIP: "127.0.0.1", port: 0)
    defer { announcement.close() }
    let reserved = try (0..<3).map { _ in try TailingSocket.listening(localIP: "127.0.0.1", port: 0) }
    let ports = try TailingPorts(control: reserved[0].localPort, auxiliary: reserved[1].localPort,
        video: reserved[2].localPort, announcement: announcement.localPort)
    reserved.forEach { $0.close() }
    let identity = try TailingIdentity.generate()
    let done = DispatchSemaphore(value: 0)
    DispatchQueue.global().async {
        var sockets: [TailingSocket] = []
        defer { sockets.forEach { $0.close() }; done.signal() }
        func connect(_ port: UInt16) throws -> TailingSocket {
            let s = try TailingSocket.create(); sockets.append(s)
            try s.connect(localIP: "127.0.0.1", remoteIP: "127.0.0.1", port: port)
            return s
        }
        do {
            let a = try announcement.accept(remoteIP: "127.0.0.1"); sockets.append(a)
            _ = try TailingProtocol.readControl { try a.readExactly($0) }
            try a.write(TailingProtocol.control(0x70000011, payload: TailingProtocol.json(["status": true])))
            let control = try connect(ports.control)
            try control.write(TailingProtocol.control(0x10010,
                payload: TailingProtocol.json(["HUName": "TL-DASH-V2", "HUID": "MEDIA-SMOKE"])))
            let info = try TailingProtocol.object(TailingProtocol.readControl { try control.readExactly($0) }.payload)
            let signature = info["encryptedHUID"] as! String
            let reverse = try connect(ports.control)
            try reverse.write(TailingProtocol.control(0x20000))
            _ = try TailingProtocol.readControl { try reverse.readExactly($0) }
            for _ in 0..<5 {
                let m = try TailingProtocol.readControl { try reverse.readExactly($0) }
                try reverse.write(TailingProtocol.control(m.command == 0x205a0 ? 0x80000010 : m.command + 1, identifier: m.identifier))
            }
            let aux = try connect(ports.auxiliary)
            var config = Data(); config.appendLE(UInt32(272 << 16 | 480))
            config.append(Data(repeating: 0, count: 28)); config.append(Data(signature.utf8))
            try aux.write(TailingProtocol.auxiliary(0x10, payload: config))
            _ = try TailingProtocol.readAuxiliary { try aux.readExactly($0) }
            try aux.write(TailingProtocol.auxiliary(0x70))
            _ = try TailingProtocol.readAuxiliary { try aux.readExactly($0) }
            let video = try connect(ports.video)
            var previous: Data?
            for _ in 0..<3 {
                try video.write(TailingProtocol.auxiliary(0x72))
                let length = Int(try video.readExactly(4, timeout: 20).uint32LE(0))
                try require((1...1_000_000).contains(length), "JPEG 长度合理")
                let jpeg = try video.readExactly(length)
                if let previous { try require(jpeg == previous, "静态画面复用最新 JPEG") }
                previous = jpeg
                guard let source = CGImageSourceCreateWithData(jpeg as CFData, nil),
                      let image = CGImageSourceCreateImageAtIndex(source, 0, nil) else {
                    throw MediaSmokeError(message: "JPEG 不可解码")
                }
                try require(image.width == 480 && image.height == 272, "JPEG 固定 480×272")
                var pixels = [UInt8](repeating: 0, count: 480 * 272 * 4)
                try pixels.withUnsafeMutableBytes { bytes in
                    guard let context = CGContext(data: bytes.baseAddress, width: 480, height: 272,
                        bitsPerComponent: 8, bytesPerRow: 480 * 4, space: CGColorSpaceCreateDeviceRGB(),
                        bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue) else {
                        throw MediaSmokeError(message: "JPEG 像素读取")
                    }
                    context.draw(image, in: CGRect(x: 0, y: 0, width: 480, height: 272))
                }
                let left = (136 * 480 + 100) * 4, right = (136 * 480 + 380) * 4
                try require(pixels[left] > 220 && pixels[left + 2] < 35 && pixels[right + 2] > 220 && pixels[right] < 35,
                            "红蓝通道、比例及左右方向正确")
            }
        } catch { failure.set(error) }
    }
    let output = TailingOutputSession(localAddress: "127.0.0.1", targetAddress: "127.0.0.1",
        phone: TailingPhoneInfo(package: "test.carwithin", versionCode: 12, model: "iPhone", systemVersion: "16.0",
            width: 1320, height: 2868, rotation: 0), log: { print($0) }, ports: ports, identityProvider: { identity })
    defer { output.close() }
    let refresh = DispatchSemaphore(value: 0)
    output.onKeyframeRequest = { refresh.signal() }
    output.start()
    output.simulateDecoderFailure()
    output.append(accessUnit) // Arrives inside the cooldown. No further source frames.
    try require(refresh.wait(timeout: .now() + 0.25) == .timedOut, "不得提前消耗台铃补帧请求")
    try require(refresh.wait(timeout: .now() + 2) == .success, "台铃冷却后必须再次请求关键帧")
    output.append(accessUnit)
    try require(done.wait(timeout: .now() + 25) == .success, "转码输出超时")
    if let error = failure.get() { throw error }
    print("PASS: 真实 H.264 → JPEG → 模拟仪表，480×272、颜色方向、静态画面三次拉取")
}


func tailingJPEGSizeSmoke() throws {
    var buffer: CVPixelBuffer?
    try require(CVPixelBufferCreate(nil, 480, 272, kCVPixelFormatType_32BGRA,
        [kCVPixelBufferIOSurfacePropertiesKey: [:]] as CFDictionary, &buffer) == kCVReturnSuccess, "创建复杂画面")
    guard let buffer else { return }
    CVPixelBufferLockBaseAddress(buffer, [])
    let base = CVPixelBufferGetBaseAddress(buffer)!.assumingMemoryBound(to: UInt8.self)
    let stride = CVPixelBufferGetBytesPerRow(buffer)
    var random: UInt32 = 1234567
    for y in 0..<272 {
        for x in 0..<480 {
            for channel in 0..<3 {
                random = random &* 1664525 &+ 1013904223
                base[y * stride + x * 4 + channel] = UInt8(truncatingIfNeeded: random >> 24)
            }
            base[y * stride + x * 4 + 3] = 255
        }
    }
    CVPixelBufferUnlockBaseAddress(buffer, [])
    let context = CIContext(options: [.cacheIntermediates: false, .useSoftwareRenderer: true])
    let colorSpace = CGColorSpaceCreateDeviceRGB()
    let image = CIImage(cvPixelBuffer: buffer)
    guard let original = context.jpegRepresentation(of: image, colorSpace: colorSpace,
        options: [kCGImageDestinationLossyCompressionQuality as CIImageRepresentationOption: 0.8]) else {
        throw MediaSmokeError(message: "复杂画面原始 JPEG 编码")
    }
    try require(original.count > TailingJPEGEncoder.byteLimit, "复杂画面须触发限幅")
    for quality in [80, 100, 0] {
        let bounded = try TailingJPEGEncoder.encode(image, context: context, colorSpace: colorSpace, quality: quality)
        try require(bounded.data.count <= TailingJPEGEncoder.byteLimit, "每帧不超过 24 KiB")
        if quality == 80 { try require(bounded.reduced, "默认质量复杂帧记录限幅") }
        guard let source = CGImageSourceCreateWithData(bounded.data as CFData, nil),
              let decoded = CGImageSourceCreateImageAtIndex(source, 0, nil) else {
            throw MediaSmokeError(message: "限幅 JPEG 无法解码")
        }
        try require(decoded.width == 480 && decoded.height == 272, "限幅保持协商尺寸")
    }
    let simple = CIImage(color: .red).cropped(to: CGRect(x: 0, y: 0, width: 480, height: 272))
    let unchanged = try TailingJPEGEncoder.encode(simple, context: context, colorSpace: colorSpace)
    let baseline = context.jpegRepresentation(of: simple, colorSpace: colorSpace,
        options: [kCGImageDestinationLossyCompressionQuality as CIImageRepresentationOption: 0.8])
    try require(!unchanged.reduced && unchanged.data == baseline, "小帧保留原质量")
    print("PASS: 复杂 JPEG 单帧 ≤24 KiB、480×272，最低质量兜底；简单画面保留原质量")
}

func tailingSevenMediaSmoke() throws {
    let ip = "127.0.0.1"
    let reserved = try (0..<3).map { _ in try TailingSocket.listening(localIP: ip, port: 0) }
    let ports = try TailingSevenOutput.Ports(video: reserved[0].localPort, heartbeat: reserved[1].localPort,
                                            control: reserved[2].localPort)
    reserved.forEach { $0.close() }

    let width = TailingSevenOutput.width
    let height = TailingSevenOutput.height
    let frame = try encodeKeyframe(width: width, height: height)
    let wrongSize = try encodeKeyframe(width: 960, height: 544)
    let units = try AnnexB.units(in: frame)
    let parameterSets = units.filter { VideoCodec.h264.parameterSet($0) != nil }
    let picture = units.filter { VideoCodec.h264.parameterSet($0) == nil }
    func pack(_ units: [Data]) -> Data {
        units.reduce(into: Data()) { $0.append(contentsOf: [0, 0, 0, 1]); $0.append($1) }
    }
    let expected = pack(parameterSets + picture)
    let keyframeRequested = DispatchSemaphore(value: 0)
    let output = TailingSevenOutput()
    output.start(local: ip, instrument: ip, state: { _ in }, log: { print($0) },
                 requestKeyframe: { keyframeRequested.signal() }, ports: ports)
    defer { output.stop() }

    func connect(_ port: UInt16) throws -> TailingSocket {
        let s = try TailingSocket.create()
        try s.connect(localIP: ip, remoteIP: ip, port: port)
        return s
    }
    func attachVideo() throws -> TailingSocket {
        let video = try connect(ports.video)
        let header = try video.readExactly(69, timeout: 2)
        try require(header[0] == 0 && header[1..<8] == Data("android".utf8), "视频头标识")
        try require(header.be16(65) == UInt16(width) && header.be16(67) == UInt16(height), "视频头 1024×600")
        try require(keyframeRequested.wait(timeout: .now() + 2) == .success, "接入后请求关键帧")
        return video
    }

    let control = try connect(ports.control)
    defer { control.close() }
    let tuc = try control.readExactly(6, timeout: 2)
    try require(tuc[0] == 0xee && tuc[1] == 0xfd, "TUC 控制握手")
    let tucPayload = try control.readExactly(Int(tuc.be32(2)) + 1, timeout: 2)
    try require(tucPayload.last == 0xff && String(decoding: tucPayload.dropLast(), as: UTF8.self).contains("TUC"),
                "TUC 载荷和尾标记")
    _ = try control.readExactly(16, timeout: 2) // 6-byte version query, 10-byte device type
    let nickname = try control.readExactly(262, timeout: 2)
    try require(nickname[0] == 1 && nickname[1] == 0x0c && nickname.be32(2) == 256 &&
                nickname[6..<15] == Data("CarWithin".utf8), "昵称请求")
    try control.write(Data([1, 1, 0, 0, 0, 0]))
    let version = try control.readExactly(518, timeout: 2)
    try require(version[0] == 1 && version[1] == 2 && version.be32(2) == 512 &&
                version[6..<15] == Data("CarWithin".utf8), "版本请求应答")
    try control.write(Data([1, 0x0e, 0, 0, 0, 0]))
    let screen = try control.readExactly(10, timeout: 2)
    try require(screen == Data([1, 0x0f, 0, 0, 0, 4, 0, 0, 0, 7]), "屏幕形状应答")
    let heartbeat = try connect(ports.heartbeat)
    defer { heartbeat.close() }
    let pulse = try heartbeat.readExactly(6, timeout: 2)
    try require(pulse == Data([2, 1, 0, 0, 0, 0]), "独立心跳")

    let video = try attachVideo()
    defer { video.close() }
    output.append(wrongSize, codec: .h264)
    let unexpected = try? video.readExactly(1, timeout: 0.15)
    try require(unexpected == nil, "不发送与视频头尺寸不一致的画面")
    output.append(frame, codec: .h264)
    let delivered = try video.readExactly(expected.count, timeout: 2)
    try require(delivered == expected, "发送 1024×600 H.264 参数集及关键帧")
    video.close()

    let reconnected = try attachVideo()
    defer { reconnected.close() }
    output.append(pack(picture), codec: .h264)
    let recovered = try reconnected.readExactly(expected.count, timeout: 2)
    try require(recovered == expected, "静止断开后再次连接时附带已保存的参数集")
    output.stop()

    let rebound = try TailingSocket.listening(localIP: ip, port: ports.video)
    rebound.close()
    print("PASS: 台铃 7 寸反连三通道、画布校验、静止断开重连、停止立即释放端口")
}
