![CarWithin · iOS / Android](docs/images/carwithin-banner.webp)

[English](README.en.md) · **简体中文** · [官网](https://www.carwithin.top/) · [下载](#下载与安装) · [查车型](#兼容车型与仪表速查) · [快速开始](#快速开始) · [反馈问题](https://github.com/xmz28/CarWithin/issues)

[![Platform: iOS 16.0+](https://img.shields.io/badge/iOS-16.0%2B-blue)](#下载与安装) [![Android 8.0+](https://img.shields.io/badge/Android-8.0%2B-3d9966)](#下载与安装) [![Status: released](https://img.shields.io/badge/status-released-brightgreen)](#快速开始) [![iOS 1.4.0](https://img.shields.io/badge/iOS-v1.4.0-3366cc)](https://github.com/xmz28/CarWithin/releases/tag/v1.4.0) [![Android 1.4.0](https://img.shields.io/badge/Android-v1.4.0-278461)](https://github.com/xmz28/CarWithin/releases/tag/android-v1.4.0) [![AGPL-3.0](https://img.shields.io/badge/license-AGPL--3.0-7357ac)](LICENSE)

**CarWithin 让你在手机上使用车载导航和音乐，也能把画面投到兼容的仪表。** iPhone 可直接运行 CarPlay，还能投到浏览器和无线 CarLife 车机。Android 可接收本机 CarLife 画面，支持触控回传和 Wi-Fi Direct 仪表投屏。

## 下载与安装

> **使用本机 CarPlay 的 iPhone 用户请暂缓升级到 iOS 27.4。** 已升级的用户请等待后续适配。浏览器和支持的 Wi-Fi 仪表会自动切换到兼容模式，默认显示 GPS 数字仪表。

| 平台 | 安装包 | 版本说明 | 源码 |
| --- | --- | --- | --- |
| iOS / iPadOS 16+ | [IPA](https://github.com/xmz28/CarWithin/releases/download/v1.4.0/CarWithin-1.4.0-unsigned.ipa) | [1.4.0 (32)](https://github.com/xmz28/CarWithin/releases/tag/v1.4.0) | [tar.gz](https://github.com/xmz28/CarWithin/releases/download/v1.4.0/CarWithin-1.4.0-source.tar.gz) |
| Android 8+ | [APK](https://github.com/xmz28/CarWithin/releases/download/android-v1.4.0/CarWithin-Android-1.4.0.apk) | [1.4.0 (15)](https://github.com/xmz28/CarWithin/releases/tag/android-v1.4.0) | [ZIP](https://github.com/xmz28/CarWithin/releases/download/android-v1.4.0/CarWithin-Android-1.4.0-source.zip) |

**iOS** 需自行签名，覆盖安装请沿用原 Bundle ID 和兼容签名。**Android** 需兼容的车联组件，如小米 CarWith 或百度 CarLife+。

[官网下载](https://www.carwithin.top/#download) · [夸克下载](https://pan.quark.cn/s/4672153beb39) · [全部版本](https://github.com/xmz28/CarWithin/releases)

<details>
<summary>安装、覆盖升级与版本变化</summary>

### iPhone / iPad

- 在发布页 Assets 下载 `CarWithin-1.4.0-unsigned.ipa`，用你的侧载工具签名并安装。**覆盖更新时请沿用原来的 Bundle ID 和兼容的签名配置**，以保留 Wi-Fi 预设与车辆记录。
- 最低要求 iOS/iPadOS 16.0（arm64）；iOS 16.x 上的本机 CarPlay、声音和后台行为尚未全面实测。CarWithin 使用 iOS 私有接口，系统升级后可能需要重新验证兼容性。

### Android

- 最低支持 Android 8.0；同机 CarLife 需要手机具备兼容的车联组件。已安装公开版可在「设置 → 关于 → 检查更新」升级。

**Android 1.4.0** 新增三阳哈士奇 150（26 款）、力刻戈壁 250 和小牛 NX 风速 Pro 三款实验预设。全屏时从右边缘向左滑可打开菜单。遇到投屏或声音问题可复制诊断摘要。GitHub 访问慢时可通过夸克查看新版。[安卓使用说明](android/README.md)

[![Release](https://img.shields.io/github/v/release/xmz28/CarWithin?label=release)](https://github.com/xmz28/CarWithin/releases/latest)

**iOS 1.4.0（32）**

- 打开 App 时已有可用 Wi-Fi 地址，浏览器投屏可直接启动。检测到切网或重新获取 IP 时仍会等待地址稳定。
- 浏览器现在可以打开 http://c.local/。短地址默认开启，可自定义名称。旧默认端口 9888 会迁移到 80，自定义端口保留。
- 在「设置 → 投屏模式」选择兼容模式，显示 GPS 数字仪表或动态测试画面。混合模式（实验）可将 CarPlay 主屏或副屏地图与 GPS 仪表分屏显示。
- 改善通话和音频中断期间的投屏恢复。在「反馈与建议」一键导出日志或创建邮件草稿，日志包含应用版本、机型和系统版本。
- 调整首驱 4.3 寸显示区域，新增春风 800NK 标准版 5 寸、三阳哈士奇 150 和巡弋 250 等车型预设。
- [查看版本更新记录](CHANGELOG.md)

</details>

## Wi-Fi 连回来了，导航画面还在更新吗？

切换到其他 App 后，部分仪表画面会卡住。这个问题已在 1.3.0 修复。另一个常见情况是仪表已经回应，画面却停在断线前的路口。**iOS 1.3.0** 会检查本机 CarPlay 有没有送来新画面。建议开启 App 的后台保持，回到仪表 Wi-Fi 覆盖范围后，先让手机自动连回原网络。

我们用 iPhone 真机投屏，让 Mac 模拟仪表。测试中让 App 退到后台，再中断连接、冻结旧视频源。Mac 同时解码手机原始视频和仪表画面，检查切页时两边是否一起变化。

| 开发版测试 | 观察到的结果 |
| --- | --- |
| 69 个内置预设 | 画面都恢复了更新。首轮 138 次切页中，135 次确认跟随，3 次缺少对照帧。 |
| 6 个预设，各投屏 12 分 15 秒 | 分别模拟中断 8、35、60 秒，18 次都在后台恢复画面。 |
| 在 iPhone 设置中实际关闭再打开 Wi-Fi | 春风 500SR、九号 7 寸和极核 AE2 Pro 各复测一次，都无需手动打开 App。 |

接收端为 Mac，实车表现还取决于仪表固件、蓝牙唤醒和网络环境。[查看测试方法与逐项结果](docs/ios-1.3.0-recovery.md) · [官网查看回连时间](https://www.carwithin.top/#recovery)

![CarWithin 连接示意图：iPhone 本机显示，也可输出到浏览器、无线 CarLife、兼容仪表或实验性 AirPlay。](docs/images/carwithin-connections-zh.png)

## 兼容车型与仪表速查

**[按品牌和型号查仪表](https://www.carwithin.top/#compatibility)** · [iOS 车型连接步骤](docs/dashboards/README.md) · [Android 兼容说明](android/README.md)

收录九号、台铃、雅迪、极核、凯越、本田、春风等品牌的部分车型。请同时核对手机平台、仪表尺寸和固件版本。**实验档还需实车验证或稳定性复测**，同品牌不同车型的结果可能不同。

<details>
<summary>完整车型表、实测状态与第三方预设</summary>

各车型的完整分步连接顺序、端口说明与限制请见 **[各车型仪表连接步骤与实测说明](docs/dashboards/README.md)**。你也可以在「设置 → 车型预设」导入第三方 `.cwprofile` 预设包（详见 [车型预设包规范](docs/vehicle-presets.md) 与 [`Examples/VehiclePresets`](Examples/VehiclePresets)）。

> 标有「实验档」表示尚缺少该档位的实车出画记录，或持续稳定性仍待实车复测。下表与[官网车型查询](https://www.carwithin.top/#compatibility)均由 [`docs/data/vehicles.json`](docs/data/vehicles.json) 同源生成。

<!-- BEGIN VEHICLE_TABLE -->
| 品牌 / 车型与尺寸 | 状态 | 连接方式与默认 IP | 官方 App 配合 | 最低版本 | 说明与文档 |
| --- | --- | --- | --- | --- | --- |
| **九号** · 4.3 寸、5 寸仪表 | 实车验证 | 仪表 Wi-Fi（UDP）+ 可选蓝牙唤醒（IP：5寸 192.168.1.1 / 4.3寸 192.168.169.1） | 蓝牙配对后免官方 App；否则先开 CarWithin 再开九号出行 | `v1.0.9+` | 已验证锁屏更新与离车后自动恢复投屏；4.3／5／7 寸分别保存配对记录，支持合成 BMS 电池卡片。 [连接步骤](docs/dashboards/README.md#九号-43-寸5-寸与-7-寸仪表) |
| **九号** · 7 寸仪表 | 实车出画 | 仪表 Wi-Fi（KCP/UDP 5012）（IP：192.168.1.1） | 先开 CarWithin，再开九号出行投屏并留后台 | `v1.0.5+` | 单台七寸仪表已确认出画，1.0.11 改善回连，支持合成 BMS 电池卡片；长时间运行仍待实测。 [连接步骤](docs/dashboards/README.md#九号-43-寸5-寸与-7-寸仪表) |
| **台铃** · 4.3 寸（TL-DASH-V2） | 实车验证 | 仪表 Wi-Fi（PXC JPEG）（IP：192.168.1.1） | 无需（需退出其他投屏 App） | `v1.0.5+` | 480×272 最高 20 FPS，已确认实车出画、锁屏恢复与仪表自动启动。 [连接步骤](docs/dashboards/README.md#台铃-43-寸与-7-寸仪表) |
| **台铃** · 7 寸仪表 | 实验档 | 仪表 Wi-Fi（PXC）（IP：自动查找 / 192.168.1.1） | 无需（需退出其他投屏 App） | `v1.0.11+` | 1.0.11 新增独立台铃 7 寸实验档，待实车验证。 [连接步骤](docs/dashboards/README.md#台铃-43-寸与-7-寸仪表) |
| **雅迪** · 5/6/7 寸智能仪表 | 实验档 | 仪表热点 Wi-Fi（`YD…ICM`，TCP 8888 控制 + UDP 8889 JPEG）（IP：默认 192.168.7.1，留空自动同网段 .1） | 无需（先手动加入仪表热点并保存 Wi-Fi 预设） | `v1.1.4+` | 新增雅迪 CarPlay 实验档、Wi-Fi 热点密码推算、高德电动车路线屏幕镜像直投与 BLE 整车遥测（电量/车速/CSV）。[适配说明](docs/yadea-adaptation.md) |
| **极核** · AE4 MAX2+ 6.2 寸 | 实车验证 | 仪表 Wi-Fi（独立原版 PXC H.264）（IP：自动查找（可改手动）） | 无需（不出画时可用极核 App 辅助唤醒后划掉） | `v1.0.4+` | 1024×480 最高 25 FPS，已确认实车出画、锁屏继续更新及 BMS 电池卡片合成。 [连接步骤](docs/dashboards/README.md#极核全系仪表) |
| **极核** · AE6 Pro、AE4i Pro+、AE5i / AE5i Pro（6.2 寸） | 已有适配 | 仪表 Wi-Fi（PXC H.264 2048×968 协商）（IP：自动查找（可改手动）） | 无需（退出极核官方投屏） | `v1.0.10+` | AE6 Pro 支持车把按键透传；1.0.8 修复 AE4i Pro+ 早期断连，1.0.11 修正 AE5i Pro 初始画布。 [按键与协议](docs/zeeho-ae6-handlebar-keys.md) |
| **极核** · AE2 Pro 5 寸、SE+ 5/5.5 寸 | 实车出画 | 仪表 Wi-Fi（PXC H.264）（IP：自动查找 / 192.168.0.1） | 无需（退出极核官方投屏） | `v1.0.5+` | 已有贡献者单台实车出画反馈；SE+ 支持 1600×770 或 800×480 画布及可选直传实验开关。 [实现范围](docs/zeeho-seplus-experimental.md) |
| **极核** · AE3 / AE3i 5 寸 | 实验档 | 仪表 Wi-Fi（PXC H.264）（IP：自动查找） | 无需（退出极核官方投屏） | `v1.0.11+` | 1.0.11 新增五寸实验档位，持续运行与锁屏恢复待更多实车测试。 [连接步骤](docs/dashboards/README.md#极核全系仪表) |
| **凯越** · 800X 硬汉、625X | 实车出画 | 仪表 Wi-Fi（800X 硬汉 H.264 / 625X Yunmo JPEG）（IP：800X硬汉 192.168.13.1 / 625X 192.168.4.1） | 无需（800X 硬汉启动后按仪表 ESC 键进投屏页） | `v1.0.9+` | 800X 硬汉（592×800 竖屏）与 625X（640×480 免扫码）均已有实车出画记录。 [实测记录](docs/凯越仪表实验测试.md) |
| **凯越** · 450RR 曼岛Ⅱ（原厂 TFT H.264 档） | 实车出画 | 仪表 Wi-Fi（TCP 11111 / 11113）（IP：192.168.13.1） | 无需（需先彻底退出凯越官方 App） | `v1.0.10+` | 640×352 H.264 档已有车主实车出画验证，1.0.10 改善断线自动恢复。 [测试指南](docs/凯越450RR曼岛II-测试与交付.md) |
| **凯越** · 450 Rally、450R 曼岛一代、800X 旅行版（23/24 款）、450RR 高性能版、650 | 实验档 | ThinkerRide（蓝牙配对 + Wi-Fi）/ EasyConn / Erya（IP：同网段 .1（按档位自动推断）） | 无需（需退出原厂 App；450 Rally/450R 需长按仪表向上键） | `v1.0.8+` | 按不同仪表方案分别保留独立实验档位，待对应年款实车验证。 [适配记录](docs/凯越450RR曼岛一代-适配与试错记录.md) |
| **本田** · NS150LA、NS150GX（25 款）、NS125LA ABS 5 寸 TFT | 实车出画 | 仪表热点 Wi-Fi（EasyConn / PXC H.264）（IP：NS125LA 192.168.13.1 / 其余同网段 .1（如 192.168.49.1）） | 无需（必须先强退「新大洲本田」App 释放端口） | `v1.0.8+` | 三款均已有贡献者实车出画记录；NS125LA 仅限 ABS 版 5 寸 TFT（CBS 普通液晶屏不支持）。 [适配记录](docs/ns125la-adaptation.md) |
| **五羊本田** · NWG150 | 实验档 | 仪表热点 Wi-Fi（NWG150- 开头，PXC H.264）（IP：同网段 .1） | 无需（需结束五羊本田 App 投屏） | `v1.0.10+` | 1024×600 源画布。1.1.2 修复通道确认缺失引起的循环重连。 [连接步骤](docs/dashboards/README.md#本田与赛科龙等踏板车型) |
| **五羊本田** · NWT150 Pro（2025 款）7 寸 | 实验档 | 仪表 Wi-Fi（EasyConn／PXC H.264）（IP：自动查找） | 无需（需结束五羊本田 App 投屏） | `v1.1.2+` | 1024×608 源画布。支持控制确认、时间应答和重连后请求关键帧。 [连接步骤](docs/dashboards/README.md#本田与赛科龙等踏板车型) |
| **赛科龙** · RT150E（宗申 RT1E 5 寸竖屏 TFT） | 实车出画 | 仪表热点 Wi-Fi（ZS_xxxx，PXC 480×720 竖屏）（IP：同网段 .1 / mDNS 自动发现） | 无需（需强退赛科龙 App，仪表停在二维码页约 10 秒） | `v1.0.8+` | 1.0.8 新增 480×720@24 竖屏档位，贡献者已确认出画。 [连接步骤](docs/dashboards/README.md#本田与赛科龙等踏板车型) |
| **张雪** · 820R（已有适配）、500RR 25/26 款（实验） | 已有适配 | 仪表热点 Wi-Fi（820R EYLink TCP 11111/11113）（IP：820R 192.168.43.1 / 500RR 192.168.13.1 或 21.1） | 无需（加入 iteAP 热点后直接启动） | `v1.0.10+` | 1.0.10 新增 820R 档位（贡献者实车适配）；500RR 25/26 款仍为实验预设。 [协议说明](docs/ZXMOTO-EYLINK-PROTOCOL.md) |
| **春风** · 5 寸、6.2 寸仪表 | 已有适配 | 仪表 Wi-Fi（独立 PXC TCP 10920–10922 + 10930 探测）（IP：同网段 .1（失败请填真实 IP）） | 无需（退出春风官方投屏） | `v1.0.5+` | 支持按仪表尺寸协商、断线重试与超时后自动启动；不同车型固件仍需逐台核验。 [连接步骤](docs/dashboards/README.md#春风-5-寸62-寸与-800mt-x) |
| **春风** · 450MT、450NK、675NK、800NK Advanced | 实验档 | MotoPlay 仪表热点 | 退出原厂投屏 | `v1.1.3+` | 在 iPhone 上操作，800NK Advanced 默认预留顶部空间。 |
| **五羊本田** · NWF150 智能扶手版 | 实验档 | 仪表 Wi-Fi | 退出原厂投屏 | `v1.1.3+` | 600×726 竖屏画布。 |
| **高金** · STORR500 铁甲蛹 | 实验档 | 仪表 Wi-Fi | 打开仪表投屏页 | `v1.1.3+` | 480×624 竖屏输出。 |
| **无极** · DS625X（2026 款） | 实验档 | 仪表 Wi-Fi | 退出咕咕行投屏 | `v1.1.3+` | 支持对时，输出尺寸由仪表协商。 |
| **春风** · 800MT-X（竖屏）、700MT-ADV、800MT、675SRR、500SR | 实验档 | 仪表 Wi-Fi（EasyConn / PXC H.264）（IP：800MT-X 192.168.49.1 / 其余 mDNS 或 .1） | 无需（彻底退出春风 App；800MT-X 支持在设置页扫仪表二维码导 Wi-Fi） | `v1.1.0+` | 800MT-X 在 1.1.2 调整为 672×1104 源画布，并按仪表协商尺寸输出。675SRR 部分固件受 Wi-Fi Direct 限制。 [800MT-X 说明](docs/cfmoto-800mtx-adaptation.md) |
| **钱江** · 26 款赛 600RS 竞技版（已出画），SRT550、赛 450 / 骁 650（实验） | 实车出画 | 仪表 Wi-Fi（EasyConn / PXC H.264）（IP：mDNS 自动发现 / 同网段 .1） | 无需（退出钱江原厂互联 App） | `v1.0.8+` | 26 款赛 600RS 竞技版为非实验档位；SRT550 与赛 450 / 骁 650 仍标实验档待实车验证。 [连接步骤](docs/dashboards/README.md#其他跨骑与拉力车型实验档) |
| **豪爵** · UFR150 VVL | 实验档 | 仪表 Wi-Fi（PXC H.264 800×384）（IP：mDNS 自动发现 / 同网段 .1） | 无需（退出原厂互联 App） | `v1.0.10+` | 1.0.10 通过手机兼容性检查（原作者曾实车投出 800×384），持续导航与恢复待长测。 [适配记录](docs/ufr150vvl-adaptation.md) |
| **无极** · 250RR、DS800X、SR150C | 实验档 | 仪表 Wi-Fi（EasyConn / PXC H.264）（IP：自动查找 / 同网段 .1） | 无需（250RR 在仪表互联页选苹果模式） | `v1.1.0+` | 250RR 已有实车出画反馈，1.1.2 调整拉帧积压及重复送帧。 [连接步骤](docs/dashboards/README.md#其他跨骑与拉力车型实验档) |
| **贝纳利** · 552X（24 / 24测试2 / 25 / 26 款）、TRK 502/702/702X | 实验档 | 仪表 Wi-Fi（EasyConn / Legacy PXC H.264）（IP：552X 192.168.0.1 / TRK 同网段 .1） | 无需（退出原厂互联 App） | `v1.0.11+` | 1.0.11 修正 552X 24 款通用档初始画布，另提供 EasyConn legacy 档位供对照测试。 [552X 说明](docs/benelli-552x.md) |
| **升仕 / 莫里尼** · 升仕 150D、368E、368G、703RR；莫里尼 X-Cape 1200 | 实验档 | 仪表 Wi-Fi（升仕 EasyConn H.264 / 莫里尼 Yunmo JPEG）（IP：150D 192.168.13.1 / 莫里尼 192.168.4.1 / 其余 .1） | 无需（结束原厂投屏 App） | `v1.0.11+` | 1.0.11 新增升仕 150D 实验档；各车型及车把控制仍待实车验证。 [连接步骤](docs/dashboards/README.md#其他跨骑与拉力车型实验档) |
| **首驱** · 4.3 寸、5 寸（H.264 / JPEG）、6.2 寸 | 实验档 | 仪表热点 Wi-Fi（DIRECT-WJMT_ / SQ_，TCP 10710/10920）（IP：同网段 .1（失败填写真实 IP）） | 无需 | `v1.0.9+` | 480×208 曾有单台出画反馈；5 寸提供 H.264 与 JPEG 双实验档，1.0.11 改善断线处理，持续稳定性待复测。 [协议与说明](docs/首驱仪表适配-20261127.md) |
| **外部预设** · 第三方 .cwprofile 车型预设包 | 可扩展 | 复用内置引擎或声明式 TCP/UDP 协议模板（IP：由预设包声明） | 依具体车型预设而定 | `v1.1.1+` | 在「设置 → 车型预设」从文件、GitHub 链接或二维码导入，无需重编译 App，已在九号 5 寸实车验证声明式出画。 [预设包规范](docs/vehicle-presets.md) |
<!-- END VEHICLE_TABLE -->

</details>

## 快速开始

**iPhone**

1. 加入 Wi-Fi，无需互联网。投到仪表时通常连接仪表热点。
2. 在「Wi-Fi 与网络」保存网络，点「启动 CarPlay」。
3. 手机出画后即可触控。要投到其他屏幕，在「设置 → 当前输出」选择目标，按对应说明连接。

**Android** · [安装与兼容说明](android/README.md)

1. 打开手机 Wi-Fi，让仪表进入投屏或互联模式。
2. 在「当前输出」选择仪表类型，扫描并连接自己的仪表。
3. 点「启动本机 CarLife」，按车联组件提示操作，再回到 CarWithin 查看画面。

<details>
<summary>iPhone 输出选择、全屏、画中画和锁屏</summary>

| 我想…… | 「设置 → 当前输出」选 | 成功标志 | 对应说明 |
| --- | --- | --- | --- |
| 只在 iPhone 上用 | 无需切换 | 主界面显示「正在显示 CarPlay」 | [快速开始](#快速开始) |
| 投到平板、电脑、车机浏览器 | 浏览器 | 网页出画并可触控 | [浏览器的 HTTP、HTTPS 与声音](#浏览器的-httphttps-与声音) |
| 投到无线 CarLife 车机 | CarLife | 车机出画并可触控 | [其他输出方式](#其他输出方式) |
| 投到电动车 / 摩托车仪表 | 对应车型档位 | 仪表出画，连接卡片显示正在投屏 | [兼容车型与仪表速查](#兼容车型与仪表速查) |

1. **在 iPhone 上用 CarPlay**：打开 CarWithin，在「Wi-Fi 与网络」保存当前 Wi-Fi 名称与密码（开放网络可勾选无密码；多网络可在「Wi-Fi 预设」一键切换），点「启动 CarPlay」。出画后可直接触控或切换全屏。
2. **用另一台设备浏览器接收**：在「设置 → 当前输出」选「浏览器」，在「输出设置」打开「局域网接收页」。两台设备接入同一 Wi-Fi，启动 CarPlay 后在接收端浏览器访问 App 显示的 HTTP 地址（本机 Safari 也可点「在本机浏览器打开」）。
3. **后台与锁屏继续运行**：在 iPhone 系统「设置 → 通用 → CarPlay → CarWithin」开启「锁定时允许 CarPlay」。设置首页「后台与画中画」默认在离开 App 时自动开启画中画；也支持通过系统「快捷指令」启停投屏。

</details>

## 实际画面

**iPhone · CarPlay 导航分屏**

<img src="docs/images/carplay-navigation.jpg" width="540" alt="左侧为地图导航，右侧为行程和媒体控制">

<details>
<summary>Android 实车照片 · 小米 15 与凯越 625X</summary>

以下为调整过帧率的 Android 1.1.0 测试版，照片已遮挡隐私信息。[查看测试环境与限制](docs/625X-test-report-2026-12.md)

<img src="docs/625X-test-images/phone-carlife-848x480-masked.jpg" height="270" alt="手机预览"> <img src="docs/625X-test-images/instrument-carlife-masked.jpg" height="270" alt="仪表实拍">

</details>

## 浏览器的 HTTP、HTTPS 与声音

iPhone 和接收设备连同一 Wi-Fi。在「当前输出」选择浏览器，打开「局域网接收页」并启动 CarPlay。在接收端输入 App 显示的完整 HTTP 地址，即可查看画面并触控。

> **停止共享**：局域网接收页目前没有登录校验，能访问该地址的设备均可观看与触控；请仅在可信网络使用，用完及时停止 CarPlay。

<details>
<summary>端口、HTTPS 证书、声音与分辨率</summary>

| 方式 | 适用场景 | 默认端口 |
| --- | --- | --- |
| HTTP | 首次连接、排查网络，或浏览器使用 MSE 兼容播放 | `80` |
| HTTPS | 浏览器支持 WebCodecs，希望获得更低画面延迟 | `9889` |

- 浏览器投屏默认开启局域网短地址。连接同一 Wi-Fi 后打开 `http://c.local/`。可自定义名称，例如 `ride.local`。升级时旧默认端口 9888 会一次性切换至 80 并开启短地址，自定义端口保留，HTTP 端口非 80 时需附上端口，例如 `http://c.local:9888/`。车机不支持 mDNS 时请使用页面显示的 IP 地址。

- **配置低延迟 HTTPS**：先在**接收设备**打开 HTTP 接收页，点击「配置 HTTPS」，核对 iPhone 日志中的证书指纹后按页面引导安装并信任本地根证书（iOS 描述文件需在「证书信任设置」开启完全信任，Android 安装为 CA 证书）。需要使用 `sslip.io` 或 `DuckDNS` + 外部 P12 证书时，详见 [HTTPS 地址与证书配置](HTTPS-SETUP.md)。
- **声音输出**：「由 iPhone 输出」（默认）走手机扬声器或已连接的车机／耳机蓝牙；「随画面传输（Wi-Fi）」在设置切换并重启 CarPlay 后由浏览器播放伴音（若被浏览器拦截自动播放，点网页「开启声音」；通话和 Siri 仍留在 iPhone）。
- **画面与车辆按钮**：默认「跟随车机」按首个连接浏览器窗口自动匹配分辨率；若车机拉伸、黑屏或卡顿，可在「设置 → 画面」改用固定分辨率、30 FPS 和 H.264，也可按输出单独调整「CarPlay 显示区域」边距。在「设置 → 车辆名称与按钮」可自定义主屏车辆图标（全屏时点该图标可退出）。

</details>

## 其他输出方式

- **无线 CarLife**：车机与 iPhone 连同一 Wi-Fi → CarWithin 选 `CarLife`（IP 留空自动发现） → 打开车机 CarLife → 启动本机 CarPlay。支持画面（最高 H.264 1080p@30）与触控，声音走蓝牙。
- **两轮仪表** 请先核对[分车型启动顺序](docs/dashboards/README.md)；雅迪 5/6/7 寸仪表（实验）见 [雅迪适配说明](docs/yadea-adaptation.md)。

<details>
<summary>实验性 CarLink、AirPlay 与可选 BMS 电池卡片</summary>

- **CarLink（实验）**：适用于在当前 Wi-Fi 开放 ICCOA CarLink 会话的车机，按提示输入车机六位配对码；详见 [CarLink 直连与构建说明](docs/carlink-direct.md)。
- **AirPlay（实验）**：选择 `AirPlay` 启动并等待画面就绪后，在主界面连接卡片点 AirPlay 图标选择同网接收端（画面有缓冲，操作和声音留在 iPhone；启动重连可能失败，停止后接收端可能保留末帧）。
- **多品牌 BMS 电池卡片（可选）**：在「设置 → 电池与 BMS」开启并明确选择蓝牙保护板／电量计（默认关闭，严格只读，5 秒无新数据自动隐藏旧值）。卡片显示在本机预览中，也可合成到九号 4.3／5／7 寸与已支持的极核仪表视频流，或显示于实时活动。详见 [ANT BMS 显示说明](docs/ant-bms-display.md) 与 [多品牌 BMS 说明](docs/multibrand-bms.md)。

</details>

## 常见问题与检查更新

[按现象排障](https://www.carwithin.top/#troubleshoot) · [提交问题](https://github.com/xmz28/CarWithin/issues)

<details>
<summary>一直停在「正在连接 CarPlay」</summary>

等待约 5 秒后会出现提示；检查所连 Wi-Fi 与保存的名称密码是否一致，可开关一次 iPhone Wi-Fi 后重试。若提示本地网络权限，到系统「设置 → 隐私与安全性 → 本地网络」开启 CarWithin。

</details>

<details>
<summary>网页打不开或连接后黑屏</summary>

确认 CarPlay 已启动且「局域网接收页」已开启，两台设备同网互访，先试 HTTP 地址；黑屏或卡顿时在「设置 → 画面」改用 H.264、固定较低分辨率和 30 FPS，或更换浏览器（出现硬解码器资源不足时重启浏览器）。

</details>

<details>
<summary>网页有画面没声音</summary>

确认已在「设置 → 声音」选「随画面传输（Wi-Fi）」并重启了 CarPlay，点网页上的「开启声音」并检查接收端音量。

</details>

<details>
<summary>仪表不出画面</summary>

确认 iPhone 已连仪表热点、选对车型档位、仪表处于互联页且未被原厂或其他投屏 App 抢占端口；按 [分车型连接步骤](docs/dashboards/README.md) 的启动顺序重试，自动查找失败时在「输出设置」填写仪表真实 IP。

</details>

<details>
<summary>提示 绑定 …:5012 失败：Address already in use (errno 48)</summary>

手机本地端口被占用。停止 CarWithin，彻底退出九号出行投屏导航及其他投屏 App，再按「先启动 CarWithin、后开官方 App」重试。

</details>

<details>
<summary>检查更新与反馈问题</summary>

「设置 → 关于 → 检查更新」支持查看更新、下载校验 IPA 并通过系统分享交给签名工具覆盖安装（App 前台空闲每 24 小时自动检查，CarPlay 运行期间自动延后）。

**iOS 问题反馈**：复现问题后打开「设置 → 反馈与建议」，点「一键导出日志」保存或分享文件，也可以点「发送日志给作者」，补充车型、问题发生时间和操作步骤后确认发送。未配置系统邮件时，可复制邮箱并选择其他邮件应用。也可填写[问卷星问卷](https://v.wjx.cn/vm/e5IX6eZ.aspx)或提交 [GitHub Issues](https://github.com/xmz28/CarWithin/issues)。

平时无需开启调试模式。长时间排查可先在「诊断与实验 → 日志管理」开启调试模式，再复现问题。导出文件含应用版本、构建号、设备型号、系统版本和连接记录，公开反馈前请检查并遮挡隐私信息。

</details>

## 工作原理、贡献者与许可

[源码编译](SOURCE-BUILD.md) · [车型预设](docs/vehicle-presets.md) · [更新协议](UPDATE-PROTOCOL.md)

<details>
<summary>iPhone 工作原理</summary>

iPhone 通过虚拟配件与本机接收端建立 CarPlay 会话，CarWithin 接收 iOS 生成的音视频并将触控与按键回传系统；网页输出通过 WebSocket 推送 fMP4（MSE）或裸帧（WebCodecs）。源码编译与调试详见 [SOURCE-BUILD.md](SOURCE-BUILD.md)。

</details>

CarWithin 基于 `tds-car-kit`，完整组合程序按 **AGPL-3.0-only** 分发；原有 GPL-3.0-or-later 代码及第三方组件保留各自许可，详见 [LICENSE](LICENSE) 与 [THIRD_PARTY_NOTICES.txt](THIRD_PARTY_NOTICES.txt)。CarLife 实现移植自 [OpenXPlay-Stream](https://github.com/OpenXPlay/OpenXPlay-Stream)（AGPL-3.0-only），协议实现参考了 [PlayPort](https://github.com/youcci/playport)、[DiPlay](https://github.com/shihabal3amri/DiPlay) 与 [xcertplay](https://github.com/shilapi/xcertplay)，并使用 MIT 许可的 [BigInt](https://github.com/attaswift/BigInt)。CarWithin 与 Apple 无官方关联。

「关于 → 赞赏与支持」可查看赞赏与开发测试贡献名单（赞赏完全自愿，不影响功能、更新或适配安排）：

<details>
<summary>展开查看开发与测试贡献者鸣谢</summary>

开发与测试贡献：[yiquchangge1](https://github.com/yiquchangge1)（SE+）、[武汉 / yuliang-shuji](https://github.com/yuliang-shuji)（AE2 Pro）、[Boos4721](https://github.com/Boos4721)（多品牌 BMS、卡片布局、电岭和小哈）、[扫毒单位 / SDDW007](https://github.com/SDDW007)（春风）、[ranchen-love](https://github.com/ranchen-love)（春风 5 寸）、[飞扬大大 / F31C-73BD](https://github.com/F31C-73BD)（极核 AE4i Pro+）。

[ZaNgVVB](https://github.com/ZaNgVVB)（九号 4.3 寸蓝牙配对与自动唤醒适配）、[Margele](https://github.com/Margele)（九号本机车辆配对与自动导航的原始实现）、[chang797](https://github.com/chang797)（九号 4.3 寸心跳、失联停发、低延迟发帧、首帧重试、ANT 通道与实时帧兼容、重连及车辆蓝牙快捷指令）、[idkdnsnsjs](https://github.com/idkdnsnsjs)（自定义 CarPlay 显示区域）、[windinvade](https://github.com/windinvade)（张雪 500RR 25／26 款实验预设）、[ajian862813451](https://github.com/ajian862813451)（ANT BMS 容量显示与极核实车测试）、[yin8086](https://github.com/yin8086)（本田 NS150LA 适配与实车测试）、[gan-jibamao](https://github.com/gan-jibamao)（本田 NS125LA iOS 适配与实车测试）、[zs1211](https://github.com/zs1211)（本田 NS125LA 协议资料）、[DavidPisces](https://github.com/DavidPisces)（画中画关闭后重开与恢复修复）、圖圖🚗📱（首驱仪表适配与实车测试）。

[lnuygah](https://github.com/lnuygah)（本田 NS150GX（25 款）适配与实车测试）、[CoolTian20](https://github.com/CoolTian20)（赛科龙 RT150E 竖屏档位）、[shado1111w](https://github.com/shado1111w)（极核 AE5i Pro 6.2 寸档位）、[xxjtong](https://github.com/xxjtong)（凯越 800X 硬汉仪表适配源码与实车测试）、[qwer2y](https://github.com/qwer2y)（凯越 450RR 曼岛Ⅱ H.264 适配、断线恢复与实车测试）、[jm9h5z47tm-dev](https://github.com/jm9h5z47tm-dev)（极核 AE4i Pro+ 握手修复与 AE6 Pro 车把按键实测）。

Leon（提供 10 个实验仪表档位的适配源码）、[XiAn-JackMa](https://github.com/XiAn-JackMa)（车把音量键映射、自动拨回与春风 150SCF 实测）、[JerryFake](https://github.com/JerryFake)（张雪 820R 仪表适配与实车测试）、[nfx3636245877-dotcom](https://github.com/nfx3636245877-dotcom)（BMS 后台卡片渲染、ANT 回前台重连与实车反馈）。

[kanen321](https://github.com/kanen321)（春风 800MT-X 仪表适配、双通道保活与竖屏画幅）、[silas-zones](https://github.com/silas-zones)（无极 250RR 仪表适配及实车测试图案验证）、[FANpingan](https://github.com/FANpingan)（Android 荣耀 CarLife 转换盒连接修复）。

感谢阿荣提供三阳（SYM）仪表协议和测试资料，帮助适配 26 款哈士奇 150 标准版与巡弋 250。感谢 8乘9等于六十几 提供凯越 800X 穿越版 Android 测试包和高德单应用投屏参考资料。

[Yont502](https://github.com/Yont502)（极核 AE3／AE3i 五寸档位与协议验证）、[zhanxin-xu](https://github.com/zhanxin-xu)（Android 凯越 450RR 曼岛一代、亿连蓝牙和高德完整地图适配）、[lzmdps](https://github.com/lzmdps)（Android OPPO Car+ 的高德完整地图适配）、[zzw757026112-oss](https://github.com/zzw757026112-oss)（CarWithinPro 的 iOS 16 启动时序修复参考）。

</details>

## 作者与支持

### ☕ 请我喝杯咖啡

CarWithin 最初是我出于兴趣做的小工具。感谢大家分享自己的使用体验，帮我发现了不少设备兼容和投屏问题。如果它对你有帮助，欢迎请我喝杯咖啡，支持后续的开发、测试和维护。

| 支付宝收款码 | 微信赞赏码 | 抖音关注码 |
| :---: | :---: | :---: |
| <img src="docs/support/alipay.png" alt="支付宝收款码" width="200"> | <img src="docs/support/wechat.png" alt="微信赞赏码" width="200"> | <img src="docs/support/douyin.png" alt="抖音关注码" width="200"> |
| [打开支付宝链接](https://qr.alipay.com/fkx16608y1puemmltuocze0) | [查看微信赞赏码大图](docs/support/wechat.png) | [关注作者（抖音）](https://v.douyin.com/x64M2NbYj0A/) |

赞赏完全自愿，下载、使用和更新照常。点个 Star、分享项目或反馈问题，也都是支持。

Copyright © 2026 xmz28

---

## Star 趋势

感谢每一位点亮 ⭐ Star 的车友与开发者！

<a href="https://www.star-history.com/?repos=xmz28%2FCarWithin&amp;type=date&amp;legend=top-left">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/svg?repos=xmz28/CarWithin&amp;type=Date&amp;theme=dark&amp;legend=top-left">
    <source media="(prefers-color-scheme: light)" srcset="https://api.star-history.com/svg?repos=xmz28/CarWithin&amp;type=Date&amp;legend=top-left">
    <img alt="CarWithin Star History Chart" src="https://api.star-history.com/svg?repos=xmz28/CarWithin&amp;type=Date&amp;legend=top-left" width="100%">
  </picture>
</a>
