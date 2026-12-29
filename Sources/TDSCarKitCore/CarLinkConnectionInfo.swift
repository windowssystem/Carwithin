import Foundation

/// 本轮车机连接信息，用于同 App 的 CarLink 配对验证；不包含 Wi-Fi 口令或任何 MFi 身份。
/// 网络就绪仅说明拿到了地址，不代表配对端口开放、CarPlay 已启动或车机已出画。
public struct CarLinkConnectionInfo {
    public let ssid: String              // 车机通过 BLE 协商出的网络名称，不是日常热点的猜测值。
    public let localAddress: String      // 本轮 iPhone 的 Wi-Fi IPv4 地址。
    public let headUnitAddress: String   // 本轮网络的网关候选，后续由 CarLink 配对验证。
    public let pairingPort: UInt16      // 已将协议特殊值 0 转换为默认端口的实际端口。
    public let channel: UInt8?           // 已知的 2.4/5 GHz 信道；nil 需在系统／车机核对。

    public init(ssid: String, localAddress: String, headUnitAddress: String, pairingPort: UInt16, channel: UInt8?) {
        self.ssid = ssid
        self.localAddress = localAddress
        self.headUnitAddress = headUnitAddress
        self.pairingPort = pairingPort
        self.channel = channel
    }

    /// 可复制给用户或维护者核对的摘要；调用方不得额外拼接口令或身份材料。
    public var summary: String {
        ["QiYuan Link 连接参数（仅网络准备完成）", "Wi-Fi：\(ssid)",
         "iPhone IP：\(localAddress)", "车机 IP：\(headUnitAddress)",
         "CarLink 配对端口：\(pairingPort)", "信道：\(channel.map { String($0) } ?? "待核对")",
         "网络取址不代表 CarLink 配对、MFi 认证或 CarPlay 输出通过。"].joined(separator: "\n")
    }
}
