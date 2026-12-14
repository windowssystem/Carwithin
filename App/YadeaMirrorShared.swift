// SPDX-License-Identifier: GPL-3.0-or-later
import CoreGraphics
import CoreVideo
import Darwin
import Foundation
import ImageIO
import VideoToolbox

/// Screen mirroring framing mode when sending iPhone screen frames to a horizontal Yadea dashboard.
enum YadeaMirrorFraming: String, CaseIterable, Codable {
    case fit
    case portraitTopCrop
    case fill

    var title: String {
        switch self {
        case .fit: return CWL("完整适应（不裁切）")
        case .portraitTopCrop: return CWL("竖屏导航裁切（保留顶部提示）")
        case .fill: return CWL("居中裁切铺满")
        }
    }
}

/// Configuration exchanged over localhost UDP between the main CarWithin app and the ReplayKit
/// broadcast upload extension without requiring an App Group entitlement.
struct YadeaMirrorConfig: Codable, Equatable {
    var target: String
    var tcpPort: UInt16
    var udpPort: UInt16
    var framing: YadeaMirrorFraming

    static let bridgePort: UInt16 = 18887

    static let `default` = YadeaMirrorConfig(
        target: "",
        tcpPort: YadeaProtocol.controlPort,
        udpPort: YadeaProtocol.videoPort,
        framing: .portraitTopCrop
    )
}

struct YadeaMirrorMessage: Codable {
    var op: String
    var state: String?
    var log: String?
    var active: Bool?
}

/// Pure POSIX interface helpers usable inside both the main app and the ReplayKit extension.
enum YadeaMirrorNetwork {
    static func localIPv4Addresses(interface: String? = nil) -> [String] {
        var first: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&first) == 0 else { return [] }
        defer { freeifaddrs(first) }
        var result: [String] = []
        var current = first
        while let entry = current {
            defer { current = entry.pointee.ifa_next }
            let name = String(cString: entry.pointee.ifa_name)
            if let interface, name != interface { continue }
            let flags = Int32(entry.pointee.ifa_flags)
            guard (flags & IFF_UP) != 0, (flags & IFF_LOOPBACK) == 0,
                  let addr = entry.pointee.ifa_addr, addr.pointee.sa_family == UInt8(AF_INET) else { continue }
            var host = [CChar](repeating: 0, count: Int(NI_MAXHOST))
            if getnameinfo(addr, socklen_t(addr.pointee.sa_len), &host, socklen_t(host.count),
                           nil, 0, NI_NUMERICHOST) == 0 {
                let ip = String(cString: host)
                if !ip.hasPrefix("169.254."), !result.contains(ip) {
                    result.append(ip)
                }
            }
        }
        return result
    }

    static func wifiIPv4Address() -> String? {
        localIPv4Addresses(interface: "en0").first ?? localIPv4Addresses().first
    }

    static func gateway(for ip: String) -> String? {
        let parts = ip.split(separator: ".")
        guard parts.count == 4 else { return nil }
        return "\(parts[0]).\(parts[1]).\(parts[2]).1"
    }

    static func resolveEndpoint(configuredTarget: String) -> (local: String, target: String)? {
        let all = localIPv4Addresses()
        let trimmed = configuredTarget.trimmingCharacters(in: .whitespacesAndNewlines)
        if !trimmed.isEmpty {
            let targetGateway = gateway(for: trimmed)
            let local = all.first(where: { gateway(for: $0) == targetGateway })
                ?? wifiIPv4Address()
            guard let local else { return nil }
            return (local, trimmed)
        }
        guard let local = wifiIPv4Address() else { return nil }
        let target = gateway(for: local) ?? YadeaProtocol.defaultAddress
        return (local, target)
    }
}

/// Ultra-low-memory encoder tailored for ReplayKit Broadcast Upload Extensions (50 MB Jetsam cap).
/// Uses `VTPixelTransferSession` to hardware-downsample NV12/BGRA screen buffers directly into a
/// compact BGRA intermediate buffer before orienting/cropping into a single reused 800×480 CGContext.
/// Avoids Core Image's 128-bit RGBAf working buffers (~80 MB on Pro iPhones) so peak stays ~12-18 MB.
final class YadeaMirrorEncoder {
    private let colorSpace = CGColorSpaceCreateDeviceRGB()
    private var transferSession: VTPixelTransferSession?
    private var intermediateBuffer: CVPixelBuffer?
    private var intermediateSize: (width: Int, height: Int) = (0, 0)
    private var outputContext: CGContext?
    private var outputSize: (width: Int, height: Int) = (0, 0)
    private var adaptiveQualityIndex = 0
    private var lowByteStreak = 0
    private var lastBounds: CGRect = .zero

    init() {
        var session: VTPixelTransferSession?
        if VTPixelTransferSessionCreate(allocator: kCFAllocatorDefault, pixelTransferSessionOut: &session) == noErr,
           let session {
            _ = VTSessionSetProperty(session, key: kVTPixelTransferPropertyKey_ScalingMode, value: kVTScalingMode_Normal)
            transferSession = session
        }
    }

    deinit {
        if let transferSession {
            VTPixelTransferSessionInvalidate(transferSession)
        }
    }

    func encode(pixelBuffer: CVPixelBuffer,
                orientation: CGImagePropertyOrientation,
                targetSize: CGSize,
                framing: YadeaMirrorFraming,
                byteLimit: Int = YadeaProtocol.imageHardLimit) -> Data? {
        let targetW = Int(targetSize.width.rounded())
        let targetH = Int(targetSize.height.rounded())
        guard targetW > 0, targetH > 0 else { return nil }
        let bounds = CGRect(x: 0, y: 0, width: targetW, height: targetH)
        if lastBounds != bounds {
            lastBounds = bounds
            adaptiveQualityIndex = 0
            lowByteStreak = 0
        }
        let qualities: [CGFloat] = targetW * targetH > 320 * 240
            ? [0.70, 0.60, 0.50, 0.40, 0.30, 0.20, 0.12]
            : [0.78, 0.68, 0.56, 0.44, 0.32, 0.20, 0.12]
        var startIndex = min(adaptiveQualityIndex, qualities.count - 1)
        if startIndex > 0, lowByteStreak >= 8 {
            startIndex -= 1
            lowByteStreak = 0
        }

        let result: (data: Data, qualityIndex: Int)? = autoreleasepool {
            guard let cgImage = renderOutputImage(pixelBuffer: pixelBuffer, orientation: orientation,
                                                  targetW: targetW, targetH: targetH, framing: framing) else {
                return nil
            }
            for index in startIndex..<qualities.count {
                if let data = Self.encodeJPEG(cgImage, quality: qualities[index]),
                   !data.isEmpty, data.count <= byteLimit {
                    return (data, index)
                }
            }
            return nil
        }

        guard let result else { return nil }
        adaptiveQualityIndex = result.qualityIndex
        if result.qualityIndex > 0, result.data.count <= (byteLimit * 72) / 100 {
            lowByteStreak += 1
        } else {
            lowByteStreak = 0
        }
        return result.data
    }

    private func renderOutputImage(pixelBuffer: CVPixelBuffer,
                                   orientation: CGImagePropertyOrientation,
                                   targetW: Int, targetH: Int,
                                   framing: YadeaMirrorFraming) -> CGImage? {
        guard let transferSession else { return nil }
        let srcW = CVPixelBufferGetWidth(pixelBuffer)
        let srcH = CVPixelBufferGetHeight(pixelBuffer)
        guard srcW > 0, srcH > 0 else { return nil }

        let rotates90 = orientation == .left || orientation == .right
            || orientation == .leftMirrored || orientation == .rightMirrored
        let oriW = CGFloat(rotates90 ? srcH : srcW)
        let oriH = CGFloat(rotates90 ? srcW : srcH)
        let dstW = CGFloat(targetW)
        let dstH = CGFloat(targetH)
        let isPortrait = oriH > oriW

        // Choose minimal intermediate resolution that preserves crisp 1:1 sharpness inside targetW×targetH.
        let desiredScale: CGFloat
        switch framing {
        case .fit:
            desiredScale = min(dstW / oriW, dstH / oriH)
        case .fill:
            desiredScale = max(dstW / oriW, dstH / oriH)
        case .portraitTopCrop:
            desiredScale = isPortrait ? (dstW / oriW) : min(dstW / oriW, dstH / oriH)
        }
        let maxSideCap: CGFloat = 1800
        let rawScale = min(1.0, desiredScale, maxSideCap / max(CGFloat(srcW), CGFloat(srcH)))
        let midW = max(16, (Int((CGFloat(srcW) * rawScale).rounded()) / 2) * 2)
        let midH = max(16, (Int((CGFloat(srcH) * rawScale).rounded()) / 2) * 2)

        guard let midBuffer = ensureIntermediateBuffer(width: midW, height: midH) else { return nil }
        guard VTPixelTransferSessionTransferImage(transferSession, from: pixelBuffer, to: midBuffer) == noErr else {
            return nil
        }
        var midImage: CGImage?
        guard VTCreateCGImageFromCVPixelBuffer(midBuffer, options: nil, imageOut: &midImage) == noErr,
              let midImage else { return nil }

        guard let ctx = ensureOutputContext(width: targetW, height: targetH) else { return nil }
        let outRect = CGRect(x: 0, y: 0, width: dstW, height: dstH)
        ctx.setFillColor(CGColor(gray: 0, alpha: 1))
        ctx.fill(outRect)

        // Effective dimensions of `midImage` after rotation into upright screen coordinates.
        let effW = CGFloat(rotates90 ? midH : midW)
        let effH = CGFloat(rotates90 ? midW : midH)

        // Compute destination rect in CGContext's bottom-left coordinate space for the upright image.
        let drawW: CGFloat
        let drawH: CGFloat
        let originX: CGFloat
        let originY: CGFloat
        switch framing {
        case .fit:
            let s = min(dstW / effW, dstH / effH)
            drawW = effW * s
            drawH = effH * s
            originX = (dstW - drawW) / 2
            originY = (dstH - drawH) / 2
        case .fill:
            let s = max(dstW / effW, dstH / effH)
            drawW = effW * s
            drawH = effH * s
            originX = (dstW - drawW) / 2
            originY = (dstH - drawH) / 2
        case .portraitTopCrop:
            if isPortrait {
                // Match width to dstW; align top of image at `dstH + 8% * drawH` so the top 8%
                // (Dynamic Island / status bar) slides just above the top edge while keeping Amap's
                // top turn card + central map filling the 800×480 horizontal dashboard.
                let s = dstW / effW
                drawW = effW * s
                drawH = effH * s
                originX = (dstW - drawW) / 2
                let topInset = drawH * 0.08
                originY = min(0, dstH - drawH + topInset)
            } else {
                let s = min(dstW / effW, dstH / effH)
                drawW = effW * s
                drawH = effH * s
                originX = (dstW - drawW) / 2
                originY = (dstH - drawH) / 2
            }
        }

        ctx.saveGState()
        // Move origin to center of upright draw rect, rotate around center, then draw unrotated `midImage`.
        let centerX = originX + drawW / 2
        let centerY = originY + drawH / 2
        ctx.translateBy(x: centerX, y: centerY)
        switch orientation {
        case .up:
            ctx.draw(midImage, in: CGRect(x: -drawW / 2, y: -drawH / 2, width: drawW, height: drawH))
        case .down:
            ctx.rotate(by: .pi)
            ctx.draw(midImage, in: CGRect(x: -drawW / 2, y: -drawH / 2, width: drawW, height: drawH))
        case .right:
            ctx.rotate(by: -.pi / 2)
            ctx.draw(midImage, in: CGRect(x: -drawH / 2, y: -drawW / 2, width: drawH, height: drawW))
        case .left:
            ctx.rotate(by: .pi / 2)
            ctx.draw(midImage, in: CGRect(x: -drawH / 2, y: -drawW / 2, width: drawH, height: drawW))
        default:
            ctx.draw(midImage, in: CGRect(x: -drawW / 2, y: -drawH / 2, width: drawW, height: drawH))
        }
        ctx.restoreGState()
        return ctx.makeImage()
    }

    private func ensureIntermediateBuffer(width: Int, height: Int) -> CVPixelBuffer? {
        if let existing = intermediateBuffer, intermediateSize == (width, height) {
            return existing
        }
        intermediateBuffer = nil
        var created: CVPixelBuffer?
        let attrs: [CFString: Any] = [kCVPixelBufferIOSurfacePropertiesKey: [:] as CFDictionary]
        guard CVPixelBufferCreate(kCFAllocatorDefault, width, height, kCVPixelFormatType_32BGRA,
                                  attrs as CFDictionary, &created) == kCVReturnSuccess,
              let created else { return nil }
        intermediateBuffer = created
        intermediateSize = (width, height)
        return created
    }

    private func ensureOutputContext(width: Int, height: Int) -> CGContext? {
        if let existing = outputContext, outputSize == (width, height) {
            return existing
        }
        outputContext = nil
        let bitmapInfo = CGImageAlphaInfo.noneSkipFirst.rawValue | CGBitmapInfo.byteOrder32Little.rawValue
        guard let ctx = CGContext(data: nil, width: width, height: height, bitsPerComponent: 8,
                                  bytesPerRow: width * 4, space: colorSpace, bitmapInfo: bitmapInfo) else {
            return nil
        }
        ctx.interpolationQuality = .medium
        outputContext = ctx
        outputSize = (width, height)
        return ctx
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
}
