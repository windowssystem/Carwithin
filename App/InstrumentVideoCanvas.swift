import CoreGraphics
import CoreImage
import CoreVideo
import Foundation
import ImageIO
import VideoToolbox

/// Shared canvas for Ninebot JPEG, Yadea JPEG, and Ninebot/ZEEHO H.264 outputs. Used only on the owning output queue/thread.
final class InstrumentVideoCanvas {
    private var bmsImage: CGImage?
    private var bmsOverlay: CIImage?
    private var bmsConfiguration = ANTBMSCardConfiguration()
    private var compositor: CIContext?
    private let colorSpace = CGColorSpaceCreateDeviceRGB()
    private var bufferPool: CVPixelBufferPool?
    private var bufferPoolSize = (0, 0)
    private var scaledOverlay: CGImage?
    private var scaledOverlaySourceID: ObjectIdentifier?
    private var scaledOverlaySize = (0, 0)
    private var cachedJPEG: Data?
    private var cachedQuality: Double?
    private var cachedBounds: CGRect?
    private var adaptiveQualityIndex = 0
    private var lowByteStreak = 0

    func setBMSOverlay(_ image: CGImage?, configuration: ANTBMSCardConfiguration) {
        let nextID = image.map { ObjectIdentifier($0 as AnyObject) }
        if nextID != scaledOverlaySourceID {
            scaledOverlay = nil
            scaledOverlaySourceID = nil
            scaledOverlaySize = (0, 0)
        }
        bmsImage = image
        bmsOverlay = image.map { CIImage(cgImage: $0) }
        bmsConfiguration = configuration
        cachedJPEG = nil
        adaptiveQualityIndex = 0
        lowByteStreak = 0
    }

    func reset() {
        bmsImage = nil
        bmsOverlay = nil
        discardRenderCaches()
    }

    /// Keep the source overlay and layout so a still map can be recomposed.
    func discardRenderCaches() {
        scaledOverlay = nil
        scaledOverlaySourceID = nil
        scaledOverlaySize = (0, 0)
        bufferPool = nil
        bufferPoolSize = (0, 0)
        cachedJPEG = nil
        cachedBounds = nil
        adaptiveQualityIndex = 0
        lowByteStreak = 0
        compositor?.clearCaches()
        compositor = nil
    }

    private func ensureCompositor() -> CIContext {
        if let compositor { return compositor }
        let created = CIContext(options: [.useSoftwareRenderer: true, .cacheIntermediates: false])
        compositor = created
        return created
    }

    func jpeg(_ image: CVPixelBuffer, in bounds: CGRect, refresh: Bool, quality: Double = 0.8) -> Data? {
        if refresh || cachedJPEG == nil || cachedBounds != bounds || cachedQuality != quality {
            cachedQuality = quality
            let context = ensureCompositor()
            cachedJPEG = autoreleasepool {
                context.jpegRepresentation(of: fittedCanvas(image, in: bounds),
                    colorSpace: colorSpace,
                    options: [kCGImageDestinationLossyCompressionQuality as CIImageRepresentationOption: quality])
            }
            cachedBounds = bounds
        }
        return cachedJPEG
    }

    func boundedJPEG(_ image: CVPixelBuffer, in bounds: CGRect, refresh: Bool,
                     byteLimit: Int, qualities: [CGFloat]) -> Data? {
        if !refresh, let cachedJPEG, cachedBounds == bounds, cachedJPEG.count <= byteLimit {
            return cachedJPEG
        }
        guard !qualities.isEmpty else { return nil }
        if cachedBounds != bounds {
            adaptiveQualityIndex = 0
            lowByteStreak = 0
        }
        var startIndex = min(adaptiveQualityIndex, qualities.count - 1)
        if startIndex > 0, lowByteStreak >= 8 {
            startIndex -= 1
            lowByteStreak = 0
        }
        let result: (data: Data, qualityIndex: Int)? = autoreleasepool {
            guard let cgImage = renderCGImage(image, in: bounds) else { return nil }
            for index in startIndex..<qualities.count {
                if let data = Self.encodeJPEG(cgImage, quality: qualities[index]),
                   !data.isEmpty, data.count <= byteLimit {
                    return (data, index)
                }
            }
            return nil
        }
        if let result {
            cachedJPEG = result.data
            cachedQuality = nil
            cachedBounds = bounds
            adaptiveQualityIndex = result.qualityIndex
            if result.qualityIndex > 0, result.data.count <= (byteLimit * 72) / 100 {
                lowByteStreak += 1
            } else {
                lowByteStreak = 0
            }
            return result.data
        }
        return nil
    }

    /// Fast path: when source matches destination 1:1 with no BMS overlay, convert the CVPixelBuffer
    /// directly to a CGImage and skip Core Image software scaling completely.
    private func renderCGImage(_ image: CVPixelBuffer, in bounds: CGRect) -> CGImage? {
        let targetWidth = Int(bounds.width.rounded())
        let targetHeight = Int(bounds.height.rounded())
        if bmsOverlay == nil,
           CVPixelBufferGetWidth(image) == targetWidth,
           CVPixelBufferGetHeight(image) == targetHeight {
            var direct: CGImage?
            if VTCreateCGImageFromCVPixelBuffer(image, options: nil, imageOut: &direct) == noErr,
               let direct {
                return direct
            }
        }
        let canvas = fittedCanvas(image, in: bounds)
        return ensureCompositor().createCGImage(canvas, from: bounds, format: .RGBA8,
                                                colorSpace: colorSpace, deferred: false)
    }

    private static func encodeJPEG(_ image: CGImage, quality: CGFloat) -> Data? {
        guard let buffer = CFDataCreateMutable(kCFAllocatorDefault, 0),
              let destination = CGImageDestinationCreateWithData(buffer, "public.jpeg" as CFString, 1, nil) else {
            return nil
        }
        let options: CFDictionary = [kCGImageDestinationLossyCompressionQuality: quality] as CFDictionary
        CGImageDestinationAddImage(destination, image, options)
        guard CGImageDestinationFinalize(destination) else { return nil }
        return buffer as Data
    }

    private enum CanvasError: LocalizedError {
        case allocation(CVReturn)
        var errorDescription: String? {
            switch self { case .allocation(let status): "无法分配仪表缩放画面（\(status)）" }
        }
    }

    private func makeBuffer(width: Int, height: Int) throws -> CVPixelBuffer {
        if bufferPool == nil || bufferPoolSize != (width, height) {
            var pool: CVPixelBufferPool?
            let attributes: [CFString: Any] = [
                kCVPixelBufferPixelFormatTypeKey: kCVPixelFormatType_32BGRA,
                kCVPixelBufferWidthKey: width,
                kCVPixelBufferHeightKey: height,
                kCVPixelBufferIOSurfacePropertiesKey: [:] as CFDictionary,
                kCVPixelBufferMetalCompatibilityKey: true
            ]
            let status = CVPixelBufferPoolCreate(kCFAllocatorDefault, nil, attributes as CFDictionary, &pool)
            guard status == kCVReturnSuccess, let pool else { throw CanvasError.allocation(status) }
            bufferPool = pool
            bufferPoolSize = (width, height)
        }
        var buffer: CVPixelBuffer?
        let status = CVPixelBufferPoolCreatePixelBuffer(kCFAllocatorDefault, bufferPool!, &buffer)
        guard status == kCVReturnSuccess, let buffer else { throw CanvasError.allocation(status) }
        return buffer
    }

    func fittedImage(_ image: CVPixelBuffer, width: Int, height: Int) throws -> CVPixelBuffer {
        let sourceWidth = CVPixelBufferGetWidth(image)
        let sourceHeight = CVPixelBufferGetHeight(image)
        if bmsOverlay == nil, sourceWidth == width, sourceHeight == height { return image }
        let buffer = try makeBuffer(width: width, height: height)
        let bounds = CGRect(x: 0, y: 0, width: width, height: height)
        // Fast path for 1:1 32BGRA frames: copy pixels directly and alpha-blend only the
        // pre-scaled BMS card region, avoiding full-frame CIContext CPU rasterization in background.
        if sourceWidth == width, sourceHeight == height,
           let bmsImage,
           CVPixelBufferGetPixelFormatType(image) == kCVPixelFormatType_32BGRA,
           !CVPixelBufferIsPlanar(image),
           compositeDirect(source: image, destination: buffer, overlay: bmsImage, in: bounds) {
            return buffer
        }
        let context = ensureCompositor()
        autoreleasepool {
            context.render(fittedCanvas(image, in: bounds), to: buffer, bounds: bounds, colorSpace: colorSpace)
        }
        return buffer
    }

    private func preparedOverlay(_ overlay: CGImage, width: Int, height: Int) -> CGImage? {
        let sourceID = ObjectIdentifier(overlay as AnyObject)
        if let scaledOverlay, scaledOverlaySourceID == sourceID, scaledOverlaySize == (width, height) {
            return scaledOverlay
        }
        let bitmapInfo = CGBitmapInfo.byteOrder32Little.rawValue | CGImageAlphaInfo.premultipliedFirst.rawValue
        guard let context = CGContext(
            data: nil,
            width: width,
            height: height,
            bitsPerComponent: 8,
            bytesPerRow: width * 4,
            space: colorSpace,
            bitmapInfo: bitmapInfo
        ) else { return nil }
        context.interpolationQuality = .high
        context.draw(overlay, in: CGRect(x: 0, y: 0, width: width, height: height))
        guard let created = context.makeImage() else { return nil }
        scaledOverlay = created
        scaledOverlaySourceID = sourceID
        scaledOverlaySize = (width, height)
        return created
    }

    private func compositeDirect(source: CVPixelBuffer, destination: CVPixelBuffer, overlay: CGImage, in bounds: CGRect) -> Bool {
        autoreleasepool {
            guard CVPixelBufferLockBaseAddress(source, .readOnly) == kCVReturnSuccess else { return false }
            defer { CVPixelBufferUnlockBaseAddress(source, .readOnly) }
            guard CVPixelBufferLockBaseAddress(destination, []) == kCVReturnSuccess else { return false }
            defer { CVPixelBufferUnlockBaseAddress(destination, []) }
            guard let srcBase = CVPixelBufferGetBaseAddress(source),
                  let dstBase = CVPixelBufferGetBaseAddress(destination) else { return false }
            let width = Int(bounds.width)
            let height = Int(bounds.height)
            let srcRowBytes = CVPixelBufferGetBytesPerRow(source)
            let dstRowBytes = CVPixelBufferGetBytesPerRow(destination)
            let copyBytes = width * 4
            guard width > 0, height > 0, srcRowBytes >= copyBytes, dstRowBytes >= copyBytes else { return false }
            if srcRowBytes == dstRowBytes {
                memcpy(dstBase, srcBase, dstRowBytes * height)
            } else {
                for row in 0..<height {
                    memcpy(dstBase.advanced(by: row * dstRowBytes),
                           srcBase.advanced(by: row * srcRowBytes),
                           copyBytes)
                }
            }
            let rawFrame = bmsConfiguration.overlayFrame(in: bounds, imageSize: CGSize(width: overlay.width, height: overlay.height))
            guard rawFrame.width >= 1, rawFrame.height >= 1 else { return true }
            let overlayWidth = max(1, Int(rawFrame.width.rounded()))
            let overlayHeight = max(1, Int(rawFrame.height.rounded()))
            guard overlayWidth <= width, overlayHeight <= height,
                  let prepared = preparedOverlay(overlay, width: overlayWidth, height: overlayHeight) else { return false }
            let drawX = min(max(0, Int(rawFrame.minX.rounded())), width - overlayWidth)
            let drawY = min(max(0, Int(rawFrame.minY.rounded())), height - overlayHeight)
            let bitmapInfo = CGBitmapInfo.byteOrder32Little.rawValue | CGImageAlphaInfo.premultipliedFirst.rawValue
            guard let context = CGContext(
                data: dstBase,
                width: width,
                height: height,
                bitsPerComponent: 8,
                bytesPerRow: dstRowBytes,
                space: colorSpace,
                bitmapInfo: bitmapInfo
            ) else { return false }
            context.interpolationQuality = .none
            // The CGContext owns the complete destination span; a right-edge subpointer
            // with the original stride may extend past the last row of the pixel buffer.
            context.draw(prepared, in: CGRect(x: drawX, y: height - drawY - overlayHeight,
                                              width: overlayWidth, height: overlayHeight))
            return true
        }
    }

    func fittedCanvas(_ image: CVPixelBuffer, in bounds: CGRect) -> CIImage {
        let source = CIImage(cvPixelBuffer: image)
        let canvas: CIImage
        if source.extent == bounds {
            canvas = source
        } else {
            let scale = min(bounds.width / source.extent.width, bounds.height / source.extent.height)
            let scaled = source.transformed(by: CGAffineTransform(scaleX: scale, y: scale))
            let positioned = scaled.transformed(by: CGAffineTransform(
                translationX: (bounds.width - scaled.extent.width) / 2,
                y: (bounds.height - scaled.extent.height) / 2))
            canvas = positioned.composited(over: CIImage(color: .black)).cropped(to: bounds)
        }
        guard let bmsOverlay else { return canvas }
        return BMSVideoCompositor.composite(bmsOverlay, configuration: bmsConfiguration, over: canvas, in: bounds)
    }
}

/// Core Image uses bottom-left coordinates; the shared configuration returns a top-left frame.
enum BMSVideoCompositor {
    static func composite(_ overlay: CIImage?, configuration: ANTBMSCardConfiguration,
                          over canvas: CIImage, in bounds: CGRect) -> CIImage {
        guard let overlay else { return canvas }
        let frame = configuration.overlayFrame(in: bounds, imageSize: overlay.extent.size)
        guard frame.width > 0, frame.height > 0 else { return canvas }
        let normalized = overlay.transformed(by: CGAffineTransform(translationX: -overlay.extent.minX, y: -overlay.extent.minY))
        let scaled = normalized.transformed(by: CGAffineTransform(scaleX: frame.width / overlay.extent.width,
                                                                  y: frame.height / overlay.extent.height))
        let positioned = scaled.transformed(by: CGAffineTransform(translationX: frame.minX,
            y: bounds.maxY - (frame.maxY - bounds.minY)))
        return positioned.composited(over: canvas).cropped(to: bounds)
    }
}
