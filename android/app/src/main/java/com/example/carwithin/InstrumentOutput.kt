package com.example.carwithin

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF

internal enum class InstrumentModel(val title: String, val profile: StreamProfile?, val byteCatBLE: Boolean = false) {
    NINEBOT_JPEG("九号 4.3 寸", StreamProfile.jpeg43()),
    NINEBOT_FIVE("九号 5 寸", StreamProfile.defaults()),
    NINEBOT_SEVEN("九号 7 寸（实验）", StreamProfile.sevenInch()),
    BROWSER("局域网浏览器", null),
    IMPORTED("外部车型预设", StreamProfile.defaults()),
    VOGE_250RR("无极 250RR（实验）", StreamProfile.easyConn(800, 480, 30, 3500000, StreamProfile.Transport.VOGE_PXC)),
    TAILING_SEVEN("台铃 7 寸（实验）", StreamProfile.easyConn(1024, 600, 30, 4000000, StreamProfile.Transport.TAILING_SEVEN)),
    TAILING("台铃 4.3 寸", StreamProfile.tailing43()),
    ZEEHO("极核 6.2 寸", StreamProfile.zeeho62()),
    ZEEHO_AE5I("极核 AE5i Pro 6.2 寸（实验）", StreamProfile.zeehoAe5i()),
    ZEEHO_SEPLUS("极核 SE+ 5/5.5 寸（实验）", StreamProfile.zeehoSePlus()),
    ZEEHO_AE2("极核 AE2 Pro 5 寸（实验）", StreamProfile.zeehoAe2()),
    ZEEHO_AE4I("极核 AE4i Pro+ 6.2 寸（实验）", StreamProfile.zeehoAe4i()),
    SHOUQU_43("首驱 4.3 寸（实验）", StreamProfile.shouqu43()),
    SHOUQU_FIVE("首驱 5 寸 H.264（实验）", StreamProfile.shouquSq(800,432)),
    SHOUQU_FIVE_JPEG("首驱 5 寸 JPEG（实验）", StreamProfile.shouqu5Jpeg()),
    SHOUQU_62("首驱 6.2 寸（实验）", StreamProfile.shouquSq(1024,512)),
    KOVE_625X("凯越 625X（实验）", StreamProfile.kove625x()),
    KOVE_450RR_MAN_ISLAND_1("凯越 450RR 曼岛一代（亿连仪表）", StreamProfile.kove450RREasyConn()),
    KOVE_450R_2024("凯越 450R 24 款（亿连仪表）", StreamProfile.kove450RREasyConn()),
    KOVE_450RR_MAN_ISLAND_2("凯越 450RR 曼岛Ⅱ H.264（实验）", StreamProfile.kove450RR()),
    KOVE_800X_HARD("凯越 800X 硬汉（实验）", StreamProfile.kove800XHard()),
    ZXMOTO_820R("张雪 820R 街车（实验）", StreamProfile.zxmoto820r()),
    MORINI_XCAPE_1200("摩托莫里尼 X-Cape 1200（实验）", StreamProfile.moriniXCape1200()),
    HONDA_NS150LA("新大洲本田 NS150LA（实验）", StreamProfile.easyConn(896,768,30,4000000,StreamProfile.Transport.NS150LA_TCP)),
    HONDA_NS150GX("本田 NS150GX（25 款，实验）", StreamProfile.easyConn(1600,700,30,4000000,StreamProfile.Transport.NS150GX_TCP)),
    HONDA_NWF150("五羊本田 NWF150 智能扶手版（实验）", StreamProfile.easyConn(600,726,30,4000000,StreamProfile.Transport.NS150GX_TCP)),
    HONDA_NS125LA("本田 NS125LA 5 寸 TFT（实验）", StreamProfile.easyConn(800,480,24,4194304,StreamProfile.Transport.NS125LA_TCP)),
    LIKEMOTO("力刻 戈壁250 5G 手机互联（实验）", StreamProfile.easyConn(800,480,25,4000000,StreamProfile.Transport.LIKEMOTO_TCP)),
    ZONGSHEN_RT150E("赛科龙 RT150E 5 寸（实验）", StreamProfile.easyConn(480,720,24,4194304,StreamProfile.Transport.RT150E_TCP)),
    CFMOTO_5("春风 5 寸（实验）", StreamProfile.easyConn(800, 386, 25, 2500000)),
    CFMOTO_62("春风 6.2 寸（实验）", StreamProfile.easyConn(1024, 516, 30, 4500000)),
    CFMOTO_700MT("春风 700MT-ADV（实验）", StreamProfile.easyConn(1280, 720, 30, 3500000)),
    CFMOTO_800MT("春风 800MT（实验）", StreamProfile.easyConn(1280, 720, 30, 3500000)),
    CFMOTO_675SRR("春风 675SRR（实验）", StreamProfile.easyConn(1280, 720, 30, 3500000)),
    CFMOTO_500SR("春风 500SR（实验）", StreamProfile.easyConn(800, 386, 25, 2500000, StreamProfile.Transport.PXC_HEARTBEAT_TCP)),
    BENELLI_TRK("贝纳利 TRK 502/702/702X（实验）", StreamProfile.easyConn(1280, 720, 30, 3500000)),
    VOGE_DS800X("无极 DS800X（实验）", StreamProfile.easyConn(1280, 720, 30, 3500000)),
    VOGE_SR150C("无极 SR150C（实验）", StreamProfile.easyConn(480, 800, 30, 3500000)),
    ZONTES_368E("升仕 368E（实验）", StreamProfile.easyConn(1280, 720, 30, 3500000)),
    ZONTES_368G("升仕 368G（实验）", StreamProfile.easyConn(1280, 720, 30, 3500000, StreamProfile.Transport.PXC_HEARTBEAT_TCP)),
    ZONTES_703RR("升仕 703RR（实验）", StreamProfile.easyConn(1280, 720, 30, 3500000)),
    QJ_SRT550("钱江 SRT550（实验）", StreamProfile.easyConn(1280, 720, 30, 3500000)),
    KOVE_450RR_HP("凯越 450RR 高性能版（实验）", StreamProfile.easyConn(800, 480, 30, 3500000)),
    WUYANG_NWT150_PRO_2025("五羊本田 NWT150 Pro 2025 款 7 寸（实验）",
        StreamProfile.easyConn(1024, 608, 30, 3500000, StreamProfile.Transport.NWT150_PRO_2025_TCP)),
    HONDA_NWG150("本田 NWG150 7 寸（实验）", StreamProfile.easyConn(1024, 608, 30, 4000000, StreamProfile.Transport.NS150LA_TCP)),
    HONDA_NWZ150("五羊本田 NWZ150 7 寸（实验）", StreamProfile.easyConn(1024, 600, 30, 4000000, StreamProfile.Transport.NS150LA_TCP)),
    ZEEHO_AE3("极核 AE3 / AE3i 5 寸（实验）", StreamProfile.zeehoAe3()),
    KOVE_450R("凯越 450R（曼岛一代）（实验）", StreamProfile.kove450R(), byteCatBLE = false),
    CFMOTO_800MTX("春风 800MT-X（实验）", StreamProfile.easyConn(448, 736, 30, 3500000, StreamProfile.Transport.CFMOTO_800MTX_TCP)),
    ZEEHO_AE6("极核 AE6 系列 6.2 寸（实验）", StreamProfile.zeehoAe4i()),
    QJ_SAISA_450("钱江赛 450／骁 650（实验）", StreamProfile.zeehoSePlus()),
    QJ_SAISA_550_ES("钱江赛 550ES（实验）", StreamProfile.qj550Es(1280, 720)),
    BENELLI_552X_2024("贝纳利 552X 24 款（实验）", StreamProfile.easyConn(800, 480, 30, 3500000)),
    KOVE_450_RALLY("凯越 450 Rally（实验）", StreamProfile.thinkerRide(1280, 640)),
    KOVE_800X("凯越 800X（实验）", StreamProfile.thinkerRide(600, 1024)),
    ZONTES_150D("升仕 150D（实验）", StreamProfile.easyConn(800, 384, 30, 3500000, StreamProfile.Transport.ZONTES_150D_TCP)),
    HAOJUE_UFR150_VVL("豪爵 UFR150 VVL（实验）", StreamProfile.easyConn(800, 384, 30, 4194304, StreamProfile.Transport.UFR150VVL_TCP)),
    QJ_SAI_600_RS("钱江 26 款赛 600RS 竞技版（实验）", StreamProfile.easyConn(800, 480, 25, 3500000, StreamProfile.Transport.QJ600RS_TCP)),
    KOVE_800X_TRAVEL_2023("凯越 800X 23 款旅行版（实验）", StreamProfile.easyConn(448, 832, 25, 3500000, StreamProfile.Transport.KOVE800X_TRAVEL23_TCP)),
    ZONGSHEN_RT250("赛科龙 RT250 6.75 寸（实验）", StreamProfile(1024,528,24,4194304,0,
        StreamProfile.Scale.STRETCH, StreamProfile.Codec.H264,80,StreamProfile.Transport.RT150E_TCP)),
    ZONGSHEN_RC401("赛科龙 RC401 6.75 寸（热点接收·实验）",
        StreamProfile.easyConn(784,512,24,6000000,StreamProfile.Transport.RC401_TCP)),
    VOGE_SR250GT("无极 SR250GT 二代 Pro 7 寸（实验）",
        StreamProfile.easyConn(1024, 608, 30, 3500000, StreamProfile.Transport.VOGE_SR250GT_TCP)),
    GAOKIN_STORR500("高金 STORR500 铁甲蛹（实验）",
        StreamProfile.easyConn(480, 624, 30, 4500000, StreamProfile.Transport.STORR500_TCP)),
    VOGE_DS625X_2026("无极 DS625X 2026 款（实验）",
        StreamProfile.easyConn(800, 480, 25, 3500000, StreamProfile.Transport.QJ600RS_TCP)),
    QJ_XIAO_600_2024("钱江骁 600 24 款（实验）",
        StreamProfile.easyConn(800, 480, 25, 3500000, StreamProfile.Transport.QJ600RS_TCP)),
    ZXMOTO_500RR_2025("张雪 500RR 25 款（实验）", StreamProfile.zxmoto500rrProfile()),
    ZXMOTO_500RR_2026("张雪 500RR 26 款（实验）", StreamProfile.zxmoto500rrProfile()),
    CFMOTO_450MT("春风 450MT MotoPlay（实验）",
        StreamProfile.easyConn(800, 384, 30, 6000000, StreamProfile.Transport.PXC_LEGACY)),
    CFMOTO_450NK("春风 450NK MotoPlay（实验）",
        StreamProfile.easyConn(800, 400, 30, 6000000, StreamProfile.Transport.PXC_LEGACY)),
    CFMOTO_675NK("春风 675NK MotoPlay（实验）",
        StreamProfile.easyConn(800, 400, 30, 6000000, StreamProfile.Transport.PXC_LEGACY)),
    CFMOTO_800NK_ADVANCED("春风 800NK Advanced MotoPlay（实验）",
        StreamProfile.easyConn(720, 712, 30, 6000000, StreamProfile.Transport.PXC_NK_ADVANCED)),
    BENELLI_552X_2024_TEST2("贝纳利 552X 24 款测试 2（实验）",
        StreamProfile.easyConn(800, 480, 30, 6000000, StreamProfile.Transport.PXC_LEGACY)),
    BENELLI_552X_2025("贝纳利 552X 25 款（实验）",
        StreamProfile.easyConn(800, 368, 30, 6000000, StreamProfile.Transport.PXC_552X_25)),
    BENELLI_552X_2026("贝纳利 552X 26 款（实验）",
        StreamProfile.easyConn(800, 480, 30, 6000000, StreamProfile.Transport.PXC_LEGACY)),
    KYMCO_H150("光阳 H150（25 款，实验）",
        StreamProfile.easyConn(1600, 700, 30, 4000000, StreamProfile.Transport.NS150GX_TCP)),
    SYM_CRUISYM_250_2026("三阳 巡弋 250 26 款 7 寸（实验）", StreamProfile.symCruisym250()),
    SYM_HUSKY150_2026("三阳 哈士奇 150 26 款（实验）", StreamProfile.symHusky150()),
    NIU_NX_PRO("小牛 NX 风速 Pro（实验）", StreamProfile.niuNx()),
    WUYANG_NWT150_COMPAT("五羊本田 NWT150 Pro 2025 款（兼容·实验）",
        StreamProfile.easyConn(1024, 600, 30, 4000000, StreamProfile.Transport.NS150LA_TCP)),
    CFMOTO_800NK_STANDARD("春风 800NK 标准版 5 寸（实验）",
        StreamProfile.easyConn(800, 480, 30, 3500000, StreamProfile.Transport.CFMOTO_800NK_TCP)),
    ZONTES_703RR_HEARTBEAT("升仕 703RR 主动心跳（实验）",
        StreamProfile.easyConn(1280, 720, 30, 3500000, StreamProfile.Transport.PXC_HEARTBEAT_TCP)),
    ZONTES_175V_2026("升仕 175V 2026 款（实验）",
        StreamProfile.easyConn(800, 368, 30, 3500000, StreamProfile.Transport.ZONTES_175V_TCP)),
    KOVE_650("凯越 650 ITY H.264（实验）", StreamProfile.kove650()),
    KOVE_450RR_ERYA("凯越 450RR 曼岛Ⅱ Erya JPEG（实验）", StreamProfile.kove450Erya()),
    KOVE_800X_TRAVEL_2024("凯越 800X 24 款旅行版（实验）", StreamProfile.kove24Travel(), byteCatBLE = true),
    RONG250("荣 250 豪华版（2024 款，实验）",
        StreamProfile.easyConn(800, 608, 30, 3500000, StreamProfile.Transport.EASYCONN_BLE_TCP)),
    CFMOTO_800MT_COMPAT("春风 800MT 横屏兼容（1280×656，实验）",
        StreamProfile.easyConn(1280, 656, 30, 3500000, StreamProfile.Transport.CFMOTO_800MTX_TCP)),
    TIANYING_TA150("天鹰 TA150（实验）", StreamProfile.eryaH264Profile()),
    YADEA("雅迪 S600（实验）", StreamProfile.yadeaProfile());

    val isInstrument get() = profile != null
    val isShouqu get() = this == SHOUQU_43 || this == SHOUQU_FIVE || this == SHOUQU_FIVE_JPEG || this == SHOUQU_62
    val is703rr get() = this == ZONTES_703RR || this == ZONTES_703RR_HEARTBEAT
    val usesNamedAp get() = this == WUYANG_NWT150_COMPAT || profile?.isZeeho() == true || isShouqu || this == ZXMOTO_820R || (name.startsWith("CFMOTO_") && !preferGateway) || name.startsWith("HONDA_") || this == KYMCO_H150 || this == NIU_NX_PRO || apOnly || this == ZONGSHEN_RT150E || this == ZONGSHEN_RT250 || this == LIKEMOTO || this == YADEA
    val thinkerRideKey get() = if (this == KOVE_800X_TRAVEL_2024) "kove24" else "thinkerride"
    val usesThinkerRide get() = profile?.thinkerRide() == true
    val usesEasyConnBle get() = profile?.easyConnBle() == true
    val easyConnBleKey get() = if (this == RONG250) "rong250_ble" else "easyconn_ble"
    fun acceptsBleHandshake(cmd: Int) = usesEasyConnBle &&
        (cmd == EasyConnBleProtocol.CMD_HANDSHAKE_RESP || this == RONG250 && cmd == EasyConnBleProtocol.CMD_HANDSHAKE_REQ)
    val usesEryaBle get() = profile?.eryaH264() == true
    val usesYadea get() = profile?.yadea() == true
    val is500rr get() = profile?.zxmoto500rr() == true
    val preferGateway get() = this == VOGE_250RR || profile?.legacyPxc() == true || is500rr || this == GAOKIN_STORR500 || this == VOGE_DS625X_2026
    val usesManualGateway get() = preferGateway || this == HAOJUE_UFR150_VVL ||
        this == QJ_SAI_600_RS || this == KOVE_800X_TRAVEL_2023
    val supportsAp get() = (supportsPeer || apOnly || usesYadea) && !p2pOnly && this != TIANYING_TA150
    val apGateway get() = when (this) {
        SYM_CRUISYM_250_2026, SYM_HUSKY150_2026 -> null
        HONDA_NWF150 -> "192.168.0.1"
        VOGE_DS625X_2026 -> "192.168.13.1"
        BENELLI_552X_2024_TEST2, BENELLI_552X_2025, BENELLI_552X_2026 -> "192.168.0.1"
        else -> defaultGateway
    }
    private val defaultGateway get() = when (profile?.transport()) {
        StreamProfile.Transport.ZXMOTO_500RR_TCP -> if (this == ZXMOTO_500RR_2025) "192.168.13.1" else "192.168.21.1"
        StreamProfile.Transport.YUNMO_TCP -> "192.168.4.1"
        StreamProfile.Transport.KOVE_450RR_TCP, StreamProfile.Transport.KOVE_800X_EY_TCP,
        StreamProfile.Transport.ZONTES_150D_TCP -> "192.168.13.1"
        StreamProfile.Transport.NWT150_PRO_2025_TCP -> "192.168.49.1"
        StreamProfile.Transport.LIKEMOTO_TCP -> "192.168.49.1"
        StreamProfile.Transport.ERYA_H264_TCP -> "192.168.1.1"
        StreamProfile.Transport.YADEA_JPEG_UDP -> YadeaProtocol.DEFAULT_ADDRESS
        else -> null
    }

    val supportsVehicleBle get() = this == NINEBOT_JPEG || this == NINEBOT_FIVE || this == NINEBOT_SEVEN

    fun matches(name: String?) = when (this) {
        NINEBOT_FIVE -> DeviceCatalog.ninebotFiveCandidate(name)
        NINEBOT_SEVEN -> name?.matches(Regex("DIRECT-[A-Za-z0-9]{8}")) == true
        TAILING, TAILING_SEVEN -> DeviceCatalog.tailingCandidate(name)
        ZEEHO, ZEEHO_AE5I, ZEEHO_AE4I, ZEEHO_AE3, ZEEHO_AE6, ZEEHO_SEPLUS, ZEEHO_AE2, QJ_SAISA_450 ->
            DeviceCatalog.zeehoCandidate(name)
        QJ_SAISA_550_ES -> DeviceCatalog.qj550EsCandidate(name)
        SHOUQU_FIVE -> DeviceCatalog.shouquCandidate(name) ||
            name?.matches(Regex("(?i)(?:DIRECT-)?SQ_[0-9A-F]{4,16}")) == true
        SHOUQU_43, SHOUQU_FIVE_JPEG, SHOUQU_62 -> DeviceCatalog.shouquCandidate(name)
        KOVE_625X, KOVE_450R, KOVE_450_RALLY, KOVE_800X, KOVE_450RR_MAN_ISLAND_2, KOVE_800X_HARD, MORINI_XCAPE_1200 -> !name.isNullOrBlank()
        HONDA_NWF150 -> name?.matches(Regex("(?i)NWF150-[A-Za-z0-9]{6}")) == true
        HONDA_NS150LA, HONDA_NS150GX -> name?.startsWith("DIRECT-go-SDH-", ignoreCase = true) == true
        KYMCO_H150 -> name?.matches(Regex("(?i)EASYCONN_5G-[A-Za-z0-9]+")) == true
        SYM_CRUISYM_250_2026, SYM_HUSKY150_2026 -> name?.matches(Regex("(?i)SmartWF-[A-Za-z0-9_-]+")) == true
        HONDA_NS125LA -> name?.startsWith("DIRECT-LA-", ignoreCase = true) == true
        NIU_NX_PRO -> name?.matches(Regex("(?i)(?:DIRECT-[a-z0-9]{2}-)?NIU[-_][a-z0-9][a-z0-9_-]{0,24}")) == true
        LIKEMOTO -> name?.matches(Regex("(?i)EASYCONN_5G-[A-Za-z0-9]+")) == true
        WUYANG_NWT150_COMPAT -> name?.matches(Regex("(?i)(?:DIRECT-go-)?NWT150-[A-Za-z0-9]{6}")) == true
        CFMOTO_800NK_STANDARD -> name?.matches(Regex("(?i)(?:DIRECT-(?:go-)?)?CFMOTO[-_][A-Za-z0-9]+(?:-[A-Za-z0-9]+)*")) == true
        HONDA_NWG150 -> name?.matches(Regex("(?i)(?:DIRECT-go-)?NWG150-[A-Za-z0-9]{6}")) == true
        HONDA_NWZ150 -> name?.matches(Regex("(?i)(?:DIRECT-go-)?NWZ150-[A-Za-z0-9]{6}")) == true
        VOGE_250RR, VOGE_SR250GT -> name?.matches(Regex("(?i)(?:DIRECT-)?VOGE-[0-9A-F]{4}")) == true
        QJ_XIAO_600_2024 -> name?.matches(Regex("(?i)(?:DIRECT-)?qj-5G-[0-9a-f]{4}")) == true
        CFMOTO_450MT, CFMOTO_450NK, CFMOTO_675NK, CFMOTO_800NK_ADVANCED,
        BENELLI_552X_2024_TEST2, BENELLI_552X_2025, BENELLI_552X_2026,
        GAOKIN_STORR500, VOGE_DS625X_2026, ZONGSHEN_RC401, ZXMOTO_500RR_2025, ZXMOTO_500RR_2026, TIANYING_TA150 -> false
        YADEA -> YadeaProtocol.matchesInstrumentName(name)
        ZONGSHEN_RT250 -> name?.matches(Regex("(?i)(?:DIRECT-)?(?:ZS|CYCLONE|RT250)[-_].+")) == true
        ZONGSHEN_RT150E -> name?.startsWith("ZS_", ignoreCase = true) == true
        CFMOTO_5, CFMOTO_62, CFMOTO_700MT, CFMOTO_800MT, CFMOTO_800MT_COMPAT, CFMOTO_800MTX, CFMOTO_675SRR, CFMOTO_500SR ->
            name?.matches(Regex("(?i)(?:DIRECT-)?CFMOTO[-_][A-Za-z0-9-]+")) == true
        BENELLI_TRK, BENELLI_552X_2024, VOGE_DS800X, VOGE_SR150C, ZONTES_150D, ZONTES_368E, ZONTES_368G, ZONTES_703RR, ZONTES_703RR_HEARTBEAT, QJ_SRT550, KOVE_450RR_HP, KOVE_450RR_MAN_ISLAND_1, KOVE_450R_2024 -> false
        ZXMOTO_820R -> name?.matches(Regex("(?i)(?:iteAP|ZXMOTO-[A-Za-z0-9-]+)")) == true
        HAOJUE_UFR150_VVL, QJ_SAI_600_RS, KOVE_800X_TRAVEL_2023, RONG250 -> false
        IMPORTED -> !name.isNullOrBlank()
        KOVE_650, KOVE_450RR_ERYA, KOVE_800X_TRAVEL_2024, ZONTES_175V_2026,
        BROWSER, WUYANG_NWT150_PRO_2025 -> false
        else -> DeviceCatalog.ninebotCandidate(name)
    }

    fun matchesP2p(name: String?, showAll: Boolean): Boolean =
        supportsPeer && !name.isNullOrBlank() && (matches(name) || (showAll && this != WUYANG_NWT150_COMPAT))
}

/** 按目标宽高比在源画面内取居中的最大等比区域，返回 {left, top, right, bottom}（源坐标）。 */
internal fun centerCropBounds(srcW: Int, srcH: Int, targetW: Int, targetH: Int): IntArray {
    if (srcW <= 0 || srcH <= 0 || targetW <= 0 || targetH <= 0) return intArrayOf(0, 0, srcW, srcH)
    val targetRatio = targetW.toDouble() / targetH
    val srcRatio = srcW.toDouble() / srcH
    return when {
        srcRatio > targetRatio -> {
            val cropW = Math.round(srcH * targetRatio).toInt().coerceIn(1, srcW)
            val left = (srcW - cropW) / 2
            intArrayOf(left, 0, left + cropW, srcH)
        }
        srcRatio < targetRatio -> {
            val cropH = Math.round(srcW / targetRatio).toInt().coerceIn(1, srcH)
            val top = (srcH - cropH) / 2
            intArrayOf(0, top, srcW, top + cropH)
        }
        else -> intArrayOf(0, 0, srcW, srcH)
    }
}

/** 等比完整显示在可用区域内，返回 {left, top, right, bottom}（相对可用区域）。 */
internal fun fitBounds(srcW: Int, srcH: Int, targetW: Int, targetH: Int): FloatArray {
    if (srcW <= 0 || srcH <= 0 || targetW <= 0 || targetH <= 0) {
        return floatArrayOf(0f, 0f, targetW.toFloat(), targetH.toFloat())
    }
    val scale = minOf(targetW.toDouble() / srcW, targetH.toDouble() / srcH)
    val width = (srcW * scale).toFloat()
    val height = (srcH * scale).toFloat()
    return floatArrayOf(
        (targetW - width) / 2f, (targetH - height) / 2f,
        (targetW + width) / 2f, (targetH + height) / 2f,
    )
}

/** The decoder owns its input bitmap. Copy once only for an active instrument output. */
internal class VideoPreview {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var bitmap: Bitmap? = null
    private var serial = 0L
    private var frameObserver: Runnable? = null
    private val browserEncoder = Any()
    private val browserBuffer = java.io.ByteArrayOutputStream()
    private var browserBitmap: Bitmap? = null
    private var previewGeneration = 0L
    private var browserJpeg: Pair<Long, ByteArray>? = null
    private var batteryCard: BatteryCardFrame? = null

    @Synchronized
    fun setBatteryCard(text: BatteryCardFrame) {
        if (batteryCard == text) return
        batteryCard = text
        serial++
        frameObserver?.run()
    }

    @Synchronized
    fun update(frame: Bitmap) {
        val previous = bitmap
        val target = if (previous?.width == frame.width && previous.height == frame.height) {
            previous
        } else {
            previous?.recycle()
            Bitmap.createBitmap(frame.width, frame.height, Bitmap.Config.ARGB_8888).also { bitmap = it }
        }
        Canvas(target).drawBitmap(frame, 0f, 0f, paint)
        serial++
        frameObserver?.run()
    }

    @Synchronized
    fun clear() {
        bitmap?.recycle()
        bitmap = null
        serial++
        previewGeneration++
        browserJpeg = null
    }

    fun browserFrame(): Pair<Long, ByteArray>? = synchronized(browserEncoder) {
        val (snapshot, frameSerial, generation) = synchronized(this) {
            val frame = bitmap ?: return null
            browserJpeg?.takeIf { it.first == serial }?.let { return it }
            val scale = minOf(1f, 960f / maxOf(frame.width, frame.height))
            val width = (frame.width * scale).toInt().coerceAtLeast(1)
            val height = (frame.height * scale).toInt().coerceAtLeast(1)
            val target = browserBitmap?.takeIf { it.width == width && it.height == height }
                ?: Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
                    browserBitmap?.recycle()
                    browserBitmap = it
                }
            Canvas(target).drawBitmap(frame, null, RectF(0f, 0f, width.toFloat(), height.toFloat()), paint)
            Triple(target, serial, previewGeneration)
        }
        browserBuffer.reset()
        if (!snapshot.compress(Bitmap.CompressFormat.JPEG, 70, browserBuffer)) return null
        val jpeg = browserBuffer.toByteArray()
        synchronized(this) {
            if (generation != previewGeneration) null
            else (frameSerial to jpeg).also { browserJpeg = it }
        }
    }

    fun source(profile: StreamProfile, displayArea: OutputDisplayArea): MirrorSession.FrameSource = object : MirrorSession.FrameSource {
        private var drawn = -1L
        private var fresh = false
        private var updates = 0L
        private val area = RectF()
        private val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun draw(canvas: Canvas, paint: Paint, frame: Int): Boolean = synchronized(this@VideoPreview) {
            val picture = bitmap ?: return@synchronized false
            if (drawn != serial) {
                val displayArea = displayArea.bounded(canvas.width, canvas.height)
                val usableWidth = canvas.width - displayArea.left - displayArea.right
                val usableHeight = canvas.height - displayArea.top - displayArea.bottom
                // 雅迪 / 天鹰：CarWith 会按自己的全局分辨率（如 800×480 或竖屏 480×800）布局，
                // 再缩放/加黑边塞进仪表请求的画布（如 800×384）。先去掉黑边得到真实内容区域，
                // 方向与目标一致时居中裁剪铺满（与 HyperCar 的 YuvConverter 一致），方向不一致才等比留边。
                var source: Rect? = null
                val bounds: FloatArray
                if ((profile.yadea() || profile.eryaH264()) && usableWidth > 0 && usableHeight > 0) {
                    val region = contentRegion(picture)
                    val targetLandscape = usableWidth >= usableHeight
                    val sourceLandscape = region.width() >= region.height()
                    if (targetLandscape == sourceLandscape) {
                        val crop = centerCropBounds(region.width(), region.height(), usableWidth, usableHeight)
                        source = Rect(region.left + crop[0], region.top + crop[1],
                            region.left + crop[2], region.top + crop[3])
                        bounds = floatArrayOf(0f, 0f, usableWidth.toFloat(), usableHeight.toFloat())
                    } else {
                        source = region
                        bounds = fitBounds(region.width(), region.height(), usableWidth, usableHeight)
                    }
                } else {
                    bounds = profile.rect(picture.width, picture.height, usableWidth, usableHeight)
                }
                val left = displayArea.left + bounds[0]
                area.set(left, displayArea.top + bounds[1],
                    left + (bounds[2] - bounds[0]), displayArea.top + bounds[3])
                canvas.drawColor(Color.BLACK)
                canvas.save()
                canvas.clipRect(displayArea.left, displayArea.top, canvas.width - displayArea.right, canvas.height - displayArea.bottom)
                if (source == null) {
                    canvas.drawBitmap(picture, null, area, this@VideoPreview.paint)
                } else {
                    canvas.drawBitmap(picture, source, area, this@VideoPreview.paint)
                }
                batteryCard?.let {
                    drawBatteryCard(canvas, cardPaint, it, displayArea.left.toFloat(), displayArea.top.toFloat(),
                        usableWidth.toFloat(), usableHeight.toFloat())
                }
                canvas.restore()
                drawn = serial
                fresh = true
                updates++
            }
            true
        }

        override fun hasFreshFrame(): Boolean = synchronized(this@VideoPreview) {
            bitmap != null && (drawn != serial || fresh)
        }
        override fun freshFrame() = fresh
        override fun observeFrames(listener: Runnable?): Boolean = synchronized(this@VideoPreview) {
            frameObserver = listener
            true
        }
        override fun freshFrames() = updates
        override fun submitted() { fresh = false }
    }

    /**
     * 识别解码画面里被 CarWith 加上的黑边，返回真实内容区域（源坐标）。
     *
     * <p>CarWith 常把按自身分辨率布局的内容缩放后居中塞进仪表画布，两侧（或上下）留下纯黑边；
     * 仅当黑边明显且基本对称时才裁掉，避免误裁暗色主题 UI。
     */
    private fun contentRegion(picture: Bitmap): Rect {
        val width = picture.width
        val height = picture.height
        val full = Rect(0, 0, width, height)
        if (width < 64 || height < 64) return full
        val stepX = (width / 240).coerceAtLeast(1)
        val stepY = (height / 160).coerceAtLeast(1)
        val pixels = IntArray(width)
        var minX = width
        var minY = height
        var maxX = -1
        var maxY = -1
        var y = 0
        while (y < height) {
            picture.getPixels(pixels, 0, width, 0, y, width, 1)
            var x = 0
            while (x < width) {
                val pixel = pixels[x]
                val r = (pixel shr 16) and 0xFF
                val g = (pixel shr 8) and 0xFF
                val b = pixel and 0xFF
                if (r > 16 || g > 16 || b > 16) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
                x += stepX
            }
            y += stepY
        }
        if (maxX < minX || maxY < minY) return full
        val left = minX
        val right = (maxX + stepX).coerceAtMost(width)
        val top = minY
        val bottom = (maxY + stepY).coerceAtMost(height)
        if (right - left < width / 8 || bottom - top < height / 8) return full
        val marginLeft = left
        val marginRight = width - right
        val marginTop = top
        val marginBottom = height - bottom
        // 真实黑边是缩放后居中留出的整条纯黑边：两侧都够宽且基本对称，避免误裁暗色主题的左右空隙。
        val horizontalBars = marginLeft >= width / 25 && marginRight >= width / 25 &&
            kotlin.math.abs(marginLeft - marginRight) <= 6
        val verticalBars = marginTop >= height / 25 && marginBottom >= height / 25 &&
            kotlin.math.abs(marginTop - marginBottom) <= 6
        if (!horizontalBars && !verticalBars) return full
        return Rect(left, top, right, bottom)
    }
}

internal class InstrumentOutput(
    context: Context,
    route: P2pController.Route,
    profile: StreamProfile,
    preview: VideoPreview?,
    displayArea: OutputDisplayArea,
    thinkerRideBle: ThinkerRideBle? = null,
    onGeometry: (Int, Int) -> Unit,
    tracePxc: Boolean,
    eryaPorts: EryaPorts?,
    onProgress: ((ProjectionDiagnostics) -> ProjectionDiagnostics) -> Unit,
    onStatus: (String) -> Unit,
    onLog: (String) -> Unit,
    onFinished: (String?) -> Unit,
    onAcknowledged: (Long) -> Unit,
    onTransportLost: (String) -> Unit,
    imported: VehicleProfile? = null,
    onInput: (Boolean, ByteArray) -> Unit = { _, _ -> },
    onYadeaDisplay: (Int, Int, Int) -> Unit = { _, _, _ -> },
) {
    private val session = MirrorSession(context, route, null, false, profile, preview?.source(profile, displayArea), object : MirrorSession.Listener {
        override fun log(message: String) {
            if (!message.startsWith("FPS：") && !message.startsWith("手机耗时") &&
                !message.startsWith("新来源帧") && !message.startsWith("封包/发送") &&
                !message.startsWith("节奏：") && !message.startsWith("RTCP #") &&
                !message.startsWith("KCP待确认")) onLog(message)
        }
        override fun geometry(width: Int, height: Int) = onGeometry(width, height)
        private val trace = if (tracePxc) PxcTrace { summary -> onProgress { it.copy(pxcSummary = summary) } } else null
        override fun pxcTrace() = trace
        override fun negotiated() = onProgress { it.copy(negotiated = true) }
        override fun peerRequestedFrame() = onProgress { it.copy(replied = true) }
        override fun firstSubmission() = onProgress { it.copy(submitted = true) }
        override fun stats(message: String) = onStatus(message)
        override fun finished() = onFinished(null)
        override fun finished(reason: String?) = onFinished(reason)
        override fun input(button: Boolean, payload: ByteArray) = onInput(button, payload)
        override fun acknowledged(elapsed: Long) = onAcknowledged(elapsed)
        override fun transportLost(reason: String) = onTransportLost(reason)
        override fun yadeaDisplay(width: Int, height: Int, fps: Int) = onYadeaDisplay(width, height, fps)
    }, thinkerRideBle)

    init {
        session.externalProfile(imported)
        if (eryaPorts != null) session.eryaPorts(eryaPorts)
    }

    fun run() = session.run()
    fun restorePage() = session.restorePage()
    fun stop() = session.stop()

    companion object {
        const val WIDTH = 848
        const val HEIGHT = 480
        const val FPS = 20
    }
}
