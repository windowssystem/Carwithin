import Foundation
import VideoToolbox

struct Failure: Error { let message: String }
func expect(_ condition: @autoclosure () throws -> Bool, _ message: String) throws {
    if try !condition() { throw Failure(message: message) }
}
final class Box<T>: @unchecked Sendable {
    let lock = NSLock(); var value: T
    init(_ value: T) { self.value = value }
    func get() -> T { lock.lock(); defer { lock.unlock() }; return value }
    func update(_ fn: (inout T) -> Void) { lock.withLock { fn(&value) } }
    func set(_ value: T) { lock.lock(); self.value = value; lock.unlock() }
}

final class SyntheticSource {
    private let result: Box<[Result<H264EncodedFrame, Error>]>
    private let encoder: H264Encoder
    private let images: [CVPixelBuffer]
    private var index: Int64 = 0
    init(width: Int, height: Int) throws {
        let result = Box<[Result<H264EncodedFrame, Error>]>([])
        self.result = result
        encoder = try H264Encoder(width: width, height: height, fps: 30, bitrate: 2_000_000) { frame in result.update { $0.append(frame) } }
        images = try (0..<4).map { try Self.image(width, height, phase: $0) }
    }
    deinit { encoder.invalidate() }
    func frame(phase: Int, key: Bool = false) throws -> H264EncodedFrame {
        try batch(phase: phase, key: key, count: 1)[0]
    }

    // Flushing each frame separately forces all-IDR on some VideoToolbox encoders.
    func predictionPair(phase: Int) throws -> (H264EncodedFrame, H264EncodedFrame) {
        let pair = try batch(phase: phase, key: true, count: 2)
        try expect(pair[0].isKeyframe && !pair[1].isKeyframe, "expected IDR followed by P-frame")
        return (pair[0], pair[1])
    }

    private func batch(phase: Int, key: Bool, count: Int) throws -> [H264EncodedFrame] {
        result.set([])
        for offset in 0..<count {
            try encoder.encode(images[phase], presentationTime: CMTime(value: index, timescale: 30), forceKeyframe: key && offset == 0)
            index += 1
        }
        encoder.complete()
        let frames = try result.get().map { try $0.get() }
        try expect(frames.count == count, "missing synthetic input frame")
        return frames
    }
    // Red, green, blue, yellow; top/bottom AND left/right are distinguishable.
    private static func image(_ width: Int, _ height: Int, phase: Int) throws -> CVPixelBuffer {
        var buffer: CVPixelBuffer?
        let attrs = [kCVPixelBufferIOSurfacePropertiesKey: [:]] as CFDictionary
        guard CVPixelBufferCreate(nil, width, height, kCVPixelFormatType_32BGRA, attrs, &buffer) == 0,
              let buffer else { throw Failure(message: "pixel buffer allocation") }
        let palette: [UInt32] = [0xffff0000, 0xff00ff00, 0xff0000ff, 0xffffff00]
        CVPixelBufferLockBaseAddress(buffer, [])
        defer { CVPixelBufferUnlockBaseAddress(buffer, []) }
        let base = CVPixelBufferGetBaseAddress(buffer)!.assumingMemoryBound(to: UInt32.self)
        let stride = CVPixelBufferGetBytesPerRow(buffer) / 4
        for y in 0..<height {
            let row = base.advanced(by: y * stride), quadrant = y < height / 2 ? 0 : 2
            row.initialize(repeating: palette[(quadrant + phase) % 4], count: width / 2)
            row.advanced(by: width / 2).initialize(repeating: palette[(quadrant + phase + 1) % 4], count: width - width / 2)
        }
        return buffer
    }
}
