# 用 Mac 检查 iPhone 投屏

iPhone 继续运行真实的 CarPlay 接收端和车型输出。Mac 模拟仪表的握手、拉帧或推流、心跳和必要的应答，独立重组视频并解码。可以分开定位源帧中断、仪表没收到首帧、视频中断、解码错误和画面长时间相同。

## 运行条件

- 在已配对的 Mac 上安装 Xcode 和 Python 3.9–3.13，确保能通过 `xcrun devicectl list devices` 找到手机。第一次运行用 venv 安装二进制包 PyAV 和 Pillow，并用 clang 构建工程已有的 ikcp。
- iPhone 安装此分支本地签名的 Debug 包，用 `--bundle-id` 指定自己签名使用的 Bundle ID，需能正常发起投屏。诊断启动参数仅在 Debug 生效，普通启动沿用日常地址。每轮测试会重启 App、临时开启后台保活、关闭仪表自动启动，跳过保存诊断地址。结束后正常重启 App。
- 先在 CarWithin 内选择与当前网络匹配的 Wi-Fi 预设。若发起本机 CarPlay 后手机 Wi-Fi 地址消失，先核对预设，再单独验证后台恢复。
- 在可信局域网使用，允许本地网络访问，关闭客户端隔离。选择 iPhone 能回连的 Mac 私网 IPv4，网线和 Wi-Fi 同时接入时可能只有一个地址可用。测试会通过局域网传输投屏画面。接收端不保存图片和视频，状态报告使用每轮独立的随机标识。只在本机浏览器预览。
- Mac 按预设使用 UDP 24931、5012/5013，TCP 10930、11111/11113、11119 或 8200，另需允许仪表协议中从 Mac 到 iPhone 的反向连接。不要同时开两轮。

## 示例

从工程根目录执行，替换两个变量。首帧从第一份手机状态到 Mac 解出首张画面计时，包含设备发现时间。

```bash
HOST=192.168.1.100
DEVICE='替换为 devicectl 设备标识'
LAB=Tools/InstrumentLab/run.sh
"$LAB" --host "$HOST" --device "$DEVICE" --presets 10 18 31 38 65 --seconds 30 --issue-sizes --motion --background 6 --cut 10 --gap 4
"$LAB" --host "$HOST" --device "$DEVICE" --all --seconds 10 --motion
"$LAB" --host "$HOST" --device "$DEVICE" --presets 10 18 --repeat 20 --seconds 12
"$LAB" --host "$HOST" --device "$DEVICE" --presets 6 --seconds 60 --new-kcp --cut 15 --gap 12 --motion
"$LAB" --host "$HOST" --device "$DEVICE" --presets 31 --seconds 900 --issue-sizes --observe-lock --motion
# 独立测试画面、模拟车速、主屏混合，以及副屏地图混合
"$LAB" --host "$HOST" --device "$DEVICE" --presets 38 --issue-sizes --seconds 20 --background 8 --dashboard pattern
"$LAB" --host "$HOST" --device "$DEVICE" --presets 38 --issue-sizes --seconds 12 --dashboard speed
"$LAB" --host "$HOST" --device "$DEVICE" --presets 38 --issue-sizes --seconds 22 --background 9 --dashboard hybrid --motion
"$LAB" --host "$HOST" --device "$DEVICE" --presets 38 --issue-sizes --seconds 21 --background 8 --dashboard hybrid --ratio3 --map
xcrun devicectl device process launch --device "$DEVICE" --terminate-existing com.hanlinzhou.SameDeviceCarPlayPoC
```

仪表实验仅在 Debug 测试启动参数下使用一次 45 km/h 模拟读数，5 秒后应变成 `--`，不申请真实定位。普通启动使用系统定位。默认比例为 2∶1，`--ratio3` 选择 3∶1，`--map` 请求副屏。主屏回退也能产生视频，确认副屏请检查外接预览和手机日志中的切屏事件。独立模式的源计数来自合成帧，混合模式的源计数来自合成前的 CarPlay 帧。两种模式都要检查接收端解码计数和内容变化。

无手机时，在 Mac 运行 `bash Tools/test_dashboard.sh` 检查横竖屏分区、合成和关键帧解码。

- `--all` 遍历当前内置的 82 个可见 Wi-Fi 仪表档位。内置编号取自 ReceiverViewController.HeadUnitOutput。27 已隐藏。23、24、42 依赖 ThinkerRide 蓝牙，诊断启动时仅对指定的 Mac 模拟蓝牙就绪，用临时 UUID 代替外设，不扫描、不配对。报告中标为 thinkerLab。Mac 回连手机 15456 端口，只测视频，不测蓝牙唤醒或实体仪表控制。其他导入的自定义协议不在列表中。
- `--issue-sizes` 按 [NS150GX 25 款 800×350](https://github.com/xmz28/CarWithin/pull/403)、[春风 250SR 使用的 5 寸档](https://github.com/xmz28/CarWithin/issues/398)、[升仕 368G](https://github.com/xmz28/CarWithin/issues/96)、[本田 NS125LA](https://github.com/xmz28/CarWithin/issues/336)、[春风 500SR](https://github.com/xmz28/CarWithin/issues/328) 和凯威 T502X（416×864）的尺寸发起协商。其他命令、时序和固件行为仍为模拟。默认尺寸来自 App 对应档位。
- `--audio-interruption` 单独模拟后台静音播放器暂停。例如 `--presets 38 53 34 --seconds 23 --background 5 --trace-source --page-check --motion --issue-sizes --audio-interruption`。Debug 版在第 8 秒模拟中断开始并暂停静音播放，第 15 秒模拟中断结束。检查 audioPause 和 audioReturn 之间的手机上报、解码帧和变化数，确认恢复后继续切页。没有触发系统音频中断、Siri、真实通话或蓝牙切换。实测时去掉此选项和自动切页。
- `--defunct-listener` 用于单独验证监听器失效后的恢复。例如 `--presets 11 38 --defunct-listener --seconds 27 --background 5 --page-check --trace-source --motion --issue-sizes`。有视频输入且启动满 8 秒后，Debug 版向接收器注入一次与 -65569 相同的失败通知。核对 listenerDefunct 发生在后台，随后有 sourceRestored、新解码帧和画面变化。此实验不能复现系统挂起进程本身。
- 74、76 模拟只报告尺寸、不回 A0/06 的三阳仪表。核对每条连接一次 sym_no_confirm，随后收到 JPEG 并回复帧号。84 的两个控制连接分别记录 rc_switch，核对配置、开流和后续保活阶段都能收到指令。
- `--stall-only` 单独模拟视频源停止。建议 `--presets 38 --seconds 50 --background 6 --issue-sizes --motion --trace-source --page-check --stall-only`。手机出过画面后第 8 秒起停止交付此会话的视频，保留真实网络和模拟仪表，不注入断线。比较 sourceStall、sourceRestored、接收端重新解码和内容变化的时刻。冻结期间仪表仍可能持续收到旧帧。
- `--omit-first-idr` 在手机收到首个关键帧时跳过该帧的仪表转发，保留真实视频源。只在新诊断版有效，核对 CSV 中 omitted_idr 为 1。它不能模拟全部丢包方式。
- `--motion` 每两秒交替移动 CarPlay 旋钮焦点，不点击选择。有的页面不会响应。判断冻结前先确认前台能看到变化，必要时用有连续动画的页面复测。
- `--page-check` 每 30 秒的第 10、14 秒发送 CarPlay 主屏按键，检查切换页面时仪表内容能否跟随变化。建议每轮至少 17 秒。它会改变 CarPlay 当前页面，不会让 iPhone 退出 App。自动返回 iPhone 主屏仅在本地临时实验包验证，常规 Debug 可手动上划或用下方命令切后台。
- `--trace-source` 额外通过 TCP 24933 将原始 CarPlay H.264 传给同一台 Mac，在内存中独立解码。会增加带宽和处理开销，只在受信任的局域网使用。报告不保存画面。对照模式示例为 `"$LAB" --host "$HOST" --device "$DEVICE" --presets 38 --issue-sizes --motion --page-check --trace-source --seconds 17 --background 2`。
- `--background 6` 第 6 秒打开 iOS 设置，让 CarWithin 退到后台，不修改设置。实际判断以手机上报的前后台状态为准。锁屏须自己按侧键，`--observe-lock` 单独采样 devicectl 的 passcodeRequired。数据保护生效可能延后，后台不等于已锁屏。
- `--seconds 735 --walk 45:8 --walk 310:35 --walk 610:60 --motion --page-check --trace-source` 在同一进程重复三段中断，分别指定开始秒数与持续秒数。与 `--cut` 互斥。报告逐次显示恢复耗时，CSV 的恢复时间仅指末次。中断期间不统计切页，刚放行但尚未恢复时的切页可能记为未跟随。
- `--cut 10 --gap 4` 从第 10 秒断开已建立的模拟仪表 TCP，拒绝期间的连接，忽略 UDP 视频、心跳和 KCP 应答。手机诊断上报继续。默认保留 KCP 会话，`--new-kcp` 在恢复时模拟仪表丢失会话。此方法无法覆盖 Wi-Fi 漫游、弱信号、真实硬件解码器或仪表主动退页。

## 查看结果

运行时访问 [本机预览](http://127.0.0.1:24932/)。每批生成 `.local/runs/日期-时间/`，有离线 report.html、summary.csv 和逐轮 JSONL。合并多批时明确选择要比较的目录。

```bash
.local/env/bin/python Tools/InstrumentLab/report.py .local/runs/日期-时间 .local/runs/另一批 -o .local/对照.html
.local/env/bin/python Tools/InstrumentLab/test_lab.py
```

| 字段 | 解释 |
| --- | --- |
| source / idr | 手机收到的源帧和关键帧数，静态页面可能降帧 |
| inputFrames / inputChanges / inputErrors | 旁路解码的源画面帧数、变化和解码错误，traceFailed 为真时旁路不完整 |
| decoded / scaled / decoderErrors | CfmotoOutput 手机解码、编码前处理和解码报错次数，其他输出暂未采集这些内部指标 |
| decodedChanges / scaledChanges | 手机两处按 BGRA 绿色分量每秒最多采样 10 次，160×90 中至少 12 像素差达 16 级。不同采样点只对照趋势与时段 |
| page_trials / page_observed / page_followed | 后台切页检查次数、原始画面明显变化次数、两路均明显变化次数。对比指令上报时与约 1.7 秒后的小图，亮度差至少 24 级的像素占比达 1% 计为明显变化。须结合 --trace-source 统计两路。动画也可能触发，仅用于筛查 |
| units / frames | Mac 收到的媒体单元与成功解码的画面数 |
| changes | 每秒最多采样 4 次，160×90 灰度图至少 12 像素变化达到 12 级时记一次。疑似全黑指最高亮度低于 12 |
| errors / drops | 解码失败与接收器发现的不完整或无效帧，不代表物理丢包率 |
| bg_* / protected_* | 连续两次上报处于后台或受保护状态、间隔小于 2.5 秒之间的接收统计 |
| resumed_s | 结束模拟中断后首次解出画面的耗时。应先确认断线前已出画面 |
| changed_after_restore_s | 恢复后观察到内容变化的耗时。恢复首张图片仅建立对照 |
| longest_gap_s | 包含人为断线及末尾等待的解码间隔，首帧延迟单独计时 |

若手机状态也中断，需先查诊断链路。连续 3 秒未解码和 5 秒无内容变化只作为排查提示。一次出帧不代表启动成功率，也无法证明实体仪表仍显示互联页。


## 真机断开 Wi-Fi 再回连

用 USB 保持真机调试，Mac 接收地址保持固定。运行 `"$LAB" --host "$HOST" --device "$DEVICE" --presets 38 --motion --page-check --issue-sizes --seconds 180 --background 8`。等终端显示后台且已经解码，在 iPhone 设置的无线局域网界面关闭总开关约 30 秒，再打开并等待原网络自动连接。不要回到 CarWithin。此实验不传 `--cut` 或 `--walk`。

手机约每秒检查 en0 上是否有可用 IPv4。缺失后首次恢复上报 wifi_return，记录缺失时长、采样时是否都在后台、地址是否改变。Mac 保留模拟仪表，计时起点为首次收到恢复上报，可能晚于实际入网甚至晚于第一帧。若始终没收到恢复上报，结合 USB 设备日志判断，不能把手机状态超时等同于 Wi-Fi 已断开。未启用源旁路时，仅看仪表画面变化、切页影响面积和手机上报的源帧数，不统计两路切页匹配率。

## 批量检查断线后视频源停帧

`"$LAB" --host "$HOST" --device "$DEVICE" --all --seconds 27 --background 5 --walk 8:3 --motion --page-check --trace-source --stall-source`

仅 Debug 诊断会话响应 `--stall-source`。手机收到首个关键帧后，在约第 8 秒停止交付本次接收会话的后续视频，并给地址监测逻辑提供约两秒的无地址样本。真实 Wi-Fi 不变，独立诊断通道继续工作。Mac 的 `--walk` 单独切断仪表协议。旧会话不会自行解冻，必须由正常恢复流程启动新会话。检查 sourceStall 和 sourceRestored 是否均在后台、恢复后 Mac 是否解出新的内容、约第 21 和 24 秒切页时源和仪表是否同步变化。切页前已恢复是判断跟随的前提。仅恢复解码可能仍在重复旧画面。没有断前首帧、没有冻结记录或缺少切页样本时需单独复测。这个实验验证停帧后的恢复路径，不能验证每款实车断线是否会引发停帧。

### 通话恢复和菜单栏对照

Debug 真机可用 `--presets 11 --seconds 55 --background 3 --audio-interruption --defunct-listener --motion --trace-source`。启动约 4 秒暂停后台播放器并模拟音频中断，运行满 8 秒且已有视频后触发一次监听失效，约 32 秒解除中断。对照 audioPause、listenerDefunct、audioReturn、sourceRestored 以及 Mac 解码画面变化。此项不拨电话，也不模拟系统调度或蓝牙切换。

追加 `--fullscreen` 可仅在本轮启用自动全屏，检查 automaticFullscreen 事件是否只出现一次。

保持同一预设，分别传入 `--width-mm 200`、`--width-mm 125`、`--width-mm 100`，可追加 `--right-drive` 对照右舵。用横屏 11 和竖屏 68 分组观察菜单栏、地图面积和图标。参数仅在模拟仪表下覆盖本次协商，不存入用户预设。最终位置以接收画面为准。
