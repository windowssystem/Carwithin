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
    CarLifeResolutionMode.HD_1080 -> 1920 to 1080
    CarLifeResolutionMode.HD_900 -> 1600 to 900
    CarLifeResolutionMode.HD_720 -> 1280 to 720
    CarLifeResolutionMode.SD_480 -> InstrumentOutput.WIDTH to InstrumentOutput.HEIGHT
    }
}

internal fun browserCanvasSize(width: Int, height: Int): Pair<Int, Int>? {
    if (width !in 320..8192 || height !in 320..8192) return null
    val scale = minOf(1.0, 1920.0 / width, 1080.0 / height)
    val fittedWidth = (width * scale).toInt() and -2
    val fittedHeight = (height * scale).toInt() and -2
    return (fittedWidth to fittedHeight).takeIf { fittedWidth >= 320 && fittedHeight >= 320 }
}

internal data class ProjectionState(
    val source: String = "CarLife 未连接",
    val connection: String = "仪表未连接",
    val output: String = "投屏未开始",
    val peers: List<WifiP2pDevice> = emptyList(),
    val showAllP2pDevices: Boolean = false,
    val connected: Boolean = false,
    val connecting: Boolean = false,
    val carLifeRunning: Boolean = false,
    val pictureReady: Boolean = false,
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
    val logs: List<String> = emptyList(),
    val browserUrl: String? = null,
    val browserSound: Boolean = false,
    val browserScreens: List<String> = emptyList(),
    val vehicleLabel: String = "",
    val thinkerRideDevice: ThinkerRideBle.Device? = null,
    val easyConnBleDevice: EasyConnBleLink.Device? = null,
    val eryaBleDevice: EryaBleLink.Device? = null,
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
    private var antRetryDelay = 2000L
    private val retryAntBattery = Runnable { reconnectRememberedAnt() }

    private fun reconnectRememberedAnt() {
        val device = batteryDeviceState.value ?: return
        if (batteryEnabledState.value && device.protocol == ReadOnlyBms.ANT.name) {
            bms.reconnectAnt(device.id, device.name)
        }
    }

    internal fun resumeAntBattery() {
        main.removeCallbacks(retryAntBattery)
        antRetryDelay = 2000L
        reconnectRememberedAnt()
    }

    private fun scheduleAntRetry() {
        if (!batteryEnabledState.value || batteryDeviceState.value?.protocol != ReadOnlyBms.ANT.name) return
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
        rememberBattery(RememberedBattery(device.device.address, device.label, device.protocol.name))
        xiaoha.stop()
        batteryCard.read(device.label, null)
        bms.connect(device)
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
        if (device.protocol == ReadOnlyBms.ANT.name) resumeAntBattery()
        else if (device.protocol == null) xiaoha.start()
        else bms.start { candidate ->
            if (candidate.device.address == device.id && candidate.protocol.name == device.protocol) rememberBattery(candidate)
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
            if (it != null && batteryDeviceState.value?.protocol == ReadOnlyBms.ANT.name) {
                antRetryDelay = 2000L
            }
            val source = bms.state.value
            if (batteryEnabledState.value && batteryDeviceState.value?.id == source.address) {
                batteryCard.read(source.connected.orEmpty(), it)
                batteryHistory.read(source.address.orEmpty(), it)
            }
        }
    }
    private var previewSurface: Surface? = null
    private lateinit var p2p: P2pController
    internal lateinit var vehicleBle: NinebotVehicleBle
        private set
    internal val thinkerRideScanner by lazy { ThinkerRideBle.Scanner(this) }
    internal val easyConnBleScanner by lazy { EasyConnBleLink.Scanner(this) }
    private var easyConnBleLink: EasyConnBleLink? = null
    internal val eryaBleScanner by lazy { EryaBleLink.Scanner(this) }
    private var eryaBleLink: EryaBleLink? = null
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
    @Volatile private var yadeaCanvasSessionActive = false
    private var source: CarLifeSession? = null
    private var output: InstrumentOutput? = null
    private var browser: LanPreviewServer? = null
    @Volatile private var browserAvc: BrowserAvcFeed? = null
    private var browserUsesJpeg = false
    private var browserOwner = BrowserScreenOwner()
    private var rejectedCanvas: Pair<Int, Int>? = null
    private var wantedCanvas: Pair<Int, Int>? = null
    private var resizeTask: Runnable? = null
    private var lastResize = -10000L
    private var foreground = false
    private var autoOutput = false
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
        val initialModel = savedModel ?: state.value.model
        val savedResKey = settings.getString("carlife_resolution_mode", null)
        val savedResMode = portraitResolutionMode(initialModel,
            CarLifeResolutionMode.entries.find { it.name == savedResKey }
                ?: defaultCarLifeResolutionMode(initialModel))
        val (phoneW, phoneH) = phoneScreenSize()
        val (canvasW, canvasH) = resolveCarLifeCanvas(savedResMode, initialModel, phoneW, phoneH)
        mutableState.update {
            it.copy(fps = settings.getInt("fps", DEFAULT_CARLIFE_FPS).takeIf { fps -> fps in carLifeFrameRates } ?: DEFAULT_CARLIFE_FPS,
                resolutionMode = savedResMode,
                resolvedCanvasWidth = canvasW,
                resolvedCanvasHeight = canvasH,
                model = initialModel, browserScreens = savedBrowserScreens(),
                browserSound = settings.getBoolean("browser_sound", false),
                showAllP2pDevices = settings.getBoolean("show_all_p2p_devices", false),
                vehicleLabel = settings.getString("vehicle_label", "").orEmpty(),
                thinkerRideDevice = settings.getString("thinkerride_address", null)?.let { address ->
                    ThinkerRideBle.Device(address, settings.getString("thinkerride_name", "ThinkerRide") ?: "ThinkerRide")
                },
                easyConnBleDevice = settings.getString("easyconn_ble_address", null)?.let { address ->
                    EasyConnBleLink.Device(address, settings.getString("easyconn_ble_name", "EasyConn") ?: "EasyConn")
                },
                eryaBleDevice = settings.getString("erya_ble_address", null)?.let { address ->
                    EryaBleLink.Device(address, settings.getString("erya_ble_name", "仪表") ?: "仪表")
                })
        }
        vehicleBle = NinebotVehicleBle(this, ::record, ::vehicleNavigationChanged)
        vehicleBle.useSize(state.value.model)
        p2p = P2pController(this, object : P2pController.Listener {
            override fun log(message: String) = record(message)
            override fun peers(peers: List<WifiP2pDevice>) = mutableState.update { it.copy(peers = peers) }
            override fun route(next: P2pController.Route?) {
                if (apRoute || state.value.model.usesEasyConnBle || state.value.model.usesEryaBle || !state.value.model.isInstrument) return
                if (next != route) stopOutput()
                route = next
                mutableState.update { it.copy(
                    connected = next != null,
                    connecting = false,
                    connection = next?.let { "已连接 " + it.target().name() } ?: it.connection,
                    output = if (next == null && autoOutput) "等待连接仪表" else it.output,
                ) }
                if (next != null) {
                    val key = state.value.model.name
                    settings.edit().putString("target_name_" + key, next.target().name())
                        .putString("target_mac_" + key, next.target().mac()).apply()
                    if (needsVehicleNavigation && vehicleNavigationReady && pendingVehicleTarget == next.target()) {
                        bindVehicleTarget(next.target())
                    }
                    pendingVehicleTarget = null
                    if (autoOutput) startOutput(false)
                }
            }
            override fun connectionStatus(message: String, connecting: Boolean) {
                if (apRoute || state.value.model.usesEasyConnBle || state.value.model.usesEryaBle || !state.value.model.isInstrument) return
                mutableState.update { it.copy(connection = message, connecting = connecting) }
            }
        })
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

    internal fun scan() {
        if (state.value.model.isInstrument && !apRoute && !state.value.model.usesEryaBle) p2p.scan()
    }

    internal fun setShowAllP2pDevices(enabled: Boolean) {
        settings.edit().putBoolean("show_all_p2p_devices", enabled).apply()
        mutableState.update { it.copy(showAllP2pDevices = enabled) }
    }

    internal fun selectModel(model: InstrumentModel) {
        if (source != null || state.value.connecting || route != null || output != null) return
        if (state.value.model == model) return
        if (state.value.model.usesThinkerRide) thinkerRideScanner.stop()
        if (state.value.model.usesEasyConnBle) easyConnBleScanner.stop()
        if (state.value.model.usesEryaBle) eryaBleScanner.stop()
        val mode = if (settings.getString("carlife_resolution_mode", null) == null) {
            defaultCarLifeResolutionMode(model)
        } else portraitResolutionMode(model, state.value.resolutionMode)
        val (canvasW, canvasH) = resolvedCanvasFor(mode, model)
        mutableState.update {
            it.copy(model = model, resolutionMode = mode, resolvedCanvasWidth = canvasW, resolvedCanvasHeight = canvasH,
                peers = emptyList(), connection = "仪表未连接", output = "投屏未开始")
        }
        vehicleBle.useSize(model)
        settings.edit().putString("model", model.name).apply()
    }

    internal fun scanThinkerRide() {
        if (state.value.model.usesThinkerRide && output == null) thinkerRideScanner.start()
    }

    internal fun selectThinkerRideDevice(device: ThinkerRideBle.Device) {
        if (!state.value.model.usesThinkerRide || output != null || device !in thinkerRideScanner.state.value.devices) return
        thinkerRideScanner.stop()
        settings.edit().putString("thinkerride_address", device.address).putString("thinkerride_name", device.name).apply()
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
        settings.edit()
            .putString("easyconn_ble_address", device.address)
            .putString("easyconn_ble_name", device.name)
            .apply()
        val phoneId = settings.getString("easyconn_ble_phone_id", null)
            ?: java.util.UUID.randomUUID().toString().also { id ->
                settings.edit().putString("easyconn_ble_phone_id", id).apply()
            }
        mutableState.update { it.copy(easyConnBleDevice = device, connecting = true, connected = false) }
        easyConnBleLink?.close()
        lateinit var link: EasyConnBleLink
        link = EasyConnBleLink(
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

    internal fun connectEryaBle(device: EryaBleLink.Device) {
        if (!state.value.model.usesEryaBle || state.value.connecting || route != null) return
        eryaBleScanner.stop()
        settings.edit()
            .putString("erya_ble_address", device.address)
            .putString("erya_ble_name", device.name)
            .apply()
        mutableState.update { it.copy(eryaBleDevice = device, connecting = true, connected = false) }
        eryaBleLink?.close()
        lateinit var link: EryaBleLink
        link = EryaBleLink(
            context = applicationContext,
            device = device,
            onStatus = { message, connecting ->
                if (eryaBleLink === link) {
                    mutableState.update { it.copy(connection = message, connecting = connecting) }
                }
            },
            onLog = ::record,
            onRoute = { next ->
                if (eryaBleLink !== link) return@EryaBleLink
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
                if (eryaBleLink !== link) return@EryaBleLink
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
        if (!current.model.matchesP2p(device.deviceName, current.showAllP2pDevices)) return
        runCatching { Target(device.deviceName.orEmpty(), device.deviceAddress.orEmpty()) }
            .onSuccess {
                if (needsVehicleNavigation && vehicleNavigationReady) pendingVehicleTarget = it
                p2p.connect(it, false)
            }
            .onFailure { record("设备缺少完整名称或地址") }
    }

    internal fun disconnect() {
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

    internal fun instrumentGateway(): String {
        val model = state.value.model
        return settings.getString("gateway_" + model.name, model.apGateway).orEmpty()
    }

    internal fun connectInstrumentAp(gatewayOverride: String? = null) {
        val model = state.value.model
        if (!model.supportsAp || route != null || state.value.connecting) return
        val address = if (model.is500rr) gatewayOverride ?: instrumentGateway() else model.apGateway
        val connectivity = getSystemService(ConnectivityManager::class.java)
        val candidates = connectivity.allNetworks.mapNotNull { network ->
            if (connectivity.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true) return@mapNotNull null
            val properties = connectivity.getLinkProperties(network) ?: return@mapNotNull null
            val gateway = if (model.usesThinkerRide) null else {
                properties.routes.firstNotNullOfOrNull { candidate ->
                    val ip = candidate.gateway as? Inet4Address
                    ip?.takeIf { candidate.isDefaultRoute && (address == null || ip.hostAddress == address) }
                } ?: return@mapNotNull null
            }
            if (model.usesNamedAp) {
                val wifi = applicationContext.getSystemService(android.net.wifi.WifiManager::class.java)
                val ssid = runCatching { wifi.connectionInfo.ssid }.getOrNull()?.removeSurrounding("\"")
                if (!model.matches(ssid)) return@mapNotNull null
            }
            val local = properties.linkAddresses.firstNotNullOfOrNull { it.address as? Inet4Address } ?: return@mapNotNull null
            P2pController.Route(null, properties.interfaceName.orEmpty(), local, gateway, network)
        }
        val target = if (model.usesThinkerRide) {
            val active = connectivity.activeNetwork
            candidates.firstOrNull { it.network() == active } ?: candidates.singleOrNull()
        } else candidates.singleOrNull()
        if (target == null) {
            val hint = when {
                model.usesThinkerRide -> "请先在系统设置中加入仪表所在的 Wi-Fi 热点"
                address == null -> "请先加入当前档位对应的仪表 Wi-Fi，并允许系统读取 Wi-Fi 名称"
                else -> "请先在系统 Wi-Fi 中加入对应仪表热点（网关 $address）"
            }
            mutableState.update { it.copy(connection = hint) }
            return
        }
        if (model.is500rr) settings.edit().putString("gateway_" + model.name, address).apply()
        closeYadeaApLink()
        apRoute = true
        route = target
        mutableState.update { it.copy(connected = true, connection = "已连接仪表热点 · AP") }
        if (autoOutput) {
            if (model == InstrumentModel.YADEA) restartYadeaCarLifeSession()
            startOutput(false)
        }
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
                    if (autoOutput) {
                        restartYadeaCarLifeSession()
                        startOutput(false)
                    }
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

    /** CarWith 按车机标识保存横竖屏/分辨率设置，固定标识才能让设置稳定复用。 */
    private fun carLifeReceiverId(): String {
        val prefs = getSharedPreferences("carlife_identity", MODE_PRIVATE)
        val key = "receiver_id_" + state.value.model.name
        prefs.getString(key, null)?.takeIf { it.isNotBlank() }?.let { return it }
        val id = java.util.UUID.randomUUID().toString()
        prefs.edit().putString(key, id).apply()
        return id
    }

    private fun vehicleTargetKey(): String? = vehicleBle.state.value.saved?.let {
        "vehicle_route_${it.address}_${state.value.model.name}"
    }

    private fun pairedVehicleTarget(): Target? {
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
        settings.edit().putString(key + "_name", target.name()).putString(key + "_mac", target.mac()).apply()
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
        if (source != null || output != null) return
        val (phoneW, phoneH) = phoneScreenSize()
        val (canvasW, canvasH) = resolveCarLifeCanvas(mode, state.value.model, phoneW, phoneH)
        mutableState.update {
            it.copy(resolutionMode = mode, resolvedCanvasWidth = canvasW, resolvedCanvasHeight = canvasH)
        }
        settings.edit().putString("carlife_resolution_mode", mode.name).apply()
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
        requireNotNull(model.profile).let { profile ->
            val saved = settings.getString("output_area_${model.name}", null)
            if (saved == null && model == InstrumentModel.KOVE_800X_HARD) OutputDisplayArea(bottom = 30)
            else OutputDisplayArea.decode(saved)
                .bounded(profile.width(), profile.height())
        }

    internal fun saveDisplayArea(model: InstrumentModel, area: OutputDisplayArea) {
        if (output != null || state.value.model != model) return
        val profile = model.profile ?: return
        val bounded = area.bounded(profile.width(), profile.height())
        settings.edit().putString("output_area_${model.name}", bounded.encode()).apply()
    }

    internal fun startCarLife(
        withInstrument: Boolean = false,
        canReconnect: Boolean = false,
        host: LocalCarLifeHost? = null,
    ): Boolean {
        if (source != null) return false
        if (state.value.testPattern) stopOutput()
        keepRunning()
        rejectedCanvas = null
        wantedCanvas = null
        lastResize = -10000L
        autoOutput = withInstrument && state.value.model.isInstrument
        recovery.reset()
        needsVehicleNavigation = autoOutput && state.value.model.supportsVehicleBle && vehicleBle.state.value.saved != null
        vehicleNavigationReady = false
        canReconnectVehicleWifi = canReconnect
        pendingVehicleTarget = null
        val retryStarterRestart = host == LocalCarLifeHost.BAIDU_CARLIFE && Build.MANUFACTURER.equals("samsung", ignoreCase = true)
        connectCarLifeSource(host, retryStarterRestart)
        if (needsVehicleNavigation) {
            if (vehicleBle.startNavigation()) mutableState.update { it.copy(output = "正在通过蓝牙唤醒九号仪表…") }
            else mutableState.update { it.copy(output = vehicleBle.state.value.status) }
        } else if (autoOutput) prepareInstrument(canReconnect)
        return true
    }

    private fun connectCarLifeSource(
        host: LocalCarLifeHost?, retryStarterRestart: Boolean,
        target: Pair<Int, Int>? = null, fallback: Pair<Int, Int>? = null,
    ) {
        val previous = source.takeIf { target != null }
        val browserSize = if (state.value.model == InstrumentModel.BROWSER) {
            settings.getString("browser_preferred_size", null)?.split('×')?.let { parts ->
                val width = parts.getOrNull(0)?.toIntOrNull() ?: return@let null
                val height = parts.getOrNull(1)?.toIntOrNull() ?: return@let null
                browserCanvasSize(width, height)
            }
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
            instrumentCanvas(checkNotNull(model.profile), displayArea(model))
        } else {
            InstrumentOutput.WIDTH to InstrumentOutput.HEIGHT
        }
        val effectiveFps = if (state.value.model.profile?.usesMtxHandshake() == true || state.value.model.is500rr ||
            state.value.model == InstrumentModel.TIANYING_TA150) {
            state.value.model.profile?.let { minOf(state.value.fps, it.fps()) } ?: state.value.fps
        } else state.value.fps
        val size = target ?: browserSize ?: (preferredWidth to preferredHeight)
        val audio = if (state.value.model == InstrumentModel.BROWSER && state.value.browserSound)
            previous?.browserAudio ?: BrowserAudioFeed() else null
        val recoverySize = fallback ?: if (target == null && host == LocalCarLifeHost.BAIDU_CARLIFE &&
            size != (848 to 480) && !fullAmap && !usesPortraitDefault) 848 to 480 else null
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
        source = session
        previous?.close()
        session.attach(previewSurface)
        val hostLabel = host?.title ?: "车联组件"
        val connectTimeout = if (host == LocalCarLifeHost.VIVO_JOVI) 60_000L else 45_000L
        mutableState.update { it.copy(carLifeRunning = true, pictureReady = false, fullAmapPending = false, source = "等待 ${hostLabel} 的本机 CarLife 连接") }
        val connect = Runnable {
            if (source === session) receiver.execute { if (!session.link.isClosed) session.link.connect(connectTimeout) }
        }
        if (previous == null) connect.run() else main.postDelayed(connect, 850)
        if (fallback != null) main.postDelayed({
            if (source === session && !session.hasPicture) session.restoreCanvas()
        }, 8000)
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
                else finishSource(session, "等待 CarLife 首帧超时，请检查 ${hostLabel} 版本和连接界面")
            }
        }, connectTimeout + 30_000)
    }

    private fun vehicleNavigationChanged(ready: Boolean, message: String) {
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
            val canBleReconnect = canReconnect && EryaBleLink.hasPermissions(this, scan = false)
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
                saved == null -> "请先在输出设置中扫描并连接亿连仪表蓝牙"
                !canBleReconnect -> "请在输出设置中授权蓝牙与 Wi-Fi 权限后连接仪表"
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
        val key = model.name
        val name = settings.getString("target_name_" + key, null)
        val mac = settings.getString("target_mac_" + key, null)
        val target = if (needsVehicleNavigation) vehicleTarget
        else if (name != null && mac != null && model.matchesP2p(name, state.value.showAllP2pDevices)) {
            runCatching { Target(name, mac) }.getOrNull()
        } else null
        val message = when {
            needsVehicleNavigation && route != null -> "当前 Wi-Fi 仪表未与此车辆关联，请断开后重新选择仪表"
            state.value.connecting -> "等待连接仪表"
            target == null && needsVehicleNavigation -> "导航已开启，请扫描并选择这辆车的 Wi-Fi 仪表"
            target == null -> "请在当前输出中选择仪表"
            !canReconnect -> "请在当前输出中授权并连接仪表"
            else -> "正在重连上次的仪表"
        }
        mutableState.update { it.copy(output = message) }
        record("CarLife 自动输出 · " + message)
        if (route == null && target != null && canReconnect && !state.value.connecting) p2p.connect(target, true)
    }

    internal fun stopCarLife() {
        source?.let { finishSource(it, "CarLife 已停止") }
    }

    private fun finishSource(session: CarLifeSession, message: String) {
        if (source !== session) return
        source = null
        pendingHostLaunch = null
        wantedCanvas = null
        resizeTask?.let { main.removeCallbacks(it) }
        resizeTask = null
        stopBrowser()
        autoOutput = false
        endVehicleNavigation()
        if (!state.value.testPattern) {
            stopOutput()
            if (easyConnBleLink != null || eryaBleLink != null ||
                state.value.model == InstrumentModel.ZONGSHEN_RC401 && apRoute ||
                state.value.model == InstrumentModel.YADEA && apRoute) disconnect()
            mutableState.update { it.copy(output = "投屏已停止") }
        }
        session.close()
        mutableState.update { it.copy(carLifeRunning = false, pictureReady = false, fullAmapPending = false, source = message) }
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
        } else if (apRoute) {
            val link = getSystemService(ConnectivityManager::class.java).getLinkProperties(target.network())
            if (link == null ||
                (state.value.model.usesThinkerRide || state.value.model.is500rr) && link.linkAddresses.none { it.address == target.local() } ||
                state.value.model.is500rr && link.routes.none { it.isDefaultRoute && it.gateway == target.remote() }) {
                disconnect()
                return
            }
        }
        if (needsVehicleNavigation && (!vehicleNavigationReady || target.target() != pairedVehicleTarget())) return
        if ((!testPattern && source == null) || output != null) return
        val settings = state.value
        val model = settings.model
        val preset = model.profile ?: return
        val thinkerRideBle = if (model.usesThinkerRide) {
            val device = settings.thinkerRideDevice
            val message = when {
                device == null -> "请先扫描并选择仪表蓝牙"
                !ThinkerRideBle.hasPermissions(this, scan = false) -> "请允许蓝牙权限后重新连接仪表"
                else -> null
            }
            if (device == null || message != null) {
                mutableState.update { it.copy(output = message.orEmpty()) }
                return
            }
            thinkerRideScanner.stop()
            ThinkerRideBle(applicationContext, device.address, model.byteCatBLE)
        } else null
        keepRunning()
        if (model == InstrumentModel.YADEA) beginYadeaCanvasSession()
        lateinit var session: InstrumentOutput
        val profile = if (model == InstrumentModel.NINEBOT_FIVE) {
            StreamProfile(preset.width(), preset.height(), settings.fps.coerceAtMost(30),
                preset.bitrate(), 0, StreamProfile.Scale.FIT)
        } else preset
        var failed: String? = null
        session = InstrumentOutput(
            this, target, profile, if (testPattern) null else preview, displayArea(model),
            thinkerRideBle = thinkerRideBle,
            onGeometry = { width, height ->
                main.post {
                    if (output === session && !testPattern && model != InstrumentModel.CFMOTO_800MTX &&
                        !getSharedPreferences("android_navigation", MODE_PRIVATE).getBoolean("full_amap", false) &&
                        (width != profile.width() || height != profile.height())) {
                        scheduleCanvas(instrumentCanvas(profile, displayArea(model), width, height))
                    }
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
                        stopOutput(reason ?: failed ?: "仪表投屏会话已结束")
                        if (needsVehicleNavigation) {
                            autoOutput = false
                            endVehicleNavigation()
                        }
                    }
                }
            },
            onAcknowledged = { elapsed ->
                main.post { if (output === session) recovery.acknowledged(elapsed) }
            },
            onTransportLost = { reason ->
                main.post {
                    if (output !== session) return@post
                    val activeSource = source
                    val sameRouteRetry = model == InstrumentModel.VOGE_SR250GT || model.is500rr
                    val eryaRetry = model == InstrumentModel.TIANYING_TA150
                    val recover = !testPattern && autoOutput && activeSource != null &&
                        (sameRouteRetry || eryaRetry || model == InstrumentModel.NINEBOT_FIVE || model == InstrumentModel.NINEBOT_SEVEN) &&
                        route == target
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
            outputRunning = true,
            testPattern = testPattern,
            output = when {
                model == InstrumentModel.NINEBOT_JPEG -> "等待九号 4.3 寸仪表回应…"
                model == InstrumentModel.YADEA -> "正在连接雅迪仪表…"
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

    internal fun pauseOutput() {
        autoOutput = false
        endVehicleNavigation()
        stopOutput()
        if (easyConnBleLink != null || eryaBleLink != null ||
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
        val session = output ?: return
        output = null
        if (state.value.model.isInstrument) {
            wantedCanvas = null
            resizeTask?.let { main.removeCallbacks(it) }
        }
        session.stop()
        source?.enableInstrument(browserUsesJpeg)
        mutableState.update { it.copy(outputRunning = false, testPattern = false, output = message) }
        releaseForegroundIfIdle()
    }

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

    private fun recordBrowserScreen(id: String, width: Int, height: Int) {
        val canvas = browserCanvasSize(width, height)
        if (canvas != null && browserOwner.accepts(id, SystemClock.elapsedRealtime())) {
            scheduleCanvas(canvas)
            val preferred = "${canvas.first}×${canvas.second}"
            if (canvas != rejectedCanvas && settings.getString("browser_preferred_size", null) != preferred) {
                settings.edit().putString("browser_preferred_size", preferred).apply()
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
        return networks.distinct().firstNotNullOfOrNull { network ->
            if (connectivity.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true) null
            else connectivity.getLinkProperties(network)?.linkAddresses?.map { it.address }
                ?.filterIsInstance<Inet4Address>()?.firstOrNull { !it.isLoopbackAddress && !it.isLinkLocalAddress }
        }
    }

    internal fun startBrowser() {
        startBrowserAt(browserAddress())
    }

    internal fun startBrowserAt(address: Inet4Address?) {
        val current = source ?: return
        if (state.value.model != InstrumentModel.BROWSER || browser != null) return
        if (address == null) {
            record("请先加入 Wi-Fi，再启动局域网接收")
            mutableState.update { it.copy(output = "请先加入 Wi-Fi，再启动局域网接收") }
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
                enableJpeg = { main.post {
                    if (browser === session && !browserUsesJpeg) {
                        browserUsesJpeg = true
                        source?.enableInstrument(true)
                        record("浏览器回退到 MJPEG")
                    }
                } },
            )
            browser = session
            browserOwner = BrowserScreenOwner()
            browserAvc = avc
            mutableState.update { it.copy(browserUrl = session.url, output = "局域网接收已开启") }
        } catch (failure: java.io.IOException) {
            record("局域网接收启动失败：${failure.message}")
            mutableState.update { it.copy(output = "局域网接收启动失败，请检查端口 9888") }
        }
    }

    private fun stopBrowser() {
        val session = browser ?: return
        browser = null
        browserAvc = null
        browserUsesJpeg = false
        session.close()
        source?.enableInstrument(output != null && !state.value.testPattern)
        mutableState.update { it.copy(browserUrl = null) }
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
            if (state.value.model == InstrumentModel.BROWSER)
                settings.edit().putString("browser_preferred_size", "${fallback.first}×${fallback.second}").apply()
            rejectedCanvas = requested
            connectCarLifeSource(host, false, fallback)
        }
        // CarWith routes USAGE_MEDIA to a privileged loopback mix even when capture is disabled.
        // Its navigation usage stays in the media volume group without feeding the replay back in.
        private val xiaomi = host == LocalCarLifeHost.XIAOMI
        private val physicalOutput: (() -> android.media.AudioDeviceInfo?)? =
            if (host == LocalCarLifeHost.VIVO_JOVI || host == LocalCarLifeHost.OPPO) ::carWithPhysicalOutput else null
        private val excludeFromCapture = xiaomi || physicalOutput != null
        private val mediaAudio = CarLifeAudio(
            browserAudio,
            navigation = false,
            excludeFromCapture = excludeFromCapture,
            physicalOutput = physicalOutput,
            phoneUsage = if (xiaomi) android.media.AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE
                else android.media.AudioAttributes.USAGE_MEDIA,
        )
        private val navigationAudio = CarLifeAudio(
            null, navigation = true, excludeFromCapture = excludeFromCapture, physicalOutput = physicalOutput,
        )

        private val devices = object : android.media.AudioDeviceCallback() {
            private fun refresh() {
                if (source !== this@CarLifeSession || closed) return
                mediaAudio.refreshRoute()
                navigationAudio.refreshRoute()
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
            if (host == LocalCarLifeHost.BAIDU_CARLIFE && requested != (848 to 480)) preferExactCanvas()
            host?.let { configureHost(it.protocolMinor, it.defersChannels, it.officialDeviceInfo) }
        }
        private val surfaceDecoder = SurfaceAvcDecoder(main)
        private var instrumentDecoder: H264Decoder? = null
        private var instrumentWaitingForKey = false
        private var sps: ByteArray? = null
        private var pps: ByteArray? = null
        @Volatile private var initialized = false
        private var received = 0L
        private var lastReceived = 0L
        private var lastRendered = 0L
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
            mutableState.update { it.copy(source = message) }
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
                        mutableState.update { it.copy(pictureReady = true) }
                        record("CarLife 已接收首个完整关键帧")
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

        override fun onClosed(reason: String) = dispatch {
            val starterRestarted = retryStarterRestart && SystemClock.elapsedRealtime() - startedAt < 15000 &&
                reason.startsWith("视频通道断开")
            if (fallback != null && !hasPicture && initialized) {
                restoreCanvas()
            } else if (starterRestarted) {
                record("三星 CarLife 启动后重置连接，正在重连一次")
                stopBrowser()
                close()
                connectCarLifeSource(host, retryStarterRestart = false)
            } else finishSource(this, reason)
        }
        override fun onDecoderReady(width: Int, height: Int) = Unit
        override fun onDecoderError(message: String) {
            val failed = instrumentDecoder
            dispatch {
                if (failed !== instrumentDecoder) return@dispatch
                stopOutput("仪表转码失败 · " + message)
                record(message)
            }
        }

        override fun onBitmap(bitmap: Bitmap) = preview.update(bitmap)
        override fun onFrameRendered(totalFrames: Long, luminance: Int) = Unit

        @Synchronized
        fun attach(surface: Surface?) {
            if (!closed) surfaceDecoder.attach(surface)
        }

        fun requestFrame() {
            if (!link.isClosed) link.requestKeyframe()
        }

        @Synchronized
        fun enableInstrument(enabled: Boolean) {
            if ((instrumentDecoder != null) == enabled) return
            instrumentDecoder?.release()
            instrumentDecoder = if (enabled) {
                val profile = state.value.model.profile
                if (profile != null) H264Decoder(this, profile.width(), profile.height(), profile.fps() + 2)
                else H264Decoder(this, 960, 960, 30)
            } else null
            instrumentWaitingForKey = enabled
            preview.clear()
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
            lastReport = now
            lastReceived = received
            lastRendered = rendered
            android.util.Log.i("CarWithinPreview", description + " · 解码输入丢帧 " + surfaceDecoder.dropped)
            dispatch { mutableState.update { it.copy(source = description, width = actualWidth, height = actualHeight) } }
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
            if (surfaceDecoder.needsKeyFrame && now - lastRequested >= 3000) {
                lastRequested = now
                receiver.execute { requestFrame() }
            }
        }

        private fun dispatch(block: () -> Unit) {
            main.post { if (source === this) block() }
        }

        @Synchronized
        fun close() {
            closed = true
            runCatching { routing?.unregisterAudioDeviceCallback(devices) }
            link.stop()
            mediaAudio.close()
            navigationAudio.close()
            surfaceDecoder.closeCodec()
            instrumentDecoder?.release()
            instrumentDecoder = null
            preview.clear()
        }
    }

    companion object {
        private const val CHANNEL = "projection"
        private const val STOP = "com.example.carwithin.STOP_PROJECTION"
    }
}
