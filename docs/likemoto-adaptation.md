# 力刻 戈壁250 手机互联（MotoFUN / EasyConn）适配记录

PR #405 贡献者于 2026-12-25 实车验证通过，CarWithin 1.2.1 Android 力刻戈壁250档（debug 构建）在力刻 5G TFT 仪表上出画，连续发送 840+ 帧 H.264（848×480 源画面按 1024×496 输出区域等比显示）。

## 使用顺序（重要）

1. 手机与仪表建立 **P2P 连接**：CarWithin「输出设置 → 扫描 P2P 仪表」选自己的 `EASYCONN_5G-xxxx`（不同车辆后缀不同）。首次必须手动选一次，之后会记住该 P2P 仪表。
2. P2P 连上后（输出设置显示「P2P 已连接 · EASYCONN_5G-xxxx」）再启动投屏，才可用。先连 P2P、后启动投屏，顺序不能反。
3. 仪表停在手机互联页；先退出 MotoFUN（否则 10922/10921/10920 端口被占）。

### 一键自动连接（第二次起）

记住自己仪表（`EASYCONN_5G-xxxx`）后，不再需要每次手动扫描点选：

- 首页直接点「启动本机 CarLife」：若 P2P 未连接，会先自动连接记住的仪表，连上后再启动 CarLife 并开始投屏；失败会在状态栏提示，可重试。
- 已启动 CarLife 但 P2P 断开时，首页/输出设置会显示「自动连接仪表 EASYCONN_5G-xxxx / 重连 EASYCONN_5G-xxxx」，点一下即可；连上后自动恢复投屏。
- 开着「仪表应答后启动 CarLife」并停留在首页：会每 2.5 秒检查一次，P2P 未连接时自动发起连接，仪表 10930 应答后自动启动本机 CarLife。
- 仍必须做的车机侧动作：退出 MotoFUN、打开仪表手机互联页；离开车辆或不想自动连接时关闭「仪表应答后启动 CarLife」即可。

## 已实测确认的协议

- 网络：仪表 P2P 组（`EASYCONN_5G-<后缀>`），车机地址 192.168.49.1；网关 192.168.49.1。
- 10930 预握手：`0x70000010 {"phoneType":"Android","packageName":"net.easyconn.carman.motofun"}` → `0x70000011 {"status":true}`，随后车机回连手机。
- 手机监听：10922（控制/P2C）、10921（媒体/Ctrl）、10920（视频/Data）。
- 10922 实测命令：`0x10000 / 0x10010 / 0x10690 / 0x20000 / 0x70000000 / 0x103e0 / 0x10450 / 0x10430 / 0x10040 / 0x10630 / 0x10770 / 0x104a0 / 0x201d1`。
  - 0x10010 身份交换 → 回 0x10011（package=net.easyconn.carman.motofun，supportFunction 回显，appVersionFingerPrint 1.0.0）
  - 0x103e0 → 回 0x103e1 + 0x201c0（client_set=easy_conn）
  - 0x10450 → 回时间 JSON；0x10430 → 回二进制时间（29B 文本）
  - 0x20000 → 回 0x20001，标记 P2C 就绪
  - 0x201d1 是车机对 0x201d0（SWITCH_FRONT）的应答，奇数命令不回复
- 10921 实测命令：`0x10`（媒体配置）→ 回 `0x11`（9B：encoder=3、宽、高、第 30 字节透传）；实测协商 **1024×496**；`0x40` 媒体心跳；`0x60`→回 `{"state":0}`；`0x70` 推流启动 → 回 `0x71`。
  - 回完 0x11 立刻经 10922 发 `0x201d0` SWITCH_FRONT，车机回 `0x201d1` 后即开始拉流。
- 10920 视频：车机逐帧发 `0x72`（空负载），手机回 `[4B LE 长度][H.264 Annex-B]`；实测 1024×496 Baseline 25fps 4Mbps，QTI 硬件编码，首帧头 `00 00 00 01 67 42 80 1f da 01 00 3f`。
- 0x20020 / 0x20030 为屏幕参数查询，回 JSON：`{"displayRotation":0,"width":<手机宽>,"height":<手机高>,"enableAccessibility":false,"enableAOAHid":true,"mode":2}`。
- 结束：车机关闭连接时日志出现 `EOFException / 对端已关闭连接`，随后 P2P 断开，属正常下车/退页行为。

## 代码改动位置（CarWithin-Android 1.2.1）

- `StreamProfile.java`：Transport 新增 `LIKEMOTO_TCP`；`hondaTft()` 纳入该档；`pxcPackage()` 返回 `net.easyconn.carman.motofun`。
- `InstrumentOutput.kt`：新增 `LIKEMOTO`（800×480 兜底，实际用媒体协商值 1024×496，`Scale.FIT` 等比显示）；热点匹配 `EASYCONN_5G-*`；网关 192.168.49.1。
- `TailingConnection.java`：新增 `likemotoDisplayInfo()` 回复 0x20020/0x20030。
- `MainActivity.kt`：品牌菜单新增「力刻」；启动 CarLife / 自动启动循环会调用 `connectRememberedPeer()`，首页与输出设置新增「自动连接仪表 / 重连 EASYCONN_5G-…」入口。
- `ProjectionService.kt`：新增 `rememberedPeer()`、`connectRememberedPeer()` 与 `pendingCarLifeStart`（P2P 连上后再启动 CarLife，避免先启动再手动选 P2P）。
- `ConnectionGuide.kt`：力刻连接指引文案。

## 输出比例尝试（2026-12-25，已回退）

- 现象：CarLife 源画面 848×480（约 1.77:1），仪表媒体协商 1024×496（约 2.06:1），`Scale.FIT` 等比显示会左右各留约 74px 黑边。
- 尝试过：力刻档 Profile 改 1024×496 + `Scale.STRETCH`、要求 1024×496 画布并关闭该档画布缓存。实测车联组件仍固定给 848×480，结果是横向拉宽约 17% 铺满。
- 结论：当前保留原来的等比显示方案（800×480 兜底 + `Scale.FIT`）；比例调整版仅作历史记录，未纳入。
- 实测日志含车机 SSID/MAC 等个人信息，未随仓库提交。

## 已知现象

- 第一次会话在第 300 帧后出现 `SocketTimeoutException / Read timed out`（13:31:02），CarWithin 自动重连后第二次会话正常出画（13:31:09–13:32:01，840 帧）。再次出现时优先排查手机端是否切屏/锁屏。
