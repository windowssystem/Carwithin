import Foundation

/// CarLink BLE 广播中的身份摘要；仅用于识别候选车机，不代表认证、配对或投屏成功。
/// 布局依据 OpenXPlay-Stream 的 BleCodec.kt / ble.rs。标识可能随设备变化，不作为车型匹配凭据。
public struct CarLinkIdentity: Equatable {
    /// 广播声明的主／次版本，不是车机 App 的安装版本。
    public let major: UInt8
    public let minor: UInt8
    /// 本次广播的序号；回绕和重置规则尚未在 A07 上确认。
    public let sequence: UInt8
    /// 广播中的 6 字节车机标识；仅保存在内存，不写入导出报告。
    public let vehicleID: Data
    /// 广播中的 4 字节型号标识；不能直接解释为车辆年款。
    public let modelID: Data

    /// 解析单条身份服务数据。输入为完整的 15 字节布局，或已知的 16 字节扩展布局。
    /// 不完整、未知长度或未知扩展头返回 nil；不读取相邻广播或猜测缺失字节。
    public init?(advertisement: Data) {
        let bytes = Array(advertisement)
        guard bytes.count == 15 ||
                (bytes.count == 16 && bytes[0] == 1 && bytes[1] == 9) else {
            return nil
        }
        major = bytes[0]
        minor = bytes[1]
        sequence = bytes[2]
        vehicleID = Data(bytes[3..<9])
        modelID = Data(bytes[9..<13])
    }
}

/// 已公开实现使用的 BLE 服务标识；只说明协议候选，A07 是否采用这些值待实机验证。
public enum CarLinkUUID {
    public static let advertisement = "FCFB"
    public static let identity = "00000001-0000-1000-8000-00805F9B34FB"
    public static let gatt = "2ABCC850-9935-4F8A-BA84-123456789100"
    /// 手机发送连接请求的特征；只读检查不写入，主动引导使用带响应写入。
    public static let phone = "2ABCC850-9935-4F8A-BA84-123456789101"
    /// 车机回复连接信息的特征；主动引导订阅其通知，只读检查不订阅。
    public static let headUnit = "2ABCC850-9935-4F8A-BA84-123456789102"
}
