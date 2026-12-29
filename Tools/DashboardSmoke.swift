import Foundation
import CoreImage

/// Test the same Annex B path as the receiver, including a main → map → main transition.
@main
enum DashboardSmoke {
    static func main() throws {
        for (width, height, divisor) in [(960, 416, 3), (720, 792, 4)] {
            let area = CGRect(x: 0, y: 0, width: width, height: height)
            let layout = DashboardLayout(area: area, style: .hybrid, divisor: divisor)
            let lock = NSLock()
            var keys = [H264EncodedFrame]()
            let ready = DispatchSemaphore(value: 0)
            let mixed = try ProjectionDashboard(width: width, height: height, layout: layout, style: .hybrid,
                request: {}, log: { print($0) }) { frame in
                if frame.isKeyframe {
                    lock.withLock { keys.append(frame) }
                    ready.signal()
                }
            }
            defer { mixed.stop() }
            mixed.update(DashboardSpeed(metersPerSecond: 12.5, accuracy: 1, timestamp: Date()), denied: false)
            let pattern = try ProjectionDashboard(width: width, height: height,
                layout: DashboardLayout(area: area, style: .testPattern, divisor: 3), style: .testPattern,
                request: {}, log: { print($0) }) { frame in
                if frame.isKeyframe {
                    mixed.append(frame.data, keyframe: true, map: lock.withLock { keys.count == 1 })
                }
            }
            defer { pattern.stop() }
            for _ in 0..<3 {
                precondition(ready.wait(timeout: .now() + 8) == .success, "missing composite keyframe")
            }
            let data = lock.withLock { keys[2].data }
            var sets = VideoParameterSets(codec: .h264)
            var picture = [Data]()
            for unit in try AnnexB.units(in: data) {
                if VideoCodec.h264.parameterSet(unit) != nil { _ = sets.absorb(unit) }
                else { picture.append(unit) }
            }
            var pixelBuffer: CVPixelBuffer?
            let decoder = try TailingH264Decoder(configuration: sets.decoderConfigurationRecord(),
                output: { image in lock.withLock { pixelBuffer = image } }, failure: { print($0) })
            try decoder.decode(AnnexB.lengthPrefixed(picture), presentationTimeMicroseconds: 0, isKeyframe: true)
            decoder.waitForFrames()
            let image = CIImage(cvPixelBuffer: lock.withLock { pixelBuffer! })
            precondition(image.extent.size == area.size)
            let context = CIContext()
            // Left/top border of test pattern must survive composition. Check for bright
            // glyphs in the panel and a dark outer edge where the test border was covered.
            func countBright(_ region: CGRect) -> Int {
                let w = Int(region.width), h = Int(region.height)
                var bitmap = [UInt8](repeating: 0, count: w*h*4)
                context.render(image, toBitmap: &bitmap, rowBytes: w*4,
                               bounds: CGRect(x: region.minX, y: area.height-region.maxY, width: region.width, height: region.height),
                               format: .RGBA8, colorSpace: CGColorSpaceCreateDeviceRGB())
                return stride(from: 1, to: bitmap.count, by: 4).filter { bitmap[$0] > 165 }.count
            }
            precondition(countBright(CGRect(x: 0, y: 0, width: 80, height: 80)) > 100)
            precondition(countBright(layout.panel) > 1000)
            precondition(countBright(CGRect(x: width-40, y: height-40, width: 40, height: 40)) < 30)
            print("OK \(width)×\(height) · \(divisor-1):1")
        }
    }
}
