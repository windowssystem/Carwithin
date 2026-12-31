package com.example.carwithin

import com.example.carwithin.InstrumentModel.*

internal val ProjectionState.canChangeModel get() = !carLifeRunning && !outputRunning

internal val InstrumentModel.p2pOnly get() = supportsVehicleBle || this == TAILING
internal val InstrumentModel.usesSymHotspot get() = this == SYM_CRUISYM_250_2026 || this == SYM_HUSKY150_2026
internal val InstrumentModel.apOnly get() = usesSymHotspot
internal val InstrumentModel.supportsPeer get() = isInstrument && !usesEasyConnBle && this != TIANYING_TA150 && !usesYadea && this != ZONGSHEN_RC401 && !apOnly
internal val InstrumentModel.keepsInstrumentConnected get() = this == TIANYING_TA150 || this == YADEA
internal val InstrumentModel.hasInstrumentQr get() = name.startsWith("CFMOTO_") ||
    this == ZONGSHEN_RT150E || this == ZXMOTO_820R || this == KOVE_800X_HARD || this == SYM_HUSKY150_2026

internal val InstrumentModel.connectionMethod: String get() = when {
    !isInstrument -> "局域网浏览器"
    p2pOnly -> "P2P 直连"
    apOnly -> "仪表热点（AP）直连"
    usesEasyConnBle -> "蓝牙配网 · 手机建组"
    this == TIANYING_TA150 -> "仪表蓝牙（Erya 配网）"
    usesYadea -> "自动扫描仪表热点（实验）"
    usesThinkerRide -> "仪表蓝牙 + Wi-Fi"
    this == ZONGSHEN_RC401 -> "仪表加入手机热点"
    preferGateway -> "仪表热点优先 · 可尝试 P2P"
    this == VOGE_SR250GT || this == QJ_XIAO_600_2024 || profile?.isZeeho() == true -> "P2P 优先 · 可尝试仪表热点"
    else -> "P2P 或仪表热点"
}

internal val InstrumentModel.setup: String get() = when {
    !isInstrument -> "让接收设备连接本机热点，或让两台设备加入同一 Wi-Fi。启动后，在接收设备的浏览器输入首页显示的完整地址和端口。"
    supportsVehicleBle -> "车辆停稳并上电，打开仪表导航互联。保持手机 Wi-Fi 开关开启，无需加入普通热点。点「扫描 P2P 仪表」，选择自己的九号。"
    this == IMPORTED -> "仅连接自己的仪表。手动选择 P2P 或已连接的仪表热点，预设地址须与对应仪表一致。"
    this == ZXMOTO_820R -> "仅限 820R 街车。820RR 仿赛请勿使用此档或发送测试图，已有仪表卡死反馈。"
    this == VOGE_250RR -> "开启仪表互联，连接仪表热点，确认网关是仪表地址。启动投屏后等待仪表回连。"
    this == TAILING_SEVEN -> "连接台铃七寸仪表网络，启动投屏并保持仪表在互联页面，等待仪表回连。"
    this == TAILING -> "开启台铃仪表投屏，退出其他投屏应用。保持手机 Wi-Fi 开关开启，扫描并选择台铃 P2P 设备，无需加入普通热点。"
    this == TIANYING_TA150 -> "天鹰 TA150 仅需蓝牙：仪表打开蓝牙并进入互联页面，到「连接设置 → Erya 蓝牙网关配网」选择仪表蓝牙（如 BXEY_XXXX）即可自动配网投屏。"
    usesYadea -> "雅迪 S600 仅需 Wi-Fi：到「连接设置」点击扫描并直连仪表热点（YD…ICM），无需输入密码；退出 CarLife 后保持仪表连接，停止投屏或断开时自动释放热点并恢复原 Wi-Fi。"
    this == ZONGSHEN_RC401 -> "先用原厂应用激活仪表并退出投屏。开启手机个人热点，让仪表加入，再从手机热点设备列表查出仪表的 IPv4 地址。"
    usesEasyConnBle -> "关闭个人热点，打开 Wi-Fi 和蓝牙。在仪表「连接设置 → WIFI连接」页停留，扫描并选择仪表蓝牙，由手机建立 P2P 组。"
    this == ZONTES_175V_2026 -> "打开仪表手机互联，连接本车热点，退出升仕智能投屏。底部默认留出 32 像素避开转速栏，可在显示区域内调整。"
    this == KOVE_800X_TRAVEL_2024 -> "仅适用于 24 款旅行版。先确认仪表互联已激活，选择本车蓝牙，再确认仪表网络。按仪表提示开启投屏。默认按竖屏可见区域显示。"
    profile?.erya() == true -> "停车后打开凯越仪表互联，退出原厂投屏。连接本车热点并核对地址，端口按仪表提示填写。650 使用 ITY H.264，曼岛Ⅱ 的 JPEG 和 H.264 需要按固件分别选择。"
    usesThinkerRide -> "先选择仪表蓝牙，再连接仪表网络。启动后按仪表提示确认配对，长按仪表向上键（UP）开启投屏。"
    this == SYM_HUSKY150_2026 -> "退出三阳原厂应用投屏，保持仪表手机互联页打开。用仪表二维码读取密码，在系统 Wi-Fi 加入自己的 SmartWF- 热点，返回确认当前热点。"
    this == SYM_CRUISYM_250_2026 -> "打开仪表互联页，在系统 Wi-Fi 加入自己的 SmartWF- 仪表热点。返回连接设置，确认使用当前热点，再启动本机 CarLife。"
    this == ZONGSHEN_RT150E -> "打开仪表二维码互联页，等待约 10 秒，退出赛科龙 App。使用热点时核对名称以 ZS_ 开头。"
    this == ZONGSHEN_RT250 -> "在车机打开手机互联，结束原厂投屏。扫描 P2P 仪表，或使用仪表热点。"
    this == VOGE_SR250GT -> "打开仪表手机互联，优先扫描 P2P，核对名称中的 VOGE- 和末尾四位。"
    this == VOGE_DS625X_2026 -> "退出咕咕行投屏，打开仪表手机互联页。使用仪表热点时请核对网关。"
    this == QJ_XIAO_600_2024 -> "打开仪表手机互联，优先扫描 P2P，核对 qj-5G- 开头的设备和地址。"
    this == QJ_SAISA_550_ES -> "在钱江仪表打开互联，核对 qj_moto 设备名和地址。连接后还会核对仪表上报的名称和投屏能力。"
    profile?.isZeeho() == true -> "点「扫描 P2P 仪表」，已有连接会排在首位。若没有画面，尝试用原厂应用开启导航投屏，再返回「仪表连接」选择已连接的设备。"
    this == CFMOTO_800MT_COMPAT -> "仅供 800MT 横屏原档连接失败时尝试。退出原厂投屏，打开仪表手机互联，核对本车热点。竖屏请选 800MT-X。"
    this == CFMOTO_800MT -> "打开仪表手机互联，核对本车热点。横屏连接失败时可试 800MT 横屏兼容档，竖屏请选 800MT-X。"
    this == CFMOTO_800NK_STANDARD -> "适用于标准版 5 寸非触摸仪表。退出春风 App 投屏，打开仪表「手机互联」，核对并连接本车 CFMOTO 热点。用手机操作。Advanced 版请选独立档。"
    this == WUYANG_NWT150_COMPAT -> "原档无法连接时再试。退出原厂投屏，打开手机互联，核对本车 NWT150- 或 DIRECT-go-NWT150- 设备。使用 NWG150 握手，起始画布 1024×600。"
    this == WUYANG_NWT150_PRO_2025 -> "退出五羊本田 App 投屏，打开仪表手机互联，核对设备地址。原档连不上时停播，再试同年款兼容档。"
    this == ZONTES_703RR -> "退出原厂投屏，连接本车仪表热点，保持互联页面打开。若仍停在二维码页，先复制诊断摘要，停播后再试 703RR 主动心跳档。"
    this == ZONTES_703RR_HEARTBEAT -> "仅用于原档不出画或几秒后断开的对照测试。保持相同连接和画布设置，改由手机额外发送心跳。请分别记录两档的仪表画面和诊断摘要。"
    name.startsWith("CFMOTO_") -> "退出春风 App 的投屏，用车把按键打开仪表互联或 MotoPlay 页面并停留。若有配网码，可从图片读取热点信息。"
    this == NIU_NX_PRO -> "先用原厂方式打开仪表投屏网络。核对设备名称和地址后选择自己的小牛仪表，确认有权接入该网络再测试。本档仅提供视频链路，不提供热点密码或原厂唤醒。"
    this == LIKEMOTO -> "退出 MotoFUN，在仪表打开手机互联页。首次扫描 P2P 仪表，选择自己的 EASYCONN_5G- 设备。连上后再启动 CarLife。"
    name.startsWith("HONDA_") || this == WUYANG_NWT150_PRO_2025 -> "结束本田原厂应用投屏，打开仪表手机互联页，核对仪表显示的设备名和手机上的连接。"
    this == KYMCO_H150 -> "结束光阳原厂应用投屏，打开仪表手机互联页，核对仪表显示的设备名和手机上的连接。"
    name.startsWith("BENELLI_552X") -> "按年款选择档位，打开仪表手机互联页。24 款标准档无画面时，停止后再试 24 款测试 2。"
    is500rr -> "选择对应年款，结束原厂应用投屏。优先加入仪表热点并核对实际网关，两个年款的默认地址不同。"
    name.startsWith("KOVE_") -> "退出凯越 App 的投屏，打开仪表互联页。确认年款与仪表版本，再选择仪表网络。"
    isShouqu -> "打开首驱仪表互联，核对设备名称。5 寸有两种编码，连接后黑屏可停播再试另一档。"
    else -> "在仪表或原厂应用中启用手机互联，结束已有投屏。保留已建立的网络，返回「仪表连接」选择已连接的设备。"
}

internal val InstrumentModel.pairingTip: String get() =
    (if (this == NINEBOT_FIVE) "保持 CarLife 运行，到九号出行开启投屏导航，再切回这里。"
     else "保持 CarLife 运行，到九号出行开启投屏导航，让九号出行留在后台。") +
    "仍无画面可停止投屏，进入「车辆配对」用蓝牙唤醒仪表。"

internal const val PAIRING_STEPS = "停车上电，退出九号出行并开启蓝牙。扫描后核对车辆，点配对，等页面提示再短按一次车上的 P 键。配对后选中车辆，关联这辆车的 P2P 仪表。若切回九号出行后认证失败，请重新配对。"

internal val InstrumentModel.usage: String get() = buildString {
    append("1　先在停车时操作\n安装并打开一次百度 CarLife+ 或兼容的系统车联组件，完成授权。在首页「投屏目标」选择浏览器或仪表，核对尺寸、年款和版本。")
    append("\n\n2　$title · $connectionMethod\n$setup")
    if (supportsPeer && this@usage != WUYANG_NWT150_COMPAT) append("\n进入「仪表连接」，点击「扫描 P2P 仪表」。扫描不到时，请检查附近设备权限、Wi-Fi 和系统定位开关。若名称有变化，点「查看附近设备」，核对完整名称和地址后手动连接。若仪表有安卓选项，切换后重新查找。")
    if (supportsAp && !usesYadea) append("\n已连接仪表热点时直接核对当前连接。切换热点可点「打开系统 Wi-Fi」，加入仪表热点后返回确认。应用内「扫描 AP 仪表」需要精确位置权限。不要选择家庭或办公网络。不同固件可用方式可能不同。")
    if (isInstrument) append("\n\n3　检查仪表\n连接后可先点「动态测试图」。仪表上图案持续变化，说明视频链路可用。点「停止测试」，回首页启动本机 CarLife。")
    append("\n\n启动与切换\n启动后按车联组件提示操作，再回到 CarWithin。")
    if (isInstrument) append("手机预览只表示已收到画面，仪表还需连接。若只有测试图能显示，请检查车联组件和授权。")
    append("切换输出前停止 CarLife 或动态测试。切换车型不会删除已保存的配对。")
    if (supportsVehicleBle) append("\n\n九号没有画面\n$pairingTip\n$PAIRING_STEPS")
}

internal const val REPLY_WINDOW_MS = 6000L
internal const val NO_REPLY = "P2P 已连接，暂未收到仪表回应"

internal fun ProjectionState.dashboardReply(now: Long): String? = when {
    !model.supportsVehicleBle || !outputRunning -> null
    lastReplyMs > 0 && now - lastReplyMs < REPLY_WINDOW_MS -> "P2P 已连接 · 仪表已回应，请确认画面"
    now - maxOf(outputStartedMs, lastReplyMs) >= REPLY_WINDOW_MS -> NO_REPLY
    else -> "P2P 已连接 · 等待仪表回应"
}
