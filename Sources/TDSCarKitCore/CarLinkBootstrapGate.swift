import Foundation

/// 单轮 BLE 网络引导的交付门控；由调用者串行使用，失败或重连时必须创建新实例。
/// 标准顺序仍需订阅确认；先请求模式允许有效业务回复证明接收通道可用，避免丢弃已收到的参数。
public struct CarLinkBootstrapGate {
    /// 本轮请求收到成功写响应时置位；新实例清零，取消后保留为诊断快照。
    public private(set) var writeAcknowledged = false
    /// 本轮系统明确确认订阅时置位；业务回复推定接收可用不修改这个原始回调标志。
    public private(set) var subscriptionAcknowledged = false
    /// 本轮已接收完整且经过校验的参数时置位，不表示 Wi-Fi 已加入或车机已配对。
    public private(set) var hasCompleteReply = false
    /// 只对已选的先请求模式开启，不把广播、任意通知或写 ACK 当作有效网络参数。
    private let allowsReplyEvidence: Bool
    private var pendingReply: CarLinkNetworkBootstrap? // 含临时口令；交付或取消时立即释放本结构的引用。
    private var terminal = false                     // 已交付或取消后忽略迟到事件，禁止重复交付。

    /// allowsReplyEvidence 仅在先请求兼容模式设为 true；标准流程仍需系统订阅确认。
    public init(allowsReplyEvidence: Bool) { self.allowsReplyEvidence = allowsReplyEvidence }

    /// 只在带响应写入成功后调用；失败须调用 cancel，不能误把发送动作当作写入成功。
    public mutating func confirmWrite() -> CarLinkNetworkBootstrap? {
        guard !terminal else { return nil }
        writeAcknowledged = true
        return takeIfReady()
    }

    /// 只在系统确认订阅成功后调用；若先请求模式已凭有效回复交付，迟到回调不再次交付。
    public mutating func confirmSubscription() -> CarLinkNetworkBootstrap? {
        guard !terminal else { return nil }
        subscriptionAcknowledged = true
        return takeIfReady()
    }

    /// 输入必须已经通过完整 JSON 汇集与参数校验；不接受原始通知或半包。
    public mutating func receive(_ reply: CarLinkNetworkBootstrap) -> CarLinkNetworkBootstrap? {
        guard !terminal else { return nil }
        hasCompleteReply = true
        pendingReply = reply
        return takeIfReady()
    }

    /// 终止本实例并释放未交付的临时口令；取消后任何确认事件都不能恢复交付。
    public mutating func cancel() {
        terminal = true
        pendingReply = nil
    }

    private mutating func takeIfReady() -> CarLinkNetworkBootstrap? {
        guard !terminal, writeAcknowledged, let reply = pendingReply,
              subscriptionAcknowledged || allowsReplyEvidence else { return nil }
        terminal = true
        pendingReply = nil
        return reply
    }
}
