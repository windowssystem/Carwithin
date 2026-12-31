package com.example.carwithin

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.graphics.Bitmap
import android.net.wifi.p2p.WifiP2pDevice
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.io.IOException
import java.net.Inet4Address
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.view.Surface
import com.example.carwithin.vendor.carlife.CarLifeLink
import com.example.carwithin.vendor.media.H264Decoder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.Executors

internal val carLifeFrameRates = listOf(20, 30, 60)
private const val DEFAULT_CARLIFE_FPS = 60

internal enum class CarLifeResolutionMode(val title: String, val note: String) {
    INSTRUMENT_PROPORTIONAL("车机等比高清", "默认·按当前仪表比例放大"),
    INSTRUMENT_SMOOTH("车机等比流畅", "低延迟，800MT-X 推荐"),
    PHONE_PROPORTIONAL("手机等比横屏", "按手机屏幕比例自动适配"),
    HD_1080("1920×1080", "16:9 1080p"),
    HD_900("1600×900", "16:9 超清"),
    HD_720("1280×720", "16:9 偏大字"),
    SD_480("848×480", "原版小屏大字"),
    MTX_NATIVE("仪表原生 448×736", "实验 · 减少缩放，部分车联组件可能不支持"),
}

private val DEFAULT_CARLIFE_RESOLUTION_MODE = CarLifeResolutionMode.INSTRUMENT_PROPORTIONAL

internal fun defaultCarLifeResolutionMode(model: InstrumentModel): CarLifeResolutionMode =
    if (model == InstrumentModel.CFMOTO_800MTX || model == InstrumentModel.TIANYING_TA150) CarLifeResolutionMode.INSTRUMENT_SMOOTH
    else DEFAULT_CARLIFE_RESOLUTION_MODE

/** TA150 为竖屏仪表：忽略其他车型留下的横屏画布选项，始终按竖屏比例请求 CarLife 画布。 */
internal fun portraitResolutionMode(model: InstrumentModel, mode: CarLifeResolutionMode): CarLifeResolutionMode =
    if (model == InstrumentModel.TIANYING_TA150 &&
        mode != CarLifeResolutionMode.INSTRUMENT_SMOOTH &&
        mode != CarLifeResolutionMode.INSTRUMENT_PROPORTIONAL) defaultCarLifeResolutionMode(model)
    else mode

internal fun resolutionPreference(model: InstrumentModel) =
    if (model == InstrumentModel.CFMOTO_800MTX) "carlife_resolution_mode_800mtx" else "carlife_resolution_mode"

internal fun CarLifeResolutionMode.availableFor(model: InstrumentModel) =
    this != CarLifeResolutionMode.MTX_NATIVE || model == InstrumentModel.CFMOTO_800MTX

internal fun savedResolution(model: InstrumentModel, saved: String?) =
    CarLifeResolutionMode.entries.firstOrNull { it.name == saved && it.availableFor(model) }
        ?: defaultCarLifeResolutionMode(model)

internal fun proportionalCanvasSize(
    sourceWidth: Int,
    sourceHeight: Int,
    forceLandscape: Boolean,
    maxLong: Int = 1920,
    maxShort: Int = 1080,
): Pair<Int, Int> {
    val rawW = sourceWidth.coerceAtLeast(1)
    val rawH = sourceHeight.coerceAtLeast(1)
    val (w, h) = if (forceLandscape && rawH > rawW) rawH to rawW else rawW to rawH
    val landscape = w >= h
    val limitW = if (landscape) maxLong else maxShort
    val limitH = if (landscape) maxShort else maxLong
    val scale = minOf(limitW.toDouble() / w, limitH.toDouble() / h)
    fun align8(value: Double, limit: Int): Int {
        val rounded = ((value / 8.0) + 0.5).toInt() * 8
        return rounded.coerceIn(320, limit and -8)
    }
    return align8(w * scale, limitW) to align8(h * scale, limitH)
}

internal fun resolveCarLifeCanvas(
    mode: CarLifeResolutionMode,
    model: InstrumentModel,
    phoneWidth: Int,
    phoneHeight: Int,
): Pair<Int, Int> {
    // TA150 竖屏仪表窗口本身就是 480×800：CarLife 画布直接按 1:1 请求，
    // 避免放大后再缩放、以及画布与帧比例不一致造成的黑边/半屏。
    if (model == InstrumentModel.TIANYING_TA150) return 480 to 800
    return when (mode) {
    CarLifeResolutionMode.PHONE_PROPORTIONAL ->
        proportionalCanvasSize(phoneWidth, phoneHeight, forceLandscape = true)
    CarLifeResolutionMode.INSTRUMENT_SMOOTH -> {
        val profile = model.profile
        if (profile != null) {
            val maxLong = maxOf(1104, maxOf(profile.width(), profile.height())).coerceAtMost(1920)
            val maxShort = maxOf(720, minOf(profile.width(), profile.height())).coerceAtMost(1080)
            proportionalCanvasSize(profile.width(), profile.height(), forceLandscape = false, maxLong = maxLong, maxShort = maxShort)
        } else proportionalCanvasSize(phoneWidth, phoneHeight, forceLandscape = true, maxLong = 1280, maxShort = 720)
    }
    CarLifeResolutionMode.INSTRUMENT_PROPORTIONAL -> {
        val profile = model.profile
        if (profile != null) proportionalCanvasSize(profile.width(), profile.height(), forceLandscape = false)
        else proportionalCanvasSize(phoneWidth, phoneHeight, forceLandscape = true)
    }
    CarLifeResolutionMode.MTX_NATIVE -> 448 to 736
    CarLifeResolutionMode.HD_1080 -> 1920 to 1080
    CarLifeResolutionMode.HD_900 -> 1600 to 900
    CarLifeResolutionMode.HD_720 -> 1280 to 720
    CarLifeResolutionMode.SD_480 -> InstrumentOutput.WIDTH to InstrumentOutput.HEIGHT
    }
}

internal fun browserCanvasSize(width: Int, height: Int, allowQhd: Boolean = true): Pair<Int, Int>? {
    if (width !in 320..8192 || height !in 320..8192) return null
    val scale = if (allowQhd) minOf(1.0, 2560.0 / width, 1440.0 / height)
        else minOf(1.0, 1920.0 / width, 1080.0 / height)
    val fittedWidth = (width * scale).toInt() and -2
    val fittedHeight = (height * scale).toInt() and -2
    return (fittedWidth to fittedHeight).takeIf { fittedWidth >= 320 && fittedHeight >= 320 }
}

internal data class ProjectionState(
    val source: String = "CarLife 未连接",
    val connection: String = "仪表未连接",
    val output: String = "投屏未开始",
    val peers: List<WifiP2pDevice> = emptyList(),
    val wakingVehicle: Boolean = false,
    val scanning: Boolean = false,
    val scanNotice: String? = null,
    val showAllBleDevices: Boolean = false,
    val existingPeer: Target? = null,
    val hotspot: Hotspot? = null,
    val lastReplyMs: Long = 0,
    val outputStartedMs: Long = 0,
    val testFinished: Boolean = false,
    val outputFailure: String? = null,
    val diagnostics: ProjectionDiagnostics = ProjectionDiagnostics(),
    val connected: Boolean = false,
    val connecting: Boolean = false,
    val carLifeRunning: Boolean = false,
    /** User tapped 启动本机 CarLife before P2P was connected; launch the host once the route is up. */
    val pendingCarLifeStart: Boolean = false,
    val pictureReady: Boolean = false,
    val honorStalled: Boolean = false,
    val honorRetrying: Boolean = false,
    /** Kept here rather than in the activity, which the system may recreate while the user is in the car host. */
    val fullAmapPending: Boolean = false,
    val width: Int = InstrumentOutput.WIDTH,
    val height: Int = InstrumentOutput.HEIGHT,
    val outputRunning: Boolean = false,
    val testPattern: Boolean = false,
    val fps: Int = DEFAULT_CARLIFE_FPS,
    val resolutionMode: CarLifeResolutionMode = DEFAULT_CARLIFE_RESOLUTION_MODE,
    val resolvedCanvasWidth: Int = InstrumentOutput.WIDTH,
    val resolvedCanvasHeight: Int = InstrumentOutput.HEIGHT,
    val model: InstrumentModel = InstrumentModel.BROWSER,
    val imported: VehicleProfile? = null,
    val logs: List<String> = emptyList(),
    val browserUrl: String? = null,
    val browserSound: Boolean = false,
    val browserPreset: BrowserPreset = BrowserPreset.AUTO,
    val browserViewport: Pair<Int, Int>? = null,
    val requestedBrowserSize: Pair<Int, Int>? = null,
    val browserVideo: String? = null,
    val browserFallback: Boolean = false,
    val receiveFps: Int? = null,
    val previewFps: Int? = null,
    val savedBrowserSize: Pair<Int, Int>? = null,
    val nextBrowserCanvas: Pair<Int, Int>? = null,
    val adjustedBrowserRequest: Pair<Int, Int>? = null,
    val browserLaunchPending: Boolean = false,
    val browserScreens: List<String> = emptyList(),
    val vehicleLabel: String = "",
    val thinkerRideDevice: ThinkerRideBle.Device? = null,
    val easyConnBleDevice: EasyConnBleLink.Device? = null,
    val eryaBleDevice: TianYin150BleLink.Device? = null,
)

class ProjectionService : Service() {
    internal inner class LocalBinder : Binder() {
        val service get() = this@ProjectionService
    }

    private val main = Handler(Looper.getMainLooper())
    private val receiver = Executors.newSingleThreadExecutor()
    private val sender = Executors.newSingleThreadExecutor()
    private val mutableState = MutableStateFlow(ProjectionState())
    internal val state = mutableState.asStateFlow()
    private val preview = VideoPreview()
    private val batteryPrefs by lazy { getSharedPreferences("bms_connection", MODE_PRIVATE) }
    private val batteryEnabledState by lazy { MutableStateFlow(batteryPrefs.getBoolean("enabled", false)) }
    internal val batteryEnabled get() = batteryEnabledState.asStateFlow()
    private val batteryDeviceState by lazy {
        val id = batteryPrefs.getString("id", null)
        val name = batteryPrefs.getString("name", null)
        val remembered = if (id != null && name != null) {
            RememberedBattery(id, name, batteryPrefs.getString("protocol", null))
        } else {
            getSharedPreferences("xiaoha_battery", MODE_PRIVATE).getString("device", null)
                ?.let { RememberedBattery("xiaoha/$it", it, null) }
        }
        MutableStateFlow(remembered)
    }
    internal val rememberedBattery get() = batteryDeviceState.asStateFlow()

    private val stopBatteryDiscoveryTask = Runnable { stopBatteryDiscovery() }
    private val recoverableBms = setOf(ReadOnlyBms.ANT.name, ReadOnlyBms.LUXING.name)
    private var antRetryDelay = 2000L
    private val retryAntBattery = Runnable { reconnectRememberedAnt() }

    private fun reconnectRememberedAnt() {
        val device = batteryDeviceState.value ?: return
        if (batteryEnabledState.value && device.protocol in recoverableBms) {
            if (device.protocol == ReadOnlyBms.LUXING.name) bms.rediscoverLuxing(device.id)
            else bms.reconnectAnt(device.id, device.name)
        }
    }

    internal fun resumeAntBattery() {
        main.removeCallbacks(retryAntBattery)
        antRetryDelay = 2000L
        reconnectRememberedAnt()
    }

    private fun scheduleAntRetry() {
        if (!batteryEnabledState.value || batteryDeviceState.value?.protocol !in recoverableBms) return
        main.removeCallbacks(retryAntBattery)
        main.postDelayed(retryAntBattery, antRetryDelay)
        antRetryDelay = (antRetryDelay * 2).coerceAtMost(30000L)
    }

    internal fun findBatteryDevices() {
        if (!batteryEnabledState.value) return
        main.removeCallbacks(retryAntBattery)
        bms.stopScan()
        bms.start()
        xiaoha.start()
        main.removeCallbacks(stopBatteryDiscoveryTask)
        main.postDelayed(stopBatteryDiscoveryTask, 15000)
    }

    internal fun stopBatteryDiscovery() {
        main.removeCallbacks(stopBatteryDiscoveryTask)
        bms.stopScan()
        if (batteryDeviceState.value?.id?.startsWith("xiaoha/") != true) xiaoha.stop(clearResults = false)
    }

    internal fun setBatteryReading(enabled: Boolean) {
        batteryPrefs.edit().putBoolean("enabled", enabled).apply()
        batteryEnabledState.value = enabled
        batteryCard.setReadingEnabled(enabled, batteryDeviceState.value?.name)
        if (!enabled) {
            main.removeCallbacks(retryAntBattery)
            main.removeCallbacks(stopBatteryDiscoveryTask)
            bms.stopScan()
            bms.disconnect()
            xiaoha.stop()
        }
    }

    internal fun rememberBattery(device: BmsDevice) {
        if (!batteryEnabledState.value || bms.state.value.devices.none { it.device.address == device.device.address }) return
        val saved = batteryDeviceState.value
        val trial = device.protocol.requiresTrial &&
            (saved?.id != device.device.address || saved.protocol != device.protocol.name)
        main.removeCallbacks(retryAntBattery)
        if (!trial) rememberBattery(RememberedBattery(device.device.address, device.label, device.protocol.name))
        xiaoha.stop()
        batteryCard.read(device.label, null)
        bms.connect(device, trial)
    }

    internal fun confirmTrialBoard() {
        val current = bms.state.value
        val id = current.address ?: return
        val name = current.connected ?: return
        if (!batteryEnabledState.value) return
        val protocol = bms.confirmTrial() ?: return
        rememberBattery(RememberedBattery(id, name, protocol.name))
        batteryCard.read(name, current.reading)
    }

    internal fun rememberXiaoha(identity: String) {
        rememberBattery(RememberedBattery("xiaoha/$identity", identity, null))
        bms.stopScan()
        bms.disconnect()
        batteryCard.read(identity, null)
        xiaoha.select(identity)
        xiaoha.start()
    }

    private fun rememberBattery(device: RememberedBattery) {
        main.removeCallbacks(retryAntBattery)
        antRetryDelay = 2000L
        batteryDeviceState.value = device
        batteryPrefs.edit().putString("id", device.id).putString("name", device.name)
            .putString("protocol", device.protocol).apply()
    }

    internal fun resumeRememberedBattery(): Boolean {
        val device = batteryDeviceState.value ?: return false
        if (!batteryEnabledState.value) return false
        if (device.protocol in recoverableBms) resumeAntBattery()
        else if (device.protocol == null) xiaoha.start()
        else bms.start { candidate ->
            if (candidate.device.address == device.id) {
                val saved = ReadOnlyBms.entries.firstOrNull { it.name == device.protocol }
                if (candidate.protocol == saved) rememberBattery(candidate)
                else if (candidate.sharedService && (saved == ReadOnlyBms.JBD || saved == ReadOnlyBms.TIANPOWER))
                    rememberBattery(candidate.copy(protocol = saved))
            }
        }
        return true
    }
    internal val batteryCard by lazy { BatteryCard(this, preview::setBatteryCard) }
    internal val batteryHistory by lazy { BatteryRideHistory(this) }
    internal val xiaoha: XiaohaBattery by lazy {
        XiaohaBattery(this) {
            val source = xiaoha.state.value
            val id = source.selected?.let { id -> "xiaoha/$id" }.orEmpty()
            if (batteryEnabledState.value && batteryDeviceState.value?.id == id) {
                batteryCard.read("小哈", it)
                batteryHistory.read(id, it)
            }
        }
    }
    internal val bms: BmsBattery by lazy {
        BmsBattery(this, ::scheduleAntRetry) {
            if (it != null && batteryDeviceState.value?.protocol in recoverableBms) {
                antRetryDelay = 2000L
            }
            val source = bms.state.value
            if (source.trial == null && batteryEnabledState.value && batteryDeviceState.value?.id == source.address) {
                batteryCard.read(source.connected.orEmpty(), it)
                batteryHistory.read(source.address.orEmpty(), it)
            }
        }
    }
    private var previewSurface: Surface? = null
    private lateinit var p2p: P2pController
    private lateinit var profileAp: ProfileApController
    internal lateinit var vehicleBle: NinebotVehicleBle
        private set
    internal val thinkerRideScanner by lazy { ThinkerRideBle.Scanner(this) }
    internal val easyConnBleScanner by lazy { EasyConnBleLink.Scanner(this) }
    private var easyConnBleLink: EasyConnBleLink? = null
    internal val eryaBleScanner by lazy { TianYin150BleLink.Scanner(this) }
    private var eryaBleLink: TianYin150BleLink? = null
    /** Host launch deferred until the Erya BLE provisioning finishes (needs a foreground app). */
    private var pendingHostLaunch: (() -> Unit)? = null
    private var route: P2pController.Route? = null
    private var apRoute = false
    private var yadeaApLink: YadeaApLink? = null
    private var yadeaApPending: YadeaApLink? = null
    private var yadeaApBusy = false
    private var yadeaApGeneration = 0
    private val yadeaCanvasLock = java.util.concurrent.locks.ReentrantLock()
    private val yadeaCanvasChanged = yadeaCanvasLock.newCondition()
    private var yadeaDisplayWidth = 0
    private var yadeaDisplayHeight = 0
    private var yadeaDisplayFps = 0
    private var yadeaCanvasSessionActive = false

    private fun beginYadeaCanvasSession() {
        yadeaCanvasLock.lock()
        try {
            yadeaDisplayWidth = 0
            yadeaDisplayHeight = 0
            yadeaDisplayFps = 0
            yadeaCanvasSessionActive = true
            yadeaCanvasChanged.signalAll()
        } finally {
            yadeaCanvasLock.unlock()
        }
    }

    private fun endYadeaCanvasSession() {
        yadeaCanvasLock.lock()
        try {
            yadeaCanvasSessionActive = false
            yadeaCanvasChanged.signalAll()
        } finally {
            yadeaCanvasLock.unlock()
        }
    }

    private fun noteYadeaDisplay(width: Int, height: Int, fps: Int) {
        if (width !in 16..3840 || height !in 16..2160) return
        yadeaCanvasLock.lock()
        try {
            yadeaDisplayWidth = width
            yadeaDisplayHeight = height
            if (fps > 0) yadeaDisplayFps = fps
            yadeaCanvasChanged.signalAll()
        } finally {
            yadeaCanvasLock.unlock()
        }
    }

    /**
     * 雅迪仪表会在握手时给出自己的显示窗口尺寸；5 寸仪表固定按 800×400 出图（见 MirrorSession.runYadea）。
     * 让 CarWith/CarLife 直接按该尺寸渲染，避免先请求 848×480 再缩放/加黑边。
     */
    private fun awaitYadeaCanvas(reqWidth: Int, reqHeight: Int, reqFps: Int): IntArray {
        val deadline = SystemClock.elapsedRealtime() + 4_000L
        yadeaCanvasLock.lock()
        try {
            while (yadeaDisplayWidth <= 0 && yadeaCanvasSessionActive) {
                val remain = deadline - SystemClock.elapsedRealtime()
                if (remain <= 0) break
                yadeaCanvasChanged.await(minOf(remain, 200L), java.util.concurrent.TimeUnit.MILLISECONDS)
            }
            val width = if (yadeaDisplayWidth > 0) yadeaDisplayWidth else reqWidth
            val height = if (yadeaDisplayHeight > 0) yadeaDisplayHeight else reqHeight
            // 雅迪仪表 0x20 握手里还给了出图帧率（5 寸为 10 FPS）。按它向 CarWith 请求，
            // 与 HyperCar/雅迪助手一致；请求 60 FPS 会让 CarWith 的编码/布局策略偏离仪表能力。
            val fps = if (yadeaDisplayFps > 0) yadeaDisplayFps.coerceIn(5, 60) else reqFps
            return intArrayOf(width, height, fps)
        } finally {
            yadeaCanvasLock.unlock()
        }
    }
    private var bypassApRoute = false
    private var pendingProfileApSave: Triple<String, PanelAp, String>? = null
    private var selectedAp: Hotspot? = null
    private var inspection = 0
    private var recoveryEpoch = 0
    private var lastProbeNotice = 0L
    private var retryUsed = false
    private var autoTried = false
    private var wakingTarget: Target? = null
    private val wakeTimeout = Runnable { cancelWake("唤醒超时，请确认车辆已上电") }
    private val scanTimeout = Runnable {
        val live = state.value
        stopDiscovery(if (live.discoveredTargets().any(live.model::acceptsPeer)) null
            else "附近未发现匹配的仪表，请确认仪表已开启互联")
    }
    private val checkSelectedAp = object : Runnable {
        override fun run() {
            val ap = selectedAp ?: return
            val now = selectedHotspot(state.value.model)
            // While the host is in front Android can redact the SSID even after
            // transport stops. Monitor the verified Network, but keep startOutput strict.
            if (!ap.sameNetwork(now, allowRedacted = true)) {
                record("仪表网络变化 · 可读取网络=${now != null} 标识可见=${now?.identity != null} 同一网络=${ap.route.network() == now?.route?.network()}")
                disconnect()
                mutableState.update { it.copy(connection = "热点已变化，请重新确认仪表网络") }
            } else main.postDelayed(this, 1500L)
        }
    }
    private var source: CarLifeSession? = null
    private var output: InstrumentOutput? = null
    private var browser: LanPreviewServer? = null
    @Volatile private var browserAvc: BrowserAvcFeed? = null
    private var browserUsesJpeg = false
    private var browserOwner = BrowserScreenOwner()
    private var rejectedCanvas: Pair<Int, Int>? = null
    private var deferBrowserResize = false
    private var wantedCanvas: Pair<Int, Int>? = null
    private var resizeTask: Runnable? = null
    private var lastResize = -10000L
    private var foreground = false
    private var autoOutput = false
    private var promptedForInstrument = false
    private val recovery = TransportRecovery()
    private var needsVehicleNavigation = false
    private var vehicleNavigationReady = false
    private var canReconnectVehicleWifi = false
    private var pendingVehicleTarget: Target? = null
    private val settings by lazy { getSharedPreferences("projection", MODE_PRIVATE) }

    override fun onCreate() {
        super.onCreate()

        val savedName = settings.getString("model", null)
        val savedModel = if (savedName == "PHONE") InstrumentModel.BROWSER
            else InstrumentModel.entries.find { it.name == savedName }
        val initialProfile = profiles().firstOrNull { it.id == settings.getString("selected_preset",null) }
        val initialModel = savedModel?.takeUnless { it == InstrumentModel.IMPORTED && initialProfile == null } ?: state.value.model
        // Preserve the old choice on upgrade only if the portrait bike was already selected.
        val key = resolutionPreference(initialModel)
        if (initialModel == InstrumentModel.CFMOTO_800MTX && !settings.contains(key)) {
            settings.getString("carlife_resolution_mode", null)?.let { settings.edit().putString(key, it).apply() }
        }
        val savedResMode = savedResolution(initialModel, settings.getString(key, null))
        val (phoneW, phoneH) = phoneScreenSize()
        val (canvasW, canvasH) = resolveCarLifeCanvas(savedResMode, initialModel, phoneW, phoneH)
        mutableState.update {
            it.copy(fps = settings.getInt("fps", DEFAULT_CARLIFE_FPS).takeIf { fps -> fps in carLifeFrameRates } ?: DEFAULT_CARLIFE_FPS,
                resolutionMode = savedResMode,
                resolvedCanvasWidth = canvasW,
                resolvedCanvasHeight = canvasH,
                model = initialModel, imported = initialProfile.takeIf { initialModel == InstrumentModel.IMPORTED }, browserScreens = savedBrowserScreens(),
                browserSound = settings.getBoolean("browser_sound", false),
                browserPreset = BrowserPreset.load(settings.getString("browser_preset", null)),
                savedBrowserSize = savedBrowserCanvas(settings.getString("browser_preferred_size", null)),
                showAllBleDevices = settings.getBoolean("show_all_ble_devices", false),
                vehicleLabel = settings.getString("vehicle_label", "").orEmpty(),
                thinkerRideDevice = savedThinkerRide(initialModel),
                easyConnBleDevice = savedEasyConnBle(initialModel),
                eryaBleDevice = settings.getString("erya_ble_address", null)?.let { address ->
                    TianYin150BleLink.Device(address, settings.getString("erya_ble_name", "仪表") ?: "仪表")
                })
        }
        vehicleBle = NinebotVehicleBle(this, ::record, ::vehicleNavigationChanged)
        vehicleBle.useSize(state.value.model)
        p2p = P2pController(this, object : P2pController.Listener {
            override fun log(message: String) = record(message)
            override fun peers(peers: List<WifiP2pDevice>) = mutableState.update { it.copy(peers = peers) }
            override fun route(next: P2pController.Route?) {
                if (apRoute || bypassApRoute || state.value.model.usesEasyConnBle || state.value.model.usesEryaBle || !state.value.model.isInstrument) return
                if (next != route) {
                    if (output != null && !intentionallyDisconnected) reportProblem("仪表网络已变化")
                    stopOutput()
                }
                val lost = route?.target()?.takeIf { next == null && !intentionallyDisconnected }
                if (lost != null) recoverLink(lost)
                intentionallyDisconnected = false
                route = next
                mutableState.update { it.copy(
                    connected = next != null, existingPeer = null, hotspot = null, testFinished = false,
                    connecting = false,
                    connection = next?.let { "P2P 已连接 · " + it.target().name() } ?: it.connection,
                    output = if (next == null && autoOutput) "等待连接仪表" else it.output,
                ) }
                if (next != null) {
                    if (state.value.model.canRememberPeer(next.target())) {
                        rememberPeer(next.target())
                        if (needsVehicleNavigation && vehicleNavigationReady && pendingVehicleTarget == next.target()) {
                            bindVehicleTarget(next.target())
                        }
                    }
                    pendingVehicleTarget = null
                    if (autoOutput) startOutput(false)
                }
            }
            override fun connectionStatus(message: String, connecting: Boolean) {
                if (wakingTarget != null && !connecting && route == null) cancelWake(message)
                if (state.value.scanning && message.startsWith("P2P 扫描失败")) stopDiscovery(message)
                if (apRoute || bypassApRoute || state.value.model.usesEasyConnBle || state.value.model.usesEryaBle || !state.value.model.isInstrument) return
                mutableState.update { it.copy(connection = message, connecting = connecting,
                    pendingCarLifeStart = if (!connecting && route == null) false else it.pendingCarLifeStart) }
            }
        })
        profileAp = ProfileApController(
            context = this,
            onLog = ::record,
            onStatus = { message, connecting ->
                if (!bypassApRoute || state.value.model != InstrumentModel.IMPORTED) return@ProfileApController
                mutableState.update {
                    it.copy(
                        connection = message,
                        connecting = connecting,
                        connected = route != null && !connecting,
                    )
                }
                if (!connecting && route == null) {
                    bypassApRoute = false
                    pendingProfileApSave = null
                }
            },
            onRoute = { next ->
                if (!bypassApRoute || state.value.model != InstrumentModel.IMPORTED) return@ProfileApController
                if (next != route) {
                    if (output != null && !intentionallyDisconnected) reportProblem("仪表网络已变化")
                    stopOutput()
                }
                route = next
                apRoute = next != null
                if (next == null) {
                    bypassApRoute = false
                    pendingProfileApSave = null
                } else {
                    pendingProfileApSave?.let { (presetId, ap, pass) ->
                        if (next.target().name() == ap.ssid && next.target().mac().equals(ap.bssid, true)) {
                            settings.edit()
                                .putString("profile_ap_ssid_$presetId", ap.ssid)
                                .putString("profile_ap_bssid_$presetId", next.target().mac())
                                .putString("profile_ap_pass_$presetId", pass)
                                .apply()
                        }
                    }
                    pendingProfileApSave = null
                }
                mutableState.update {
                    it.copy(
                        connected = next != null,
                        existingPeer = null,
                        hotspot = null,
                        testFinished = false,
                        connecting = false,
                        connection = next?.let { r ->
                            "已连接仪表热点 · ${r.target().name()} (${r.remote().hostAddress})"
                        } ?: it.connection,
                        output = if (next == null && autoOutput) "等待连接仪表" else it.output,
                    )
                }
                if (next != null && autoOutput) startOutput(false)
            },
        )
        val notifications = getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(NotificationChannel(CHANNEL, "投屏会话", NotificationManager.IMPORTANCE_LOW))
        batteryCard.setReadingEnabled(batteryEnabledState.value, batteryDeviceState.value?.name)
        if (batteryEnabledState.value && NinebotVehicleBle.permissions(true).all {
                checkSelfPermission(it) == android.content.pm.PackageManager.PERMISSION_GRANTED
            }) resumeRememberedBattery()
    }

    override fun onBind(intent: Intent): IBinder = LocalBinder()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            stopOutput()
            stopCarLife()
        }
        return START_NOT_STICKY
    }

    private var autoBlocked = false
    private var intentionallyDisconnected = false
    internal fun wakeEnabled(): Boolean {
        val key = vehicleTargetKey() ?: return false
        return state.value.model.supportsVehicleBle && pairedVehicleTarget() != null &&
            settings.getBoolean("wake_" + key, false)
    }

    internal fun setWakeEnabled(enabled: Boolean) {
        val key = vehicleTargetKey() ?: return
        if (!state.value.model.supportsVehicleBle || pairedVehicleTarget() == null) return
        settings.edit().putBoolean("wake_" + key, enabled).apply()
        autoTried = false
        if (!enabled) cancelWake()
    }

    private fun takeWake(): Target? {
        val target = wakingTarget ?: return null
        main.removeCallbacks(wakeTimeout)
        wakingTarget = null
        mutableState.update { it.copy(wakingVehicle = false) }
        return target
    }

    internal fun cancelWake(reason: String? = null) {
        if (takeWake() == null) return
        autoBlocked = true
        if (state.value.connecting) p2p.disconnect()
        vehicleBle.stopNavigation()
        mutableState.update { it.copy(scanNotice = reason) }
    }

    internal fun setAutomatic(enabled: Boolean) {
        if (!enabled) cancelWake()
        intentionallyDisconnected = false
        autoTried = false
        autoBlocked = false
        settings.edit().putBoolean("auto_start_" + state.value.model.name, enabled).apply()
    }

    internal fun automatic(model: InstrumentModel) = model.canProbe &&
        settings.getBoolean("auto_start_" + model.name, false)

    private fun boundPeer(model: InstrumentModel): Target? {
        val name = settings.getString("target_name_" + connectionKey(model), null) ?: return null
        val mac = settings.getString("target_mac_" + connectionKey(model), null) ?: return null
        return runCatching { Target(name, mac) }.getOrNull()
    }

    internal fun rememberedPeer(model: InstrumentModel = state.value.model): Target? =
        if (model.supportsVehicleBle && vehicleBle.state.value.saved != null) pairedVehicleTarget()
        else boundPeer(model)

    internal fun rememberedPeers(): List<Target> {
        val model = state.value.model
        val saved = settings.getStringSet("peers_" + connectionKey(model), emptySet()).orEmpty()
        val history = decodePeerHistory(saved)
        return (listOfNotNull(boundPeer(model)) + history).distinct().filter(model::acceptsPeer)
    }

    private fun rememberPeer(target: Target) {
        val key = connectionKey(state.value.model)
        val edit = settings.edit().putString("target_name_" + key, target.name())
            .putString("target_mac_" + key, target.mac())
        if (state.value.model.acceptsPeer(target)) {
            edit.putStringSet("peers_" + key, encodePeerHistory(rememberTarget(rememberedPeers(), target)))
        }
        edit.apply()
    }

    internal fun forgetPeer(target: Target) {
        val model = state.value.model
        if (!state.value.canChangeModel || route != null || state.value.connecting) return
        val key = connectionKey(model)
        val edit = settings.edit().putStringSet("peers_" + key, encodePeerHistory(rememberedPeers().filterNot { it == target }))
        if (boundPeer(model) == target) edit.remove("target_name_" + key).remove("target_mac_" + key)
        if (pairedVehicleTarget() == target) vehicleTargetKey()?.let { edit.remove(it + "_name").remove(it + "_mac").remove("wake_" + it) }
        edit.apply()
        autoBlocked = true
    }

    private fun recoverLink(lost: Target) {
        val model = state.value.model
        val session = source ?: return
        if (!autoOutput || retryUsed || !model.acceptsPeer(lost) || rememberedPeer() != lost) return
        retryUsed = true
        val epoch = ++recoveryEpoch
        val started = SystemClock.elapsedRealtime()
        val wifi = applicationContext.getSystemService(android.net.wifi.WifiManager::class.java)
        val recovery = object : Runnable {
            override fun run() {
                if (epoch != recoveryEpoch || source !== session || state.value.model != model || !autoOutput ||
                    route != null || state.value.connecting || rememberedPeer() != lost ||
                    (needsVehicleNavigation && !vehicleNavigationReady)) return
                val now = SystemClock.elapsedRealtime()
                when (peerRecoveryStep(started, now, p2p.enabledSince(), wifi?.isWifiEnabled == true)) {
                    PeerRecoveryStep.WAIT -> {
                        mutableState.update { it.copy(connection = "等待 Wi-Fi 直连恢复，稍后自动重连") }
                        main.postDelayed(this, 500)
                    }
                    PeerRecoveryStep.RECONNECT -> {
                        record("Wi-Fi 直连就绪，尝试恢复原仪表")
                        p2p.connect(lost, true)
                    }
                    PeerRecoveryStep.EXPIRED -> mutableState.update { it.copy(connection = "直连恢复超时，请手动重连仪表") }
                }
            }
        }
        main.postDelayed(recovery, 1800)
    }

    internal fun discoverNearby(manual: Boolean = false) {
        val live = state.value
        if (live.wakingVehicle || live.connecting || route != null || (!manual && source != null) || output != null) return
        stopDiscovery()
        if (manual) {
            p2p.stopScan()
            inspection++
        }
        mutableState.update { it.copy(scanning = true, scanNotice = null, peers = emptyList(), existingPeer = null) }
        main.postDelayed(scanTimeout, 10_000)
        p2p.inspect { existing ->
            if (!state.value.scanning || state.value.model != live.model || route != null || state.value.connecting) return@inspect
            if (existing != null) {
                mutableState.update { it.copy(existingPeer = existing) }
                stopDiscovery()
            } else p2p.scan()
        }
    }

    internal fun cancelDiscovery() {
        cancelWake()
        autoBlocked = true
        stopDiscovery()
        mutableState.update { it.copy(peers = emptyList(), scanNotice = null) }
    }

    internal fun stopDiscovery(notice: String? = null) {
        main.removeCallbacks(scanTimeout)
        if (!state.value.scanning) return
        p2p.stopScan()
        mutableState.update { it.copy(scanning = false, scanNotice = notice) }
    }

    internal fun connectAndLaunch(target: Target) {
        val live = state.value
        if (!live.model.acceptsPeer(target) || live.connected || live.connecting || live.carLifeRunning ||
            (live.existingPeer != null && live.existingPeer != target) ||
            (live.model.supportsVehicleBle && vehicleBle.state.value.saved != null && pairedVehicleTarget() != target)) return
        if (target !in live.discoveredTargets() && target != live.existingPeer && target !in rememberedPeers()) return
        stopDiscovery()
        autoTried = true
        p2p.connect(target, false, live.existingPeer == target)
        if (state.value.connecting) mutableState.update { it.copy(pendingCarLifeStart = true) }
    }

    internal fun rememberedAp(ap: Hotspot) = ap.identity != null &&
        ap.identity == settings.getString("hotspot_" + connectionKey(state.value.model), null)

    internal fun refreshHotspot() {
        val model = state.value.model
        if (!model.quickAp || route != null || state.value.connecting) return
        val ap = selectedHotspot(model)
        mutableState.update {
            if (it.hotspot != ap && ap != null && model.quickAddress(ap) != null)
                it.copy(hotspot = ap, connection = "已检测到当前热点")
            else it.copy(hotspot = ap)
        }
    }

    internal fun selectHomeAp(ap: Hotspot): Boolean {
        val address = state.value.model.quickAddress(ap) ?: return false
        if (route != null || state.value.connecting || state.value.carLifeRunning) return false
        stopDiscovery()
        connectInstrumentAp(ap, address)
        return selectedAp == ap && apRoute
    }

    /** 力刻档：用记住的 P2P 仪表直接发起连接/复用现有组，省去每次扫描再点选。 */
    internal fun connectRememberedPeer(launchWhenReady: Boolean = false): Boolean {
        val model = state.value.model
        if (model != InstrumentModel.LIKEMOTO || route != null || state.value.connecting) return false
        val target = boundPeer(model) ?: return false
        if (!model.matches(target.name())) return false
        p2p.connect(target, true)
        if (!state.value.connecting && route == null) return false
        mutableState.update { it.copy(pendingCarLifeStart = launchWhenReady) }
        return true
    }

    // Only opted-in presets may reconnect a previously confirmed peer.
    internal suspend fun instrumentReady(canInspect: Boolean): Boolean {
        val model = state.value.model
        if (!automatic(model) || source != null || output != null || state.value.connecting) return false
        val current = route
        if (current == null) {
            if (autoBlocked || wakingTarget != null) return false
            val peer = rememberedPeer(model)
            if (state.value.hotspot?.let(::rememberedAp) == true &&
                exactPeer(peer, state.value.existingPeer, state.value.discoveredTargets()) != null) return false
            if (canInspect && !autoTried && peer != null && model.acceptsPeer(peer) &&
                exactPeer(peer, state.value.existingPeer, state.value.discoveredTargets()) != null &&
                state.value.hotspot?.let(::rememberedAp) != true) {
                autoTried = true
                stopDiscovery()
                p2p.connect(peer, true, state.value.existingPeer == peer)
                return false
            }
            if (canInspect && peer != null) {
                val found = kotlinx.coroutines.CompletableDeferred<Target?>()
                p2p.inspect { found.complete(it) }
                val actual = kotlinx.coroutines.withTimeoutOrNull(1000) { found.await() }
                if (model != state.value.model || source != null || output != null || route != null ||
                    state.value.connecting || !automatic(model) || autoBlocked) return false
                if (!autoTried && found.isCompleted && actual == null && wakeEnabled() &&
                    !state.value.scanning && model.acceptsPeer(peer) && peer == pairedVehicleTarget()) {
                    // The rider opted in for this vehicle and size. Never substitute a global last peer.
                    autoTried = true
                    wakingTarget = peer
                    mutableState.update { it.copy(wakingVehicle = true, scanNotice = null) }
                    main.postDelayed(wakeTimeout, 40_000)
                    if (!vehicleBle.startNavigation()) cancelWake(vehicleBle.state.value.status)
                    return false
                }
                if (!autoTried && model == InstrumentModel.LIKEMOTO && found.isCompleted && actual == null && model.matches(peer.name())) {
                    autoTried = true
                    connectRememberedPeer()
                    return false
                }
                if (actual != null) {
                    if (actual == peer && (if (model.quickPeer) model.acceptsPeer(actual) else model.matches(actual.name()))) {
                        if (!autoTried) {
                            autoTried = true
                            stopDiscovery()
                            p2p.connect(peer, true, true)
                        }
                        return false
                    }
                }
            }
            val identity = settings.getString("hotspot_" + connectionKey(model), null)
            if (model.supportsAp && identity != null) {
                val ap = selectedHotspot(model)
                if (ap != null && ap.identity == identity && (!model.quickAp || model.quickAddress(ap) != null)) {
                    stopDiscovery()
                    connectInstrumentAp(ap, instrumentGateway())
                }
            }
            return false
        }
        if (autoBlocked || !apRoute && current.target() != rememberedPeer(model)) return false
        if (apRoute) {
            val saved = settings.getString("hotspot_" + connectionKey(model), null) ?: return false
            if (selectedHotspot(model)?.identity != saved) return false
        }
        val verified = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            verifyInstrument(model, current, packageName, this@ProjectionService) { reason ->
                val now = SystemClock.elapsedRealtime()
                if (now - lastProbeNotice >= 15_000L) {
                    lastProbeNotice = now
                    record(reason)
                }
            }
        }
        if (apRoute && selectedAp?.sameNetwork(selectedHotspot(model)) != true) return false
        if (!apRoute && current.target() != rememberedPeer(model)) return false
        if (verified && route === current && state.value.model == model && automatic(model) &&
            !autoBlocked && source == null && output == null && !state.value.connecting) {
            autoBlocked = true
            return true
        }
        return false
    }

    internal fun scan() {
        if (!state.value.model.supportsPeer || route != null || state.value.connecting) return
        inspectConnections {
            if (state.value.existingPeer == null && !state.value.connecting && route == null) p2p.scan()
        }
    }

    internal fun setShowAllBleDevices(enabled: Boolean) {
        settings.edit().putBoolean("show_all_ble_devices", enabled).apply()
        mutableState.update { it.copy(showAllBleDevices = enabled) }
    }

    internal fun connectConfirmedPeer(model: InstrumentModel, peer: Target) {
        val live = state.value
        if (route != null || model != live.model || !live.canManuallySelect(peer)) return
        recoveryEpoch++
        if (model.supportsVehicleBle && vehicleBle.state.value.saved != null &&
            pairedVehicleTarget()?.let { it != peer } == true) {
            mutableState.update { it.copy(connection = "与已配对车辆不符，请先在车辆配对中核对仪表") }
            return
        }
        stopDiscovery()
        if (needsVehicleNavigation && vehicleNavigationReady) pendingVehicleTarget = peer
        p2p.connect(peer, false, live.existingPeer == peer)
    }

    internal fun profiles(): List<VehicleProfile> = settings.all.mapNotNull { (key,value) ->
        if (!key.startsWith("external_preset_") || value !is String) null
        else runCatching { readVehicleProfiles(value).single() }.getOrNull()
    }.sortedBy { it.name }

    internal fun saveProfiles(items: List<VehicleProfile>) {
        val old = profiles().associateBy { it.id }
        require((old.keys + items.map { it.id }).size <= 48 && state.value.canChangeModel)
        val edit = settings.edit()
        items.forEach {
            require((old[it.id]?.revision ?: 0) <= it.revision)
            if (old[it.id]?.raw?.toString() != it.raw.toString()) {
                edit.remove("profile_ap_ssid_" + it.id)
                    .remove("profile_ap_bssid_" + it.id)
                    .remove("profile_ap_pass_" + it.id)
            }
            edit.putString("external_preset_" + it.id,it.raw.toString())
        }
        edit.apply()
        selectModel(InstrumentModel.IMPORTED,items.first())
    }

    internal fun removeProfile(item: VehicleProfile) {
        if (!state.value.canChangeModel) return
        if (state.value.imported?.id == item.id) selectModel(InstrumentModel.BROWSER)
        forgetProfileAp(item.id)
        settings.edit().remove("external_preset_" + item.id).apply()
    }

    internal fun recentTargets(): List<String> =
        settings.getString("recent_projection_targets", null)?.split('\n').orEmpty()

    internal fun selectModel(model: InstrumentModel, imported: VehicleProfile? = null) {
        if (source != null || output != null || !state.value.canChangeModel) return
        if ((model == InstrumentModel.IMPORTED) != (imported != null)) return
        if (state.value.model == model && state.value.imported == imported) return
        autoTried = false
        autoOutput = false
        endVehicleNavigation()
        if (state.value.model.supportsVehicleBle) vehicleBle.cancelPairing()
        disconnect()
        autoBlocked = false
        if (state.value.model.usesEasyConnBle) easyConnBleScanner.stop()
        if (state.value.model.usesEryaBle) eryaBleScanner.stop()
        if (state.value.model.usesThinkerRide) thinkerRideScanner.clear()
        val mode = savedResolution(model, settings.getString(resolutionPreference(model), null))
        if (model == InstrumentModel.CFMOTO_800MTX) {
            settings.edit().putString(resolutionPreference(model), mode.name).apply()
        }
        val (canvasW, canvasH) = resolvedCanvasFor(mode, model)
        mutableState.update {
            it.copy(model = model, imported = imported, thinkerRideDevice = savedThinkerRide(model),
                easyConnBleDevice = savedEasyConnBle(model), diagnostics = ProjectionDiagnostics(), resolutionMode = mode, resolvedCanvasWidth = canvasW, resolvedCanvasHeight = canvasH,
                peers = emptyList(), scanNotice = null, existingPeer = null, hotspot = null, connecting = false, connected = false,
                lastReplyMs = 0, outputFailure = null, testFinished = false, connection = "仪表未连接", output = "投屏未开始")
        }
        vehicleBle.useSize(model)
        val recent = updateRecentTargets(recentTargets(), targetKey(model, imported))
        settings.edit().putString("model", model.name).putString("selected_preset", imported?.id)
            .putString("recent_projection_targets", recent.joinToString("\n")).apply()
    }

    internal fun eryaPorts(model: InstrumentModel): EryaPorts =
        EryaPorts.parse(settings.getString("erya_ports_" + model.name, null)) ?: EryaPorts()

    internal fun saveEryaPorts(model: InstrumentModel, ports: EryaPorts) {
        if (model == state.value.model && model.profile?.erya() == true && state.value.canChangeModel)
            settings.edit().putString("erya_ports_" + model.name, ports.encode()).apply()
    }

    private fun savedEasyConnBle(model: InstrumentModel): EasyConnBleLink.Device? {
        if (!model.usesEasyConnBle) return null
        val key = model.easyConnBleKey
        val address = settings.getString(key + "_address", null) ?: return null
        return EasyConnBleLink.Device(address, settings.getString(key + "_name", null) ?: "EasyConn")
    }

    private fun savedThinkerRide(model: InstrumentModel): ThinkerRideBle.Device? {
        if (!model.usesThinkerRide) return null
        val key = model.thinkerRideKey
        val address = settings.getString(key + "_address", null) ?: return null
        return ThinkerRideBle.Device(address, settings.getString(key + "_name", null) ?: "ThinkerRide")
    }

    internal fun scanThinkerRide() {
        if (state.value.model.usesThinkerRide && output == null) thinkerRideScanner.start(state.value.model.profile?.kove24() == true)
    }

    internal fun selectThinkerRideDevice(device: ThinkerRideBle.Device) {
        if (!state.value.model.usesThinkerRide || output != null || device !in thinkerRideScanner.state.value.devices) return
        thinkerRideScanner.stop()
        val key = state.value.model.thinkerRideKey
        settings.edit().putString(key + "_address", device.address).putString(key + "_name", device.name).apply()
        mutableState.update { it.copy(thinkerRideDevice = device) }
        if (autoOutput) prepareInstrument(canReconnectVehicleWifi)
    }

    internal fun scanEasyConnBle(includeAllNamed: Boolean = false) {
        if (state.value.model.usesEasyConnBle && !state.value.connecting && !state.value.connected) {
            easyConnBleScanner.start(includeAllNamed)
        }
    }

    internal fun connectEasyConnBle(device: EasyConnBleLink.Device) {
        if (!state.value.model.usesEasyConnBle || state.value.connecting || route != null) return
        easyConnBleScanner.stop()
        val key = state.value.model.easyConnBleKey
        settings.edit()
            .putString(key + "_address", device.address)
            .putString(key + "_name", device.name)
            .apply()
        val phoneId = settings.getString("easyconn_ble_phone_id", null)
            ?: java.util.UUID.randomUUID().toString().also { id ->
                settings.edit().putString("easyconn_ble_phone_id", id).apply()
            }
        mutableState.update { it.copy(easyConnBleDevice = device, connecting = true, connected = false) }
        easyConnBleLink?.close()
        lateinit var link: EasyConnBleLink
        link = EasyConnBleLink(
            model = state.value.model,
            context = applicationContext,
            device = device,
            phoneId = phoneId,
            onStatus = { message, connecting ->
                if (easyConnBleLink === link) {
                    mutableState.update { it.copy(connection = message, connecting = connecting) }
                }
            },
            onLog = ::record,
            onRoute = { next ->
                if (easyConnBleLink !== link) return@EasyConnBleLink
                if (next != route) {
                    if (output != null && !intentionallyDisconnected) reportProblem("仪表网络已变化")
                    stopOutput()
                }
                apRoute = false
                route = next
                mutableState.update {
                    it.copy(
                        connected = true,
                        connecting = false,
                        connection = "已连接 ${device.name} (${next.remote().hostAddress})",
                    )
                }
                if (autoOutput) startOutput(false)
            },
            onFailed = { reason ->
                if (easyConnBleLink !== link) return@EasyConnBleLink
                easyConnBleLink = null
                stopOutput()
                route = null
                mutableState.update {
                    it.copy(
                        connected = false,
                        connecting = false,
                        connection = reason,
                        output = if (autoOutput) "等待连接仪表" else it.output,
                    )
                }
            },
        )
        easyConnBleLink = link
        link.start()
    }

    internal fun scanEryaBle(includeAllNamed: Boolean = false) {
        if (state.value.model.usesEryaBle && !state.value.connecting && !state.value.connected) {
            eryaBleScanner.start(includeAllNamed)
        }
    }

    internal fun setPendingHostLaunch(action: (() -> Unit)?) {
        pendingHostLaunch = action
    }

    private fun launchPendingHost() {
        val action = pendingHostLaunch ?: return
        pendingHostLaunch = null
        action()
    }

    internal fun connectEryaBle(device: TianYin150BleLink.Device) {
        if (!state.value.model.usesEryaBle || state.value.connecting || route != null) return
        eryaBleScanner.stop()
        settings.edit()
            .putString("erya_ble_address", device.address)
            .putString("erya_ble_name", device.name)
            .apply()
        mutableState.update { it.copy(eryaBleDevice = device, connecting = true, connected = false) }
        eryaBleLink?.close()
        lateinit var link: TianYin150BleLink
        link = TianYin150BleLink(
            context = applicationContext,
            device = device,
            onStatus = { message, connecting ->
                if (eryaBleLink === link) {
                    mutableState.update { it.copy(connection = message, connecting = connecting) }
                }
            },
            onLog = ::record,
            onRoute = { next ->
                if (eryaBleLink !== link) return@TianYin150BleLink
                if (next != route) stopOutput()
                apRoute = false
                route = next
                mutableState.update {
                    it.copy(
                        connected = true,
                        connecting = false,
                        connection = "已连接 ${device.name} (${next.remote().hostAddress})",
                    )
                }
                if (autoOutput) startOutput(false)
                launchPendingHost()
            },
            onFailed = { reason ->
                if (eryaBleLink !== link) return@TianYin150BleLink
                eryaBleLink = null
                pendingHostLaunch = null
                stopOutput()
                route = null
                mutableState.update {
                    it.copy(
                        connected = false,
                        connecting = false,
                        connection = reason,
                        output = if (autoOutput) "等待连接仪表" else it.output,
                    )
                }
            },
        )
        eryaBleLink = link
        link.start()
    }

    internal fun connect(device: WifiP2pDevice) {
        val current = state.value
        if (route != null || current.connecting || !current.model.matchesP2p(device.deviceName, false)) return
        runCatching { Target(device.deviceName.orEmpty(), device.deviceAddress.orEmpty()) }
            .onSuccess {
                if (needsVehicleNavigation && vehicleNavigationReady) pendingVehicleTarget = it
                p2p.connect(it, false)
            }
            .onFailure { record("设备缺少完整名称或地址") }
    }

    internal fun reusePeer(peer: Target) {
        val current = state.value
        if (route != null || current.connecting || current.existingPeer != peer ||
            !current.model.matchesP2p(peer.name(), false)) return
        if (needsVehicleNavigation && vehicleNavigationReady) pendingVehicleTarget = peer
        p2p.connect(peer, false, true)
    }

    internal fun disconnect() {
        recoveryEpoch++
        cancelWake()
        stopDiscovery()
        main.removeCallbacks(checkSelectedAp)
        intentionallyDisconnected = route != null && !apRoute
        autoBlocked = true
        inspection++
        selectedAp = null
        pendingVehicleTarget = null
        mutableState.update { it.copy(existingPeer = null, hotspot = null, peers = emptyList(), testFinished = false, outputFailure = null, pendingCarLifeStart = false) }
        val eryaLink = eryaBleLink
        if (eryaLink != null) {
            eryaBleLink = null
            pendingHostLaunch = null
            eryaLink.close()
            stopOutput()
            apRoute = false
            route = null
            mutableState.update { it.copy(connected = false, connecting = false, connection = "仪表未连接") }
            return
        }
        val bleLink = easyConnBleLink
        if (bleLink != null) {
            easyConnBleLink = null
            bleLink.close()
            stopOutput()
            apRoute = false
            route = null
            mutableState.update { it.copy(connected = false, connecting = false, connection = "仪表未连接") }
            return
        }
        if (bypassApRoute || profileAp.isActive) {
            pendingProfileApSave = null
            stopOutput()
            bypassApRoute = false
            apRoute = false
            route = null
            profileAp.disconnect()
            mutableState.update { it.copy(connected = false, connecting = false, connection = "仪表未连接") }
            return
        }
        if (!apRoute) {
            if (yadeaApBusy || yadeaApPending != null) {
                yadeaApBusy = false
                yadeaApGeneration++
                val pending = yadeaApPending
                yadeaApPending = null
                runCatching { pending?.close() }
                mutableState.update { it.copy(connecting = false, connection = "仪表未连接") }
            }
            p2p.disconnect()
            return
        }
        closeYadeaApLink()
        yadeaApBusy = false
        stopOutput()
        apRoute = false
        route = null
        mutableState.update { it.copy(connected = false, connection = "仪表未连接") }
    }

    internal fun rememberedProfileAp(presetId: String): Pair<PanelAp, String>? {
        val ssid = settings.getString("profile_ap_ssid_$presetId", null) ?: return null
        val bssid = settings.getString("profile_ap_bssid_$presetId", null) ?: return null
        val pass = settings.getString("profile_ap_pass_$presetId", null) ?: return null
        if (!validWpa2(pass) || runCatching { Target(ssid, bssid) }.isFailure) return null
        return PanelAp(ssid, bssid) to pass
    }

    internal fun forgetProfileAp(presetId: String) {
        settings.edit()
            .remove("profile_ap_ssid_$presetId")
            .remove("profile_ap_bssid_$presetId")
            .remove("profile_ap_pass_$presetId")
            .apply()
    }

    internal fun connectProfileAp(ap: PanelAp, passphrase: String, remember: Boolean = true) {
        val current = state.value
        val preset = current.imported
        if (current.model != InstrumentModel.IMPORTED || preset?.rules == null || route != null || current.connecting) return
        val wanted = runCatching { Target(ap.ssid, ap.bssid) }.getOrNull()
        if (wanted == null) {
            mutableState.update { it.copy(connection = "仪表热点名称或 BSSID 无效") }
            return
        }
        if (preset.wifi?.matchesHotspot(wanted.name(), wanted.mac()) == false) {
            mutableState.update { it.copy(connection = "热点与当前车型预设的配网信息不匹配") }
            return
        }
        if (!validWpa2(passphrase)) {
            mutableState.update { it.copy(connection = "Wi-Fi 密码须为 8–63 位可见 ASCII 字符") }
            return
        }
        inspection++
        p2p.disconnect()
        selectedAp = null
        apRoute = false
        bypassApRoute = true
        if (!remember) forgetProfileAp(preset.id)
        pendingProfileApSave = if (remember) Triple(preset.id, PanelAp(wanted.name(), wanted.mac()), passphrase) else null
        mutableState.update { it.copy(existingPeer = null, hotspot = null, connecting = true, connected = false) }
        profileAp.connect(wanted, passphrase, preset.address)
    }

    internal fun connectRc401(address: String) {
        if (state.value.model != InstrumentModel.ZONGSHEN_RC401 || route != null) return
        val target = Rc401Hotspot.route(this, address)
        if (target == null) {
            mutableState.update { it.copy(connection = "请检查本机热点和仪表 IPv4 地址") }
            return
        }
        apRoute = true
        route = target
        mutableState.update { it.copy(connected = true, connection = "已选择热点仪表 · $address") }
        if (autoOutput) startOutput(false)
    }

    private fun connectionKey(model: InstrumentModel): String {
        if (model != InstrumentModel.IMPORTED) return model.name
        // A replaced profile, even at the same revision, needs fresh confirmation.
        val raw = requireNotNull(state.value.imported).raw.toString()
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(raw.toByteArray())
        return "IMPORTED_" + android.util.Base64.encodeToString(digest, android.util.Base64.NO_WRAP)
    }

    private fun selectedHotspot(model: InstrumentModel): Hotspot? {
        val declared = if (model == InstrumentModel.IMPORTED)
            state.value.imported?.takeIf { it.rules != null }?.address ?: return null
        else null
        val hotspot = currentHotspot(model, declared, instrumentGateway()) ?: return null
        val wifi = if (model == InstrumentModel.IMPORTED) state.value.imported?.wifi else null
        return hotspot.takeIf { wifi == null || wifi.matchesHotspot(it.ssid, it.bssid) }
    }

    internal fun instrumentGateway(): String {
        val model = state.value.model
        return settings.getString("gateway_" + model.name, model.apGateway).orEmpty()
    }

    internal fun inspectConnections(tryRememberedAp: Boolean = false, onChecked: (() -> Unit)? = null) {
        val model = state.value.model
        if ((!model.supportsPeer && !model.supportsAp) || route != null || state.value.connecting) return
        val id = ++inspection
        val ap = selectedHotspot(model)
        mutableState.update { it.copy(existingPeer = null, hotspot = ap) }
        fun checked(peer: Target?) {
            if (id != inspection || state.value.model != model || route != null || state.value.connecting) return
            mutableState.update { it.copy(existingPeer = peer) }
            val remembered = settings.getString("hotspot_" + connectionKey(model), null)
            if (tryRememberedAp && autoOutput && (peer == null || peer != rememberedPeer(model)) && ap != null &&
                (!model.quickAp || model.quickAddress(ap) != null) &&
                remembered != null && remembered == ap.identity) {
                connectInstrumentAp(ap, instrumentGateway())
            } else onChecked?.invoke()
        }
        if (model.supportsPeer) p2p.inspect { checked(it) } else checked(null)
    }

    internal fun connectInstrumentAp(expected: Hotspot?, gatewayOverride: String? = null) {
        val model = state.value.model
        if (!model.supportsAp || route != null || state.value.connecting) return
        val ap = selectedHotspot(model)
        val address = gatewayOverride ?: instrumentGateway()
        val problem = when {
            ap == null -> "未检测到可用的仪表热点，请检查系统 Wi-Fi 和仪表地址"
            !ap.sameNetwork(expected) -> "当前网络已改变，请重新核对热点"
            model.usesNamedAp && ap.ssid == null -> "无法读取热点名，请检查精确位置权限和系统定位开关"
            model.usesNamedAp && !model.matches(ap.ssid) -> "热点名称与所选仪表不符，请核对车型和网络"
            (model.profile?.isZeeho() == true || model.apOnly || model == InstrumentModel.WUYANG_NWT150_COMPAT || model == InstrumentModel.CFMOTO_800NK_STANDARD) && ap.route.target() == null -> "无法验证热点身份，请检查定位权限"
            !model.acceptsHotspot(ap.ssid, ap.gateway, address) -> "网关不匹配，请核对当前 Wi-Fi 和仪表地址"
            else -> null
        }
        if (ap == null || problem != null) {
            mutableState.update { it.copy(connection = problem.orEmpty(), hotspot = ap) }
            return
        }
        inspection++
        p2p.disconnect()
        settings.edit().apply {
            if (model.usesManualGateway) putString("gateway_" + model.name, address)
            ap.identity?.let { putString("hotspot_" + connectionKey(model), it) }
        }.apply()
        apRoute = true
        selectedAp = ap
        main.removeCallbacks(checkSelectedAp)
        main.postDelayed(checkSelectedAp, 1500L)
        route = ap.route
        mutableState.update { it.copy(connected = true, existingPeer = null, hotspot = null,
            connection = "已选择仪表热点 · " + ap.label) }
        if (autoOutput) startOutput(false)
    }

    /** 扫描当前雅迪仪表热点（YD…ICM），按热点名称与 BSSID 推算密码后自动连接。 */
    internal fun connectYadeaApAuto() {
        if (state.value.model != InstrumentModel.YADEA) return
        if (route != null || state.value.connecting || yadeaApBusy) return
        val blocked = YadeaAp.blockReason(this)
        if (blocked != null) {
            mutableState.update { it.copy(connection = blocked) }
            record(blocked)
            return
        }
        val generation = ++yadeaApGeneration
        yadeaApBusy = true
        mutableState.update { it.copy(connecting = true, connection = "正在扫描雅迪仪表热点…", output = if (autoOutput) "正在扫描雅迪仪表热点…" else it.output) }
        record("雅迪 AP：正在扫描名称以 YD 开头、ICM 结尾的仪表热点…")
        val link = YadeaApLink(applicationContext) { lost ->
            main.post {
                if (route?.network() === lost) {
                    record("雅迪仪表热点已断开")
                    yadeaApLink = null
                    if (apRoute) {
                        yadeaApBusy = false
                        disconnect()
                    }
                }
            }
        }
        yadeaApPending = link
        Thread({
            try {
                val candidates = link.scan { found ->
                    if (found.isNotEmpty()) {
                        record("雅迪 AP：扫描到 " + found.joinToString("、") { "${it.ssid}（${it.bssid}）" })
                    }
                }
                if (candidates.isEmpty()) {
                    throw IOException("未发现雅迪仪表热点，请确认仪表热点已开启并靠近仪表后重试")
                }
                val candidate = candidates.first()
                record("雅迪 AP：选择 ${candidate.ssid}（${candidate.bssid}，${candidate.rssi} dBm），正在推算密码并直连…")
                val network = link.connect(candidate.ssid, candidate.password, candidate.bssid)
                val target = link.routeFor(network)
                main.post {
                    if (generation != yadeaApGeneration) {
                        runCatching { link.close() }
                        return@post
                    }
                    if (yadeaApPending === link) yadeaApPending = null
                    if (state.value.model != InstrumentModel.YADEA || route != null || !yadeaApBusy) {
                        runCatching { link.close() }
                        yadeaApBusy = false
                        mutableState.update { it.copy(connecting = false) }
                        return@post
                    }
                    yadeaApLink = link
                    apRoute = true
                    route = target
                    yadeaApBusy = false
                    mutableState.update { it.copy(connected = true, connecting = false, connection = "已连接雅迪仪表热点 · AP") }
                    record("雅迪 AP：已连接 ${candidate.ssid}（密码由热点名称与 BSSID 推算），仪表地址 ${target.remote().hostAddress}")
                    if (autoOutput) startOutput(false)
                }
            } catch (error: Exception) {
                runCatching { link.close() }
                val reason = "雅迪 AP 连接失败：" + (error.message ?: error.javaClass.simpleName)
                main.post {
                    if (generation != yadeaApGeneration) return@post
                    if (yadeaApPending === link) yadeaApPending = null
                    record(reason)
                    mutableState.update {
                        it.copy(connecting = false, connection = reason, output = if (autoOutput) reason else it.output)
                    }
                    yadeaApBusy = false
                }
            }
        }, "yadea-ap-auto").start()
    }

    private fun closeYadeaApLink() {
        yadeaApGeneration++
        val link = yadeaApLink
        yadeaApLink = null
        runCatching { link?.close() }
        val pending = yadeaApPending
        yadeaApPending = null
        runCatching { pending?.close() }
    }

    /** CarWith 按车机标识保存横竖屏/分辨率设置，固定标识才能让设置稳定复用。 */
    private fun carLifeReceiverId(): String = "receiver_id_" + state.value.model.name

    private fun vehicleTargetKey(): String? = vehicleBle.state.value.saved?.let {
        "vehicle_route_${it.address}_${state.value.model.name}"
    }

    internal fun pairedVehicleTarget(): Target? {
        val key = vehicleTargetKey() ?: return null
        val name = settings.getString(key + "_name", null) ?: return null
        val mac = settings.getString(key + "_mac", null) ?: return null
        return runCatching { Target(name, mac) }.getOrNull()
    }

    internal fun bindConnectedVehicleTarget() {
        val active = route?.target() ?: return
        if (!state.value.model.supportsVehicleBle || source != null) return
        bindVehicleTarget(active)
        record("已为当前车辆保存仪表 ${active.name()}")
    }

    private fun bindVehicleTarget(target: Target) {
        val key = vehicleTargetKey() ?: return
        val edit = settings.edit().putString(key + "_name", target.name()).putString(key + "_mac", target.mac())
        if (pairedVehicleTarget() != target) edit.remove("wake_" + key)
        edit.apply()
    }

    internal fun selectSound(browser: Boolean) {
        if (source != null) return
        settings.edit().putBoolean("browser_sound", browser).apply()
        mutableState.update { it.copy(browserSound = browser) }
    }

    internal fun selectFps(fps: Int) {
        if (source != null || output != null || fps !in carLifeFrameRates) return
        mutableState.update { it.copy(fps = fps) }
        settings.edit().putInt("fps", fps).apply()
    }

    internal fun selectResolutionMode(mode: CarLifeResolutionMode) {
        if (source != null || output != null || !mode.availableFor(state.value.model)) return
        val (phoneW, phoneH) = phoneScreenSize()
        val (canvasW, canvasH) = resolveCarLifeCanvas(mode, state.value.model, phoneW, phoneH)
        mutableState.update {
            it.copy(resolutionMode = mode, resolvedCanvasWidth = canvasW, resolvedCanvasHeight = canvasH)
        }
        settings.edit().putString(resolutionPreference(state.value.model), mode.name).apply()
    }

    internal fun resolvedCanvasFor(mode: CarLifeResolutionMode, model: InstrumentModel = state.value.model): Pair<Int, Int> {
        val (phoneW, phoneH) = phoneScreenSize()
        return resolveCarLifeCanvas(mode, model, phoneW, phoneH)
    }

    private fun phoneScreenSize(): Pair<Int, Int> {
        val wm = getSystemService(android.view.WindowManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && wm != null) {
            val bounds = wm.maximumWindowMetrics.bounds
            if (bounds.width() > 0 && bounds.height() > 0) return bounds.width() to bounds.height()
        }
        val dm = resources.displayMetrics
        return dm.widthPixels.coerceAtLeast(1) to dm.heightPixels.coerceAtLeast(1)
    }

    internal fun displayArea(model: InstrumentModel) =
        (state.value.imported?.profile?.takeIf { model == InstrumentModel.IMPORTED } ?: requireNotNull(model.profile)).let { profile ->
            val saved = settings.getString("output_area_" + (if (model == InstrumentModel.IMPORTED) state.value.imported?.id else model.name), null)
            (if (saved == null) defaultOutputDisplayArea(model) else OutputDisplayArea.decode(saved))
                .bounded(profile.width(), profile.height())
        }

    internal fun saveDisplayArea(model: InstrumentModel, area: OutputDisplayArea) {
        if (output != null || state.value.model != model) return
        val profile = state.value.imported?.profile ?: model.profile ?: return
        val bounded = area.bounded(profile.width(), profile.height())
        settings.edit().putString("output_area_" + (if (model == InstrumentModel.IMPORTED) state.value.imported?.id else model.name), bounded.encode()).apply()
    }

    internal fun cancelPendingCarLifeStart() {
        mutableState.update { it.copy(pendingCarLifeStart = false) }
    }

    internal fun startCarLife(
        withInstrument: Boolean = false,
        canReconnect: Boolean = false,
        host: LocalCarLifeHost? = null,
    ): Boolean {
        if (source != null || (withInstrument && host == null)) return false
        if (!withInstrument) cancelWake()
        stopDiscovery()
        retryUsed = false
        if (state.value.testPattern) stopOutput()
        keepRunning()
        rejectedCanvas = null
        mutableState.update { it.copy(pendingCarLifeStart = false) }
        wantedCanvas = null
        lastResize = -10000L
        mutableState.update { it.copy(diagnostics = ProjectionDiagnostics(host)) }
        autoOutput = withInstrument && state.value.model.isInstrument
        promptedForInstrument = false
        val retryStarterRestart = host == LocalCarLifeHost.BAIDU_CARLIFE && Build.MANUFACTURER.equals("samsung", ignoreCase = true)
        connectCarLifeSource(host, retryStarterRestart)
        if (autoOutput) beginInstrument(canReconnect)
        return true
    }

    internal fun resumeOutput(canReconnect: Boolean) {
        if (source == null || route == null || output != null || !state.value.model.isInstrument) return
        if (needsVehicleNavigation && (vehicleNavigationReady || vehicleBle.state.value.busy)) {
            startOutput(false)
            return
        }
        autoOutput = true
        beginInstrument(canReconnect)
    }

    private fun beginInstrument(canReconnect: Boolean) {
        recovery.reset()
        needsVehicleNavigation = state.value.model.supportsVehicleBle && vehicleBle.state.value.saved != null
        vehicleNavigationReady = false
        canReconnectVehicleWifi = canReconnect
        pendingVehicleTarget = null
        val awake = takeWake()
        if (awake != null && awake == pairedVehicleTarget() && route?.target() == awake && needsVehicleNavigation) {
            vehicleNavigationReady = true
            prepareInstrument(canReconnect)
        } else if (needsVehicleNavigation) {
            if (vehicleBle.startNavigation()) mutableState.update { it.copy(output = "正在通过蓝牙唤醒九号仪表…") }
            else mutableState.update { it.copy(output = vehicleBle.state.value.status) }
        } else prepareInstrument(canReconnect)
    }

    private fun canvasKey(host: LocalCarLifeHost?): String? {
        val model = state.value.model
        if (model == InstrumentModel.IMPORTED || host != LocalCarLifeHost.BAIDU_CARLIFE || !model.isInstrument ||
            model == InstrumentModel.CFMOTO_800MTX ||
            getSharedPreferences("android_navigation", MODE_PRIVATE).getBoolean("full_amap", false)) return null
        val key = "instrument_canvas_" + model.name + "_" + displayArea(model).encode()
        if (model != InstrumentModel.CFMOTO_800NK_STANDARD) return key
        // A different 800NK panel may negotiate a different size. Never reuse an unbound canvas.
        val peer = route?.target() ?: return null
        return key + "_" + peer.mac()
    }

    private fun connectCarLifeSource(
        host: LocalCarLifeHost?, retryStarterRestart: Boolean,
        target: Pair<Int, Int>? = null, fallback: Pair<Int, Int>? = null,
        joviRetryBudget: Long? = null,
        honorRetry: Boolean = false,
    ) {
        deferBrowserResize = false
        val previous = source.takeIf { target != null }
        val browserSize = if (state.value.model == InstrumentModel.BROWSER) {
            state.value.browserPlan(host)
        } else null
        val fullAmap = Build.VERSION.SDK_INT >= 29 &&
            getSharedPreferences("android_navigation", MODE_PRIVATE).getBoolean("full_amap", false)
        val usesPortraitDefault = state.value.model == InstrumentModel.CFMOTO_800MTX ||
            state.value.model == InstrumentModel.TIANYING_TA150
        val (preferredWidth, preferredHeight) = if (fullAmap || usesPortraitDefault) {
            resolvedCanvasFor(portraitResolutionMode(state.value.model, state.value.resolutionMode))
        } else if (state.value.model == InstrumentModel.YADEA) {
            // 雅迪 5 寸仪表实际画面区为 800×400；仪表未连接时先按该尺寸请求，
            // 连接后若为 6/7 寸，会由 CanvasResolver 按仪表协商尺寸向 CarWith 重新请求。
            800 to 400
        } else if (state.value.model.isInstrument) {
            val model = state.value.model
            state.value.imported?.sourceSize ?: instrumentCanvas(checkNotNull(model.profile), displayArea(model))
        } else {
            InstrumentOutput.WIDTH to InstrumentOutput.HEIGHT
        }
        val effectiveFps = if (state.value.model.profile?.usesMtxHandshake() == true || state.value.model.is500rr ||
            state.value.model == InstrumentModel.TIANYING_TA150) {
            state.value.model.profile?.let { minOf(state.value.fps, it.fps()) } ?: state.value.fps
        } else state.value.fps
        val remembered = canvasKey(host)?.let { cachedInstrumentSize(settings.getString(it,null)) }
        val size = target ?: browserSize ?: remembered ?: (preferredWidth to preferredHeight)
        val audio = if (state.value.model == InstrumentModel.BROWSER && state.value.browserSound)
            previous?.browserAudio ?: BrowserAudioFeed() else null
        val recoverySize = fallback ?: if (target == null && browserSize != null &&
            (browserSize.requiresQhd() || state.value.browserPreset == BrowserPreset.FHD))
            DEFAULT_BROWSER_CANVAS
        else if (target == null && host == LocalCarLifeHost.BAIDU_CARLIFE &&
            size != (848 to 480) && !fullAmap && !usesPortraitDefault)
            if (remembered != null && remembered != (preferredWidth to preferredHeight)) preferredWidth to preferredHeight
            else 848 to 480 else null
        val session = CarLifeSession(effectiveFps, size.first, size.second, audio, host, retryStarterRestart, recoverySize)
        if (host == LocalCarLifeHost.XIAOMI) {
            session.link.setReceiverId(carLifeReceiverId())
            // CarWith 的「我的车」按车机身份分别保存竖屏显示与分辨率；每个输出车型用独立身份，
            // 避免天鹰 TA150（竖屏 480×800）与雅迪（横屏）互相覆盖 CarWith 的全局设置。
            val modelLabel = state.value.model.title.substringBefore("（").trim()
            session.link.setModelIdentity(state.value.model.name, "CarWithin $modelLabel")
        }
        if (state.value.model == InstrumentModel.YADEA && route != null) {
            session.link.setCanvasResolver { width, height, fps -> awaitYadeaCanvas(width, height, fps) }
        }
        if (host == LocalCarLifeHost.HONOR && state.value.model.isInstrument) {
            session.honorStartup = HonorStartup(honorRetry)
        }
        session.retryClosingJovi = joviRetryBudget == null && previous != null && host == LocalCarLifeHost.VIVO_JOVI && browserSize != null
        source = session
        val preservePreview = output != null && !state.value.testPattern && state.value.model.keepsInstrumentConnected
        previous?.close(clearPreview = !preservePreview)
        if (previous != null) mutableState.update {
            it.copy(diagnostics = it.diagnostics.copy(sourceSize = null, media = "未收到数据", navigation = "未收到数据"))
        }
        session.checkBluetoothMedia()
        session.attach(previewSurface)
        val hostLabel = host?.title ?: "车联组件"
        val connectTimeout = when (host) {
            LocalCarLifeHost.HONOR -> 120_000L
            LocalCarLifeHost.VIVO_JOVI -> 60_000L
            else -> 45_000L
        }
        mutableState.update { it.copy(carLifeRunning = true, honorStalled = false, honorRetrying = honorRetry,
            nextBrowserCanvas = null, adjustedBrowserRequest = null, browserLaunchPending = false,
            requestedBrowserSize = size.takeIf { browserSize != null }, browserVideo = null,
            browserFallback = browserSize != null && rejectedCanvas != null && target != null && fallback == null,
            receiveFps = null, previewFps = null,
            testFinished = false, pictureReady = false, fullAmapPending = false, source =
                if (host == LocalCarLifeHost.VIVO_JOVI) "请连接蓝牙，在 Jovi InCar 点「开始连接」"
                else "等待 ${hostLabel} 的本机 CarLife 连接") }
        val connect = Runnable {
            if (source !== session) return@Runnable
            // Reopen the host in the foreground for both resize and rollback.
            // During a Jovi rollback the confirmation screen is already open.
            val needsLaunch = host == LocalCarLifeHost.OPPO ||
                (host == LocalCarLifeHost.VIVO_JOVI && joviRetryBudget == null && fallback != null)
            if (previous != null && needsLaunch && state.value.model == InstrumentModel.BROWSER) {
                mutableState.update { it.copy(browserLaunchPending = true) }
            }
            receiver.execute { if (!session.link.isClosed) session.link.connect(connectTimeout) }
        }
        // Old Jovi versions still accept sockets briefly while tearing down the previous session.
        if (previous == null) connect.run() else main.postDelayed(connect,
            when {
                session.retryClosingJovi -> 2600L
                honorRetry -> 2000L
                else -> 850L
            })
        if (fallback != null) main.postDelayed({
            if (source === session && !session.hasPicture) session.restoreCanvas()
        }, joviRetryBudget ?: browserRetryDelay(host))
        if (state.value.model == InstrumentModel.BROWSER) startBrowser()
        if (browserUsesJpeg || output != null && !state.value.testPattern) session.enableInstrument(true)
        main.postDelayed({
            if (source === session && !session.hasPicture) {
                receiver.execute { session.link.requestKeyframe() }
            }
        }, connectTimeout + 5_000)
        main.postDelayed({
            if (source === session && !session.hasPicture) {
                if (recoverySize != null) session.restoreCanvas()
                else finishSource(session, "等待 CarLife 首帧超时，请先停止其他投屏应用，再检查 ${hostLabel} 的连接界面")
            }
        }, connectTimeout + 30_000)
    }

    private fun vehicleNavigationChanged(ready: Boolean, message: String) {
        wakingTarget?.let { target ->
            if (!ready || !wakeEnabled() || !automatic(state.value.model) || autoBlocked ||
                target != pairedVehicleTarget() || route != null || source != null) cancelWake(message)
            else p2p.connect(target, true)
            return
        }
        if (!needsVehicleNavigation || !autoOutput || source == null) return
        vehicleNavigationReady = ready
        if (ready) {
            prepareInstrument(canReconnectVehicleWifi)
        } else {
            stopOutput(message)
            mutableState.update { it.copy(output = message) }
        }
    }

    private fun prepareInstrument(canReconnect: Boolean) {
        if (state.value.model.usesEryaBle) {
            if (route != null) {
                startOutput(false)
                launchPendingHost()
                return
            }
            val saved = state.value.eryaBleDevice
            val canBleReconnect = canReconnect && TianYin150BleLink.hasPermissions(this, scan = false)
            val message = when {
                state.value.connecting -> "正在通过蓝牙与天鹰 TA150 配网…"
                saved == null -> "请先在输出设置中扫描并连接天鹰 TA150 仪表蓝牙"
                !canBleReconnect -> "请在输出设置中授权蓝牙与 Wi-Fi 权限后连接仪表"
                else -> "正在自动通过蓝牙重连 ${saved.name}…"
            }
            mutableState.update { it.copy(output = message) }
            record("CarLife 自动输出 · $message")
            if (saved != null && canBleReconnect && !state.value.connecting) connectEryaBle(saved)
            return
        }
        if (state.value.model.usesEasyConnBle) {
            if (route != null) {
                startOutput(false)
                return
            }
            val saved = state.value.easyConnBleDevice
            val canBleReconnect = canReconnect && EasyConnBleLink.hasPermissions(this, scan = false)
            val message = when {
                state.value.connecting -> "正在通过蓝牙与仪表建网…"
                saved == null -> "请先在「仪表连接」中扫描并连接亿连仪表蓝牙"
                !canBleReconnect -> "请在「仪表连接」中授权蓝牙与 Wi-Fi 权限后连接仪表"
                else -> "正在自动通过蓝牙重连 ${saved.name}…"
            }
            mutableState.update { it.copy(output = message) }
            record("CarLife 自动输出 · $message")
            if (saved != null && canBleReconnect && !state.value.connecting) connectEasyConnBle(saved)
            return
        }
        if (state.value.model.usesThinkerRide && state.value.thinkerRideDevice == null) {
            mutableState.update { it.copy(output = "请先扫描并选择仪表蓝牙") }
            return
        }
        val vehicleTarget = if (needsVehicleNavigation) pairedVehicleTarget() else null
        if (route != null && (!needsVehicleNavigation || route?.target() == vehicleTarget)) {
            startOutput(false)
            return
        }
        val model = state.value.model
        if (model == InstrumentModel.IMPORTED && route == null && !state.value.connecting &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val saved = state.value.imported?.id?.let(::rememberedProfileAp)
            if (saved != null) {
                val existing = selectedHotspot(model)
                if (existing != null && existing.ssid == saved.first.ssid &&
                    existing.bssid.equals(saved.first.bssid, true)) {
                    connectInstrumentAp(existing, instrumentGateway())
                    if (route != null) return
                }
                val msg = "正在自动连接已记住的仪表热点 · ${saved.first.ssid}"
                mutableState.update { it.copy(output = msg) }
                record("CarLife 自动输出 · $msg")
                connectProfileAp(saved.first, saved.second, remember = true)
                return
            }
        }
        val key = connectionKey(model)
        val name = settings.getString("target_name_" + key, null)
        val mac = settings.getString("target_mac_" + key, null)
        val target = if (needsVehicleNavigation) vehicleTarget
        else if (name != null && mac != null && model.matchesP2p(name, false)) {
            runCatching { Target(name, mac) }.getOrNull()
        } else null
        val message = when {
            needsVehicleNavigation && route != null -> "当前 Wi-Fi 仪表未与此车辆关联，请断开后重新选择仪表"
            state.value.connecting -> "等待连接仪表"
            target == null && needsVehicleNavigation -> "导航已开启，请扫描并选择这辆车的 Wi-Fi 仪表"
            model == InstrumentModel.IMPORTED -> "正在检查已有连接，首次使用请到连接设置确认仪表"
            model == InstrumentModel.ZONGSHEN_RC401 -> "请到连接设置填写加入手机热点的仪表地址"
            target == null -> "请到连接设置选择仪表 · ${model.connectionMethod}"
            !canReconnect -> "请在「仪表连接」中授权并连接仪表"
            else -> "正在重连上次的仪表"
        }
        mutableState.update { it.copy(output = message) }
        record("CarLife 自动输出 · " + message)
        if (route == null && !state.value.connecting && (model.supportsPeer || model.supportsAp)) {
            inspectConnections(tryRememberedAp = true) {
                val existing = state.value.existingPeer
                if (autoOutput && model.supportsPeer && target != null && canReconnect) {
                    if (existing == target) p2p.connect(target, true, true)
                    else if (existing == null && model != InstrumentModel.IMPORTED) p2p.connect(target, true)
                }
            }
        }
    }

    private val dashboardTouch = DashboardTouch(::touch)
    private var lastButton = -250L
    private fun inputKey(key: String) = "input_" + (state.value.imported?.id ?: state.value.model.name) + "_" + key
    internal fun inputEnabled(key: String) = settings.getBoolean(inputKey(key),false)
    internal fun mapped(gesture: BarGesture): HandlebarAction {
        val value = settings.getString(inputKey(gesture.name), null)
        return HandlebarAction.entries.firstOrNull { it.name == value } ?: gesture.default
    }
    internal fun mapKey(gesture: BarGesture, action: HandlebarAction) {
        settings.edit().putString(inputKey(gesture.name), action.name).apply()
    }
    internal fun sendKey(action: HandlebarAction) {
        if (state.value.pictureReady && action != HandlebarAction.NONE) source?.link?.dashboardKey(action.code)
    }
    internal fun setInputEnabled(key: String, enabled: Boolean) {
        if (key == "instrument_touch" && !enabled) dashboardTouch.release()
        settings.edit().putBoolean(inputKey(key),enabled).apply()
    }

    internal fun restoreDashboard() {
        val sent = state.value.model == InstrumentModel.HONDA_NS125LA && output?.restorePage() == true
        android.widget.Toast.makeText(this, if (sent) "已请求恢复投屏页" else "请等首帧发出后再试，操作间隔 3 秒", android.widget.Toast.LENGTH_SHORT).show()
    }

    internal fun stopCarLife() {
        cancelWake()
        recoveryEpoch++
        if (state.value.pendingCarLifeStart && state.value.connecting) disconnect()
        mutableState.update { it.copy(pendingCarLifeStart = false) }
        autoBlocked = true
        val session = source
        if (session != null) finishSource(session, "CarLife 已停止")
        else if (!state.value.outputRunning && profileAp.isActive) disconnect()
    }

    private fun reportProblem(reason: String) {
        mutableState.update { it.copy(diagnostics = it.diagnostics.copy(failure = it.diagnostics.failure ?: reason)) }
    }

    private fun finishSource(session: CarLifeSession, message: String) {
        if (source !== session) return
        val keepConnected = !state.value.testPattern && output != null && state.value.connected &&
            state.value.model.keepsInstrumentConnected
        if (!keepConnected && message != "CarLife 已停止") reportProblem("CarLife 来源结束")
        source = null
        pendingHostLaunch = null
        wantedCanvas = null
        resizeTask?.let { main.removeCallbacks(it) }
        resizeTask = null
        stopBrowser()
        autoOutput = false
        inspection++
        endVehicleNavigation()
        if (state.value.connecting) disconnect()
        if (keepConnected) {
            session.close(clearPreview = false)
            val kept = "仪表已保持连接，等待 CarLife 画面"
            mutableState.update {
                it.copy(carLifeRunning = false, pictureReady = false, fullAmapPending = false,
                    source = kept, output = kept, outputFailure = null)
            }
            record("$message；仪表已保持连接")
            return
        }
        if (!state.value.testPattern) {
            stopOutput()
            if (easyConnBleLink != null || eryaBleLink != null || profileAp.isActive ||
                state.value.model == InstrumentModel.ZONGSHEN_RC401 && apRoute ||
                state.value.model == InstrumentModel.YADEA && apRoute) disconnect()
            mutableState.update { it.copy(output = "投屏已停止", outputFailure = null) }
        }
        session.close()
        mutableState.update { it.copy(carLifeRunning = false, browserLaunchPending = false, pictureReady = false,
            honorStalled = false, honorRetrying = false,
            fullAmapPending = false, browserFallback = false, requestedBrowserSize = null,
            adjustedBrowserRequest = null, nextBrowserCanvas = null, source = message) }
        record(message)
        releaseForegroundIfIdle()
    }

    internal fun startOutput(testPattern: Boolean) {
        val target = route ?: return
        if (apRoute && state.value.model == InstrumentModel.ZONGSHEN_RC401) {
            if (Rc401Hotspot.route(this, target.remote().hostAddress.orEmpty()) != target) {
                disconnect()
                return
            }
        } else if (apRoute && !bypassApRoute && selectedAp?.sameNetwork(selectedHotspot(state.value.model)) != true) {
            disconnect()
            mutableState.update { it.copy(connection = "热点已变化，请重新确认仪表网络") }
            return
        }
        if (needsVehicleNavigation && (!vehicleNavigationReady || target.target() != pairedVehicleTarget())) {
            if (vehicleNavigationReady) mutableState.update { it.copy(output = "请先在车辆配对中关联当前仪表") }
            return
        }
        if ((!testPattern && source == null) || output != null) return
        val settings = state.value
        val model = settings.model
        val preset = settings.imported?.profile ?: model.profile ?: return
        if (model == InstrumentModel.IMPORTED && settings.imported?.address != target.remote()?.hostAddress) {
            mutableState.update { it.copy(outputFailure = "当前仪表地址与预设不符，请重新确认连接。") }
            autoOutput = false
            return
        }
        val thinkerRideBle = if (model.usesThinkerRide) {
            val device = settings.thinkerRideDevice
            val message = when {
                device == null -> "请先扫描并选择仪表蓝牙"
                !ThinkerRideBle.hasPermissions(this, scan = false) -> "请允许蓝牙权限后重新连接仪表"
                else -> null
            }
            if (device == null || message != null) {
                mutableState.update { it.copy(output = message.orEmpty(), outputFailure = message) }
                return
            }
            thinkerRideScanner.stop()
            ThinkerRideBle(applicationContext, device.address, model.byteCatBLE, preset.kove24())
        } else null
        keepRunning()
        if (model == InstrumentModel.YADEA) beginYadeaCanvasSession()
        lateinit var session: InstrumentOutput
        val profile = if (model == InstrumentModel.NINEBOT_FIVE) {
            StreamProfile(preset.width(), preset.height(), settings.fps.coerceAtMost(30),
                preset.bitrate(), 0, StreamProfile.Scale.FIT)
        } else preset
        var canvasW = profile.width()
        var canvasH = profile.height()
        var failed: String? = null
        session = InstrumentOutput(
            this, target, profile, if (testPattern) null else preview, displayArea(model),
            thinkerRideBle = thinkerRideBle,
            onGeometry = { width, height ->
                main.post {
                    canvasW = width
                    canvasH = height
                    if (output === session && !testPattern && model != InstrumentModel.CFMOTO_800MTX &&
                        !getSharedPreferences("android_navigation", MODE_PRIVATE).getBoolean("full_amap", false) &&
                        (width != profile.width() || height != profile.height())) {
                        scheduleCanvas(instrumentCanvas(profile, displayArea(model), width, height))
                    }
                }
            },
            tracePxc = model.is703rr,
            eryaPorts = if (profile.erya()) eryaPorts(model) else null,
            onProgress = { change ->
                main.post {
                    if (output === session) mutableState.update { it.copy(diagnostics = change(it.diagnostics)) }
                }
            },
            onStatus = { status ->
                main.post {
                    if (output === session) mutableState.update { it.copy(output = status) }
                }
            },
            onLog = { message ->
                main.post {
                    if (output === session) {
                        if (message.contains("失败")) failed = message
                        record(message)
                    }
                }
            },
            onFinished = { reason ->
                main.post {
                    if (output === session) {
                        val message = reason ?: failed ?: "仪表投屏会话已结束"
                        reportProblem(outputProblem(message))
                        stopOutput(message)
                        if (profileAp.isActive) disconnect()
                        mutableState.update { it.copy(outputFailure = message) }
                        if (needsVehicleNavigation) {
                            autoOutput = false
                            endVehicleNavigation()
                        }
                    }
                }
            },
            onAcknowledged = { elapsed ->
                main.post {
                    if (output === session) {
                        recovery.acknowledged(elapsed)
                        mutableState.update { it.copy(lastReplyMs = elapsed, diagnostics = it.diagnostics.copy(replied = true)) }
                    }
                }
            },
            imported = settings.imported,
            onInput = { button, payload ->
                if (!testPattern && payload.size <= 512) main.post {
                    if (output !== session || !state.value.pictureReady) return@post
                    if (button && profile.isZeeho() && inputEnabled("instrument_buttons")) {
                        val key = dashboardButton(payload) ?: return@post
                        val now = android.os.SystemClock.elapsedRealtime()
                        if (now - lastButton >= 200) {
                            lastButton = now
                            val action = HandlebarAction.dashboard(key)
                            if (action != null) sendKey(action)
                            else runCatching { getSystemService(android.media.AudioManager::class.java).handleDashboardKey(key) }
                        }
                    } else if (!button && inputEnabled("instrument_touch")) {
                        dashboardTouch.receive(payload,profile.isZeeho()) { x,y ->
                            val area = displayArea(model).bounded(canvasW,canvasH)
                            if (x !in area.left until canvasW-area.right || y !in area.top until canvasH-area.bottom)
                                return@receive null
                            val live = state.value
                            if (live.width <= 0 || live.height <= 0) return@receive null
                            val r = profile.rect(live.width,live.height,
                                canvasW-area.left-area.right,canvasH-area.top-area.bottom)
                            val u = (x-area.left-r[0]) / (r[2]-r[0])
                            val v = (y-area.top-r[1]) / (r[3]-r[1])
                            if (u >= 0 && u < 1 && v >= 0 && v < 1) u to v else null
                        }
                    }
                }
            },
            onTransportLost = { reason ->
                main.post {
                    if (output !== session) return@post
                    val activeSource = source
                    val sameRouteRetry = profile.retriesPxc() || model.is500rr
                    val eryaRetry = model == InstrumentModel.TIANYING_TA150
                    val recover = !testPattern && autoOutput && activeSource != null &&
                        (sameRouteRetry || eryaRetry || model == InstrumentModel.NINEBOT_FIVE || model == InstrumentModel.NINEBOT_SEVEN) &&
                        route == target
                    reportProblem("仪表传输中断")
                    stopOutput(reason)
                    if (recover) {
                        val name = if (sameRouteRetry) model.title else if (eryaRetry) "天鹰 TA150" else "九号"
                        val delayMs = recovery.nextDelay(sameRouteRetry) ?: run {
                            record("$name 连续恢复失败，请检查连接后重新启动投屏")
                            return@post
                        }
                        record("$name 传输中断，$delayMs 毫秒后重试")
                        main.postDelayed({
                            if (source === activeSource && autoOutput && route == target &&
                                state.value.model == model && output == null) {
                                startOutput(false)
                            }
                        }, delayMs)
                    }
                }
            },
            onYadeaDisplay = { width, height, fps -> noteYadeaDisplay(width, height, fps) },
        )
        recovery.beginTransport()
        output = session
        if (!testPattern) source?.enableInstrument(true)
        mutableState.update { it.copy(
            diagnostics = it.diagnostics.begin(when {
                apRoute && model == InstrumentModel.ZONGSHEN_RC401 -> "手机热点"
                easyConnBleLink != null -> "蓝牙配网"
                apRoute || profileAp.isActive -> "仪表热点"
                bypassApRoute -> "局域网"
                else -> "Wi-Fi 直连"
            }, testPattern),
            outputRunning = true, outputStartedMs = SystemClock.elapsedRealtime(), lastReplyMs = 0, testFinished = false,
            testPattern = testPattern, outputFailure = null,
            output = when {
                model == InstrumentModel.NINEBOT_JPEG -> "等待九号 4.3 寸仪表回应…"
                model == InstrumentModel.YADEA -> "正在连接雅迪仪表…"
                profile.kove24() -> "正在连接凯越仪表蓝牙，等待投屏通道就绪"
                model.usesThinkerRide -> "正在连接仪表蓝牙，请在仪表上确认配对并长按向上键（UP）"
                testPattern -> "正在发送动态测试图"
                else -> "等待 CarLife 画面"
            },
        ) }
        sender.execute {
            when {
                profile.rc401() -> Rc401Hotspot.withPower(this) { session.run() }
                profile.eryaH264() -> Rc401Hotspot.withPower(this, "CarWithin:TA150") { session.run() }
                else -> session.run()
            }
        }
    }

    internal fun stopTest() {
        if (!state.value.testPattern) return
        stopOutput("测试已停止")
        if (easyConnBleLink != null || profileAp.isActive) disconnect()
        mutableState.update { it.copy(testFinished = true) }
    }

    internal fun pauseOutput() {
        autoOutput = false
        endVehicleNavigation()
        stopOutput()
        if (easyConnBleLink != null || eryaBleLink != null || profileAp.isActive ||
            state.value.model == InstrumentModel.YADEA &&
            (state.value.connected || state.value.connecting || apRoute || yadeaApLink != null || yadeaApPending != null)) {
            disconnect()
        }
    }

    private fun endVehicleNavigation() {
        if (needsVehicleNavigation) vehicleBle.stopNavigation()
        needsVehicleNavigation = false
        vehicleNavigationReady = false
        pendingVehicleTarget = null
    }

    private fun stopOutput(message: String = "投屏已停止") {
        endYadeaCanvasSession()
        dashboardTouch.release()
        val session = output ?: return
        output = null
        if (state.value.model.isInstrument) {
            wantedCanvas = null
            resizeTask?.let { main.removeCallbacks(it) }
        }
        session.stop()
        source?.enableInstrument(browserUsesJpeg)
        mutableState.update { it.copy(outputRunning = false, honorStalled = false, testPattern = false, outputStartedMs = 0, lastReplyMs = 0, output = message) }
        releaseForegroundIfIdle()
    }

    internal fun previewProgress() = source?.previewProgress()

    internal fun attachPreview(surface: Surface) {
        previewSurface = surface
        source?.let { session ->
            session.attach(surface)
            receiver.execute { session.requestFrame() }
        }
    }

    internal fun setVehicleLabel(value: String) {
        val label = value.trim().take(40)
        settings.edit().putString("vehicle_label", label).apply()
        mutableState.update { it.copy(vehicleLabel = label) }
    }

    private fun savedBrowserScreens() = settings.all.entries.filter { it.key.startsWith("browser_screen_") }
        .sortedBy { it.key }.mapNotNull { it.value as? String }

    private fun scheduleCanvas(size: Pair<Int, Int>, firstFrame: Boolean = false) {
        val current = source ?: return
        if (!firstFrame && wantedCanvas == size) return
        wantedCanvas = size
        resizeTask?.let { main.removeCallbacks(it) }
        val task = Runnable {
            if (source !== current || !current.hasPicture || wantedCanvas != size) return@Runnable
            val actual = state.value.width to state.value.height
            if (size == rejectedCanvas || !needsCanvasChange(actual, size) || current.requested == size) return@Runnable
            if (current.host != LocalCarLifeHost.BAIDU_CARLIFE) {
                record("当前车联组件保留原画面，按输出区域等比显示")
                return@Runnable
            }
            lastResize = SystemClock.elapsedRealtime()
            record("跟随输出尺寸，重新协商 CarLife ${size.first}×${size.second}")
            connectCarLifeSource(current.host, false, size, actual)
        }
        resizeTask = task
        main.postDelayed(task, maxOf(1200L, lastResize + 5000L - SystemClock.elapsedRealtime()))
    }

    internal fun selectBrowserPreset(preset: BrowserPreset, applyNow: Boolean) {
        val live = state.value
        if (live.model != InstrumentModel.BROWSER || live.carLifeRunning && !live.pictureReady) return
        val host = source?.host
        val target = live.browserPlan(host, preset)
        // A previously queued automatic resize must not win after a manual choice.
        resizeTask?.let { main.removeCallbacks(it) }
        wantedCanvas = null
        rejectedCanvas = null
        deferBrowserResize = !applyNow && live.canSwitchBrowserNow(target)
        val rememberAuto = preset == BrowserPreset.AUTO && live.browserViewport != null && !target.requiresQhd()
        settings.edit().apply {
            putString("browser_preset", preset.name)
            if (rememberAuto) putString("browser_preferred_size", target.dimensions)
        }.apply()
        mutableState.update { it.copy(browserPreset = preset, browserFallback = false,
            savedBrowserSize = if (rememberAuto) target else it.savedBrowserSize,
            nextBrowserCanvas = target.takeIf { live.carLifeRunning && it != live.requestedBrowserSize &&
                it != (live.width to live.height) },
            adjustedBrowserRequest = live.requestedBrowserSize?.takeIf { it == target && it != (live.width to live.height) }) }
        if (applyNow && live.canSwitchBrowserNow(target)) {
            record("切换浏览器分辨率 ${preset.label} · ${target.dimensions}")
            connectCarLifeSource(host, false, target, live.width to live.height)
        }
    }

    internal fun applyBrowserCanvas(target: Pair<Int, Int>) {
        val live = state.value
        val host = source?.host ?: return
        if (!live.canApplyBrowserCanvas() || live.nextBrowserCanvas != target ||
            live.diagnostics.host != host || target == rejectedCanvas) return
        record("按浏览器尺寸重连 ${host.title} ${target.first}×${target.second}")
        connectCarLifeSource(host, false, target, live.width to live.height)
    }

    internal fun consumeBrowserLaunch(): LocalCarLifeHost? {
        val live = state.value
        if (!live.browserLaunchPending) return null
        mutableState.update { it.copy(browserLaunchPending = false) }
        return source?.host?.takeIf {
            it.reopensBrowser && live.model == InstrumentModel.BROWSER && live.carLifeRunning && !live.pictureReady
        }
    }

    private fun recordBrowserScreen(id: String, width: Int, height: Int) {
        val canvas = browserCanvasSize(width, height, allowQhd = source?.host == LocalCarLifeHost.VIVO_JOVI)
        val primary = canvas != null && browserOwner.accepts(id, SystemClock.elapsedRealtime())
        if (primary && state.value.browserViewport != (width to height)) {
            mutableState.update { it.copy(browserViewport = width to height) }
        }
        if (primary && !deferBrowserResize && state.value.browserPreset == BrowserPreset.AUTO) {
            scheduleCanvas(canvas)
            val pending = canvas.takeIf {
                source?.host != LocalCarLifeHost.BAIDU_CARLIFE && source?.requested != it && rejectedCanvas != it
            }
            mutableState.update { it.copy(nextBrowserCanvas = pending) }
            val preferred = "${canvas.first}×${canvas.second}"
            if (canvas != rejectedCanvas && !canvas.requiresQhd() &&
                settings.getString("browser_preferred_size", null) != preferred) {
                settings.edit().putString("browser_preferred_size", preferred).apply()
                mutableState.update { it.copy(savedBrowserSize = canvas) }
                record("浏览器尺寸 ${width}×${height}，目标画布 $preferred")
            }
        }
        val key = "browser_screen_$id"
        if (!settings.contains(key) && savedBrowserScreens().size >= 20) return
        val size = "${width}×${height}"
        if (settings.getString(key, null) == size) return
        settings.edit().putString(key, size).apply()
        mutableState.update { it.copy(browserScreens = savedBrowserScreens()) }
    }

    /**
     * 雅迪仪表连上后按仪表协商尺寸重新向 CarLife/CarWith 请求画布。
     * 如果用户先启动 CarLife、后连接雅迪热点，旧会话可能已按默认画布完成握手，需要重连一次才能换成仪表原生尺寸。
     */
    private fun restartYadeaCarLifeSession() {
        val previous = source ?: return
        if (state.value.model != InstrumentModel.YADEA) return
        val host = previous.sessionHost
        val retry = previous.sessionRetryStarter
        source = null
        pendingHostLaunch = null
        previous.close()
        record("正在按雅迪仪表画布重连 CarLife")
        mutableState.update {
            it.copy(carLifeRunning = false, pictureReady = false, fullAmapPending = false,
                source = "正在按雅迪仪表画布重连 CarLife")
        }
        connectCarLifeSource(host, retry)
    }

    internal fun browserAddress(): Inet4Address? {
        val connectivity = getSystemService(ConnectivityManager::class.java)
        val networks = listOfNotNull(connectivity.activeNetwork) + connectivity.allNetworks
        // Android 的共享热点通常没有对应的上游 Network。只接受独立的本机 WLAN 接口。
        val attached = networks.mapNotNull { connectivity.getLinkProperties(it)?.interfaceName }.toSet()
        val hotspot = runCatching {
            java.net.NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback && it.name !in attached }
                .flatMap { nic -> nic.inetAddresses.toList().filterIsInstance<Inet4Address>()
                    .filter { browserHotspot(nic.name, it) } }.singleOrNull()
        }.getOrNull()
        if (hotspot != null) return hotspot
        return networks.distinct().firstNotNullOfOrNull { network ->
            if (connectivity.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true) null
            else connectivity.getLinkProperties(network)?.linkAddresses?.map { it.address }
                ?.filterIsInstance<Inet4Address>()?.firstOrNull { !it.isLoopbackAddress && !it.isLinkLocalAddress }
        }
    }

    internal fun startBrowser() {
        main.removeCallbacks(checkBrowserNetwork)
        checkBrowserNetwork.run()
    }

    private var browserAddressInUse: Inet4Address? = null
    private val checkBrowserNetwork = object : Runnable {
        override fun run() {
            if (source == null || state.value.model != InstrumentModel.BROWSER) return
            val address = browserAddress()
            if (address != browserAddressInUse || browser == null && address != null) {
                stopBrowser()
                startBrowserAt(address)
            } else if (address == null && browser == null) {
                mutableState.update { it.copy(output = "等待手机热点或 Wi-Fi") }
            }
            main.postDelayed(this, 3000)
        }
    }

    internal fun startBrowserAt(address: Inet4Address?) {
        val current = source ?: return
        if (state.value.model != InstrumentModel.BROWSER || browser != null) return
        if (address == null) {
            record("等待手机热点或 Wi-Fi")
            mutableState.update { it.copy(output = "等待手机热点或 Wi-Fi") }
            return
        }
        try {
            val avc = BrowserAvcFeed()
            val browserBattery = BrowserBatteryCard { batteryCard.frame.value }
            lateinit var session: LanPreviewServer
            session = LanPreviewServer(address, preview::browserFrame,
                touch = { action, x, y -> main.post { if (browser === session) touch(action, x, y) } },
                viewport = { id, w, h -> main.post { if (browser === session) recordBrowserScreen(id, w, h) } },
                frameIntervalMs = 1000L / state.value.fps,
                avc = avc,
                audio = current.browserAudio,
                batteryOverlay = browserBattery::png,
                requestKeyframe = { main.post { if (browser === session) source?.let { receiver.execute { it.requestFrame() } } } },
                onVideoSent = { format -> main.post {
                if (browser === session && state.value.pictureReady) {
                    mutableState.update { it.copy(browserVideo = format) }
                    main.removeCallbacks(clearBrowserVideo)
                    main.postDelayed(clearBrowserVideo, 6500L)
                }
            } },
            enableJpeg = { main.post {
                    if (browser === session && !browserUsesJpeg) {
                        browserUsesJpeg = true
                        source?.enableInstrument(true)
                        record("浏览器回退到 MJPEG")
                    }
                } },
            )
            browserAddressInUse = address
            browser = session
            browserOwner = BrowserScreenOwner()
            browserAvc = avc
            mutableState.update { it.copy(browserUrl = session.url, output = "局域网接收已开启") }
        } catch (failure: java.io.IOException) {
            record("局域网接收启动失败：${failure.message}")
            mutableState.update { it.copy(output = "局域网接收启动失败，请检查端口 9888") }
        }
    }

    private val clearBrowserVideo = Runnable {
        mutableState.update { it.copy(browserVideo = null) }
    }

    private fun stopBrowser() {
        main.removeCallbacks(clearBrowserVideo)
        main.removeCallbacks(checkBrowserNetwork)
        browserAddressInUse = null
        val session = browser ?: return
        browser = null
        browserAvc = null
        browserUsesJpeg = false
        session.close()
        source?.enableInstrument(output != null && !state.value.testPattern)
        mutableState.update { it.copy(browserUrl = null, nextBrowserCanvas = null, browserVideo = null, browserViewport = null) }
    }

    internal fun detachPreview(surface: Surface) {
        if (previewSurface !== surface) return
        previewSurface = null
        source?.attach(null)
    }

    internal fun touch(action: Int, x: Float, y: Float): Boolean {
        val session = source ?: return false
        val width = session.link.canvasWidth
        val height = session.link.canvasHeight
        if (!session.hasPicture || width <= 0 || height <= 0) return false
        return session.link.touch(action, (x * width).toInt(), (y * height).toInt())
    }

    internal fun setFullAmapPending(pending: Boolean) {
        mutableState.update { it.copy(fullAmapPending = pending && it.carLifeRunning) }
    }

    internal fun record(message: String) {
        if (message.isBlank()) return
        android.util.Log.i("CarWithin", message)
        val stamp = java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.ROOT).format(java.util.Date())
        val line = "$stamp $message"
        mutableState.update { it.copy(logs = (listOf(line) + it.logs).take(200)) }
        appendLogFile(line)
    }

    private val logFileLock = Any()
    internal fun retainedLog(): String = synchronized(logFileLock) {
        java.io.File(filesDir, "carwithin.log").let { if (it.exists()) it.readText() else "" }
    }

    private fun appendLogFile(line: String) {
        synchronized(logFileLock) {
            runCatching {
                val file = java.io.File(filesDir, "carwithin.log")
                if (file.exists() && file.length() > 512 * 1024) {
                    val tail = file.readLines().takeLast(500).joinToString("\n") + "\n"
                    file.writeText(tail)
                }
                file.appendText(line + "\n")
            }
        }
    }

    private fun keepRunning() {
        if (foreground) return
        startService(Intent(this, ProjectionService::class.java))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 0, Intent(this, ProjectionService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_slideshow)
            .setContentTitle("CarWithin")
            .setContentText("车联会话运行中")
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "停止", stop).build())
            .build()
        startForeground(1, notification)
        foreground = true
    }

    private fun releaseForegroundIfIdle() {
        if (source == null && output == null && foreground) {
            foreground = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    override fun onDestroy() {
        recoveryEpoch++
        main.removeCallbacks(retryAntBattery)
        main.removeCallbacks(stopBatteryDiscoveryTask)
        thinkerRideScanner.stop()
        easyConnBleScanner.stop()
        easyConnBleLink?.close()
        easyConnBleLink = null
        eryaBleScanner.stop()
        eryaBleLink?.close()
        eryaBleLink = null
        pendingHostLaunch = null
        batteryHistory.stop()
        stopBrowser()
        xiaoha.stop()
        bms.stopScan()
        bms.disconnect()
        output?.stop()
        output = null
        val session = source
        source = null
        session?.close()
        vehicleBle.close()
        closeYadeaApLink()
        profileAp.close()
        p2p.close()
        receiver.shutdownNow()
        sender.shutdown()
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun carWithPhysicalOutput(): android.media.AudioDeviceInfo? {
        val audio = getSystemService(android.media.AudioManager::class.java)
        val outputs = audio.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS)
        val externalTypes = setOf(
            android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            android.media.AudioDeviceInfo.TYPE_BLE_HEADSET,
            android.media.AudioDeviceInfo.TYPE_BLE_SPEAKER,
            android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET,
            android.media.AudioDeviceInfo.TYPE_USB_HEADSET,
        )
        val external = outputs.filter { it.type in externalTypes }
        // With multiple devices respect the system's route instead of guessing from enumeration order.
        return if (external.isEmpty()) outputs.firstOrNull {
            it.type == android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        } else external.singleOrNull()
    }

    private inner class CarLifeSession(fps: Int, requestedWidth: Int, requestedHeight: Int, val browserAudio: BrowserAudioFeed?,
                                       val host: LocalCarLifeHost?,
                                       private val retryStarterRestart: Boolean,
                                       private val fallback: Pair<Int, Int>?) : CarLifeLink.Callback, H264Decoder.Listener {
        val requested = requestedWidth to requestedHeight
        val sessionHost get() = host
        val sessionRetryStarter get() = retryStarterRestart

        fun restoreCanvas() {
            if (fallback == null || source !== this || hasPicture) return
            record("目标尺寸未出画，回退至 ${fallback.first}×${fallback.second}")
            if (state.value.model == InstrumentModel.BROWSER) {
                settings.edit().putString("browser_preferred_size", fallback.dimensions)
                    .putString("browser_preset", BrowserPreset.AUTO.name).apply()
                mutableState.update { it.copy(savedBrowserSize = fallback, browserPreset = BrowserPreset.AUTO) }
            }
            canvasKey(host)?.let { settings.edit().remove(it).apply() }
            rejectedCanvas = requested
            connectCarLifeSource(host, false, fallback)
        }
        // CarWith routes USAGE_MEDIA to a privileged loopback mix even when capture is disabled.
        // Its navigation usage stays in the media volume group without feeding the replay back in.
        private val xiaomi = host == LocalCarLifeHost.XIAOMI
        private val physicalOutput: (() -> android.media.AudioDeviceInfo?)? =
            if (host == LocalCarLifeHost.VIVO_JOVI || host == LocalCarLifeHost.OPPO) ::carWithPhysicalOutput else null
        private val excludeFromCapture = xiaomi || physicalOutput != null
        private fun reportAudio(nav: Boolean, status: String) = dispatch {
            mutableState.update {
                val d = it.diagnostics
                it.copy(diagnostics = if (nav) d.copy(navigation = status) else d.copy(media = status))
            }
        }

        private val mediaAudio = CarLifeAudio(
            browserAudio,
            navigation = false,
            oppoMedia = host == LocalCarLifeHost.OPPO,
            report = { reportAudio(false, it) },
            excludeFromCapture = excludeFromCapture,
            physicalOutput = physicalOutput,
            phoneUsage = if (xiaomi) android.media.AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE
                else android.media.AudioAttributes.USAGE_MEDIA,
        )
        private val navigationAudio = CarLifeAudio(
            null, navigation = true, report = { reportAudio(true, it) }, excludeFromCapture = excludeFromCapture, physicalOutput = physicalOutput,
        )

        // Capture the baseline before launching the host. Recheck after the route settles so
        // transient device changes don't flash a warning or report a false recovery.
        private val monitorBluetooth = physicalOutput != null && browserAudio == null
        private val checkRoute = Runnable { checkBluetoothMedia() }

        fun checkBluetoothMedia() {
            if (!monitorBluetooth || source !== this || closed) return
            val available = runCatching {
                routing?.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS)
                    ?.any { isBluetoothMedia(it.type) }
            }.getOrNull() ?: return
            val previous = state.value.diagnostics.bluetoothMedia
            val next = previous.observe(available)
            if (previous == next) return
            mutableState.update { it.copy(diagnostics = it.diagnostics.copy(bluetoothMedia = next)) }
            record("蓝牙媒体通道" + next.label)
        }

        private val devices = object : android.media.AudioDeviceCallback() {
            private fun refresh() {
                if (source !== this@CarLifeSession || closed) return
                mediaAudio.refreshRoute()
                navigationAudio.refreshRoute()
                if (monitorBluetooth) {
                    main.removeCallbacks(checkRoute)
                    main.postDelayed(checkRoute, 1200L)
                }
            }
            override fun onAudioDevicesAdded(added: Array<out android.media.AudioDeviceInfo>) = refresh()
            override fun onAudioDevicesRemoved(removed: Array<out android.media.AudioDeviceInfo>) = refresh()
        }
        private val routing = if (physicalOutput == null) null else runCatching {
            getSystemService(android.media.AudioManager::class.java).also { it.registerAudioDeviceCallback(devices, main) }
        }.getOrNull()

        override fun onAudioFormat(navigation: Boolean, rate: Int, channels: Int, format: Int) {
            (if (navigation) navigationAudio else mediaAudio).configure(rate, channels, format)
        }

        override fun onAudioFrame(navigation: Boolean, data: ByteArray, aac: Boolean) {
            (if (navigation) navigationAudio else mediaAudio).accept(data, aac)
        }

        override fun onAudioStopped(navigation: Boolean, pause: Boolean) {
            val audio = if (navigation) navigationAudio else mediaAudio
            when {
                pause -> audio.pause()
                navigation -> audio.endPrompt()
                else -> audio.reset()
            }
        }
        val link = CarLifeLink(this, requestedWidth, requestedHeight, fps).apply {
            // Xiaomi CarWith announces 4.1 and keeps the media channels closed until the version
            // handshake; OPPO Car+ keeps the verified 4.0 / open-everything-first behaviour.
            // Hosts whose downstream component is Baidu CarLife map a custom canvas back to 16:9
            // unless DISABLE_RESOLUTION_OPTION is sent. That need is declared per host as
            // keepExactCanvas (Xiaomi is covered implicitly by officialDeviceInfo). Protocol dialect
            // fields stay configured per host below.
            if (host?.keepExactCanvas == true && requested != (848 to 480)) preferExactCanvas()
            host?.let { configureHost(it.protocolMinor, it.defersChannels, it.officialDeviceInfo) }
        }
        private val surfaceDecoder = SurfaceAvcDecoder(main)
        private var instrumentDecoder: H264Decoder? = null
        private var instrumentWaitingForKey = false
        private var sps: ByteArray? = null
        private var pps: ByteArray? = null
        @Volatile private var initialized = false
        private val previewToken = Any()
        @Volatile private var received = 0L
        fun previewProgress() = PreviewProgress(previewToken, received, surfaceDecoder.framesRendered)
        private var lastReceived = 0L
        private var lastRendered = 0L
        @Volatile
        private var lastRequested = 0L
        private var width = requestedWidth
        private var height = requestedHeight
        private var lastPts = 0L
        private var lastReport = 0L
        private var lastDecodedWidth = 0
        private var lastDecodedHeight = 0
        private var decodedSizeWarned = false
        private var closed = false
        @Volatile var hasPicture = false
            private set

        override fun onState(message: String) = dispatch {
            val label = if (message.startsWith("等待手机端监听")) when (host) {
                LocalCarLifeHost.VIVO_JOVI -> "等待 Jovi InCar，请连接蓝牙并点「开始连接」"
                LocalCarLifeHost.HONOR -> "请在荣耀车联选「无线 WLAN 连接」，按提示点「开始连接」"
                else -> message
            } else message
            mutableState.update { it.copy(source = label) }
            record(message)
        }

        @Synchronized
        override fun onVideoInit(width: Int, height: Int, fps: Int) {
            if (width !in 16..3840 || height !in 16..2160) {
                dispatch { finishSource(this, "收到不支持的 CarLife 画布 " + width + "×" + height) }
                return
            }
            initialized = true
            this.width = width
            this.height = height
            dispatch { mutableState.update { it.copy(width = width, height = height) } }
            onState("CarLife 已协商 " + width + "×" + height + " · " + fps + " FPS，等待画面")
            if (xiaomi && (state.value.model == InstrumentModel.TIANYING_TA150 || state.value.model == InstrumentModel.YADEA)) {
                val model = state.value.model
                val profile = model.profile
                if (profile != null && (profile.height() > profile.width()) != (height > width)) {
                    val expectedPortrait = profile.height() > profile.width()
                    record(
                        "CarWith 返回" + (if (height > width) "竖屏" else "横屏") + "画布 " + width + "×" + height +
                            "，与 " + model.title + " 的" + (if (expectedPortrait) "竖屏" else "横屏") + "仪表不一致，画面会很小或变形。" +
                            "请打开 CarWith 设备设置，" +
                            (if (expectedPortrait) "开启「竖屏显示」并填 ${profile.width()} x ${profile.height()}"
                            else "关闭「竖屏显示」并把分辨率恢复为默认/自适应") +
                            "，重新连接后生效",
                    )
                } else if (model == InstrumentModel.TIANYING_TA150 && (width != 480 || height != 800)) {
                    record(
                        "CarWith 返回画布 " + width + "×" + height +
                            "，与天鹰 TA150 的 480×800 不一致，画面会被缩放/留边。请打开 CarWith 设备设置，" +
                            "确认开启「竖屏显示」且自定义分辨率为 480 x 800，重新连接后生效",
                    )
                }
            }
        }

        @Synchronized
        override fun onVideoFrame(data: ByteArray, timestampSec: Long) {
            if (closed) return
            try {
                val bytes = Avc.annexB(data)
                lastPts = maxOf(lastPts + 1, SystemClock.elapsedRealtimeNanos() / 1000)
                received++
                val key = Avc.hasNal(bytes, 5)
                sps = Avc.parameterSet(bytes, 7) ?: sps
                pps = Avc.parameterSet(bytes, 8) ?: pps
                if (key && sps != null && pps != null && !hasPicture) {
                    hasPicture = true
                    dispatch {
                        mutableState.update { it.copy(pictureReady = true, honorRetrying = false, diagnostics = it.diagnostics.copy(sourceSize = "$width×$height")) }
                        canvasKey(host)?.let { key ->
                            val size = width.toString() + "x" + height
                            if (cachedInstrumentSize(size) != null && (size != "848x480" || rejectedCanvas == null)) {
                                settings.edit().putString(key,size).apply()
                            }
                        }
                        if (state.value.model == InstrumentModel.BROWSER && requested != (width to height)) {
                            mutableState.update { it.copy(adjustedBrowserRequest = requested) }
                        }
                        if (state.value.browserPreset == BrowserPreset.AUTO &&
                            host == LocalCarLifeHost.VIVO_JOVI && state.value.model == InstrumentModel.BROWSER &&
                            requested.requiresQhd() && browserCanvasSize(width, height) == (width to height)) {
                            val actual = width to height
                            settings.edit().putString("browser_preferred_size", "${width}×${height}").apply()
                            mutableState.update { it.copy(savedBrowserSize = actual,
                                adjustedBrowserRequest = requested.takeIf { it != actual }) }
                        }
                        record("CarLife 已接收首个完整关键帧")
                    val current = state.value
                    if (autoOutput && !promptedForInstrument && !current.connected && !current.connecting &&
                        (!needsVehicleNavigation || vehicleNavigationReady)) {
                        promptedForInstrument = true
                        val tip = if (current.model.p2pOnly) "回到 CarWithin 连接 P2P 仪表" else "回到 CarWithin 完成仪表连接"
                        android.widget.Toast.makeText(this@ProjectionService, "手机已有画面，$tip", android.widget.Toast.LENGTH_LONG).show()
                    }
                        if (requested != (width to height)) record("宿主调整画布，实际使用 ${width}×${height}")
                        wantedCanvas?.let { scheduleCanvas(it, firstFrame = true) }
                    }
                }
                browserAvc?.offer(bytes, key, sps, pps, width, height, lastPts)
                surfaceDecoder.feed(bytes, key, sps, pps, lastPts, width, height)
                feedInstrument(bytes, key)
                report()
            } catch (error: Exception) {
                dispatch { finishSource(this, "CarLife 视频格式异常 · " + error.message) }
            }
        }

        private val startedAt = SystemClock.elapsedRealtime()
        var retryClosingJovi = false

        override fun onClosed(reason: String) = dispatch {
            val starterRestarted = retryStarterRestart && SystemClock.elapsedRealtime() - startedAt < 15000 &&
                reason.startsWith("视频通道断开")
            val remaining = browserRetryDelay(host) - (SystemClock.elapsedRealtime() - startedAt)
            if (retryClosingJovi && !initialized && remaining >= 3000L) {
                record("Jovi 在协商画面前断开，保留目标尺寸再试一次。请在系统页点「开始连接」")
                connectCarLifeSource(host, false, requested, fallback, joviRetryBudget = remaining)
            } else if (fallback != null && !hasPicture && (initialized || host.reopensBrowser ||
                    state.value.model == InstrumentModel.BROWSER && (requested.requiresQhd() || host == LocalCarLifeHost.BAIDU_CARLIFE))) {
                restoreCanvas()
            } else if (starterRestarted) {
                record("三星 CarLife 启动后重置连接，正在重连一次")
                stopBrowser()
                close()
                connectCarLifeSource(host, retryStarterRestart = false)
            } else finishSource(this, reason)
        }
        override fun onDecoderReady(width: Int, height: Int) = Unit
        private var lastInputTimeout = -10_000L
        @Volatile private var awaitingRecovery: H264Decoder? = null

        override fun onInputTimeout() {
            val failed = instrumentDecoder ?: return
            dispatch {
                if (failed !== instrumentDecoder) return@dispatch
                val now = SystemClock.elapsedRealtime()
                if (output == null || now - lastInputTimeout < 10_000) {
                    onDecoderError("解码器输入缓冲区超时")
                    return@dispatch
                }
                lastInputTimeout = now
                record("仪表解码输入超时，保留连接并重建解码器")
                synchronized(this) {
                    enableInstrument(false)
                    enableInstrument(true)
                    awaitingRecovery = instrumentDecoder
                }
                val retry = instrumentDecoder ?: return@dispatch
                main.postDelayed({
                    if (source === this && retry === instrumentDecoder && awaitingRecovery === retry) {
                        receiver.execute { requestFrame() }
                    }
                }, 800)
                main.postDelayed({
                    if (source === this && retry === instrumentDecoder && awaitingRecovery === retry) {
                        onDecoderError("仪表解码重建后仍未出画")
                    }
                }, 3500)
            }
        }

        override fun onDecoderError(message: String) {
            val failed = instrumentDecoder
            dispatch {
                if (failed !== instrumentDecoder) return@dispatch
                reportProblem("仪表转码失败")
                stopOutput("仪表转码失败 · " + message)
                record(message)
            }
        }

        var honorStartup: HonorStartup? = null

        override fun onBitmap(bitmap: Bitmap) {
            val action = honorStartup?.observe(SystemClock.elapsedRealtime()) {
                honorSplash(bitmap.width, bitmap.height) { x, y -> bitmap.getPixel(x, y) }
            }
            if (action != null) dispatch {
                if (action == HonorStartup.Action.CLEARED) {
                    mutableState.update { it.copy(honorStalled = false) }
                } else if (autoOutput && output != null && !state.value.testPattern && state.value.connected) {
                    if (action == HonorStartup.Action.RETRY) {
                        record("荣耀车联持续停在启动标志，保留仪表连接，重连一次。请在系统页确认无线 WLAN 连接")
                        connectCarLifeSource(LocalCarLifeHost.HONOR, false, requested, honorRetry = true)
                    } else {
                        record("荣耀车联重连后仍在启动页，停止自动重试")
                        mutableState.update { it.copy(honorStalled = true) }
                    }
                }
            }
            preview.update(bitmap)
            if (awaitingRecovery != null) {
                awaitingRecovery = null
                dispatch { record("仪表解码重建后已出画") }
            }
        }
        override fun onFrameRendered(totalFrames: Long, luminance: Int) = Unit

        @Synchronized
        fun attach(surface: Surface?) {
            if (!closed) surfaceDecoder.attach(surface)
        }

        fun requestFrame() {
            if (!link.isClosed) {
                lastRequested = SystemClock.elapsedRealtime()
                link.requestKeyframe()
            }
        }

        @Synchronized
        fun enableInstrument(enabled: Boolean) {
            if ((instrumentDecoder != null) == enabled) return
            instrumentDecoder?.release()
            instrumentDecoder = if (enabled) {
                val profile = state.value.imported?.profile ?: state.value.model.profile
                if (profile != null) H264Decoder(this, profile.width(), profile.height(), profile.fps() + 2)
                else H264Decoder(this, 960, 960, 30)
            } else null
            awaitingRecovery = null
            instrumentWaitingForKey = enabled
            if (!(enabled && output != null && !state.value.testPattern && state.value.model.keepsInstrumentConnected)) {
                preview.clear()
            }
            if (enabled) receiver.execute { requestFrame() }
        }

        private fun feedInstrument(bytes: ByteArray, key: Boolean) {
            val decoder = instrumentDecoder ?: return
            var frame = bytes
            if (instrumentWaitingForKey) {
                if (!key) return
                val serial = sps ?: return
                val picture = pps ?: return
                frame = Avc.join(Avc.join(serial, picture), bytes)
                instrumentWaitingForKey = false
            }
            decoder.feed(frame, 0, frame.size, lastPts, width, height)
        }

        private fun report() {
            val now = SystemClock.elapsedRealtime()
            if (lastReport == 0L) {
                lastReport = now
                return
            }
            val duration = now - lastReport
            if (duration < 1000) return
            val rendered = surfaceDecoder.framesRendered
            val actualWidth = surfaceDecoder.width.takeIf { it > 0 } ?: width
            val actualHeight = surfaceDecoder.height.takeIf { it > 0 } ?: height
            val description = String.format(
                java.util.Locale.ROOT,
                "CarLife %d×%d · 接收 %.1f / 预览 %.1f FPS",
                actualWidth, actualHeight,
                (received - lastReceived) * 1000.0 / duration,
                (rendered - lastRendered) * 1000.0 / duration,
            )
            val inputRate = ((received - lastReceived) * 1000.0 / duration + .5).toInt()
            val previewRate = ((rendered - lastRendered) * 1000.0 / duration + .5).toInt()
            lastReport = now
            lastReceived = received
            lastRendered = rendered
            android.util.Log.i("CarWithinPreview", description + " · 解码输入丢帧 " + surfaceDecoder.dropped)
            dispatch { mutableState.update { it.copy(source = description, width = actualWidth, height = actualHeight,
                receiveFps = inputRate, previewFps = previewRate) } }
            val instrument = instrumentDecoder
            if (instrument != null && hasPicture && state.value.model == InstrumentModel.YADEA) {
                val decodedWidth = instrument.width
                val decodedHeight = instrument.height
                if (decodedWidth > 0 && decodedHeight > 0 &&
                    (decodedWidth != lastDecodedWidth || decodedHeight != lastDecodedHeight)) {
                    lastDecodedWidth = decodedWidth
                    lastDecodedHeight = decodedHeight
                    val negotiatedWidth = width
                    val negotiatedHeight = height
                    val mismatch = decodedWidth != negotiatedWidth || decodedHeight != negotiatedHeight
                    val warn = mismatch && !decodedSizeWarned
                    if (warn) decodedSizeWarned = true
                    dispatch {
                        record("CarWith 实际画面 " + decodedWidth + "×" + decodedHeight +
                            "（协议画布 " + negotiatedWidth + "×" + negotiatedHeight + "）")
                        if (warn) record(
                            "CarWith 实际画面尺寸与协商画布不一致，雅迪仪表上画面会偏小或留边。" +
                                "请打开 CarWith 设备设置，关闭「竖屏显示」并把分辨率恢复为默认/自适应" +
                                "（或自定义 " + negotiatedWidth + " x " + negotiatedHeight + "），重新连接后生效",
                        )
                    }
                }
            }
            if (surfaceDecoder.needsKeyFrame && now - lastRequested >= 1000) {
                lastRequested = now
                receiver.execute { requestFrame() }
            }
        }

        private fun dispatch(block: () -> Unit) {
            main.post { if (source === this) block() }
        }

        @Synchronized
        fun close(clearPreview: Boolean = true) {
            if (closed) return
            closed = true
            main.removeCallbacks(checkRoute)
            runCatching { routing?.unregisterAudioDeviceCallback(devices) }
            link.stop()
            mediaAudio.close()
            navigationAudio.close()
            surfaceDecoder.closeCodec()
            instrumentDecoder?.release()
            instrumentDecoder = null
            if (clearPreview) preview.clear()
        }
    }

    companion object {
        private const val CHANNEL = "projection"
        private const val STOP = "com.example.carwithin.STOP_PROJECTION"
    }
}

internal fun browserHotspot(name: String, ip: Inet4Address): Boolean =
    name.matches(Regex("(?:ap|swlan|softap|wlan|wifi)[0-9]+")) && ip.isSiteLocalAddress
