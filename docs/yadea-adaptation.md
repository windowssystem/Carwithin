# 雅迪 5/6/7 寸仪表 iOS 适配说明（实验）

## 协议与参考来源

- 参考实现：`fw867/hypercar` 与 `ghhccghk/hypercar` 的 `YadeaWire.kt`、`YadeaTransport.kt`、`YadeaAp.kt`（GPL-3.0）。
- iOS 侧新增文件：
  - `App/YadeaProtocol.swift`：TCP/UDP 帧编解码（`YD<` / `YDL` 头、`KJ` 尾、SUM8、Modbus CRC-16）、`0x20` 分辨率/帧率协商解析、1434 字节 UDP 分片与 `YD…ICM` 热点凭据推算。
  - `App/YadeaConnection.swift`：TCP 8888 控制会话（`SO_KEEPALIVE` 断电检测、1 Hz `0x1F` 心跳、`0x10` 启动、`0x13` 优雅停止、`0xF1` NRC 检测、非阻塞健康轮询与前景探测）与 UDP 8889 图像发送。
  - `App/YadeaOutput.swift`：解码与 JPEG 编码/发送解耦，复用 `TailingH264Decoder` 与 `InstrumentVideoCanvas`（支持 1:1 点对点无缩放快路径、自适应 JPEG 质量、锁屏瞬间恢复、3 分钟动态 IP 自动重连与 BMS 卡片叠加），将 CarPlay H.264 压缩为单帧不超过 80 KiB 的 JPEG 投屏到雅迪仪表。

## 推荐仪表固件版本与连接方式

| 仪表尺寸 | iOS 连接方式 | 参考最低仪表固件版本 |
| --- | --- | --- |
| 5 寸 | 加入仪表 AP 热点（`YD…ICM`） | 1.44 |
| 6 寸 | 加入仪表 AP 热点（`YD…ICM`） | 1.28 |
| 7 寸 | 加入仪表 AP 热点或填入仪表局域网 IP | 1.94 |

> iOS 系统未开放 Wi-Fi Direct（P2P）接口，因此无法像 Android 版那样自动走 P2P 扫描，需先在系统「设置 → 无线局域网」连接仪表 AP 热点。

## 热点密码推算规则

- **通过车辆蓝牙 MAC**：`SSID = "YD" + MAC 后 4 字节大写十六进制 + "ICM"`；Wi-Fi MAC 为蓝牙 MAC 第 2 字节加 `0x82`（模 256），密码为 `Yadea@<Wi-Fi MAC>`。
- **通过热点名称与 BSSID**：取 `ICM` 前 2 位十六进制与 BSSID 第 2–5 字节组装 `C1:B2:B3:B4:B5:<last2>`，密码为 `Yadea@<MAC>`。
- 可直接在 App 内「输出设置 → 推算雅迪热点与密码」计算并一键保存为 Wi-Fi 预设。

## 验证范围与已知边界

- 已通过本地协议单元测试与回环（`127.0.0.1`）TCP/UDP 会话测试（`Tools/test_yadea.sh`）以及 Xcode arm64 Release 编译验证。
- 实车联调、不同年份/固件的雅迪仪表出画、长时间锁屏续传及 7 寸仪表 AP 兼容性仍需对应实车验证。
