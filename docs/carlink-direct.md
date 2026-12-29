# ICCOA CarLink 局域网直连

CarWithin 在 iPhone 内运行 CarLink 发送端，从本机 CarPlay 输出 H.264 画面并接收触控。第一次配对时，在 CarWithin 输入车机显示的六位配对码。声音走 iPhone 当前音频路由，可选车机蓝牙。

## 连接步骤

1. 打开车机的 ICCOA CarLink 互联页面。让 iPhone 加入车机热点，或让双方加入可以互访的 Wi-Fi。
2. 在 CarWithin 的「设置 → 当前输出」选择「CarLink（实验）」。车机自己提供热点时，可将车机 IP 留空，App 会使用当前 Wi-Fi 的 IPv4 网关，并在「连接地址」显示结果。共用路由器时请填写车机 IPv4。使用本机 CarPlay 模式启动。
3. 如出现配对提示，在 iPhone 输入车机显示的六位数字。车机若请求替换已有配对，核对车机后再确认。
4. 等待连接状态显示投屏会话已建立，并在车机上验证画面和触控。查看车机连接失败时，先核对 Wi-Fi 和车机 IP，再停止并重新启动 CarPlay。

车机需要在现有 Wi-Fi 链路上开放 CarLink 会话。若连接报错误 61，请检查 iPhone 访问的车机地址是否开放配对端口 TCP 57209。MiAuto v0.1.3 的侧载版依赖 Wi-Fi Direct 建链。它可以显示 PIN 并广播，同时拒绝普通 Wi-Fi 接口上的配对连接。

## 原厂车机（实验）

在「CarLink（实验）」的输出设置中选择「蓝牙搜索并连接车机」。停车后打开车机的 CarLink 页面，选择扫描结果，按提示使用车机显示的配对码。拿到车机回复的网络参数后，加入该 Wi-Fi，再回到 App 确认继续。开发签名没有自动加入热点权限时可以从系统设置手动加入。

实验路径使用 1280×640 H.264 画面，声音走 iPhone 或车机蓝牙。连接、配对、出画、触控和断线回连需要分开验收。此路径参考了[启源 A07 适配工程](https://github.com/GongYuanQiang/CarWithin-A07-Adaptation)。

## 本地构建

安装 [Rust 工具链](https://rustup.rs/)，在仓库根目录执行：

```sh
rustup target add aarch64-apple-ios
bash Tools/build_carlink_direct.sh
# 需要构建原厂车机实验路径时执行
bash Tools/build_carlink_vehicle.sh
```

脚本下载固定版本的 OpenXPlay-Stream 源码并构建 iPhone arm64 静态库。之后用 Xcode 构建普通 iOS 目标，工程会自动读取本地生成的配置。没有生成静态库时，其他输出模式可以正常构建，直连入口会提示当前构建缺少组件。模拟器构建不包含该库。

Powered by OpenXPlay. [OpenXPlay-Stream 源码](https://github.com/OpenXPlay/OpenXPlay-Stream/tree/5bedbd0713d6262c6f58cdbb75e31c2aaca2b598)
