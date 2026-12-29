import Foundation

/// 一轮会话的本机 IPv4 约束；只在调用者的串行队列使用，地址失效后必须新建实例再建链。
public struct CarLinkNetworkLease {
    public enum State: Equatable { case valid, temporarilyMissing, invalidated }
    public let expectedAddress: String // 本轮建立套接字时的本机地址，不是车机地址。
    private let missingGraceSeconds: TimeInterval // 无地址的连续宽限秒数，避免瞬时重新关联导致误停。
    private var missingSince: TimeInterval?         // 首次无地址的单调时钟秒数；恢复原地址时清除。
    private var invalidated = false                 // 一旦失效不恢复，禁止旧套接字跨网络复用。

    /// missingGraceSeconds 为本地观察期限，不是 CarLink 协议参数；now 由调用方提供同一单调时源。
    public init(expectedAddress: String, missingGraceSeconds: TimeInterval = 3) {
        self.expectedAddress = expectedAddress
        self.missingGraceSeconds = missingGraceSeconds
    }

    /// 换成不同地址立即失效；完全没有地址时允许短暂宽限，超时后失效且不自动恢复。
    public mutating func observe(currentAddress: String?, now: TimeInterval) -> State {
        guard !invalidated else { return .invalidated }
        if let currentAddress {
            guard currentAddress == expectedAddress else { invalidated = true; return .invalidated }
            missingSince = nil
            return .valid
        }
        if missingSince == nil { missingSince = now }
        if now - (missingSince ?? now) >= missingGraceSeconds {
            invalidated = true
            return .invalidated
        }
        return .temporarilyMissing
    }
}

/// 仅本地读取描述文件的授权范围；不输出其中的账号、设备列表或证书，也不修改签名。
public enum CarLinkWiFiProvisioning {
    /// CMS 容器中有可解析 XML 时返回该能力是否获准；格式未知返回 nil，留给系统 API 判断。
    /// true 只说明描述文件允许，不能代替对可执行文件实际签名权限的检查。
    public static func allowsHotspotConfiguration(profile: Data) -> Bool? {
        guard profile.count <= 2 * 1024 * 1024,
              let start = profile.range(of: Data("<?xml".utf8)),
              let end = profile.range(of: Data("</plist>".utf8), in: start.lowerBound..<profile.endIndex),
              let object = try? PropertyListSerialization.propertyList(from: profile[start.lowerBound..<end.upperBound], options: [], format: nil),
              let dictionary = object as? [String: Any],
              let entitlements = dictionary["Entitlements"] as? [String: Any] else { return nil }
        return entitlements["com.apple.developer.networking.HotspotConfiguration"] as? Bool ?? false
    }
}
