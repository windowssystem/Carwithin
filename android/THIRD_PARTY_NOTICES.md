# CarWithin Android 第三方声明 / Third-party notices

- [CarNine](https://github.com/xiaolu5hao/CarNine-Ninebot)，提交 f97b9300d62a2737c098a58108057b3e25960b72。CarLife 会话和软件解码模块按 Apache-2.0 引入并适配。保留 [LICENSE](app/src/main/assets/licenses/CarNine-LICENSE.txt) 与 [NOTICE](app/src/main/assets/licenses/CarNine-NOTICE.txt)。
- [KCP](https://github.com/skywind3000/kcp)。Kcp.java 通过 Ninebot Pro 使用其可靠 UDP 核心的 Java 移植，保留 [MIT 许可](app/src/main/assets/licenses/KCP-LICENSE.txt)。
- [Ninebot Pro](https://github.com/xmz28/ninebot_pro) 是本项目维护者的仪表输出实现来源。CarWithin 使用其中的 P2P 设备核验、五寸和七寸封包、九号 JPEG、台铃及极核传输、视频编码和相关测试。迁移基线为本地 0cf3a6e 加工作区适配，以本项目实际收录源码为准。
- AndroidX、Compose 和 Material Icons 由 Gradle 声明并按各自的 Apache-2.0 许可分发。
- 九号 BLE 广播、车辆配对与导航协议移植自本仓库 iOS 的车辆连接实现和协议测试，参见 [PR #80](https://github.com/xmz28/CarWithin/pull/80)。iOS 版车辆连接实现源自 [NineCast Link for iOS](https://github.com/Margele/NineCast-iOS/tree/c0696d3d1aad2de2d7657a238b5c7fb915f01658)。
- Yunmo TCP/JPEG 仪表协议来自 [CarWithin iOS 1.0.8](https://github.com/xmz28/CarWithin/blob/v1.0.8/App/YunmoProtocol.swift) 对 MOTO-HUB 的适配。Copyright © 2026 Vincenzo Buonomano and the MOTO-HUB contributors，AGPL-3.0-only。
- ThinkerRide TCP/BLE 仪表协议移植自本仓库的 iOS 实现，源自 MOTO-HUB（16b14b8）。Copyright © 2026 Vincenzo Buonomano and the MOTO-HUB contributors，AGPL-3.0-only。完整许可见 [MOTO-HUB-LICENSE.txt](../App/MOTO-HUB-LICENSE.txt)。

- Android 的蚂蚁和嘉佰达只读帧格式参考本仓库 iOS 的 maibms 适配，使用 [maibms MIT 许可证](../LICENSES/maibms-MIT.txt)。

- 电岭只读协议移植自 CarWithin iOS 的 NinebotEnhance 适配，保留 [Apache-2.0 许可](app/src/main/assets/licenses/DL-BMS-LICENSE.txt)。Android 版椭圆曲线计算使用 [Bouncy Castle 许可](app/src/main/assets/licenses/BouncyCastle-LICENSE.txt)。

- 凯越 800X 24 款旅行版的控制和蓝牙协议参考本仓库 [Kove24Protocol.swift](../App/Kove24Protocol.swift) 和 [MapaX/KoveMirror](https://github.com/MapaX/KoveMirror)，Copyright (c) 2026 MapaX，[MIT 许可](app/src/main/assets/licenses/KoveMirror-MIT.txt)。
- 凯越 650 ITY 和 450RR 曼岛Ⅱ JPEG 采用本仓库 iOS 的 [EryaProtocol.swift](../App/EryaProtocol.swift) 和 [EryaConnection.swift](../App/EryaConnection.swift) 的协议格式。
- 凯越 800X 硬汉 EY/H.264 适配参考 CarWithin iOS 1.0.9 的 [Kove800XEYOutput.swift](https://github.com/xmz28/CarWithin/blob/v1.0.9/App/Kove800XEYOutput.swift) 和其上游 [xxjtong/carwithin-kove](https://github.com/xxjtong/carwithin-kove/tree/e4c86510ca153a6c58661fb8ad434fca511242ac)，AGPL-3.0-only。
- 首驱 5 寸 SQ 适配参考用户提供的《首驱投屏-源码与协议包-v9.2》协议字段与测试记录。Android 使用本项目的传输实现，原始抓包和参考程序保留在本地资料包内。
- 春风、本田、赛科龙等 EasyConn/PXC 适配基于本仓库 iOS 1.0.9 的 [PxcConnection.swift](https://github.com/xmz28/CarWithin/blob/v1.0.9/App/PxcConnection.swift) 与 [MotorcycleProfile.swift](https://github.com/xmz28/CarWithin/blob/v1.0.9/App/MotorcycleProfile.swift)。核对了 [OpenCfMoto](https://github.com/zanderp/open-cfmoto) 与 [MOTO-HUB](https://github.com/vincenzobpt/MOTO-HUB/tree/16b14b80065ef0a5d58af5c77cd4aa4965267df6) 的 Android 车型和协议资料。资料中的实测结果不代表本实现已实测。

- [ZXing Core](https://github.com/zxing/zxing/tree/zxing-3.5.3) 用于离线读取二维码图片，保留 [Apache-2.0 许可](app/src/main/assets/licenses/ZXing-LICENSE.txt)。二维码字段参考本仓库 [PR #92](https://github.com/xmz28/CarWithin/pull/92) 和 [PR #97](https://github.com/xmz28/CarWithin/pull/97)。
