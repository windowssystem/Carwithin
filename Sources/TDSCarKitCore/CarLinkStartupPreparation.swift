import Foundation

/// 本轮预先输入的连接码；仅由主队列持有，不持久化、不写日志，不替代车机认证。
public final class CarLinkPendingPIN: CustomStringConvertible, CustomDebugStringConvertible {
    private var value: String?       // 六位 ASCII 数字；取用、取消或发现过期后清除引用。
    private let vehicleID: UUID      // 只允许交给此次选择的候选车机，身份仍需后续公钥验证。
    private let expiresAt: TimeInterval // systemUptime 秒数；输入后 90 秒失效，访问／取消时清除引用，不因切后台延长。

    public init?(_ value: String, vehicleID: UUID, now: TimeInterval) {
        guard value.utf8.count == 6, value.utf8.allSatisfy({ (48...57).contains($0) }), now.isFinite else { return nil }
        self.value = value
        self.vehicleID = vehicleID
        expiresAt = now + 90
    }

    /// 只返回一次；车机不匹配或过期也清除，不允许把旧连接码用于后续尝试。
    public func take(for vehicleID: UUID, now: TimeInterval) -> String? {
        defer { clear() }
        guard self.vehicleID == vehicleID, now.isFinite, now < expiresAt else { return nil }
        return value
    }

    public func clear() { value = nil }
    public var description: String { "CarLinkPendingPIN(<redacted>)" }
    public var debugDescription: String { description }
}

/// 主队列启动门控：本地监听及车机认证都就绪后，才允许启动本机 CarPlay；每轮只放行一次。
public struct CarLinkSourceStartupGate {
    private let requiresAuthentication: Bool // CarLink 等待认证，其他输出沿用监听就绪即启动的流程。
    private var authenticated = false // 只由 CarLink 协议认证成功事件置位，输入连接码不置位。
    private var port: UInt16?           // 当前本地监听端口；新启动创建新门控，不跨会话复用。
    private var delivered = false       // 防止认证／监听重复回调再次创建 iAP2 端点。

    public init(requiresAuthentication: Bool) { self.requiresAuthentication = requiresAuthentication }

    public mutating func listenerReady(_ port: UInt16) -> UInt16? {
        guard port != 0 else { return nil }
        self.port = port
        return readyPort()
    }

    public mutating func authenticationSucceeded() -> UInt16? {
        authenticated = true
        return readyPort()
    }

    private mutating func readyPort() -> UInt16? {
        guard !delivered, let port, !requiresAuthentication || authenticated else { return nil }
        delivered = true
        return port
    }
}
