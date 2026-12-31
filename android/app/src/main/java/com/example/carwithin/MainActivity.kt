package com.example.carwithin

import android.Manifest
import android.app.Activity
import android.app.ActivityManager
import android.app.ActivityOptions
import android.app.PictureInPictureParams
import android.content.res.Configuration
import android.util.Rational
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.net.Uri
import android.graphics.SurfaceTexture
import android.view.TextureView
import android.view.ViewConfiguration
import kotlin.math.abs
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.view.MotionEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.remember
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlin.math.roundToInt
import com.example.carwithin.ui.theme.CarWithinTheme
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DateRange
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.border
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.zIndex
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color as UiColor
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.platform.LocalDensity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// Keep supported brands and their presets in the order used by the iOS output menu.
private val instrumentBrands = listOf(
    "九号" to listOf(InstrumentModel.NINEBOT_JPEG, InstrumentModel.NINEBOT_FIVE, InstrumentModel.NINEBOT_SEVEN),
    "台铃" to listOf(InstrumentModel.TAILING, InstrumentModel.TAILING_SEVEN),
    "极核" to listOf(InstrumentModel.ZEEHO, InstrumentModel.ZEEHO_AE5I, InstrumentModel.ZEEHO_SEPLUS, InstrumentModel.ZEEHO_AE2, InstrumentModel.ZEEHO_AE4I, InstrumentModel.ZEEHO_AE6, InstrumentModel.ZEEHO_AE3),
    "春风" to listOf(InstrumentModel.CFMOTO_5, InstrumentModel.CFMOTO_62, InstrumentModel.CFMOTO_700MT,
        InstrumentModel.CFMOTO_800MT, InstrumentModel.CFMOTO_800MT_COMPAT, InstrumentModel.CFMOTO_800MTX, InstrumentModel.CFMOTO_675SRR, InstrumentModel.CFMOTO_500SR,
        InstrumentModel.CFMOTO_450MT, InstrumentModel.CFMOTO_450NK, InstrumentModel.CFMOTO_675NK, InstrumentModel.CFMOTO_800NK_STANDARD, InstrumentModel.CFMOTO_800NK_ADVANCED),
    "本田" to listOf(InstrumentModel.HONDA_NS150LA, InstrumentModel.HONDA_NS125LA, InstrumentModel.HONDA_NS150GX, InstrumentModel.HONDA_NWG150, InstrumentModel.HONDA_NWZ150, InstrumentModel.HONDA_NWF150, InstrumentModel.WUYANG_NWT150_PRO_2025,
        InstrumentModel.WUYANG_NWT150_COMPAT),
    "光阳" to listOf(InstrumentModel.KYMCO_H150),
    "三阳" to listOf(InstrumentModel.SYM_CRUISYM_250_2026, InstrumentModel.SYM_HUSKY150_2026),
    "小牛" to listOf(InstrumentModel.NIU_NX_PRO),
    "力刻" to listOf(InstrumentModel.LIKEMOTO),
    "赛科龙" to listOf(InstrumentModel.ZONGSHEN_RT150E, InstrumentModel.ZONGSHEN_RT250, InstrumentModel.ZONGSHEN_RC401),
    "贝纳利" to listOf(InstrumentModel.BENELLI_TRK, InstrumentModel.BENELLI_552X_2024,
        InstrumentModel.BENELLI_552X_2024_TEST2, InstrumentModel.BENELLI_552X_2025, InstrumentModel.BENELLI_552X_2026),
    "高金" to listOf(InstrumentModel.GAOKIN_STORR500),
    "无极" to listOf(InstrumentModel.VOGE_250RR, InstrumentModel.VOGE_DS625X_2026, InstrumentModel.VOGE_DS800X, InstrumentModel.VOGE_SR150C, InstrumentModel.VOGE_SR250GT),
    "升仕" to listOf(InstrumentModel.ZONTES_150D, InstrumentModel.ZONTES_175V_2026, InstrumentModel.ZONTES_368E, InstrumentModel.ZONTES_368G, InstrumentModel.ZONTES_703RR, InstrumentModel.ZONTES_703RR_HEARTBEAT),
    "豪爵" to listOf(InstrumentModel.HAOJUE_UFR150_VVL),
    "钱江" to listOf(InstrumentModel.QJ_SRT550, InstrumentModel.QJ_SAISA_450, InstrumentModel.QJ_SAISA_550_ES, InstrumentModel.QJ_SAI_600_RS, InstrumentModel.QJ_XIAO_600_2024),
    "首驱" to listOf(InstrumentModel.SHOUQU_43, InstrumentModel.SHOUQU_FIVE, InstrumentModel.SHOUQU_FIVE_JPEG, InstrumentModel.SHOUQU_62),
    "张雪" to listOf(InstrumentModel.ZXMOTO_820R, InstrumentModel.ZXMOTO_500RR_2025, InstrumentModel.ZXMOTO_500RR_2026),
    "凯越" to listOf(InstrumentModel.KOVE_625X, InstrumentModel.KOVE_650,
        InstrumentModel.KOVE_450RR_ERYA, InstrumentModel.KOVE_450RR_MAN_ISLAND_1, InstrumentModel.KOVE_450R_2024, InstrumentModel.KOVE_450RR_MAN_ISLAND_2, InstrumentModel.KOVE_450RR_HP, InstrumentModel.KOVE_450R, InstrumentModel.KOVE_450_RALLY, InstrumentModel.KOVE_800X, InstrumentModel.KOVE_800X_HARD, InstrumentModel.KOVE_800X_TRAVEL_2023,
        InstrumentModel.KOVE_800X_TRAVEL_2024),
    "摩托莫里尼" to listOf(InstrumentModel.MORINI_XCAPE_1200),
    "荣 250" to listOf(InstrumentModel.RONG250),
    "天鹰" to listOf(InstrumentModel.TIANYING_TA150),
    "雅迪（实验）" to listOf(InstrumentModel.YADEA),
)

class MainActivity : ComponentActivity() {
    private var projection by mutableStateOf<ProjectionService?>(null)
    private var previewBeforeJovi = false
    private var choosingTarget by mutableStateOf(false)
    private var findingDevices by mutableStateOf(false)
    private var welcome by mutableStateOf(false)
    private var choosingHost by mutableStateOf(false)
    private var choosingPeer by mutableStateOf(false)
    private val nearbyPermission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (hasWifiPermission()) { projection?.discoverNearby() } else {
            android.widget.Toast.makeText(this, "请允许附近设备或精确位置后再查找", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private fun requestNearby() {
        if (hasWifiPermission()) projection?.discoverNearby()
        else nearbyPermission.launch(if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES)
            else arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
    }

    private var wifiPermissionDenied by mutableStateOf(false)
    private var apRequest by mutableStateOf(0)
    private var bound = false
    private var resumed by mutableStateOf(false)
    private var floatingPreview by mutableStateOf(false)
    private var honorAdapterNeedsHost by mutableStateOf(false)
    private var needsHonorSetup by mutableStateOf(false)
    private var showJoviBluetooth by mutableStateOf(false)
    private var showHostSetup by mutableStateOf(false)
    private val navigationPreferences by lazy { getSharedPreferences("android_navigation", MODE_PRIVATE) }
    private var fullAmapEnabled by mutableStateOf(false)
    private var amapFeedback by mutableStateOf<String?>(null)
    private var amapRequest = 0
    private var unrestricted by mutableStateOf(true)
    private val usesStartupManager = Build.BRAND.equals("HONOR", ignoreCase = true) ||
        Build.MANUFACTURER.equals("HUAWEI", ignoreCase = true)
    private var showBackgroundHelp by mutableStateOf(false)
    private var immersiveFullscreen by mutableStateOf(false)
    private var cutoutModeBeforeImmersive: Int? = null

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        floatingPreview = isInPictureInPictureMode
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // Re-hide bars after a dialog, notification shade, or PiP return gives the window focus back.
        if (hasFocus && immersiveFullscreen) applyImmersiveWindow(true)
    }

    private fun updateImmersiveFullscreen(enabled: Boolean) {
        if (immersiveFullscreen == enabled) return
        immersiveFullscreen = enabled
        applyImmersiveWindow(enabled)
    }

    private fun applyImmersiveWindow(enabled: Boolean) {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        if (enabled) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                if (cutoutModeBeforeImmersive == null) cutoutModeBeforeImmersive = window.attributes.layoutInDisplayCutoutMode
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                } else {
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
                if (window.attributes.layoutInDisplayCutoutMode != mode) {
                    window.attributes = window.attributes.apply { layoutInDisplayCutoutMode = mode }
                }
            }
            // Sticky immersive: edge swipe transiently reveals bars, then they auto-hide.
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
            controller.show(WindowInsetsCompat.Type.systemBars())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                cutoutModeBeforeImmersive?.let { mode ->
                    window.attributes = window.attributes.apply { layoutInDisplayCutoutMode = mode }
                }
            }
            cutoutModeBeforeImmersive = null
        }
    }
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            val service = (binder as ProjectionService.LocalBinder).service
            if (service.state.value.model != InstrumentModel.BROWSER) welcome = false
            projection = service
            if (resumed) projection?.resumeAntBattery()
            runCarLifeShortcut()
        }

        override fun onServiceDisconnected(name: ComponentName) {
            projection = null
        }
    }
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (hasWifiPermission()) {
            wifiPermissionDenied = false
            projection?.scan()
        } else {
            projection?.record("请授予附近 Wi-Fi 设备或精确位置权限，然后重新扫描")
            wifiPermissionDenied = true
        }
    }
    private val instrumentHotspotPermission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        projection?.inspectConnections()
    }
    private val scanHotspotPermission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        apRequest++
    }
    private val yadeaApPermission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        projection?.connectYadeaApAuto()
    }

    private fun connectYadeaAp() {
        val service = projection ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val missing = YadeaAp.missingPermissions(this)
            if (missing.isNotEmpty()) {
                yadeaApPermission.launch(missing)
                return
            }
        }
        service.connectYadeaApAuto()
    }
    private val thinkerRidePermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (ThinkerRideBle.hasPermissions(this, scan = true)) projection?.scanThinkerRide()
        else android.widget.Toast.makeText(this, "请允许仪表蓝牙扫描权限", android.widget.Toast.LENGTH_SHORT).show()
    }

    private fun scanThinkerRide() {
        val missing = ThinkerRideBle.permissions(scan = true).filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) projection?.scanThinkerRide() else thinkerRidePermissions.launch(missing.toTypedArray())
    }
    private var pendingEasyConnBleConnect: EasyConnBleLink.Device? = null
    private var pendingEasyConnBleShowAll = false
    private val easyConnBlePermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val connectTarget = pendingEasyConnBleConnect
        val showAll = pendingEasyConnBleShowAll
        pendingEasyConnBleConnect = null
        pendingEasyConnBleShowAll = false
        if (connectTarget != null) {
            if (EasyConnBleLink.hasPermissions(this, scan = false)) projection?.connectEasyConnBle(connectTarget)
            else android.widget.Toast.makeText(this, "请允许蓝牙与附近 Wi-Fi 设备权限", android.widget.Toast.LENGTH_SHORT).show()
        } else {
            if (EasyConnBleLink.hasPermissions(this, scan = true)) projection?.scanEasyConnBle(showAll)
            else android.widget.Toast.makeText(this, "请允许蓝牙与附近 Wi-Fi 设备权限", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private fun scanEasyConnBle(showAll: Boolean = false) {
        val missing = EasyConnBleLink.permissions(scan = true).filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) projection?.scanEasyConnBle(showAll) else {
            pendingEasyConnBleConnect = null
            pendingEasyConnBleShowAll = showAll
            easyConnBlePermissions.launch(missing.toTypedArray())
        }
    }

    private fun connectEasyConnBle(device: EasyConnBleLink.Device) {
        val missing = EasyConnBleLink.permissions(scan = false).filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) projection?.connectEasyConnBle(device) else {
            pendingEasyConnBleConnect = device
            pendingEasyConnBleShowAll = false
            easyConnBlePermissions.launch(missing.toTypedArray())
        }
    }
    private var pendingEryaBleConnect: TianYin150BleLink.Device? = null
    private var pendingEryaBleShowAll = false
    private var wifiPrompt by mutableStateOf(false)
    private var pendingWifiConnect: (() -> Unit)? = null
    private val eryaBlePermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val connectTarget = pendingEryaBleConnect
        val showAll = pendingEryaBleShowAll
        pendingEryaBleConnect = null
        pendingEryaBleShowAll = false
        if (connectTarget != null) {
            if (TianYin150BleLink.hasPermissions(this, scan = false)) connectEryaBle(connectTarget)
            else android.widget.Toast.makeText(this, "请允许蓝牙与附近 Wi-Fi 设备权限", android.widget.Toast.LENGTH_SHORT).show()
        } else {
            if (TianYin150BleLink.hasPermissions(this, scan = true)) projection?.scanEryaBle(showAll)
            else android.widget.Toast.makeText(this, "请允许蓝牙与附近 Wi-Fi 设备权限", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private fun scanEryaBle(showAll: Boolean = false) {
        val missing = TianYin150BleLink.permissions(scan = true).filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) projection?.scanEryaBle(showAll) else {
            pendingEryaBleConnect = null
            pendingEryaBleShowAll = showAll
            eryaBlePermissions.launch(missing.toTypedArray())
        }
    }

    private fun wifiEnabled(): Boolean =
        (applicationContext.getSystemService(Context.WIFI_SERVICE) as? android.net.wifi.WifiManager)?.isWifiEnabled == true

    private fun connectEryaBle(device: TianYin150BleLink.Device) {
        if (!wifiEnabled()) {
            pendingWifiConnect = { connectEryaBle(device) }
            wifiPrompt = true
            return
        }
        val missing = TianYin150BleLink.permissions(scan = false).filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) projection?.connectEryaBle(device) else {
            pendingEryaBleConnect = device
            pendingEryaBleShowAll = false
            eryaBlePermissions.launch(missing.toTypedArray())
        }
    }
    private var pendingVehicleScan = false
    private var restoreBatteryAfterPermission = false
    private fun performBatteryScan() {
        val service = projection ?: return
        if (!restoreBatteryAfterPermission || !service.resumeRememberedBattery()) service.findBatteryDevices()
    }
    private val batteryPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (NinebotVehicleBle.permissions(true).all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED })
            performBatteryScan()
    }

    private fun requestBatteryScan(restore: Boolean = false) {
        restoreBatteryAfterPermission = restore
        val missing = NinebotVehicleBle.permissions(true).filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) performBatteryScan() else batteryPermissions.launch(missing.toTypedArray())
    }
    private var pendingVehiclePair: NinebotVehicle? = null
    private val vehiclePermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val scan = pendingVehicleScan
        val pair = pendingVehiclePair
        pendingVehicleScan = false
        pendingVehiclePair = null
        if (NinebotVehicleBle.permissions(scan).all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) {
            if (scan) projection?.vehicleBle?.scan()
            else if (pair != null) projection?.vehicleBle?.pair(pair)
        } else {
            projection?.record("请在应用权限中允许九号车辆蓝牙访问")
            android.widget.Toast.makeText(this, "请允许九号车辆蓝牙权限", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private fun requestVehicleAccess(vehicle: NinebotVehicle? = null) {
        val scan = vehicle == null
        val missing = NinebotVehicleBle.permissions(scan).filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) {
            if (vehicle == null) projection?.vehicleBle?.scan() else projection?.vehicleBle?.pair(vehicle)
        } else {
            pendingVehicleScan = scan
            pendingVehiclePair = vehicle
            vehiclePermissions.launch(missing.toTypedArray())
        }
    }

    private val hostPreferences by lazy { getPreferences(MODE_PRIVATE) }
    private var preferredHost by mutableStateOf<LocalCarLifeHost?>(null)
    private var installedHosts by mutableStateOf(emptyList<LocalCarLifeHost>())
    private val selectedHost: LocalCarLifeHost?
        get() = LocalCarLifeHost.resolve(preferredHost, installedHosts)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        fullAmapEnabled = Build.VERSION.SDK_INT >= 29 && navigationPreferences.getBoolean("full_amap", false)
        enableEdgeToEdge()
        welcome = intent.action == Intent.ACTION_MAIN && !hostPreferences.contains("target_guide") &&
            getSharedPreferences("projection", MODE_PRIVATE).all.isEmpty()
        val savedHost = hostPreferences.getString("carlife_host", null)
        preferredHost = LocalCarLifeHost.entries.firstOrNull { it.name == savedHost }
        bound = bindService(Intent(this, ProjectionService::class.java), connection, Context.BIND_AUTO_CREATE)
        setContent { CarWithinTheme { Interface() } }
        CarLifeShortcut.publish(this)
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        projection?.resumeAntBattery()
        unrestricted = isUnrestricted()
        refreshCarLifeHosts()
        runCarLifeShortcut()
    }

    private fun refreshCarLifeHosts() {
        installedHosts = LocalCarLifeHost.installed(this)
        val enabled: (String) -> Boolean = { name ->
            runCatching { packageManager.getApplicationInfo(name, 0).enabled }.getOrDefault(false)
        }
        if (!wifiPrompt && pendingWifiConnect != null) {
            val action = pendingWifiConnect
            pendingWifiConnect = null
            if (wifiEnabled()) action?.invoke()
        }
        honorAdapterNeedsHost = LocalCarLifeHost.honorAdapterNeedsSeparateHost(enabled)
        needsHonorSetup = LocalCarLifeHost.needsHonorSetup(enabled)
        if (selectedHost != null) showHostSetup = false
    }

    private fun requireCarLifeHost(service: ProjectionService): LocalCarLifeHost? {
        refreshCarLifeHosts()
        return selectedHost ?: run {
            service.cancelPendingCarLifeStart()
            showHostSetup = true
            null
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        runCarLifeShortcut()
    }

    private fun runCarLifeShortcut() {
        val service = projection ?: return
        if (!resumed) return
        when (CarLifeShortcut.consume(intent)) {
            CarLifeShortcut.START -> startLocalCarLife(service)
            CarLifeShortcut.STOP -> service.stopCarLife()
            null -> Unit
        }
    }

    private fun startLocalCarLife(service: ProjectionService, checkBluetooth: Boolean = true, preview: Boolean = false) {
        val host = requireCarLifeHost(service) ?: return
        if (checkBluetooth && host == LocalCarLifeHost.VIVO_JOVI) {
            val connected = runCatching {
                getSystemService(android.media.AudioManager::class.java)
                    .getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS)
                    .any { isJoviBluetoothOutput(it.type) }
            }.getOrNull()
            if (connected == false) {
                previewBeforeJovi = preview
                showJoviBluetooth = true
                return
            }
        }
        val live = service.state.value
        if (!preview && live.model == InstrumentModel.LIKEMOTO && !live.connected && !live.connecting && hasWifiPermission() &&
            service.connectRememberedPeer(launchWhenReady = true)) return
        launchLocalCarLife(service, host, preview = preview)
    }

    private fun launchLocalCarLife(service: ProjectionService, host: LocalCarLifeHost, checkSetup: Boolean = true, preview: Boolean = false) {
        // Wi-Fi Direct / LocalOnlyHotspot (Erya BLE provisioning) are rejected while the app is
        // in the background, so keep CarWithin foreground until the instrument link is ready.
        val deferHost = service.state.value.model.usesEryaBle
        if (deferHost) service.setPendingHostLaunch { host.launch(this, service::record) }
        // Installation and consent may take longer than the connection timeout.
        if (checkSetup && host == LocalCarLifeHost.HONOR && needsHonorSetup) {
            service.cancelPendingCarLifeStart()
            if (deferHost) service.setPendingHostLaunch(null)
            host.launch(this, service::record)
            return
        }
        amapRequest++
        amapFeedback = null
        if (!service.startCarLife(withInstrument = !preview, canReconnect = hasWifiPermission(), host = host)) {
            if (deferHost) service.setPendingHostLaunch(null)
            return
        }
        service.setFullAmapPending(fullAmapEnabled)
        if (usesStartupManager) service.record("若退到后台或锁屏后画面停止，请检查 CarWithin 和车联组件的「允许后台活动」设置")
        else if (fullAmapEnabled && !unrestricted) service.record("省电策略可能影响锁屏投屏")
        if (host == LocalCarLifeHost.XIAOMI && fullAmapEnabled) warmUpAmapForXiaomi()
        val profile = service.state.value.model.profile
        if (host == LocalCarLifeHost.XIAOMI && profile != null && profile.height() > profile.width()) {
            service.record("小米 CarWith：已按 ${profile.width()}×${profile.height()} 竖屏原生画布请求；若画面仍为横屏，请在 CarWith「我的车」确认开启「竖屏显示」后重新连接")
        }
        if (deferHost) service.record("等待仪表蓝牙配网完成后自动打开 ${host.title}")
        else host.launch(this, service::record)
    }

    private val barHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var pendingBar: Runnable? = null
    private var pendingCode = 0

    private val heldBarKeys = mutableSetOf<Int>()

    override fun onKeyUp(keyCode: Int, event: android.view.KeyEvent): Boolean =
        heldBarKeys.remove(keyCode) || super.onKeyUp(keyCode,event)

    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent): Boolean {
        val service = projection
        val live = service?.state?.value
        val plus = event.keyCode == android.view.KeyEvent.KEYCODE_VOLUME_UP
        val volume = plus || event.keyCode == android.view.KeyEvent.KEYCODE_VOLUME_DOWN
        if (!volume || !resumed || service == null || live == null || !live.pictureReady ||
            !live.outputRunning || live.testPattern || !service.inputEnabled("volume_keys"))
            return super.onKeyDown(keyCode,event)
        val single = service.mapped(if (plus) BarGesture.PLUS else BarGesture.MINUS)
        val double = service.mapped(if (plus) BarGesture.DOUBLE_PLUS else BarGesture.DOUBLE_MINUS)
        if (single == HandlebarAction.NONE && double == HandlebarAction.NONE) return super.onKeyDown(keyCode,event)
        heldBarKeys.add(keyCode)
        if (event.repeatCount > 0) return true
        pendingBar?.let { last ->
            barHandler.removeCallbacks(last)
            pendingBar = null
            if (pendingCode == event.keyCode) {
                service.sendKey(double)
                return true
            }
            last.run()
        }
        if (double == HandlebarAction.NONE) service.sendKey(single)
        else {
            pendingCode = event.keyCode
            pendingBar = Runnable {
                pendingBar = null
                val now = service.state.value
                if (resumed && now.outputRunning && now.outputStartedMs == live.outputStartedMs &&
                    service.inputEnabled("volume_keys")) service.sendKey(single)
            }.also { barHandler.postDelayed(it, 300) }
        }
        return true
    }

    override fun onPause() {
        heldBarKeys.clear()
        barHandler.removeCallbacksAndMessages(null)
        pendingBar = null
        resumed = false
        super.onPause()
    }

    private enum class Page { HOME, SETTINGS, DISPLAY, KEYS, OUTPUT, VEHICLES, VEHICLE_NAME, BATTERY, BATTERY_DEVICE, BATTERY_SUPPORT, BATTERY_CARD, BATTERY_FIELDS, BATTERY_RECORDS, BATTERY_DETAILS, SOUND, ABOUT, HISTORY, DIAGNOSTICS, COFFEE, THANKS, SUPPORT_INFO, FULLSCREEN }

    @Composable
    private fun Interface() {
        var page by rememberSaveable { mutableStateOf(Page.HOME) }
        var pairingParent by rememberSaveable { mutableStateOf(Page.SETTINGS) }
        fun showPairing() {
            pairingParent = page
            page = Page.VEHICLES
        }
        var diagnosticsParent by rememberSaveable { mutableStateOf(Page.SETTINGS) }
        var outputParent by rememberSaveable { mutableStateOf(Page.HOME) }
        var coffeeFromSettings by rememberSaveable { mutableStateOf(false) }
        var supportRoot by rememberSaveable { mutableStateOf(Page.COFFEE) }
        fun showOutput(parent: Page) {
            outputParent = parent
            page = Page.OUTPUT
        }
        fun depth(destination: Page) = when (destination) {
            Page.HOME -> 0
            Page.OUTPUT -> if (outputParent == Page.SETTINGS) 2 else 1
            Page.SETTINGS, Page.FULLSCREEN -> 1
            Page.DISPLAY, Page.KEYS, Page.ABOUT, Page.DIAGNOSTICS, Page.VEHICLES, Page.VEHICLE_NAME, Page.BATTERY, Page.SOUND -> 2
            Page.COFFEE, Page.THANKS -> (if (supportRoot == Page.THANKS) 3 else 2) + if (destination == supportRoot) 0 else 1
            Page.BATTERY_DEVICE, Page.BATTERY_SUPPORT, Page.BATTERY_CARD, Page.BATTERY_RECORDS, Page.BATTERY_DETAILS, Page.HISTORY -> 3
            Page.BATTERY_FIELDS -> 4
            Page.SUPPORT_INFO -> if (supportRoot == Page.COFFEE) 3 else 5
        }
        var checking by remember { mutableStateOf(false) }
        var tryingMirror by remember { mutableStateOf(false) }
        var result by remember { mutableStateOf<UpdateResult?>(null) }
        var releaseDetails by remember { mutableStateOf<AndroidReleaseDetails?>(null) }
        var downloadingUpdate by remember { mutableStateOf<Pair<AndroidUpdates.Update, Boolean>?>(null) }
        var loadingRelease by remember { mutableStateOf<AndroidUpdates.Release?>(null) }
        var releaseError by remember { mutableStateOf<String?>(null) }
        val service = projection
        val state = service?.state?.collectAsState()?.value ?: ProjectionState()
        val pageState = rememberSaveableStateHolder()
        LaunchedEffect(service, resumed, state.browserLaunchPending) {
            if (resumed && service != null) {
                service.consumeBrowserLaunch()?.launch(this@MainActivity, service::record)
            }
        }
        val previewHost = remember { PreviewHostState() }
        LaunchedEffect(resumed, state.pictureReady, state.fullAmapPending) {
            if (resumed && state.pictureReady && state.fullAmapPending && service != null) {
                // The car host can still bring its default navigation to the front after the first video frame.
                delay(2_500)
                // Clearing the effect key before the display retries finish cancels this coroutine.
                openFullAmap(service, state.width, state.height)
                service.setFullAmapPending(false)
            }
        }
        LaunchedEffect(service, resumed, state.pendingCarLifeStart, state.connected, page) {
            if (service != null && resumed && state.pendingCarLifeStart && state.connected && !state.carLifeRunning) {
                service.cancelPendingCarLifeStart()
                if (page == Page.HOME) startLocalCarLife(service)
            }
        }
        val idle = service != null && !state.carLifeRunning && !state.outputRunning && !state.connecting
        fun check(manual: Boolean) {
            if (checking || downloadingUpdate != null || loadingRelease != null) return
            val currentSession = projection?.state?.value
            if (currentSession?.let { it.carLifeRunning || it.outputRunning || it.connecting } == true) {
                if (manual) result = UpdateResult("请先停止投屏", "结束连接或投屏后再检查更新。")
                return
            }
            checking = true
            lifecycleScope.launch {
                var notice: AndroidReleaseDetails? = null
                var listing: SharedApk? = null
                fun canShow(): Boolean {
                    val live = projection?.state?.value ?: return false
                    return resumed && !findingDevices && !choosingTarget && !welcome && !showHostSetup && !showJoviBluetooth && !showBackgroundHelp && !live.carLifeRunning && !live.outputRunning && !live.connecting &&
                        result == null && releaseDetails === notice && page == (if (manual) Page.ABOUT else Page.HOME)
                }
                fun showMirror(apk: SharedApk) {
                    if (!canShow() || (!manual && !apk.shouldNotify(BuildConfig.VERSION_CODE,
                            AndroidUpdates.isIgnored(this@MainActivity, apk.build)))) return
                    releaseError = null
                    notice = AndroidReleaseDetails(null, automatic = !manual, listing = apk)
                    releaseDetails = notice
                }
                try {
                    val update = checkWithMirror(onFallback = { tryingMirror = true }) { apk ->
                        listing = apk
                        if (manual) showMirror(apk)
                    }
                    AndroidUpdates.markChecked(this@MainActivity)
                    if (!canShow()) return@launch
                    if (manual || (update != null && update.build > BuildConfig.VERSION_CODE &&
                            update.minSdk <= Build.VERSION.SDK_INT &&
                            !AndroidUpdates.isIgnored(this@MainActivity, update.build))) {
                        if (update == null) {
                            releaseDetails = null
                            result = UpdateResult("尚无 Android 发布", "公开发布后，可在这里查看版本与下载入口。")
                        } else {
                            releaseError = null
                            releaseDetails = AndroidReleaseDetails(update.release, update, automatic = !manual,
                                listing = listing?.takeIf { manual && it.matches(update) })
                        }
                    }
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    AndroidUpdates.markChecked(this@MainActivity, failed = true)
                    if (failure is java.io.IOException && listing != null) {
                        if (notice == null) listing?.let(::showMirror)
                    } else if (manual && canShow()) {
                        releaseDetails = null
                        val network = failure is java.io.IOException
                        result = UpdateResult("检查更新失败",
                            if (network) "暂时无法读取版本信息，请检查网络后重试，或前往夸克手动查看安卓安装包。"
                            else "无法验证发布信息，请稍后重试。",
                            quark = network, retry = true)
                    }
                } finally {
                    tryingMirror = false
                    checking = false
                }
            }
        }
        val homeIdle = resumed && !findingDevices && !choosingTarget && !welcome && page == Page.HOME && !state.carLifeRunning && !state.outputRunning && !showHostSetup && !showJoviBluetooth
        LaunchedEffect(service, homeIdle, state.model, state.connected) {
            if (!homeIdle || state.connected || state.connecting || state.pendingCarLifeStart || service == null) return@LaunchedEffect
            val model = state.model
            if (model.quickAp) service.refreshHotspot()
            if (model.quickPeer && !state.scanning && hasWifiPermission() && service.state.value.hotspot?.let { model.quickAddress(it) } == null) {
                service.discoverNearby()
            }
            while (model.quickAp) {
                delay(3000)
                service.refreshHotspot()
            }
        }
        LaunchedEffect(service, resumed, page) {
            if (!resumed || (page != Page.HOME && !findingDevices)) service?.stopDiscovery()
        }
        val choosing = choosingTarget || choosingHost || choosingPeer || findingDevices || welcome
        if (findingDevices && service != null) {
            NearbyDevices(service, state, resumed, selecting = choosingTarget,
                wifi = { open("", android.provider.Settings.ACTION_WIFI_SETTINGS) },
                dismiss = { findingDevices = false })
        }
        LaunchedEffect(service, resumed, page, choosing) {
            if (!resumed || page != Page.HOME || choosing) service?.cancelWake()
        }
        val canAutoCheck = resumed && idle && !choosing && !state.pendingCarLifeStart && !showHostSetup && !showJoviBluetooth && !showBackgroundHelp && !checking && downloadingUpdate == null &&
            releaseDetails == null && result == null && page == Page.HOME
        LaunchedEffect(canAutoCheck, service, state.model, selectedHost, needsHonorSetup, state.connected) {
            if (canAutoCheck && service != null && service.automatic(state.model) && selectedHost != null &&
                !(selectedHost == LocalCarLifeHost.HONOR && needsHonorSetup)) {
                delay(if (state.connected) 350L else 1500L)
                while (true) {
                    if (service.instrumentReady(hasWifiPermission()) && resumed && page == Page.HOME) {
                        startLocalCarLife(service)
                        break
                    }
                    delay(2500)
                }
            }
        }
        LaunchedEffect(canAutoCheck) {
            if (!canAutoCheck) return@LaunchedEffect
            delay(2_000)
            while (true) {
                if (AndroidUpdates.isDue(this@MainActivity)) check(false)
                delay(60_000)
            }
        }
        LaunchedEffect(Unit) {
            if (BuildConfig.DEBUG && intent.getBooleanExtra("show_update_preview", false)) {
                intent.removeExtra("show_update_preview")
                val release = AndroidUpdates.Release("android-v1.0.8", "CarWithin Android 1.0.8",
                    "此弹窗用于预览自动更新界面。", "", 14_000_000L, true)
                val update = AndroidUpdates.Update(release, "1.0.8", BuildConfig.VERSION_CODE + 1,
                    26, release.notes, "", 14_000_000L, "")
                releaseDetails = AndroidReleaseDetails(release, update, automatic = true, preview = true)
            }
        }
        fun back() {
            page = when (page) {
                Page.VEHICLES -> pairingParent
                Page.DIAGNOSTICS -> diagnosticsParent
                Page.DISPLAY, Page.KEYS, Page.ABOUT, Page.VEHICLE_NAME, Page.BATTERY, Page.SOUND -> Page.SETTINGS
                Page.BATTERY_FIELDS -> Page.BATTERY_CARD
                Page.BATTERY_DEVICE, Page.BATTERY_SUPPORT, Page.BATTERY_CARD, Page.BATTERY_RECORDS, Page.BATTERY_DETAILS -> Page.BATTERY
                Page.HISTORY -> Page.ABOUT
                Page.SUPPORT_INFO -> supportRoot
                Page.COFFEE, Page.THANKS -> if (page != supportRoot) supportRoot
                    else if (supportRoot == Page.THANKS) Page.ABOUT else Page.SETTINGS
                Page.OUTPUT -> outputParent
                else -> Page.HOME
            }
        }
        BackHandler(page != Page.HOME) { back() }
        val inFullscreen = (page == Page.FULLSCREEN || floatingPreview) && service != null
        val previewVisible = inFullscreen ||
            (page == Page.HOME && service != null && state.carLifeRunning && state.pictureReady)
        val hasModal = result != null || releaseDetails != null || downloadingUpdate != null
        val preserveVirtualIme = previewVisible && fullAmapEnabled && !hasModal
        // Keep Back/gesture input deliverable while the preview's input method belongs to the virtual display.
        val previewFocusFlag = WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
        DisposableEffect(preserveVirtualIme, previewFocusFlag) {
            if (preserveVirtualIme) window.addFlags(previewFocusFlag)
            onDispose {
                if (preserveVirtualIme) window.clearFlags(previewFocusFlag)
            }
        }
        val immersiveFullscreen = page == Page.FULLSCREEN && service != null && !floatingPreview
        DisposableEffect(immersiveFullscreen) {
            updateImmersiveFullscreen(immersiveFullscreen)
            onDispose { if (immersiveFullscreen) updateImmersiveFullscreen(false) }
        }
        val fullscreenLandscape = page == Page.FULLSCREEN && !floatingPreview && service != null && state.width >= state.height
        DisposableEffect(fullscreenLandscape) {
            requestedOrientation = if (fullscreenLandscape) {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            } else {
                ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
            onDispose {
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
        }
        Box(
            Modifier.fillMaxSize()
                .onGloballyPositioned { previewHost.updateRootOrigin(it.positionInRoot()) },
        ) {
        if (inFullscreen) {
            BoxWithConstraints(Modifier.fillMaxSize().background(UiColor(0xFF030819))) {
                val videoRatio = state.width.toFloat() / state.height.coerceAtLeast(1)
                val containerRatio = if (maxHeight > 0.dp) maxWidth / maxHeight else videoRatio
                val fit = if (containerRatio > videoRatio) {
                    Modifier.fillMaxHeight().aspectRatio(videoRatio, matchHeightConstraintsFirst = true)
                } else {
                    Modifier.fillMaxWidth().aspectRatio(videoRatio)
                }
                Box(fit.align(Alignment.Center)) {
                    PreviewSlotBox(
                        host = previewHost,
                        kind = PreviewSlotKind.Fullscreen,
                        active = true,
                        radius = 0.dp,
                        border = null,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        } else {
            Scaffold(
                containerColor = MaterialTheme.colorScheme.background,
                topBar = {
                    Box(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background)
                        .statusBarsPadding().heightIn(min = 58.dp).padding(horizontal = 16.dp)) {
                        val title = when (page) {
                            Page.HOME -> "CarWithin"
                            Page.SETTINGS -> "设置"
                            Page.OUTPUT -> if (state.model.isInstrument) "仪表连接" else "浏览器访问"
                            Page.DISPLAY -> "画面与布局"
                            Page.KEYS -> "车把按键"
                            Page.VEHICLES -> "车辆配对"
                            Page.VEHICLE_NAME -> "车辆名称与按钮"
                            Page.BATTERY -> "电池与 BMS"
                            Page.BATTERY_DEVICE -> "BMS 连接设备"
                            Page.BATTERY_SUPPORT -> "板型与支持范围"
                            Page.BATTERY_CARD -> "BMS 卡片显示"
                            Page.BATTERY_FIELDS -> "字段顺序"
                            Page.BATTERY_RECORDS -> "本次统计与记录"
                            Page.BATTERY_DETAILS -> "电池详情"
                            Page.SOUND -> "声音"
                            Page.ABOUT -> "关于"
                            Page.HISTORY -> "版本记录"
                            Page.DIAGNOSTICS -> "反馈与诊断"
                            Page.COFFEE -> "请我喝杯咖啡"
                            Page.THANKS -> "赞赏与支持"
                            Page.SUPPORT_INFO -> "名单说明"
                            Page.FULLSCREEN -> "CarLife"
                        }
                        val rootPage = page == Page.HOME || page == Page.SETTINGS
                        Text(title, modifier = if (rootPage) Modifier.align(Alignment.CenterStart).padding(start = 4.dp, end = 56.dp)
                            else Modifier.align(Alignment.Center).padding(horizontal = 56.dp),
                            textAlign = if (rootPage) TextAlign.Start else TextAlign.Center,
                            style = if (rootPage) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold)
                        if (page != Page.HOME && page != Page.SETTINGS) {
                            NavigationButton(Icons.AutoMirrored.Outlined.ArrowBack, "返回",
                                Modifier.align(Alignment.CenterStart), onClick = ::back)
                        }
                        when (page) {
                            Page.HOME -> NavigationButton(Icons.Outlined.Settings, "设置",
                                Modifier.align(Alignment.CenterEnd)) { page = Page.SETTINGS }
                            Page.SETTINGS -> NavigationButton(Icons.Outlined.Check, "完成",
                                Modifier.align(Alignment.CenterEnd), primary = true, onClick = ::back)
                            Page.COFFEE, Page.THANKS -> NavigationButton(Icons.Outlined.Info, "名单说明",
                                Modifier.align(Alignment.CenterEnd)) { page = Page.SUPPORT_INFO }
                            else -> Unit
                        }
                    }
                },
            ) { padding ->
                AnimatedContent(
                    targetState = page,
                    modifier = Modifier.fillMaxSize().padding(padding).clipToBounds(),
                    transitionSpec = {
                        val direction = if (depth(targetState) >= depth(initialState)) 1 else -1
                        (slideInHorizontally(tween(250, easing = FastOutSlowInEasing)) { direction * it / 5 } +
                            fadeIn(tween(200))) togetherWith
                            (slideOutHorizontally(tween(220, easing = FastOutSlowInEasing)) { -direction * it / 7 } +
                                fadeOut(tween(140)))
                    },
                    label = "CarWithin page transition",
                ) { visiblePage ->
                    pageState.SaveableStateProvider(visiblePage.name) {
                        if (visiblePage == Page.COFFEE || visiblePage == Page.THANKS) {
                            SupportContent(
                                coffee = visiblePage == Page.COFFEE,
                                autoOpenAlipay = page == Page.COFFEE && visiblePage == page && coffeeFromSettings,
                            )
                            return@SaveableStateProvider
                        }
                        val scrollState = rememberScrollState()
                        Column(
                            Modifier.fillMaxSize()
                                .onGloballyPositioned { coordinates ->
                                    val topLeft = coordinates.positionInRoot()
                                    previewHost.updateHomeViewport(
                                        Rect(
                                            topLeft.x,
                                            topLeft.y,
                                            topLeft.x + coordinates.size.width,
                                            topLeft.y + coordinates.size.height,
                                        ),
                                    )
                                }
                                .verticalScroll(scrollState)
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(if (visiblePage == Page.HOME) 12.dp else 18.dp),
                        ) {
                            when (visiblePage) {
                                Page.HOME -> {
                                    if (service == null) Text("正在启动投屏服务…")
                                    else Home(service, state, { showOutput(Page.HOME) }, ::showPairing, { page = Page.FULLSCREEN },
                                        visiblePage == page, previewHost, scrollState) {
                                        diagnosticsParent = Page.HOME
                                        page = Page.DIAGNOSTICS
                                    }
                                }
                                Page.OUTPUT -> if (service != null) Output(service, state, ::showPairing)
                                Page.VEHICLES -> if (service != null) VehiclePairing(service, state)
                                Page.VEHICLE_NAME -> if (service != null) VehicleName(service, state)
                                Page.BATTERY -> if (service != null) BatteryOverview(service,
                                    toggle = { enabled ->
                                        service.setBatteryReading(enabled)
                                        if (enabled && service.rememberedBattery.value != null) requestBatteryScan(restore = true)
                                    }, device = { page = Page.BATTERY_DEVICE }, support = { page = Page.BATTERY_SUPPORT },
                                    card = { page = Page.BATTERY_CARD }, records = { page = Page.BATTERY_RECORDS },
                                    details = { page = Page.BATTERY_DETAILS })
                                Page.BATTERY_DEVICE -> if (service != null) BatteryConnectionSettings(service) {
                                    if (service.bms.state.value.scanning) service.stopBatteryDiscovery()
                                    else {
                                        service.setBatteryReading(true)
                                        requestBatteryScan()
                                    }
                                }
                                Page.BATTERY_SUPPORT -> if (service != null) BatterySupportSettings(service)
                                Page.BATTERY_CARD -> if (service != null) {
                                    val frame by service.batteryCard.frame.collectAsState()
                                    BatteryCardSettings(frame.config, frame.reading, state.imported?.profile ?: state.model.profile,
                                        onFields = { page = Page.BATTERY_FIELDS }, update = service.batteryCard::update)
                                }
                                Page.BATTERY_FIELDS -> if (service != null) {
                                    val config by service.batteryCard.config.collectAsState()
                                    BatteryFieldSettings(config, service.batteryCard::update)
                                }
                                Page.BATTERY_RECORDS -> if (service != null) {
                                    val remembered by service.rememberedBattery.collectAsState()
                                    Group("骑行记录") {
                                        BatteryRideSettings(service.batteryHistory,
                                            remembered?.id, remembered?.name, state.vehicleLabel)
                                    }
                                }
                                Page.BATTERY_DETAILS -> if (service != null) BatteryDetailSettings(service)
                                Page.SOUND -> if (service != null) SoundSettings(service, state)
                                Page.SETTINGS -> {
                                    Group("连接与设备") {
                                        if (service != null) ModelSelector(service, state)
                                        else Setting(Icons.Outlined.Share, Indigo, "投屏目标", state.model.title, enabled = false)
                                        Rule()
                                        HostSelector(state)
                                        Rule()
                                        Setting(ImageVector.vectorResource(R.drawable.ic_output_screen), Blue,
                                            if (state.model.isInstrument) "仪表连接" else "浏览器访问",
                                            if (state.model.isInstrument) (if (state.connected) "已连接" else state.model.connectionMethod) else "局域网") {
                                            showOutput(Page.SETTINGS)
                                        }
                                        Rule()
                                        Setting(Icons.Outlined.Settings, Blue, "Wi-Fi 与网络", "系统设置", external = true) {
                                            open("", android.provider.Settings.ACTION_WIFI_SETTINGS)
                                        }
                                        if (service != null && state.model.supportsVehicleBle) {
                                            val ble by service.vehicleBle.state.collectAsState()
                                            Rule()
                                            Setting(Icons.Outlined.Share, Blue, "车辆配对", ble.saved?.name ?: "未选车辆") {
                                                showPairing()
                                            }
                                        }
                                    }
                                    Group("画面与声音") {
                                        val size = state.browserPlan(selectedHost)
                                        Setting(ImageVector.vectorResource(R.drawable.ic_frame_speed), Green, "画面与布局",
                                            when {
                                                state.pictureReady -> "${state.width}×${state.height}"
                                                state.model.isInstrument -> "跟随车型"
                                                else -> "${size.first}×${size.second}"
                                            }) { page = Page.DISPLAY }
                                        Rule()
                                        Setting(Icons.Outlined.PlayArrow, Orange, "声音输出",
                                            if (!state.model.isInstrument && state.browserSound) "Wi-Fi 伴音" else "手机或蓝牙") { page = Page.SOUND }
                                        if (Build.VERSION.SDK_INT >= 29) {
                                            Rule()
                                            Setting(Icons.AutoMirrored.Outlined.ArrowForward, Blue, "高德完整地图",
                                                subtitle = if (selectedHost == LocalCarLifeHost.XIAOMI)
                                                    "CarWith 卡片无法在此切换路线。完整地图打开后，请在高德选择骑行或电动车路线。" else null,
                                                trailing = {
                                                Switch(fullAmapEnabled, onCheckedChange = { enabled ->
                                                    amapRequest++
                                                    amapFeedback = null
                                                    fullAmapEnabled = enabled
                                                    if (!enabled) projection?.setFullAmapPending(false)
                                                    navigationPreferences.edit().putBoolean("full_amap", enabled).apply()
                                                })
                                            })
                                        }
                                    }
                                    if (Build.VERSION.SDK_INT >= 29 || state.model.canProbe) Group("后台与自动化") {
                                        if (Build.VERSION.SDK_INT >= 29) {
                                            if (usesStartupManager) {
                                                Setting(Icons.Outlined.CheckCircle, Blue, "后台与锁屏", "设置说明") {
                                                    showBackgroundHelp = true
                                                }
                                            } else {
                                                Setting(Icons.Outlined.CheckCircle, if (unrestricted) Green else Orange, "锁屏继续投屏",
                                                    if (unrestricted) "已允许" else "去设置", external = !unrestricted) { openAppDetails() }
                                            }
                                        }
                                        if (service != null && state.model.canProbe) {
                                            if (Build.VERSION.SDK_INT >= 29) Rule()
                                            AutomaticStart(service, state)
                                        }
                                    }
                                    Group("车辆与配件") {
                                        Setting(Icons.Outlined.Build, Blue, "车辆名称与按钮") { page = Page.VEHICLE_NAME }
                                        if (state.model.isInstrument) {
                                            Rule()
                                            Setting(Icons.Outlined.Settings, Gray, "车把按键", "实验") { page = Page.KEYS }
                                        }
                                        Rule()
                                        Setting(Icons.Outlined.CheckCircle, Green, "电池与 BMS") { page = Page.BATTERY }
                                    }
                                    Group("帮助与支持") {
                                        Setting(Icons.AutoMirrored.Outlined.List, Orange, "使用说明") {
                                            result = UpdateResult("使用说明", state.model.usage)
                                        }
                                        Rule()
                                        Setting(Icons.Outlined.FavoriteBorder, Red, "关注作者", "抖音", external = true) { open("https://v.douyin.com/x64M2NbYj0A/") }
                                        Rule()
                                        Setting(ImageVector.vectorResource(R.drawable.ic_support_coffee), Orange, "请我喝杯咖啡", "支付宝") {
                                            supportRoot = Page.COFFEE
                                            coffeeFromSettings = true
                                            page = Page.COFFEE
                                        }
                                        Rule()
                                        Setting(Icons.Outlined.Build, Indigo, "反馈与诊断", "导出日志") {
                                            diagnosticsParent = Page.SETTINGS
                                            page = Page.DIAGNOSTICS
                                        }
                                        Rule()
                                        Setting(Icons.Outlined.Info, Blue, "关于", BuildConfig.VERSION_NAME) { page = Page.ABOUT }
                                    }
                                }
                                Page.DISPLAY -> {
                                    Group("画面参数") {
                                        if (service != null && state.model.isInstrument) {
                                            var editingArea by remember(state.model) { mutableStateOf(false) }
                                            Setting(Icons.Outlined.Build, Gray, "显示区域",
                                                subtitle = if (state.model == InstrumentModel.VOGE_SR250GT) "可避让原车指示灯" else null,
                                                enabled = !state.outputRunning) { editingArea = true }
                                            if (editingArea) OutputDisplayAreaDialog(state.model, service.displayArea(state.model), imported = state.imported,
                                                dismiss = { editingArea = false }) {
                                                service.saveDisplayArea(state.model, it)
                                                editingArea = false
                                            }
                                            Rule()
                                        }
                                        var expanded by remember { mutableStateOf(false) }
                                        Box {
                                            Setting(ImageVector.vectorResource(R.drawable.ic_frame_speed), Green, "请求帧率", "${state.fps} FPS",
                                                enabled = idle, selector = true) { expanded = true }
                                            DropdownMenu(expanded, { expanded = false }) {
                                                carLifeFrameRates.forEach { fps ->
                                                    DropdownMenuItem(text = { Text("$fps FPS") }, onClick = {
                                                        service?.selectFps(fps)
                                                        expanded = false
                                                    })
                                                }
                                            }
                                        }
                                        if (Build.VERSION.SDK_INT >= 29 && (fullAmapEnabled || state.model == InstrumentModel.CFMOTO_800MTX) &&
                                            state.model != InstrumentModel.BROWSER) {
                                            Rule()
                                            var resolutionExpanded by remember { mutableStateOf(false) }
                                            Box {
                                                val currentCanvas = service?.resolvedCanvasFor(state.resolutionMode, state.model)
                                                    ?: (state.resolvedCanvasWidth to state.resolvedCanvasHeight)
                                                val resValue = when (state.resolutionMode) {
                                                    CarLifeResolutionMode.PHONE_PROPORTIONAL,
                                                    CarLifeResolutionMode.INSTRUMENT_SMOOTH,
                                                    CarLifeResolutionMode.INSTRUMENT_PROPORTIONAL ->
                                                        "${state.resolutionMode.title}（${currentCanvas.first}×${currentCanvas.second}）"
                                                    else -> state.resolutionMode.title
                                                }
                                                Setting(Icons.Outlined.Build, Blue, "画布分辨率", resValue,
                                                    enabled = idle, selector = true) { resolutionExpanded = true }
                                                DropdownMenu(resolutionExpanded, { resolutionExpanded = false }) {
                                                    CarLifeResolutionMode.entries.filter { it.availableFor(state.model) }.forEach { mode ->
                                                        val size = service?.resolvedCanvasFor(mode, state.model)
                                                        val label = when (mode) {
                                                            CarLifeResolutionMode.PHONE_PROPORTIONAL,
                                                            CarLifeResolutionMode.INSTRUMENT_SMOOTH,
                                                            CarLifeResolutionMode.INSTRUMENT_PROPORTIONAL ->
                                                                if (size != null) "${mode.title} · ${size.first}×${size.second}（${mode.note}）"
                                                                else "${mode.title}（${mode.note}）"
                                                            else -> "${mode.title}（${mode.note}）"
                                                        }
                                                        DropdownMenuItem(text = { Text(label) }, onClick = {
                                                            service?.selectResolutionMode(mode)
                                                            resolutionExpanded = false
                                                        })
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    if (service != null && state.model == InstrumentModel.BROWSER) {
                                        Group("浏览器投屏") {
                                            BrowserResolutionRow(service, state, selectedHost)
                                            Rule()
                                            Setting(Icons.Outlined.CheckCircle, Blue, "下次请求",
                                                state.browserPlan(selectedHost).dimensions)
                                            if (state.pictureReady) {
                                                Rule()
                                                Setting(Icons.Outlined.CheckCircle, Green, "当前画面", (state.width to state.height).dimensions)
                                            }
                                        }
                                    }
                                }
                                Page.KEYS -> if (service != null && state.model.isInstrument) HandlebarOptions(service, state)
                                Page.ABOUT -> {
                                    Group {
                                        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 28.dp),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Image(painterResource(R.drawable.carwithin_ios_icon), null,
                                                Modifier.size(76.dp).clip(RoundedCornerShape(16.dp)))
                                            Text("CarWithin", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Medium)
                                            Text("版本 ${BuildConfig.VERSION_NAME}（${BuildConfig.VERSION_CODE}）",
                                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            Text("在 Android 手机上运行本机 CarLife，并把画面投送到兼容仪表。",
                                                modifier = Modifier.padding(top = 4.dp), textAlign = TextAlign.Center,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                style = MaterialTheme.typography.bodyMedium)
                                        }
                                    }
                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Group {
                                            Setting(Icons.Outlined.Share, Indigo, "GitHub 项目", external = true) { open(AndroidUpdates.REPO) }
                                            Rule()
                                            val checkStatus = when {
                                                tryingMirror -> "正在尝试备用渠道"
                                                checking -> "正在检查"
                                                else -> null
                                            }
                                            Setting(Icons.Outlined.Refresh, Blue, "检查更新", checkStatus,
                                                enabled = !checking, chevron = false) { check(true) }
                                            Rule()
                                            Setting(Icons.Outlined.DateRange, Purple, "版本记录", chevron = false) { page = Page.HISTORY }
                                            Rule()
                                            Setting(Icons.Outlined.FavoriteBorder, Orange, "赞赏与支持") {
                                                supportRoot = Page.THANKS
                                                coffeeFromSettings = false
                                                page = Page.THANKS
                                            }
                                        }
                                        Text("Copyright © 2026 xmz28", Modifier.padding(horizontal = 18.dp),
                                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        TextButton(onClick = {
                                            val text = listOf("CarNine-NOTICE.txt", "KCP-LICENSE.txt").joinToString("\n\n") { file ->
                                                assets.open("licenses/$file").bufferedReader().use { it.readText() }
                                            }
                                            result = UpdateResult("第三方许可", text)
                                        }) { Text("第三方许可") }
                                    }
                                }
                                Page.HISTORY -> History { release ->
                                    releaseError = null
                                    releaseDetails = AndroidReleaseDetails(release)
                                }
                                Page.DIAGNOSTICS -> {
                                    Group("反馈与建议") {
                                        Setting(Icons.Outlined.Share, Indigo, "车型实测问卷", external = true) {
                                            open("https://v.wjx.cn/vm/e5IX6eZ.aspx")
                                        }
                                    }
                                    Group("诊断与实验") {
                                        Setting(Icons.AutoMirrored.Outlined.ArrowForward, Blue, "仅连接 CarLife", enabled = !state.carLifeRunning && service != null) {
                                            if (service != null && requireCarLifeHost(service) != null) service.startCarLife()
                                        }
                                    }
                                    Group("连接日志") {
                                        LogActions(service, state)
                                        if (state.logs.isEmpty()) Text("暂无日志", Modifier.padding(16.dp))
                                        else state.logs.forEach { Text(it, Modifier.padding(horizontal = 16.dp, vertical = 7.dp),
                                            style = MaterialTheme.typography.bodySmall) }
                                    }
                                }
                                Page.COFFEE, Page.THANKS -> Unit
                                Page.SUPPORT_INFO -> SupportInfo()
                                Page.FULLSCREEN -> Unit
                            }
                        }
                    }
                }
            }
        }
        if (wifiPrompt) {
            AlertDialog(
                onDismissRequest = { wifiPrompt = false; pendingWifiConnect = null },
                title = { Text("需要开启 Wi-Fi") },
                text = {
                    Text("蓝牙配网需要手机 Wi-Fi 处于开启状态（无需连接任何网络，也不要开启个人热点）。开启 Wi-Fi 后返回本应用会自动继续连接。")
                },
                confirmButton = {
                    TextButton(onClick = {
                        wifiPrompt = false
                        open("", if (Build.VERSION.SDK_INT >= 29) android.provider.Settings.Panel.ACTION_WIFI
                            else android.provider.Settings.ACTION_WIFI_SETTINGS)
                    }) { Text("去开启") }
                },
                dismissButton = {
                    TextButton(onClick = { wifiPrompt = false; pendingWifiConnect = null }) { Text("取消") }
                },
            )
        }
        if (showBackgroundHelp) {
            val hostLabel = selectedHost?.title ?: "使用的车联组件"
            AlertDialog(
                onDismissRequest = { showBackgroundHelp = false },
                title = { Text("后台或锁屏后画面卡住？") },
                text = {
                    Text("打开手机「设置」，搜索「应用启动管理」。分别找到 CarWithin 和 $hostLabel，关闭「自动管理」，选中「允许后台活动」并确定。\n\n如果没有这个选项，请在应用的电池设置中允许后台运行。")
                },
                confirmButton = {
                    TextButton(onClick = {
                        showBackgroundHelp = false
                        open("", android.provider.Settings.ACTION_SETTINGS)
                    }) { Text("打开手机设置") }
                },
                dismissButton = { TextButton(onClick = { showBackgroundHelp = false }) { Text("关闭") } },
            )
        }
        if (showJoviBluetooth && service != null && !state.carLifeRunning) {
            AlertDialog(
                onDismissRequest = { showJoviBluetooth = false },
                title = { Text("先连接蓝牙设备") },
                text = { Text("未检测到蓝牙音频设备。请连接车机、耳机或音箱，再回到这里继续启动，在 Jovi InCar 点「开始连接」。已连接的用户可直接继续。") },
                confirmButton = {
                    TextButton(onClick = { open("", android.provider.Settings.ACTION_BLUETOOTH_SETTINGS) }) {
                        Text("打开蓝牙设置")
                    }
                },
                dismissButton = {
                    TextButton(onClick = {
                        showJoviBluetooth = false
                        startLocalCarLife(service, checkBluetooth = false, preview = previewBeforeJovi)
                    }) { Text("继续启动") }
                },
            )
        }
        if (showHostSetup) {
            val hasHonor = LocalCarLifeHost.HONOR in installedHosts
            AlertDialog(
                onDismissRequest = { showHostSetup = false },
                title = { Text(if (hasHonor) "请选择车联组件" else "需要安装百度 CarLife+") },
                text = {
                    Text(when {
                        hasHonor && needsHonorSetup -> "首次使用请在荣耀车联中安装 CarLife+ 增强版，再返回启动。部分版本需中国大陆 SIM 卡。也可选择独立百度 CarLife+。"
                        hasHonor && state.waitForInstrumentSelection() ->
                            "会记住荣耀车联。请先在首页核对仪表，再点投屏。若系统要求确认，请选择「无线 WLAN 连接」。"
                        hasHonor -> "选择后会记住荣耀车联。请在系统页选「无线 WLAN 连接」，连上蓝牙，按提示点「开始连接」。"
                        honorAdapterNeedsHost -> "荣耀内置转换盒不能用于本机投屏。请在应用市场安装独立的百度 CarLife+，打开一次后返回重试。"
                        else -> "没有检测到可用的车联组件。请在应用市场搜索并安装百度 CarLife+，打开一次后返回重试。"
                    })
                },
                confirmButton = {
                    TextButton(onClick = {
                        if (hasHonor && service != null) {
                            showHostSetup = false
                            preferredHost = LocalCarLifeHost.HONOR
                            hostPreferences.edit().putString("carlife_host", LocalCarLifeHost.HONOR.name).apply()
                            if (needsHonorSetup || !service.state.value.waitForInstrumentSelection()) startLocalCarLife(service)
                            return@TextButton
                        }
                        val market = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=com.baidu.carlife"))
                        runCatching { startActivity(market) }
                            .onSuccess { showHostSetup = false }
                            .onFailure {
                                android.widget.Toast.makeText(this@MainActivity,
                                    "无法打开应用市场，请手动搜索百度 CarLife+", android.widget.Toast.LENGTH_LONG).show()
                            }
                    }) { Text(if (hasHonor && service != null) "使用荣耀车联（实验）" else "打开应用市场") }
                },
                dismissButton = {
                    if (hasHonor && service != null) TextButton(onClick = {
                        open("market://details?id=com.baidu.carlife")
                        showHostSetup = false
                    }) { Text("安装百度 CarLife+") }
                    else TextButton(onClick = { showHostSetup = false }) { Text("关闭") }
                },
            )
        }
        if (service != null) {
            PreviewHost(previewHost, service)
        }
        if (inFullscreen && service != null && !floatingPreview) {
            FullscreenOverlay(
                service = service,
                state = state,
                onBack = ::back,
                onPip = { openFloatingWindow(state) },
            )
        }
        result?.let { detail ->
            AlertDialog(
                onDismissRequest = { result = null },
                title = { Text(detail.title) },
                text = {
                    Column(Modifier.heightIn(max = 340.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(detail.message)
                    }
                },
                confirmButton = {
                    if (detail.retry) {
                        Column(Modifier.fillMaxWidth()) {
                            Button(onClick = { result = null; check(true) }, modifier = Modifier.fillMaxWidth()) { Text("重试") }
                            if (detail.quark) TextButton(onClick = { result = null; open(QuarkListing.LINK) },
                                modifier = Modifier.fillMaxWidth()) { Text("打开夸克网盘") }
                            TextButton(onClick = { result = null }, modifier = Modifier.fillMaxWidth()) { Text("关闭") }
                        }
                    } else TextButton(onClick = { result = null }) { Text("完成") }
                },
            )
        }
        releaseDetails?.takeIf { downloadingUpdate == null }?.let { detail ->
            AndroidReleaseDetailsScreen(
                detail = detail,
                busy = loadingRelease != null && loadingRelease == detail.release,
                checking = checking,
                error = releaseError,
                close = { releaseDetails = null },
                open = { url ->
                    if (!detail.preview) {
                        if (url == QuarkListing.LINK) releaseDetails = null
                        open(url)
                    }
                },
                download = {
                    fun begin(update: AndroidUpdates.Update) {
                        val install = detail.update != null && update.build > BuildConfig.VERSION_CODE &&
                            update.minSdk <= Build.VERSION.SDK_INT
                        downloadingUpdate = update to install
                    }
                    val known = detail.update
                    if (known != null && !detail.preview) begin(known)
                    else if (!detail.preview && detail.release != null && loadingRelease == null) {
                        loadingRelease = detail.release
                        releaseError = null
                        lifecycleScope.launch {
                            try {
                                val update = AndroidUpdates.details(detail.release)
                                if (releaseDetails === detail) begin(update)
                            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                throw cancelled
                            } catch (failure: Exception) {
                                if (releaseDetails === detail) releaseError = failure.message ?: "无法验证发布信息"
                            } finally {
                                loadingRelease = null
                            }
                        }
                    }
                },
                snooze = {
                    if (!detail.preview) AndroidUpdates.snooze(this@MainActivity)
                    releaseDetails = null
                },
                ignore = {
                    if (!detail.preview) (detail.update?.build ?: detail.listing?.build)?.let { AndroidUpdates.ignore(this@MainActivity, it) }
                    releaseDetails = null
                },
            )
        }
        downloadingUpdate?.let { (update, install) ->
            UpdateInstallDialog(update, install, resumed) {
                downloadingUpdate = null
            }
        }
        }
    }

    private data class UpdateResult(
        val title: String,
        val message: String,
        val quark: Boolean = false,
        val retry: Boolean = false,
    )

    @Composable
    private fun History(show: (AndroidUpdates.Release) -> Unit) {
        var items by remember { mutableStateOf<List<AndroidUpdates.Release>?>(null) }
        var failed by remember { mutableStateOf(false) }
        var attempt by remember { mutableStateOf(0) }
        LaunchedEffect(attempt) {
            failed = false
            try {
                items = AndroidUpdates.history()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failed = true
            }
        }
        Group {
            when {
                failed -> Setting(Icons.Outlined.Refresh, Blue, "加载失败 · 重试") { attempt++ }
                items == null -> Text("正在读取 Android 发布…", Modifier.padding(16.dp))
                items.orEmpty().isEmpty() -> Text("暂无 Android 发布记录", Modifier.padding(16.dp))
                else -> items.orEmpty().forEachIndexed { index, release ->
                    if (index > 0) Rule()
                    Setting(Icons.Outlined.DateRange, Blue, release.name,
                        androidReleaseDate(release.published).takeIf(String::isNotBlank)) { show(release) }
                }
            }
            Rule()
            Setting(Icons.Outlined.Share, Indigo, "在 GitHub 查看", external = true) { open(AndroidUpdates.REPO + "/releases") }
        }
    }

    @Composable
    private fun BluetoothMediaHelp(state: ProjectionState) {
        if (!state.carLifeRunning || state.diagnostics.bluetoothMedia != BluetoothMedia.LOST) return
        Text("蓝牙媒体已断开，声音可能从手机播放。请在蓝牙设备详情中重新开启「媒体音频」。",
            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = { open("", android.provider.Settings.ACTION_BLUETOOTH_SETTINGS) }) {
            Text("打开蓝牙设置")
        }
    }

    @Composable
    private fun SoundSettings(service: ProjectionService, state: ProjectionState) {
        val browserOutput = state.model == InstrumentModel.BROWSER
        val wifi = browserOutput && state.browserSound
        Group {
            Setting(Icons.Outlined.PlayArrow, Orange, "手机或蓝牙",
                subtitle = "使用手机扬声器或已连接的音频设备。蓝牙无声时，请检查系统蓝牙设置中的「媒体音频」。",
                enabled = !state.carLifeRunning, chevron = false,
                trailing = { OutputSelectionMark(!wifi) }) { service.selectSound(false) }
            if (browserOutput) {
                Rule()
                Setting(Icons.Outlined.Share, Orange, "随画面传输（Wi-Fi）",
                    subtitle = "媒体声音由浏览器播放，请在接收页点「开启声音」。",
                    enabled = !state.carLifeRunning, chevron = false,
                    trailing = { OutputSelectionMark(wifi) }) { service.selectSound(true) }
            }
        }
        if (state.carLifeRunning) {
            Text("媒体 · ${state.diagnostics.media}\n导航 · ${state.diagnostics.navigation}",
                modifier = Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.bodySmall)
        }
        BluetoothMediaHelp(state)
        if (browserOutput) Text(
            if (state.carLifeRunning) "停止 CarLife 后可切换声音输出。"
            else "更改在下次启动 CarLife 时生效。导航提示继续由手机输出。",
            modifier = Modifier.padding(horizontal = 12.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
        )
    }

    private fun openFloatingWindow(state: ProjectionState) {
        val ratio = (state.width.toFloat() / state.height.coerceAtLeast(1)).coerceIn(0.5f, 2.3f)
        enterPictureInPictureMode(PictureInPictureParams.Builder()
            .setAspectRatio(Rational((ratio * 1000).toInt(), 1000)).build())
    }

    @Composable
    private fun Home(
        service: ProjectionService, state: ProjectionState, showOutput: () -> Unit, showPairing: () -> Unit, fullScreen: () -> Unit, showLiveSurface: Boolean,
        previewHost: PreviewHostState, scrollState: ScrollState, openDiagnostics: () -> Unit,
    ) {
        val colors = MaterialTheme.colorScheme
        val running = state.carLifeRunning
        val ready = running && state.pictureReady
        val host = if (running) state.diagnostics.host else selectedHost
        val install = host == LocalCarLifeHost.HONOR && needsHonorSetup
        var details by rememberSaveable(state.model, running) { mutableStateOf(false) }
        var resolution by rememberSaveable(state.model, running) { mutableStateOf(false) }
        val showSummary = running || state.outputRunning
        if (details && showSummary) ConnectionDetails(state, dismiss = { details = false },
            diagnostics = { details = false; openDiagnostics() },
            openHost = if (host == LocalCarLifeHost.HONOR || host == LocalCarLifeHost.VIVO_JOVI) {
                { details = false; host.launch(this@MainActivity, service::record) }
            } else null,
            backgroundHelp = {
                details = false
                if (usesStartupManager) showBackgroundHelp = true else openAppDetails()
            })
        if (resolution && ready && !state.model.isInstrument) {
            BrowserResolutionDialog(service, state, host) { resolution = false }
        }
        LaunchedEffect(running, ready) {
            if (running) scrollState.scrollTo(0)
        }
        val config = androidx.compose.ui.platform.LocalConfiguration.current
        val wide = config.screenWidthDp >= 600 && config.screenWidthDp > config.screenHeightDp
        val split = wide && ready
        if (!split && showSummary) ConnectionSummary(state) { details = true }
        if (!showSummary) Group {
            ModelSelector(service, state, home = true)
            Rule()
            HostSelector(state)
            if (state.model == InstrumentModel.BROWSER) {
                Rule()
                BrowserResolutionRow(service, state, selectedHost)
            }
        }
        if (!showSummary) XiaomiCarWithNotice(service, state)
        val interrupted = !running && state.diagnostics.failure != null &&
            state.source != "CarLife 已停止" && state.source != "CarLife 未连接" && !state.pendingCarLifeStart
        if (state.honorStalled && ready && host == LocalCarLifeHost.HONOR) Group {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("荣耀车联仍停在启动页。请确认蓝牙已连接，重启后在系统页选择「无线 WLAN 连接」。")
                Button(onClick = {
                    service.stopCarLife()
                    startLocalCarLife(service)
                }) { Text("重新启动荣耀车联") }
            }
        }
        if (!ready && !state.testPattern) Group {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (!running && !state.pendingCarLifeStart && host != null && !install &&
                    (state.model.quickPeer || state.model.quickAp)) {
                    HomeInstrument(service, state, hasWifiPermission(),
                        checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED,
                        scan = ::requestNearby, showAll = { findingDevices = true }, choosingPeer = { choosingPeer = it },
                        allowAp = { instrumentHotspotPermission.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)) },
                        wifi = { open("", android.provider.Settings.ACTION_WIFI_SETTINGS) },
                        location = { open("", android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS) },
                        start = { startLocalCarLife(service) }, preview = { startLocalCarLife(service, preview = true) },
                        settings = showOutput, pairing = showPairing)
                } else {
                    val title = when {
                        state.pendingCarLifeStart && !running -> "正在连接仪表"
                        state.honorRetrying -> "荣耀车联正在重新连接"
                        running && host == LocalCarLifeHost.HONOR -> "等待荣耀车联确认"
                        running && host == LocalCarLifeHost.VIVO_JOVI -> "等待 Jovi InCar 确认"
                        running -> "正在启动 CarLife"
                        install -> "安装 CarLife+ 增强版"
                        host == null && LocalCarLifeHost.HONOR in installedHosts -> "选择车联组件"
                        host == null -> "需要百度 CarLife+"
                        interrupted -> "CarLife 连接中断"
                        else -> "启动投屏"
                    }
                    Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text(when {
                        state.pendingCarLifeStart && !running -> state.connection
                        running && host != LocalCarLifeHost.HONOR && host != LocalCarLifeHost.VIVO_JOVI -> state.source
                        !running && install -> "插入中国大陆 SIM 卡后，可在荣耀车联一键安装。安装完成后返回这里启动。"
                        host == null && honorAdapterNeedsHost -> "荣耀内置转换盒不能单独启动，请在应用市场安装独立百度 CarLife+。"
                        host == null && LocalCarLifeHost.HONOR in installedHosts -> "可以使用荣耀车联，也可以安装独立百度 CarLife+。"
                        host == null -> "请先从应用市场安装百度 CarLife+，完成授权后返回。"
                        interrupted -> state.source
                        state.honorRetrying -> "刚才画面停在启动页。仪表仍已连接，请打开荣耀车联，选择「无线 WLAN 连接」并点「开始连接」。"
                        host == LocalCarLifeHost.HONOR -> "连接蓝牙后，选择「无线 WLAN 连接」，按提示确认并点「开始连接」。"
                        host == LocalCarLifeHost.VIVO_JOVI -> "先连接蓝牙，再在 Jovi InCar 点「开始连接」。"
                        !state.model.isInstrument -> "启动后可在手机预览，也可通过浏览器投屏。"
                        state.model.p2pOnly -> "可先在手机预览。投到仪表时需通过 P2P 直连。"
                        else -> "可先在手机预览。仪表连接方式为" + state.model.connectionMethod + "。"
                    }, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                    if (running && (host == LocalCarLifeHost.HONOR || host == LocalCarLifeHost.VIVO_JOVI)) {
                        Button(onClick = { host.launch(this@MainActivity, service::record) },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp), shape = RoundedCornerShape(14.dp)) {
                            Text(if (host == LocalCarLifeHost.HONOR) "打开荣耀车联" else "打开 Jovi InCar")
                        }
                    } else if (!running && !state.pendingCarLifeStart) {
                        Button(onClick = { startLocalCarLife(service) }, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                            shape = RoundedCornerShape(14.dp)) {
                            Icon(Icons.Outlined.PlayArrow, null)
                            Spacer(Modifier.width(6.dp))
                            Text(when {
                                install -> "安装 CarLife+ 增强版"
                                interrupted && host != null -> "重新启动 CarLife"
                                host != null -> "启动本机 CarLife"
                                LocalCarLifeHost.HONOR in installedHosts -> "选择车联组件"
                                else -> "安装百度 CarLife+"
                            }, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
                if (interrupted) TextButton(onClick = openDiagnostics) { Text("查看连接日志") }
                if (!state.carLifeRunning && selectedHost == LocalCarLifeHost.HONOR && needsHonorSetup) {
                    Row {
                        TextButton(onClick = {
                            launchLocalCarLife(service, LocalCarLifeHost.HONOR, checkSetup = false)
                        }) { Text("已安装，尝试启动") }
                        TextButton(onClick = { open("market://details?id=com.baidu.carlife") }) {
                            Text("安装独立版")
                        }
                    }
                }
            }
        }
        if (!running && !state.model.isInstrument) {
            val address by androidx.compose.runtime.produceState<String?>(null, service, resumed) {
                while (resumed) {
                    value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        service.browserAddress()?.hostAddress
                    }
                    delay(5_000)
                }
            }
            Group {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(ImageVector.vectorResource(R.drawable.ic_lan_browser), null, tint = colors.primary)
                        Text("在其他设备上查看", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    }
                    Text(if (address == null) "让两台设备加入同一 Wi-Fi，或让接收设备连接手机热点。"
                        else "请在同一网络的浏览器里打开下方地址。", style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant)
                    if (address != null) {
                        Text("http://$address:9888", style = MaterialTheme.typography.titleMedium,
                            color = colors.primary, fontWeight = FontWeight.Medium)
                        Text("启动后可访问，以投屏时显示的地址为准", style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant)
                    } else TextButton(onClick = { open("", android.provider.Settings.ACTION_WIFI_SETTINGS) }) { Text("打开 Wi-Fi 设置") }
                }
            }
        }
        if (!ready && (running || state.pendingCarLifeStart)) {
            TextButton(onClick = { service.stopCarLife() }, modifier = Modifier.fillMaxWidth()) { Text("取消启动") }
        }
        if (split) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Column(Modifier.weight(1.15f)) {
                    if (showLiveSurface) HomePreview(state, fullScreen, previewHost, scrollState, wide = true) { resolution = true }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    ConnectionSummary(state) { details = true }
                    HomeOutput(service, state, showOutput, showPairing)
                    StopProjection(service)
                }
            }
        } else {
            if (ready && showLiveSurface) HomePreview(state, fullScreen, previewHost, scrollState, wide = false) { resolution = true }
            if (showSummary || !(state.model.quickPeer || state.model.quickAp))
                HomeOutput(service, state, showOutput, showPairing)
            if (ready) StopProjection(service)
        }
        if (ready) {
            BluetoothMediaHelp(state)
            if (fullAmapEnabled && state.carLifeRunning) {
                // The car host may bring its own desktop back; this returns to the phone map without ending guidance.
                FilledTonalButton(
                    onClick = {
                        service.setFullAmapPending(false)
                        lifecycleScope.launch { openFullAmap(service, state.width, state.height, resumeExisting = true) }
                    },
                    enabled = state.pictureReady,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    shape = RoundedCornerShape(15.dp),
                ) { Text("在车机画面打开高德完整地图") }
                amapFeedback?.let { message ->
                    Text(message, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
                if (selectedHost == LocalCarLifeHost.XIAOMI) {
                    Text("若导航无语音或没有退出键，请在 CarWith 中将其他地图排在高德前面。无法打开时，先在手机上启动一次高德再试。",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (!usesStartupManager && !unrestricted) {
                    TextButton(onClick = ::openAppDetails, modifier = Modifier.fillMaxWidth()) {
                        Text("锁屏会断流 · 把省电策略设为「无限制」", color = Orange)
                    }
                }
            }
        }
        if (ready && wide && !state.model.isInstrument) {
            Group { BrowserResolutionRow(service, state, host) }
        }
    }

    @Composable
    private fun XiaomiCarWithNotice(service: ProjectionService, state: ProjectionState) {
        val host = selectedHost?.takeIf { it == LocalCarLifeHost.XIAOMI } ?: return
        val portrait = state.model.profile?.takeIf { it.height() > it.width() }
        if (portrait == null && !state.model.usesYadea) return
        Group {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    if (state.model.usesYadea)
                        "已按 800×400 原生画布请求 CarWith；若画面仍异常，请在 CarWith「我的车」选择本车型，关闭「竖屏显示」并恢复自适应分辨率后重连。"
                    else
                        "已按 ${portrait!!.width()}×${portrait.height()} 竖屏原生画布请求 CarWith，一般无需改分辨率设置；若画面仍为横屏，请在 CarWith「我的车」选择本车型并开启「竖屏显示」后重连。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = {
                    if (!host.openDeviceSettings(this@MainActivity)) {
                        service.record("未能直接打开 CarWith 设备设置，请手动进入 CarWith 设置")
                    }
                }) { Text("打开 CarWith 设备设置") }
            }
        }
    }

    @Composable
    private fun HomePreview(
        state: ProjectionState, fullScreen: () -> Unit, previewHost: PreviewHostState, scrollState: ScrollState, wide: Boolean, selectSize: () -> Unit,
    ) {
        val colors = MaterialTheme.colorScheme
        Group {
            val aspect = state.width.toFloat() / state.height.coerceAtLeast(1)
            val maxPreviewHeight = (androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp -
                if (wide) 194 else 245).coerceAtLeast(124).dp
            Column(Modifier.padding(if (wide) 10.dp else 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (!wide) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("本机预览", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    val size = (state.width to state.height).dimensions
                    if (!state.model.isInstrument) {
                        Row(Modifier.clip(CircleShape).background(colors.primaryContainer).clickable(onClick = selectSize)
                            .padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(size, style = MaterialTheme.typography.labelLarge, color = colors.onPrimaryContainer)
                            Icon(Icons.Outlined.KeyboardArrowDown, "切换分辨率", Modifier.size(18.dp), tint = colors.onPrimaryContainer)
                        }
                    } else Text(size, color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelLarge)
                }
                Box(Modifier.align(Alignment.CenterHorizontally).widthIn(max = maxPreviewHeight * aspect).fillMaxWidth().aspectRatio(aspect)
                    .clip(RoundedCornerShape(14.dp)).background(UiColor(0xFF080F24))) {
                    PreviewSlotBox(
                        host = previewHost,
                        kind = PreviewSlotKind.Home,
                        active = true,
                        radius = 14.dp,
                        border = null,
                        modifier = Modifier.fillMaxSize(),
                        scrollState = scrollState,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    FilledTonalButton(onClick = fullScreen, modifier = Modifier.weight(1f).heightIn(min = 48.dp), shape = RoundedCornerShape(13.dp)) { Text("全屏显示") }
                    if (packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) {
                        FilledTonalButton(onClick = { openFloatingWindow(state) }, modifier = Modifier.weight(1f).heightIn(min = 48.dp), shape = RoundedCornerShape(13.dp)) { Text("悬浮窗") }
                    }
                }
            }
        }
    }

    @Composable
    private fun HomeOutput(
        service: ProjectionService, state: ProjectionState, showOutput: () -> Unit, showPairing: () -> Unit,
    ) {
        val colors = MaterialTheme.colorScheme
        if (state.model == InstrumentModel.BROWSER && state.carLifeRunning) {
            val address = state.browserUrl
            Group {
                Column(Modifier.padding(horizontal = 15.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(ImageVector.vectorResource(R.drawable.ic_lan_browser), null, tint = Green)
                        Text("浏览器访问", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    }
                        if (address != null) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Box(Modifier.weight(1f)) {
                                androidx.compose.foundation.text.selection.SelectionContainer {
                                    Text(address.removeSuffix("/"), fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                                        style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                                }
                            }
                            TextButton(onClick = {
                                getSystemService(android.content.ClipboardManager::class.java)
                                    .setPrimaryClip(android.content.ClipData.newPlainText("局域网浏览器地址", address))
                            }, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp)) {
                                Icon(ImageVector.vectorResource(R.drawable.ic_copy_address), null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(5.dp))
                                Text("复制")
                            }
                        }
                    }
                    Text(if (address == null) "请连接 Wi-Fi 或开启手机热点" else "请在同一网络的设备上打开",
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    if (state.browserFallback) Text("上次请求未出画，已回到自动模式。", color = colors.onSurfaceVariant)
                    if (state.nextBrowserCanvas != null || state.adjustedBrowserRequest != null) browserCanvasLabel(state)?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    }
                    if (state.canApplyBrowserCanvas()) {
                        FilledTonalButton(onClick = {
                            state.nextBrowserCanvas?.let { service.applyBrowserCanvas(it) }
                        }) { Text("应用新尺寸并重连") }
                    }
                    if (state.carLifeRunning && state.browserUrl == null && state.output.contains("启动失败")) {
                        Text(state.output, style = MaterialTheme.typography.bodySmall, color = colors.error)
                    }
                }
            }
        }
        if (state.model.isInstrument) Group {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(state.vehicleLabel.ifBlank { "仪表连接" },
                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                InstrumentStatus(service, state, showPairing, onHome = true)
                if (state.connected && state.pictureReady && !state.outputRunning && !state.connecting) {
                    Button(onClick = { service.resumeOutput(hasWifiPermission()) }, modifier = Modifier.fillMaxWidth()) {
                        Text("投到仪表")
                    }
                }
                FilledTonalButton(onClick = showOutput, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(when {
                        state.connected -> "连接设置与测试"
                        state.model.p2pOnly -> "连接 P2P 仪表"
                        else -> "连接设置"
                    })
                }
            }
        }
    }

    @Composable
    private fun StopProjection(service: ProjectionService) {
        val colors = MaterialTheme.colorScheme
        androidx.compose.material3.OutlinedButton(onClick = { service.stopCarLife() },
            modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp), shape = RoundedCornerShape(14.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, colors.error.copy(alpha = 0.28f)),
            colors = ButtonDefaults.outlinedButtonColors(containerColor = colors.surface, contentColor = colors.error)) {
            Icon(ImageVector.vectorResource(R.drawable.ic_stop_screen), null)
            Spacer(Modifier.width(8.dp))
            Text("停止 CarLife", fontWeight = FontWeight.SemiBold)
        }
    }

    @Composable
    private fun InstrumentStatus(
        service: ProjectionService, state: ProjectionState, showPairing: () -> Unit, onHome: Boolean = false,
    ) {
        val model = state.model
        var now by remember(state.outputStartedMs, state.lastReplyMs) {
            androidx.compose.runtime.mutableLongStateOf(android.os.SystemClock.elapsedRealtime())
        }
        LaunchedEffect(state.outputStartedMs, state.lastReplyMs) {
            if (model.supportsVehicleBle && state.outputRunning) {
                val deadline = maxOf(state.outputStartedMs, state.lastReplyMs) + REPLY_WINDOW_MS
                kotlinx.coroutines.delay((deadline - now).coerceAtLeast(0))
                now = android.os.SystemClock.elapsedRealtime()
            }
        }
        val reply = state.dashboardReply(now)
        val prompt = when {
            state.outputFailure != null -> state.outputFailure
            state.connecting -> state.connection
            !state.connected && state.existingPeer != null -> "发现已有 P2P 连接，请在连接设置中选择仪表"
            !state.connected && state.hotspot != null -> "检测到 Wi-Fi，请在连接设置中确认仪表热点"
            !state.connected && state.pictureReady -> "手机已有画面，仪表尚未连接 · " + model.connectionMethod
            !state.connected -> "仪表尚未连接 · " + model.connectionMethod
            !state.outputRunning -> state.connection
            reply != null -> reply
            else -> state.output
        }
        if (onHome || reply != null) {
            Text(prompt, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
        }
        if (onHome && state.model == InstrumentModel.LIKEMOTO && state.carLifeRunning &&
            !state.connected && !state.connecting && !state.outputRunning) {
            val peer = service.rememberedPeer(state.model)
            if (peer != null) {
                FilledTonalButton(onClick = {
                    if (!service.connectRememberedPeer()) service.inspectConnections()
                }, modifier = Modifier.fillMaxWidth()) {
                    Text("自动连接仪表 ${peer.name()}")
                }
            }
        }
        if (onHome && !state.connected && !state.connecting && !state.carLifeRunning) {
            Text(model.setup, style = MaterialTheme.typography.bodySmall)
        } else if (!state.outputRunning && state.carLifeRunning && !state.connecting) {
            val detail = if (!state.connected && state.connection != "仪表未连接") state.connection else state.output
            Text(detail, style = MaterialTheme.typography.bodySmall)
        }
        if (model.supportsVehicleBle) {
            val ble by service.vehicleBle.state.collectAsState()
            val needsHelp = reply == NO_REPLY || state.carLifeRunning && !state.outputRunning && ble.saved != null && !ble.busy
            var expanded by remember(model) { mutableStateOf(false) }
            if (needsHelp || expanded) {
                Text(when {
                    ble.saved != null -> "检查已选车辆与当前仪表的关联。若九号出行更新了密钥，请重新配对。"
                    !state.carLifeRunning -> "先启动本机 CarLife，再到九号出行开启投屏导航。也可以在这里配对车辆，启动时自动唤醒仪表。"
                    else -> model.pairingTip
                },
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FilledTonalButton(onClick = {
                    if (state.testPattern) service.stopTest()
                    if (state.carLifeRunning) service.stopCarLife()
                    showPairing()
                }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (state.canChangeModel) "前往车辆配对" else "停止投屏并前往车辆配对")
                }
            } else {
                TextButton(onClick = { expanded = true }) {
                    Text(if (state.pictureReady) "仪表没显示？查看九号配对方法" else "查看九号车辆配对方法")
                }
            }
        }
    }

    @Composable
    private fun OutputSelectionMark(selected: Boolean) {
        if (selected) Icon(Icons.Outlined.Check, "当前选中")
        else Spacer(Modifier.size(24.dp))
    }

    @Composable
    private fun ModelSelector(service: ProjectionService, state: ProjectionState, home: Boolean = false) {
        var expanded by rememberSaveable { mutableStateOf(false) }
        if (home && welcome && state.canChangeModel && !state.pendingCarLifeStart && !state.connecting &&
            !showHostSetup && !showJoviBluetooth && state.model == InstrumentModel.BROWSER) {
            FirstTargetDialog { instruments ->
                hostPreferences.edit().putBoolean("target_guide", true).apply()
                welcome = false
                expanded = instruments
            }
        }
        var managing by remember { mutableStateOf(false) }
        Setting(Icons.Outlined.Share, Indigo, "投屏目标", state.imported?.name ?: state.model.title,
            enabled = state.canChangeModel, selector = true,
            subtitle = if (state.testPattern) "停止测试后可切换" else null,
        ) { expanded = true }
        LaunchedEffect(state.canChangeModel) { if (!state.canChangeModel) expanded = false }
        if (expanded || managing) DisposableEffect(Unit) {
            choosingTarget = true
            onDispose { choosingTarget = false }
        }
        if (expanded && state.canChangeModel) ProjectionTargetPicker(service, state, instrumentBrands,
            scan = ::requestNearby, showAll = { findingDevices = true }, onManage = { service.stopDiscovery(); expanded = false; managing = true },
            dismiss = { service.stopDiscovery(); expanded = false })
        if (managing) VehicleProfileDialog(service) { managing = false }
    }

    @Composable
    private fun HostSelector(state: ProjectionState) {
        Box {
            var hostsExpanded by remember { mutableStateOf(false) }
            val hostLabel = if (preferredHost in installedHosts) selectedHost?.title
                else selectedHost?.title ?: "自动选择"
            Setting(Icons.Outlined.Build, Blue, "车联组件", hostLabel,
                enabled = !state.carLifeRunning, selector = true) { hostsExpanded = true }
            if (hostsExpanded) DisposableEffect(Unit) {
                choosingHost = true
                onDispose { choosingHost = false }
            }
            DropdownMenu(hostsExpanded, { hostsExpanded = false }) {
                (listOf(null) + installedHosts).forEach { host ->
                    DropdownMenuItem(text = { Text(host?.title ?: "自动") }, onClick = {
                        preferredHost = host
                        hostPreferences.edit().putString("carlife_host", host?.name).apply()
                        hostsExpanded = false
                    })
                }
            }
        }
    }

    @Composable
    private fun AutomaticStart(service: ProjectionService, state: ProjectionState) {
        var automatic by remember(state.model) { mutableStateOf(service.automatic(state.model)) }
        Setting(Icons.Outlined.PlayArrow, Blue, "仪表应答后启动 CarLife",
            subtitle = if (selectedHost == LocalCarLifeHost.HONOR)
                "仅在首页前台生效。荣耀车联可能仍需确认「无线 WLAN 连接」。手动停止后，可重新打开此开关。"
            else if (state.model.quickPeer)
                "仅在首页前台生效。自动连接已记住的仪表，应答后启动 CarLife。手动停止后，可重新打开此开关。"
            else "仅在首页前台生效。手动停止后，可重新打开此开关。", trailing = {
                Switch(automatic, { automatic = it; service.setAutomatic(it) })
            })
        if (automatic && state.model.supportsVehicleBle) {
            val vehicle by service.vehicleBle.state.collectAsState()
            val associated = service.pairedVehicleTarget()
            if (vehicle.saved != null && associated != null) {
                var wake by remember(vehicle.saved, associated) { mutableStateOf(service.wakeEnabled()) }
                Setting(Icons.Outlined.PlayArrow, Blue, "自动唤醒九号车辆",
                    subtitle = "仅在首页查找不到已关联仪表时，尝试一次蓝牙唤醒。", trailing = {
                        Switch(wake, { wake = it; service.setWakeEnabled(it) })
                    })
            }
        }
    }

    @Composable
    private fun HotspotChoice(service: ProjectionService, state: ProjectionState) {
        val model = state.model
        val ap = state.hotspot
        var gateway by remember(model, ap?.gateway) {
            mutableStateOf(service.instrumentGateway().ifBlank { ap?.gateway.orEmpty() })
        }
        var confirming by remember(model, ap) { mutableStateOf(false) }
        if (model.usesManualGateway) {
            androidx.compose.material3.OutlinedTextField(
                value = gateway, singleLine = true,
                onValueChange = { gateway = it.trim().take(15) },
                label = { Text("仪表热点网关 IPv4") },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp))
        }
        if (ap != null) {
            if (model.usesNamedAp && ap.ssid == null &&
                checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                Setting(Icons.Outlined.Settings, Blue, "允许读取热点名称", subtitle = "需要精确位置权限和系统定位开关") {
                    instrumentHotspotPermission.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
                }
            } else {
                Setting(Icons.Outlined.Share, Indigo, "使用当前热点", subtitle = ap.label, enabled = !model.usesManualGateway || gateway.isNotBlank()) {
                    confirming = true
                }
            }
            if (confirming) AlertDialog(
                onDismissRequest = { confirming = false },
                title = { Text("确认这是仪表热点？") },
                text = { Text(ap.label + "\n请确认手机已连接自己的仪表热点。连接后可能立即投屏，切勿选择家庭或办公网络。") },
                confirmButton = { TextButton(onClick = {
                    confirming = false
                    service.connectInstrumentAp(ap, gateway)
                }) { Text("确认连接") } },
                dismissButton = { TextButton(onClick = { confirming = false }) { Text("取消") } })
        }
    }

    @Composable
    private fun Output(service: ProjectionService, state: ProjectionState, showPairing: () -> Unit) {
        Group { ModelSelector(service, state) }
        if (!state.model.isInstrument) {
            if (state.model == InstrumentModel.BROWSER) {
                Group("浏览器访问") {
                    Text("让接收设备连接本机热点，或让两台设备加入同一 Wi-Fi。启动 CarLife 后，用接收设备的浏览器打开首页显示的地址。", Modifier.padding(16.dp))
                    BrowserResolutionRow(service, state, selectedHost)
                    state.browserViewport?.let { size ->
                        Rule()
                        Setting(Icons.Outlined.CheckCircle, Green, "最近上报窗口", size.dimensions)
                    }
                }
                if (state.browserScreens.isNotEmpty()) Group("历史接收窗口") {
                    state.browserScreens.distinct().forEachIndexed { index, size ->
                        if (index > 0) Rule()
                        Setting(Icons.Outlined.Info, Gray, "窗口尺寸", size)
                    }
                }
            }
            return
        }
        var readingInstrumentQr by remember(state.model) { mutableStateOf(false) }
        LaunchedEffect(state.model, state.imported, resumed, state.connected, state.connecting) {
            if (resumed && !findingDevices && !state.connected && !state.connecting) service.inspectConnections()
        }
        if (readingInstrumentQr && (state.model.hasInstrumentQr || state.imported?.wifi?.qr == true)) InstrumentQrDialog { readingInstrumentQr = false }
        if (state.model.usesThinkerRide) ThinkerRideDashboard(service, state)
        if (!state.model.usesEasyConnBle || state.connected || state.connecting) Group("仪表连接") {
            if (state.connected || state.connecting) {
                Setting(Icons.Outlined.CheckCircle, if (state.connected) Green else Orange, state.connection)
            }
            if (!state.connected && (state.model.hasInstrumentQr || state.imported?.wifi?.qr == true)) {
                Setting(Icons.Outlined.Share, Indigo, "仪表二维码", subtitle = "扫码、从图片或文本读取配网信息") { readingInstrumentQr = true }
            }
            if (!state.connected && state.model == InstrumentModel.ZONGSHEN_RC401) {
                var address by remember { mutableStateOf("") }
                androidx.compose.material3.OutlinedTextField(
                    value = address, singleLine = true,
                    onValueChange = { address = it.trim().take(15) },
                    label = { Text("热点设备列表中的仪表 IPv4 地址") },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp))
                Setting(Icons.Outlined.Share, Indigo, "使用本机热点连接仪表", enabled = address.isNotBlank()) {
                    service.connectRc401(address)
                }
            } else if (!state.connected && state.model == InstrumentModel.YADEA) {
                Rule()
                Text("点击下方按钮扫描雅迪 S600 仪表热点（YD…ICM）并自动直连，无需输入密码；请保持定位服务及附近 Wi-Fi/定位权限开启，断开时会自动释放热点并恢复原 Wi-Fi。",
                    Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Rule()
                Setting(Icons.Outlined.Search, Blue, "扫描并直连雅迪仪表 Wi-Fi（自动 · 实验）", enabled = !state.connecting) {
                    connectYadeaAp()
                }
            } else if (!state.connected && !state.connecting && (state.model.supportsPeer || state.model.supportsAp)) {
                if (state.model == InstrumentModel.LIKEMOTO) {
                    val rememberedPeer = service.rememberedPeer(state.model)
                    if (rememberedPeer != null && state.model.matches(rememberedPeer.name())) {
                        Setting(Icons.Outlined.Refresh, Blue, "重连 ${rememberedPeer.name()}",
                            subtitle = "已记住的 P2P 仪表") {
                            service.connectRememberedPeer()
                        }
                        Rule()
                    }
                }
                if (state.model.supportsPeer) {
                    Setting(Icons.Outlined.Search, Blue,
                        if (state.existingPeer == null) "扫描 P2P 仪表" else "重新检查直连",
                        onClick = { if (state.existingPeer == null) scan() else service.inspectConnections() })
                    val current = state.existingPeer
                    if (current != null) {
                        Rule()
                        Setting(Icons.Outlined.CheckCircle, Green, current.name(), "已连接",
                            subtitle = if (!state.model.matchesP2p(current.name(), false)) "与当前车型不匹配" else null,
                            enabled = state.model.matchesP2p(current.name(), false)) {
                            service.reusePeer(current)
                        }
                    }
                    val available = state.peers.filter {
                        !it.deviceAddress.equals(current?.mac(), true) &&
                            state.model.matchesP2p(it.deviceName, false)
                    }.distinctBy { it.deviceAddress }.sortedBy { it.deviceName.orEmpty() }
                    available.forEach { device ->
                        Rule()
                        Setting(ImageVector.vectorResource(R.drawable.ic_output_screen), Indigo,
                            device.deviceName.orEmpty().ifBlank { "未命名设备" }, subtitle = device.deviceAddress) {
                            service.connect(device)
                        }
                    }
                    if (current == null && available.isEmpty() && state.connection !in listOf("", "仪表未连接")) {
                        Hint(state.scanNotice ?: if (state.connection == "已完成搜索") "未找到匹配的仪表，可点「查看附近设备」核对名称。" else state.connection)
                    }
                    if (wifiPermissionDenied) {
                        Text("请在应用权限中允许附近 Wi-Fi 设备或精确位置，然后重新扫描。",
                            Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            color = MaterialTheme.colorScheme.error)
                        TextButton(onClick = {
                            open("package:$packageName", android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                        }, modifier = Modifier.padding(horizontal = 8.dp)) { Text("打开应用权限设置") }
                    }
                }
                if (state.model.supportsAp && (state.imported == null || state.imported.rules != null)) {
                    Rule()
                    ApScan(service, state)
                }
                Rule()
                Setting(Icons.Outlined.Search, Gray, "查看附近设备",
                    subtitle = "查看直连设备和当前 Wi-Fi，可跳转系统切换热点。") {
                    findingDevices = true
                }
            }
            if (state.connected || state.connecting) {
                Rule()
                Setting(Icons.Outlined.Close, Red,
                    if (state.model == InstrumentModel.YADEA) "释放 Wi-Fi 并断开仪表" else "断开仪表",
                    onClick = service::disconnect)
            }
        }
        if (state.model.profile?.erya() == true) Group("Erya 端口") {
            var ports by remember(state.model) { mutableStateOf(service.eryaPorts(state.model)) }
            var editing by remember(state.model) { mutableStateOf(false) }
            Setting(Icons.Outlined.Settings, Blue, "仪表端口", "视频 " + ports.video + " · 控制 " + ports.control,
                enabled = state.canChangeModel) { editing = true }
            if (editing) EryaPortsDialog(ports, { editing = false }) {
                service.saveEryaPorts(state.model, it)
                ports = it
                editing = false
            }
        }
        if (state.model.usesEasyConnBle) EasyConnBleDashboard(service, state)
        if (state.model.usesEryaBle) EryaBleDashboard(service, state)
        if (state.connected || state.testPattern || state.outputRunning) Group("投屏与测试") {
            state.outputFailure?.let { Hint(it) }
            if (state.model.supportsVehicleBle && state.outputRunning) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    InstrumentStatus(service, state, showPairing)
                }
            }
            if (state.testPattern) {
                Setting(ImageVector.vectorResource(R.drawable.ic_stop_screen), Red, "停止测试") { service.stopTest() }
            } else if (state.outputRunning) {
                Setting(ImageVector.vectorResource(R.drawable.ic_stop_screen), Red, "停止仪表投屏") { service.pauseOutput() }
            } else if (state.carLifeRunning) {
                Setting(Icons.Outlined.PlayArrow, Blue, "投送 CarLife", enabled = state.connected) {
                    service.resumeOutput(hasWifiPermission())
                }
            } else {
                var confirmStreetBike by remember { mutableStateOf(false) }
                if (confirmStreetBike && state.connected && state.model == InstrumentModel.ZXMOTO_820R) {
                    AlertDialog(onDismissRequest = { confirmStreetBike = false },
                        title = { Text("确认是 820R 街车") },
                        text = { Text(state.model.setup) },
                        confirmButton = { TextButton(onClick = {
                            confirmStreetBike = false
                            if (service.state.value.model == InstrumentModel.ZXMOTO_820R && service.state.value.connected)
                                service.startOutput(true)
                        }) { Text("是 820R 街车，发送测试图") } },
                        dismissButton = { TextButton(onClick = { confirmStreetBike = false }) { Text("取消") } })
                }
                Setting(ImageVector.vectorResource(R.drawable.ic_test_grid), Orange, "动态测试图",
                    subtitle = if (state.model == InstrumentModel.ZXMOTO_820R) state.model.setup else "无需启动 CarLife，检查仪表能否出画",
                    enabled = state.connected) {
                    if (state.model == InstrumentModel.ZXMOTO_820R) confirmStreetBike = true
                    else service.startOutput(true)
                }
            }
        }
        if (state.model == InstrumentModel.HONDA_NS125LA && state.outputRunning) Group {
            Setting(Icons.Outlined.Refresh, Blue, "恢复仪表投屏页", onClick = service::restoreDashboard)
        }
        val profile = state.model.profile
        if (state.model.canProbe || profile?.easyConn() == true) Group("自动化与控制") {
            if (state.model.canProbe) AutomaticStart(service, state)
            if (profile?.isZeeho() == true) {
                Rule()
                InputOption(service, state.model, "instrument_buttons", "车把方向与媒体键")
            }
            if (state.model != InstrumentModel.CFMOTO_800NK_STANDARD &&
                (profile?.isZeeho() == true || profile?.easyConn() == true || state.model == InstrumentModel.TAILING)) {
                Rule()
                InputOption(service, state.model, "instrument_touch", "仪表触控回传")
            }
        }
        Group("帮助") {
            var expanded by remember(state.model) { mutableStateOf(false) }
            val method = if (state.imported != null && state.imported.rules == null) "P2P 直连" else state.model.connectionMethod
            Setting(Icons.AutoMirrored.Outlined.List, Blue, "连接说明", method,
                selector = true) { expanded = !expanded }
            if (expanded) Hint(when {
                state.imported == null -> state.model.setup
                state.imported.rules == null -> "连接九号 P2P 仪表，组主地址需为 " + state.imported.address
                else -> state.model.setup + " 目标地址为 " + state.imported.address
            })
            if (state.model.supportsVehicleBle && !state.outputRunning) {
                Rule()
                Setting(Icons.Outlined.Share, Blue, "九号车辆配对", subtitle = "连接后没有画面时使用", onClick = showPairing)
            }
        }
    }

    @Composable
    private fun HandlebarOptions(service: ProjectionService, state: ProjectionState) {
        var enabled by remember(state.model,state.imported) { mutableStateOf(service.inputEnabled("volume_keys")) }
        Group("车把按键（实验）") {
            Setting(Icons.Outlined.Settings, Blue, "映射音量键", subtitle = if (enabled)
                "仅在本应用前台投屏时接管音量键。部分车联组件不响应硬键。" else "适用于发送音量键的蓝牙车把", trailing = {
                Switch(enabled, { enabled = it; service.setInputEnabled("volume_keys",it) })
            })
            if (enabled) BarGesture.entries.forEach { gesture ->
                Rule()
                var action by remember(gesture,state.model,state.imported) { mutableStateOf(service.mapped(gesture)) }
                var open by remember { mutableStateOf(false) }
                Box {
                    Setting(Icons.Outlined.Build, Gray, gesture.title, action.title, selector = true) { open = true }
                    DropdownMenu(open, { open = false }) {
                        HandlebarAction.entries.forEach { choice ->
                            DropdownMenuItem(text = { Text(choice.title) }, onClick = {
                                action = choice
                                service.mapKey(gesture,choice)
                                open = false
                            })
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun InputOption(service: ProjectionService, model: InstrumentModel, key: String, label: String) {
        var enabled by remember(key,model) { mutableStateOf(service.inputEnabled(key)) }
        Setting(Icons.Outlined.Settings, Indigo, label, trailing = {
            Switch(enabled, { enabled = it; service.setInputEnabled(key,it) })
        })
    }

    @Composable
    private fun Hint(content: String) {
        Text(content, Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Suppress("DEPRECATION")
    @Composable
    private fun ApScan(service: ProjectionService, state: ProjectionState) {
        var request by remember(state.model) { mutableStateOf(apRequest) }
        val wifiProfile = state.imported?.wifi
        val presetId = state.imported?.id
        var names by remember(state.model, wifiProfile) { mutableStateOf(emptyList<PanelAp>()) }
        var choice by remember(state.model, wifiProfile) { mutableStateOf<PanelAp?>(null) }
        var copyTarget by remember(state.model, wifiProfile) { mutableStateOf<PanelAp?>(null) }
        var note by remember(state.model) { mutableStateOf("") }
        var rememberedVersion by remember(presetId) { mutableStateOf(0) }
        val remembered = remember(presetId, state.connected, rememberedVersion) {
            presetId?.let(service::rememberedProfileAp)
        }
        fun locationAllowed() = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        LaunchedEffect(apRequest) {
            if (request == apRequest) return@LaunchedEffect
            request = apRequest
            names = emptyList()
            service.inspectConnections()
            if (!locationAllowed()) {
                note = "扫描热点需要精确位置权限。也可以直接打开系统 Wi-Fi。"
                return@LaunchedEffect
            }
            val wifi = applicationContext.getSystemService(android.net.wifi.WifiManager::class.java)
            note = "正在扫描附近热点…"
            val fresh = runCatching { wifi.startScan() }.getOrDefault(false)
            if (fresh) delay(3500)
            val scans = runCatching { wifi.scanResults }.getOrDefault(emptyList())
            names = nearbyHotspots(scans.sortedByDescending { it.level }.mapNotNull {
                val name = it.SSID?.takeIf(String::isNotBlank) ?: return@mapNotNull null
                PanelAp(name, it.BSSID.orEmpty())
            }, state.model)
            note = if (names.isEmpty()) "未发现热点，请检查系统定位和 Wi-Fi。"
                else "请选择自己的仪表热点，长按可复制名称或 MAC 地址。"
        }
        if (remembered != null && state.model == InstrumentModel.IMPORTED && state.imported?.rules != null &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !state.connected && !state.connecting) {
            Setting(
                icon = Icons.Outlined.CheckCircle,
                accent = Green,
                label = "重连 ${remembered.first.ssid}",
                detail = "已记住密码",
                subtitle = remembered.first.bssid.uppercase(java.util.Locale.US),
            ) {
                service.connectProfileAp(remembered.first, remembered.second, remember = true)
            }
            TextButton(
                onClick = {
                    presetId?.let(service::forgetProfileAp)
                    rememberedVersion++
                },
                modifier = Modifier.padding(horizontal = 10.dp),
            ) { Text("清除已记住的密码", color = MaterialTheme.colorScheme.error) }
            Rule()
        }
        if (state.hotspot != null) HotspotChoice(service, state)
        Setting(Icons.Outlined.Settings, Blue, "打开系统 Wi-Fi", external = true,
            subtitle = "连接或切换仪表热点，返回后自动检查") {
            open("", android.provider.Settings.ACTION_WIFI_SETTINGS)
        }
        Setting(Icons.Outlined.Search, Gray, "扫描 AP 仪表", subtitle = "可选 · 在应用内查看附近热点需要精确位置权限") {
            if (locationAllowed()) apRequest++
            else scanHotspotPermission.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
        }
        if (note.isNotEmpty()) {
            Hint(note)
            val nearby = names.filterNot { it.ssid == state.hotspot?.ssid && it.bssid.equals(state.hotspot?.bssid,true) }
                .sortedByDescending { ap -> wifiProfile?.let { ap.ssid.startsWith(it.prefix) } ?: state.model.matches(ap.ssid) }
            var expanded by remember(request) { mutableStateOf(false) }
            val visibleNames = if (expanded) nearby else nearby.take(4)
            visibleNames.forEach { ap ->
                Rule()
                val canConfigureInApp = state.model == InstrumentModel.IMPORTED && state.imported?.rules != null &&
                    runCatching { Target(ap.ssid, ap.bssid) }.isSuccess &&
                    (wifiProfile == null || wifiProfile.matchesHotspot(ap.ssid, ap.bssid))
                Setting(
                    icon = Icons.Outlined.Share,
                    accent = Indigo,
                    label = ap.ssid,
                    subtitle = ap.bssid.uppercase(java.util.Locale.US),
                    external = !canConfigureInApp,
                    onLongClick = { copyTarget = ap },
                ) {
                    if (canConfigureInApp) choice = ap
                    else open("", android.provider.Settings.ACTION_WIFI_SETTINGS)
                }
            }
            copyTarget?.let { ap ->
                val mac = ap.bssid.trim().uppercase(java.util.Locale.US)
                fun copyText(label: String, text: String) {
                    getSystemService(android.content.ClipboardManager::class.java)
                        .setPrimaryClip(android.content.ClipData.newPlainText(label, text))
                    android.widget.Toast.makeText(this@MainActivity, "已复制$label：$text", android.widget.Toast.LENGTH_SHORT).show()
                    copyTarget = null
                }
                AlertDialog(
                    onDismissRequest = { copyTarget = null },
                    title = { Text("复制热点信息") },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("名称：${ap.ssid}", style = MaterialTheme.typography.bodyMedium)
                            if (mac.isNotEmpty()) {
                                Text("MAC：$mac", style = MaterialTheme.typography.bodyMedium)
                            }
                            FilledTonalButton(
                                onClick = { copyText("名称", ap.ssid) },
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text("复制名称") }
                            if (mac.isNotEmpty()) {
                                FilledTonalButton(
                                    onClick = { copyText("MAC 地址", mac) },
                                    modifier = Modifier.fillMaxWidth(),
                                ) { Text("复制 MAC 地址") }
                            }
                        }
                    },
                    confirmButton = { TextButton({ copyTarget = null }) { Text("取消") } },
                )
            }
            choice?.let { ap ->
                val hint = wifiProfile?.passwordHint
                val presetPasswords = wifiProfile?.presetPasswords.orEmpty()
                val configs = wifiProfile?.choices(ap).orEmpty()
                val savedPass = remembered?.takeIf {
                    it.first.ssid == ap.ssid && it.first.bssid.equals(ap.bssid, true)
                }?.second
                var password by remember(ap, wifiProfile, savedPass) {
                    mutableStateOf(
                        savedPass ?: if (wifiProfile?.autoFillPassword == true) presetPasswords.firstOrNull().orEmpty() else ""
                    )
                }
                var rememberPassword by remember(ap, wifiProfile, savedPass) { mutableStateOf(savedPass != null) }
                AlertDialog(
                    onDismissRequest = { choice = null },
                    shape = RoundedCornerShape(24.dp),
                    title = { Text("连接仪表热点", fontWeight = FontWeight.SemiBold) },
                    text = {
                        Column(
                            Modifier.verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Text(
                                            ap.ssid,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                        if (savedPass != null) {
                                            Text(
                                                "已记住密码",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = Green,
                                                fontWeight = FontWeight.Medium,
                                            )
                                        }
                                    }
                                    Text(
                                        ap.bssid.uppercase(java.util.Locale.US),
                                        style = MaterialTheme.typography.bodySmall,
                                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            if (hint != null) {
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(
                                        "密码提示：$hint",
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    )
                                }
                            }
                            androidx.compose.material3.OutlinedTextField(
                                value = password,
                                onValueChange = { password = it.take(63) },
                                singleLine = true,
                                shape = RoundedCornerShape(14.dp),
                                label = { Text("Wi-Fi 密码") },
                                placeholder = { Text(hint ?: "请输入 8–63 位 WPA2 密码") },
                                supportingText = if (password.isNotEmpty() && !validWpa2(password)) {
                                    { Text("WPA2 密码需为 8–63 位可见字符（当前 ${password.length} 位）") }
                                } else null,
                                trailingIcon = if (password.isNotEmpty()) {
                                    {
                                        IconButton(onClick = { password = "" }) {
                                            Icon(Icons.Outlined.Close, "清空密码", modifier = Modifier.size(18.dp))
                                        }
                                    }
                                } else null,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            if (presetPasswords.isNotEmpty()) {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        "快捷填入",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        presetPasswords.forEach { candidate ->
                                            FilterChip(
                                                selected = password == candidate,
                                                onClick = { password = candidate },
                                                label = { Text(candidate, style = MaterialTheme.typography.bodySmall) },
                                            )
                                        }
                                    }
                                }
                            }
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text("记住密码，下次启动 CarLife 时连接", style = MaterialTheme.typography.bodyMedium)
                                    Switch(checked = rememberPassword, onCheckedChange = { rememberPassword = it })
                                }
                                Button(
                                    onClick = {
                                        choice = null
                                        service.connectProfileAp(ap, password, remember = rememberPassword)
                                    },
                                    enabled = validWpa2(password),
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                ) { Text("连接此热点") }
                                Text(
                                    "通过系统弹窗申请仪表本地网络。部分手机会切换 Wi-Fi，停止投屏时将释放此连接。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (configs.isNotEmpty()) {
                                HorizontalDivider()
                                Text("预设已知配置", style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                configs.forEach { config ->
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                        FilledTonalButton(
                                            onClick = {
                                                choice = null
                                                service.connectProfileAp(ap, config.password, remember = rememberPassword)
                                            },
                                            shape = RoundedCornerShape(12.dp),
                                            modifier = Modifier.fillMaxWidth(),
                                        ) { Text("直连 · " + config.label) }
                                    }
                                }
                            }
                        }
                    },
                    dismissButton = {
                        TextButton({ open("", android.provider.Settings.ACTION_WIFI_SETTINGS) }) { Text("系统 Wi-Fi") }
                    },
                    confirmButton = {
                        TextButton({ choice = null }) { Text("取消") }
                    },
                )
            }
            if (nearby.size > 4) TextButton({ expanded = !expanded }, Modifier.padding(horizontal = 10.dp)) {
                Text(if (expanded) "收起" else "显示全部热点（" + nearby.size + "）")
            }
        }
    }

    @Composable
    private fun ThinkerRideDashboard(service: ProjectionService, state: ProjectionState) {
        val scan by service.thinkerRideScanner.state.collectAsState()
        val selected = state.thinkerRideDevice
        Group("仪表蓝牙") {
            Text(if (state.model == InstrumentModel.KOVE_800X_TRAVEL_2024)
                "先打开仪表互联页，扫描并选择本车蓝牙，连接本车 Wi-Fi。开始投屏后按仪表提示操作。"
                else "先扫描并选择自己的仪表蓝牙。开始投屏后，请按仪表提示确认配对，并在连接过程中长按仪表向上键（UP）开启投屏。",
                Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
            Rule()
            Setting(Icons.Outlined.CheckCircle, Blue, selected?.name ?: "未选择仪表蓝牙", selected?.address, chevron = false)
            Rule()
            Setting(Icons.Outlined.Search, Blue, "扫描仪表蓝牙", enabled = !state.outputRunning && !scan.scanning,
                onClick = ::scanThinkerRide)
            if (scan.scanning) {
                Rule()
                Setting(Icons.Outlined.Close, Red, "停止蓝牙扫描") { service.thinkerRideScanner.stop() }
            }
            if (scan.status.isNotEmpty() && (scan.scanning || scan.devices.isEmpty() || selected == null)) {
                Text(scan.status, Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            scan.devices.filter { it.address != selected?.address }.forEach { device ->
                Rule()
                Setting(Icons.Outlined.Share, Indigo, device.name, device.address, enabled = !state.outputRunning) {
                    service.selectThinkerRideDevice(device)
                }
            }
        }
    }

    /** 亿连 / Erya 共用的蓝牙网关配网面板：同样的两个选项（扫描仪表蓝牙、显示全部附近蓝牙设备），仅名称适配。 */
    @Composable
    private fun <T> BleGatewayDashboard(
        service: ProjectionService,
        state: ProjectionState,
        title: String,
        description: String,
        scanLabel: String,
        remembered: T?,
        devices: List<T>,
        scanning: Boolean,
        status: String,
        nameOf: (T) -> String,
        addressOf: (T) -> String,
        onRemembered: (T) -> Unit,
        onScan: () -> Unit,
        onStop: () -> Unit,
        onPick: (T) -> Unit,
    ) {
        Group(title) {
            Text(description, Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
            if (remembered != null) {
                Rule()
                Setting(Icons.Outlined.CheckCircle, Blue,
                    if (state.connected) "已连接 ${nameOf(remembered)}" else "重连 ${nameOf(remembered)}",
                    addressOf(remembered),
                    enabled = !state.connected && !state.connecting,
                    chevron = !state.connected && !state.connecting) {
                    onRemembered(remembered)
                }
            }
            if (!state.connected && !state.connecting) {
                Rule()
                Setting(Icons.Outlined.Search, Blue, scanLabel, enabled = !scanning) { onScan() }
                Rule()
                Setting(Icons.Outlined.Settings, Gray, "显示全部附近蓝牙设备", trailing = {
                    Switch(state.showAllBleDevices, onCheckedChange = service::setShowAllBleDevices)
                })
                if (scanning) {
                    Rule()
                    Setting(Icons.Outlined.Close, Red, "停止蓝牙扫描") { onStop() }
                }
                if (status.isNotEmpty()) {
                    Text(status, Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                devices.forEach { device ->
                    Rule()
                    Setting(Icons.Outlined.Share, Indigo, nameOf(device), addressOf(device)) { onPick(device) }
                }
            }
        }
    }

    @Composable
    private fun EasyConnBleDashboard(service: ProjectionService, state: ProjectionState) {
        val scan by service.easyConnBleScanner.state.collectAsState()
        BleGatewayDashboard(
            service = service, state = state,
            title = "亿连蓝牙配网",
            description = "请关闭手机个人热点、保持 Wi-Fi 与蓝牙开启，并在仪表进入「连接设置 → WIFI连接」二维码页面。点击仪表蓝牙（如 KY055D46）后会自动完成配网并建网。",
            scanLabel = "扫描亿连仪表蓝牙",
            remembered = state.easyConnBleDevice,
            devices = scan.devices,
            scanning = scan.scanning,
            status = scan.status,
            nameOf = { it.name },
            addressOf = { it.address },
            onRemembered = { connectEasyConnBle(it) },
            onScan = { scanEasyConnBle(state.showAllBleDevices) },
            onStop = { service.easyConnBleScanner.stop() },
            onPick = { connectEasyConnBle(it) },
        )
    }

    @Composable
    private fun EryaBleDashboard(service: ProjectionService, state: ProjectionState) {
        val scan by service.eryaBleScanner.state.collectAsState()
        val ta150 = state.model == InstrumentModel.TIANYING_TA150
        BleGatewayDashboard(
            service = service, state = state,
            title = if (ta150) "Erya 蓝牙网关配网" else "Erya 蓝牙配网",
            description = if (ta150)
                "保持蓝牙与 Wi-Fi 开启并关闭系统个人热点，让仪表停留在互联页面；点击仪表蓝牙（如 BXEY_XXXX）即可自动配网并启动投屏。"
            else
                "保持蓝牙与 Wi-Fi 开启，关闭系统个人热点，并让仪表停留在手机互联页面。点击仪表蓝牙（如 BXEY_XXXX）后会自动通过 BLE 通知仪表连接本机热点，再读取仪表 IP 启动 Erya H.264 投屏。",
            scanLabel = if (ta150) "扫描 Erya 仪表蓝牙" else "扫描仪表蓝牙",
            remembered = state.eryaBleDevice,
            devices = scan.devices,
            scanning = scan.scanning,
            status = scan.status,
            nameOf = { it.name },
            addressOf = { it.address },
            onRemembered = { connectEryaBle(it) },
            onScan = { scanEryaBle(state.showAllBleDevices) },
            onStop = { service.eryaBleScanner.stop() },
            onPick = { connectEryaBle(it) },
        )
    }

    @Composable
    private fun VehicleName(service: ProjectionService, state: ProjectionState) {
        var editingVehicle by remember { mutableStateOf(false) }
        var vehicleName by remember { mutableStateOf("") }
        Group("车辆名称") {
            Setting(Icons.Outlined.Build, Blue, "编辑显示名称", state.vehicleLabel.ifBlank { "使用默认名称" }) {
                vehicleName = state.vehicleLabel
                editingVehicle = true
            }
        }
        if (editingVehicle) {
            AlertDialog(onDismissRequest = { editingVehicle = false }, title = { Text("车辆名称") },
                text = {
                    androidx.compose.material3.OutlinedTextField(vehicleName, { vehicleName = it.take(40) },
                        singleLine = true, label = { Text("CarWithin 内的显示名称") })
                },
                confirmButton = {
                    TextButton(onClick = { service.setVehicleLabel(vehicleName); editingVehicle = false }) { Text("保存") }
                },
                dismissButton = { TextButton(onClick = { editingVehicle = false }) { Text("取消") } })
        }
    }

    @Composable
    private fun VehiclePairing(service: ProjectionService, state: ProjectionState) {
        val ble by service.vehicleBle.state.collectAsState()
        val available = !state.carLifeRunning && !state.outputRunning
        Group("九号车辆配对") {
            Text(PAIRING_STEPS, Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
            if (!available) {
                Setting(Icons.Outlined.Close, Red, "停止投屏以配对") {
                    service.stopTest()
                    service.stopCarLife()
                }
            }
            Rule()
            Text(ble.status, Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium,
                color = if (ble.pressButton) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                fontWeight = if (ble.pressButton) FontWeight.Bold else FontWeight.Normal)
            Rule()
            Setting(Icons.Outlined.Search, Blue, "扫描九号车辆", enabled = available && !ble.busy) {
                requestVehicleAccess()
            }
            if (available && ble.busy) {
                Rule()
                Setting(Icons.Outlined.Close, Red, "取消扫描或配对") { service.vehicleBle.cancelPairing() }
            }
            ble.devices.filter { device -> ble.vehicles.none { it.address == device.address } }.forEach { vehicle ->
                Rule()
                Setting(Icons.Outlined.CheckCircle, Indigo, "配对 ${vehicle.name}", vehicle.address,
                    enabled = available && (!ble.busy || ble.scanning)) { requestVehicleAccess(vehicle) }
            }
            ble.vehicles.forEach { vehicle ->
                val selected = vehicle.address == ble.saved?.address
                Rule()
                Setting(Icons.Outlined.CheckCircle, Indigo, vehicle.name,
                    if (selected) "自动连接 · ${vehicle.address}" else vehicle.address,
                    enabled = available && !ble.busy) { service.vehicleBle.select(if (selected) null else vehicle) }
                if (selected && state.connected) {
                    Rule()
                    Setting(Icons.Outlined.Share, Indigo, "将已连接仪表关联到此车辆",
                        enabled = available && !ble.busy) { service.bindConnectedVehicleTarget() }
                }
                Rule()
                Setting(Icons.Outlined.Build, Blue, "重新配对（按 P 键）", enabled = available && !ble.busy) {
                    requestVehicleAccess(vehicle)
                }
                Rule()
                Setting(Icons.Outlined.Close, Red, "删除本机配对", enabled = available && !ble.busy) {
                    service.vehicleBle.forget(vehicle)
                }
            }
        }
    }

    private fun open(url: String, action: String = Intent.ACTION_VIEW) {
        runCatching { startActivity(Intent(action).apply { if (url.isNotEmpty()) data = android.net.Uri.parse(url) }) }
            .onFailure { android.widget.Toast.makeText(this, "找不到可打开此链接的应用", android.widget.Toast.LENGTH_SHORT).show() }
    }


    private fun hasWifiPermission(): Boolean {
        val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES
        else Manifest.permission.ACCESS_FINE_LOCATION
        return checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    }

    private fun scan() {
        if (hasWifiPermission()) {
            wifiPermissionDenied = false
            projection?.scan()
        } else permissions.launch(
            if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES)
            else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
        )
    }

    @Composable
    private fun FullscreenOverlay(
        service: ProjectionService,
        state: ProjectionState,
        onBack: () -> Unit,
        onPip: () -> Unit,
    ) {
        var fullscreenMenuOpen by remember { mutableStateOf(false) }
        // 0 = drawer fully hidden, 1 = fully open. Dragging snaps this value so the drawer follows the finger;
        // releasing animates it to the nearest settled state.
        val fullscreenDrawerProgress = remember { Animatable(0f) }
        val fullscreenDrawerScope = rememberCoroutineScope()
        var fullscreenMenuHint by remember { mutableStateOf(false) }
        var fullscreenHandleHighlight by remember { mutableStateOf(false) }
        fun setFullscreenMenuOpen(open: Boolean) {
            fullscreenMenuOpen = open
            if (open) {
                fullscreenMenuHint = false
                // Mark the guide as learned only after the user actually opens the drawer once.
                navigationPreferences.edit()
                    .putBoolean("fullscreen_drawer_guide_seen", true)
                    .apply()
            }
            fullscreenDrawerScope.launch {
                fullscreenDrawerProgress.animateTo(
                    if (open) 1f else 0f,
                    tween(if (open) 220 else 180, easing = FastOutSlowInEasing),
                )
            }
        }

        LaunchedEffect(Unit) {
            // Old versions recorded that a hint was shown, even when the drawer stayed closed.
            val learned = navigationPreferences.getBoolean("fullscreen_drawer_guide_seen", false)
            fullscreenHandleHighlight = true
            fullscreenMenuHint = !learned
            delay(if (learned) 1800L else 5000L)
            fullscreenMenuHint = false
            fullscreenHandleHighlight = false
        }
        FullscreenDrawerOverlay(
            state = state,
            drawerProgress = fullscreenDrawerProgress,
            menuOpen = fullscreenMenuOpen,
            hintVisible = fullscreenMenuHint,
            highlighted = fullscreenHandleHighlight,
            onOpen = { setFullscreenMenuOpen(true) },
            onDismissHint = { fullscreenMenuHint = false },
            onClose = { setFullscreenMenuOpen(false) },
            onExit = onBack,
            onPip = onPip,
            onStop = {
                service.stopCarLife()
                onBack()
            },
        )
    }

    @Composable
    @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
    private fun FullscreenDrawerOverlay(
        state: ProjectionState,
        drawerProgress: Animatable<Float, AnimationVector1D>,
        menuOpen: Boolean,
        hintVisible: Boolean,
        highlighted: Boolean,
        onOpen: () -> Unit,
        onDismissHint: () -> Unit,
        onClose: () -> Unit,
        onExit: () -> Unit,
        onPip: () -> Unit,
        onStop: () -> Unit,
    ) {
        val scope = rememberCoroutineScope()
        // Root-level overlay with a higher zIndex than the preview (and shared preview host) so the
        // drawer and guide stay above the projection surface in fullscreen.
        BoxWithConstraints(Modifier.fillMaxSize().zIndex(3f)) {
            val drawerWidth = (maxWidth * 0.38f).coerceAtMost(360.dp)
                .coerceAtLeast(minOf(280.dp, maxWidth * 0.86f))
            val density = LocalDensity.current
            val drawerWidthPx = with(density) { drawerWidth.toPx() }
            val openThreshold = with(density) { 24.dp.toPx() }
            val closeThreshold = with(density) { 48.dp.toPx() }
            // Keep the activation strip narrow so the map remains touchable:
            // swipe left to open the drawer, including gestures that start right at the bezel.
            Box(
                Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight(0.65f)
                    .width(24.dp)
                    .systemGestureExclusion()
                    .pointerInput(drawerWidthPx) {
                        var drag = 0f
                        var startProgress = 0f
                        var snapJob: Job? = null
                        detectHorizontalDragGestures(
                            onDragStart = {
                                drag = 0f
                                startProgress = drawerProgress.value
                            },
                            onHorizontalDrag = { change, dragAmount ->
                                drag += dragAmount
                                change.consume()
                                snapJob?.cancel()
                                snapJob = scope.launch {
                                    drawerProgress.snapTo(
                                        (startProgress - drag / drawerWidthPx).coerceIn(0f, 1f),
                                    )
                                }
                            },
                            onDragEnd = {
                                snapJob?.cancel()
                                if (drag <= -openThreshold) {
                                    onDismissHint()
                                    onOpen()
                                } else {
                                    onClose()
                                }
                            },
                            onDragCancel = {
                                snapJob?.cancel()
                                onClose()
                            },
                        )
                    },
            )
            BackHandler(enabled = menuOpen) { onClose() }
            if (drawerProgress.value > 0f || menuOpen) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = drawerProgress.value * 0.45f }
                        .background(UiColor.Black)
                        .pointerInput(Unit) { detectTapGestures { onClose() } },
                )
            }
            // Drawer and rail indicator share one container, offset by the same drawer progress so
            // the rail travels with the drawer in the same layout pass. The rail is draw-only (no
            // input modifiers) so touches pass through to the projection; the 24dp edge strip above
            // is the only activation area.
            val railWidth = 4.dp
            val railGap = 8.dp
            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight()
                    .width(drawerWidth + railWidth + railGap * 2)
                    .offset {
                        IntOffset(
                            (drawerWidthPx * (1f - drawerProgress.value)).roundToInt(),
                            0,
                        )
                    },
            ) {
                val railHighlighted = highlighted || hintVisible
                Box(
                    Modifier
                        .align(Alignment.CenterStart)
                        .padding(start = railGap)
                        .width(railWidth)
                        .height(48.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(
                            MaterialTheme.colorScheme.surface.copy(
                                alpha = if (railHighlighted) 0.88f else 0.48f,
                            ),
                        ),
                )
                Surface(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .fillMaxHeight()
                        .width(drawerWidth)
                        .systemGestureExclusion()
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {},
                        )
                        .pointerInput(drawerWidthPx) {
                            var drag = 0f
                            var startProgress = 1f
                            var snapJob: Job? = null
                            detectHorizontalDragGestures(
                                onDragStart = {
                                    drag = 0f
                                    startProgress = drawerProgress.value
                                },
                                onHorizontalDrag = { change, dragAmount ->
                                    drag += dragAmount
                                    if (drag > 0f) change.consume()
                                    snapJob?.cancel()
                                    snapJob = scope.launch {
                                        drawerProgress.snapTo(
                                            (startProgress - drag / drawerWidthPx).coerceIn(0f, 1f),
                                        )
                                    }
                                },
                                onDragEnd = {
                                    snapJob?.cancel()
                                    if (drag < closeThreshold) onOpen() else onClose()
                                },
                                onDragCancel = {
                                    snapJob?.cancel()
                                    onOpen()
                                },
                            )
                        },
                    color = MaterialTheme.colorScheme.surface,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    shape = RoundedCornerShape(topStart = 24.dp, bottomStart = 24.dp),
                    tonalElevation = 0.dp,
                    shadowElevation = 12.dp,
                ) {
                    Column(
                        Modifier
                            .fillMaxSize()
                            .windowInsetsPadding(WindowInsets.systemBarsIgnoringVisibility)
                            .safeDrawingPadding()
                            .verticalScroll(rememberScrollState())
                            .padding(vertical = 8.dp),
                    ) {
                        Setting(
                            ImageVector.vectorResource(R.drawable.ic_fullscreen_exit),
                            Blue,
                            "退出全屏",
                            chevron = false,
                        ) { onExit() }
                        Rule()
                        if (state.carLifeRunning && packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) {
                            Setting(
                                ImageVector.vectorResource(R.drawable.ic_pip),
                                Indigo,
                                "悬浮窗",
                                chevron = false,
                            ) { onPip() }
                            Rule()
                        }
                        Setting(
                            ImageVector.vectorResource(R.drawable.ic_stop_carlife),
                            Red,
                            "停止 CarLife",
                            chevron = false,
                        ) { onStop() }
                    }
                }
            }
            AnimatedVisibility(
                visible = hintVisible,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .windowInsetsPadding(WindowInsets.systemBarsIgnoringVisibility)
                    .safeDrawingPadding()
                    .padding(end = 20.dp),
                enter = fadeIn(tween(200)),
                exit = fadeOut(tween(300)),
                label = "CarLife fullscreen guide",
            ) {
                Row(
                    Modifier
                        .widthIn(max = 230.dp)
                        .background(
                            MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.92f),
                            RoundedCornerShape(14.dp),
                        )
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Column {
                        Text(
                            "从右缘向左滑动",
                            color = MaterialTheme.colorScheme.inverseOnSurface,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            "打开全屏菜单",
                            color = MaterialTheme.colorScheme.inverseOnSurface.copy(alpha = 0.78f),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Icon(
                        Icons.AutoMirrored.Outlined.ArrowBack,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.inverseOnSurface,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }

    @Composable
    private fun PreviewHost(host: PreviewHostState, service: ProjectionService) {
        val slot = host.slot ?: return
        val density = LocalDensity.current
        val rootOrigin = host.rootOrigin
        // Home bounds are stored in the scroll content's space; fullscreen bounds are on-screen.
        val bounds = slot.bounds
        val onScreen = slot.present
        val homeScroll = if (slot.kind == PreviewSlotKind.Home) host.homeScroll else null
        val x = (bounds.left - rootOrigin.x).roundToInt()
        val baseTop = bounds.top - rootOrigin.y
        val width = with(density) { bounds.width.toDp() }
        val height = with(density) { bounds.height.toDp() }
        val radius = RoundedCornerShape(slot.radius)
        val viewport = slot.viewport

        var modifier = Modifier
            .zIndex(if (slot.active) 2f else -1f)
            .offset {
                // Read ScrollState.value during placement so the overlay moves in the same layout
                // frame as the scrolled home content instead of a frame late via state feedback.
                val scroll = homeScroll?.value ?: 0
                val top = if (onScreen) (baseTop - scroll).roundToInt() else PREVIEW_OFFSCREEN_OFFSET
                IntOffset(x, top)
            }
            .size(width, height)
        if (viewport != null) {
            modifier = modifier.drawWithContent {
                val scroll = homeScroll?.value ?: 0
                clipRect(
                    left = viewport.left - bounds.left,
                    top = viewport.top - baseTop + scroll,
                    right = viewport.right - bounds.left,
                    bottom = viewport.bottom - baseTop + scroll,
                ) {
                    this@drawWithContent.drawContent()
                }
            }
        }
        modifier = modifier.clip(radius)
        slot.border?.let { border ->
            modifier = modifier.border(1.dp, border, radius)
        }

        var generation by remember(service) { mutableStateOf(0) }
        LaunchedEffect(service, resumed, slot.active, slot.present, slot.kind, homeScroll, viewport, bounds) {
            if (!resumed || !slot.active || !slot.present) return@LaunchedEffect
            val guard = PreviewStallGuard()
            while (true) {
                val scroll = homeScroll?.value ?: 0
                val visible = viewport == null || bounds.translate(0f, -scroll.toFloat()).overlaps(viewport)
                val sample = if (visible && service.state.value.pictureReady) service.previewProgress() else null
                if (guard.sample(sample)) {
                    android.util.Log.i("CarWithinPreview", "接收持续但预览停滞，重建本机预览")
                    generation++
                }
                delay(750)
            }
        }
        Box(modifier) {
            androidx.compose.runtime.key(service, generation) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { previewView(it, service) },
                )
            }
            val card by service.batteryCard.frame.collectAsState()
            // Keep the BMS layer above the shared texture in both fullscreen and the home card.
            BatteryOverlay(card, Modifier.fillMaxSize())
        }
    }

    private fun previewView(context: Context, service: ProjectionService) = PreviewView(context, service, { fullAmapEnabled }) {
        if (!service.state.value.fullAmapPending) {
            val state = service.state.value
            lifecycleScope.launch { openFullAmap(service, state.width, state.height, resumeExisting = true) }
        }
    }

    // HyperOS may block a cold launch onto the CarWith display. Keep the current
    // navigation task intact and return to the existing CarWithin activity.
    private fun warmUpAmapForXiaomi() {
        val amap = packageManager.getLaunchIntentForPackage("com.autonavi.minimap")
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            ?: return
        val self = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        runCatching { startActivities(arrayOf(amap, self)) }
    }

    private suspend fun openFullAmap(service: ProjectionService, width: Int, height: Int, resumeExisting: Boolean = false) {
        if (Build.VERSION.SDK_INT < 29 || !fullAmapEnabled) return
        val request = ++amapRequest
        fun feedback(message: String) {
            if (request != amapRequest) return
            amapFeedback = message
            service.record(message)
        }
        amapFeedback = "正在查找车机显示屏…"
        val amap = if (resumeExisting || selectedHost == LocalCarLifeHost.XIAOMI) {
            // The regular launcher brings the map task forward without ending current guidance.
            packageManager.getLaunchIntentForPackage("com.autonavi.minimap")
                ?.addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        } else {
            Intent(Intent.ACTION_VIEW, Uri.parse("androidamap://rootmap?sourceApplication=CarWithin"))
                .setPackage("com.autonavi.minimap").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (amap == null || amap.resolveActivity(packageManager) == null) {
            feedback("未找到可启动的高德地图，请先在手机上安装并打开一次。")
            return
        }
        val displays = getSystemService(DisplayManager::class.java)
        val tasks = getSystemService(ActivityManager::class.java)
        var reason = ""
        repeat(8) {
            if (request != amapRequest || !fullAmapEnabled) return
            if (!service.state.value.pictureReady) {
                amapFeedback = null
                return
            }
            val screens = displays.displays.mapNotNull { display ->
                runCatching {
                    val mode = display.mode
                    CarDisplay(display.displayId, display.name, mode.physicalWidth, mode.physicalHeight)
                }.getOrNull()
            }
            val match = matchCarDisplay(screens, width, height, selectedHost == LocalCarLifeHost.BAIDU_CARLIFE)
            reason = match.reason
            val id = match.id
            if (id != null) {
                if (!runCatching { tasks.isActivityStartAllowedOnDisplay(this, id, amap) }.getOrDefault(false)) {
                    feedback("已识别车机显示屏，但系统不允许在此屏幕启动高德。可继续使用 CarLife 自带导航。")
                    return
                }
                val opened = runCatching {
                    startActivity(amap, ActivityOptions.makeBasic().setLaunchDisplayId(id).toBundle())
                }.isSuccess
                feedback(when {
                    !opened -> "已识别车机显示屏，但高德启动失败"
                    resumeExisting -> "已向车机显示屏发送高德启动请求"
                    else -> "已请求打开高德手机版 · 搜索目的地后选骑行 → 电动车，或摩托车"
                })
                return
            }
            delay(250)
        }
        feedback("无法在车机画面打开高德 · $reason。可继续使用 CarLife 自带导航。")
    }

    /** HyperOS freezes apps a few seconds after screen off unless their battery policy is unrestricted. */
    private fun isUnrestricted() =
        getSystemService(android.os.PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)

    private fun openAppDetails() {
        runCatching {
            startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", packageName, null)))
        }
    }

    override fun onDestroy() {
        if (bound) unbindService(connection)
        super.onDestroy()
    }


}


private val Blue = UiColor(0xFF317BE6)
private val Indigo = UiColor(0xFF584CE2)
private val Orange = UiColor(0xFFB9500D)
private val Red = UiColor(0xFFBA3650)
private val Purple = UiColor(0xFF9E33B7)
private val Green = UiColor(0xFF357E46)
private val Gray = UiColor(0xFF686870)

@Composable
private fun NavigationButton(
    icon: ImageVector, label: String, modifier: Modifier = Modifier, primary: Boolean = false, onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    IconButton(onClick, modifier.size(48.dp), colors = IconButtonDefaults.iconButtonColors(
        containerColor = if (primary) colors.primary else colors.surface,
        contentColor = if (primary) colors.onPrimary else colors.onSurface,
    )) { Icon(icon, label) }
}

@Composable
internal fun Group(
    title: String? = null,
    titleStyle: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.titleSmall,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        if (title != null) Text(title, Modifier.padding(horizontal = 18.dp),
            style = titleStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Surface(shape = RoundedCornerShape(19.dp), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxWidth(), content = content)
        }
    }
}

@Composable
internal fun Rule() = HorizontalDivider(Modifier.padding(start = 65.dp, end = 18.dp),
    color = MaterialTheme.colorScheme.outlineVariant)

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun Setting(
    icon: ImageVector, accent: UiColor, label: String, detail: String? = null,
    enabled: Boolean = true, external: Boolean = false, trailing: (@Composable () -> Unit)? = null,
    selector: Boolean = false, chevron: Boolean = true, subtitle: String? = null,
    onLongClick: (() -> Unit)? = null, onClick: (() -> Unit)? = null,
) {
    val action = when {
        onClick == null && onLongClick == null -> Modifier
        onLongClick != null -> Modifier.combinedClickable(enabled = enabled, onClick = { onClick?.invoke() }, onLongClick = onLongClick)
        else -> Modifier.clickable(enabled = enabled, onClick = requireNotNull(onClick))
    }
    val colors = MaterialTheme.colorScheme
    val detailBelow = LocalDensity.current.fontScale >= 1.3f
    BoxWithConstraints(Modifier.fillMaxWidth().then(action).heightIn(min = 56.dp)
        .padding(horizontal = 18.dp, vertical = 10.dp)) {
        val inlineDetail = !detailBelow && maxWidth >= 255.dp && (detail == null || detail.length <= 13) && (label.length <= 7 || (detail?.length ?: 0) <= 4)
        val detailWidth = if (label.length <= 4) maxWidth * 0.45f else maxWidth * 0.36f
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(29.dp).background(if (enabled) accent else colors.surfaceVariant, RoundedCornerShape(7.dp)),
                contentAlignment = Alignment.Center) {
                Icon(icon, contentDescription = null, tint = if (enabled) UiColor.White else colors.onSurfaceVariant,
                    modifier = Modifier.size(18.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.bodyLarge,
                    color = if (enabled) colors.onSurface else colors.onSurfaceVariant)
                if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                if (detail != null && !inlineDetail) Text(detail, style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant)
            }
            if (detail != null && inlineDetail) Text(detail, Modifier.widthIn(max = detailWidth),
                textAlign = TextAlign.End, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            if (trailing != null) trailing()
            else if (onClick != null && enabled && chevron) Icon(
                when {
                    external -> ImageVector.vectorResource(R.drawable.ic_external_link)
                    selector -> Icons.Outlined.KeyboardArrowDown
                    else -> Icons.AutoMirrored.Outlined.KeyboardArrowRight
                },
                contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(17.dp),
            )
        }
    }
}

private class PreviewView(
    context: Context,
    private val service: ProjectionService,
    private val fullAmapEnabled: () -> Boolean,
    private val openAmap: () -> Unit,
) :
    TextureView(context), TextureView.SurfaceTextureListener {
    private var surface: android.view.Surface? = null
    private var dragging = false
    private var lastX = 0f
    private var lastY = 0f
    private var dockDown: Pair<Float, Float>? = null
    private var gesture = 0
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    init {
        surfaceTextureListener = this
        contentDescription = "CarLife 画面与触控区域"
    }

    override fun onSurfaceTextureAvailable(surfaceTexture: SurfaceTexture, width: Int, height: Int) {
        val next = android.view.Surface(surfaceTexture)
        surface = next
        service.attachPreview(next)
    }

    override fun onSurfaceTextureSizeChanged(surfaceTexture: SurfaceTexture, width: Int, height: Int) = Unit

    override fun onSurfaceTextureDestroyed(surfaceTexture: SurfaceTexture): Boolean {
        gesture++
        cancelTouch()
        surface?.let { current ->
            service.detachPreview(current)
            current.release()
        }
        surface = null
        return true
    }

    override fun onSurfaceTextureUpdated(surfaceTexture: SurfaceTexture) = Unit

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                gesture++
                if (fullAmapEnabled() && width > 0 && height > 0 && service.state.value.pictureReady &&
                    AmapDock.isInSlot(event.x / width, event.y / height)) {
                    dockDown = event.x to event.y
                    parent.requestDisallowInterceptTouchEvent(true)
                    return true
                }
                dragging = send(event, MotionEvent.ACTION_DOWN)
                if (dragging) parent.requestDisallowInterceptTouchEvent(true)
                return dragging
            }
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_POINTER_DOWN -> {
                val down = dockDown
                if (down != null) {
                    if (event.actionMasked == MotionEvent.ACTION_MOVE &&
                        abs(event.x - down.first) <= touchSlop && abs(event.y - down.second) <= touchSlop) return true
                    dockDown = null
                    dragging = service.touch(MotionEvent.ACTION_DOWN, down.first / width, down.second / height)
                }
                if (dragging && event.actionMasked == MotionEvent.ACTION_MOVE) send(event, MotionEvent.ACTION_MOVE)
            }
            MotionEvent.ACTION_UP -> {
                val down = dockDown
                if (down != null) {
                    dockDown = null
                    parent.requestDisallowInterceptTouchEvent(false)
                    handleDockTap(down, event.x, event.y)
                    performClick()
                    return true
                }
                if (!dragging) return false
                send(event, MotionEvent.ACTION_UP)
                dragging = false
                parent.requestDisallowInterceptTouchEvent(false)
                performClick()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                cancelTouch()
                return true
            }
        }
        return dragging
    }

    override fun performClick(): Boolean = super.performClick()

    private fun handleDockTap(down: Pair<Float, Float>, x: Float, y: Float) {
        val startX = down.first / width
        val startY = down.second / height
        val endX = x / width
        val endY = y / height
        fun forward() {
            service.touch(MotionEvent.ACTION_DOWN, startX, startY)
            service.touch(MotionEvent.ACTION_UP, endX, endY)
        }
        if (!AmapDock.isInSlot(endX, endY) || abs(x - down.first) > touchSlop || abs(y - down.second) > touchSlop) {
            forward()
            return
        }

        val serial = gesture
        // Scale the whole video frame first. The decoder buffer size can differ from the view size.
        val pixels = runCatching { getBitmap(320, 150) }.getOrNull()
        if (pixels == null) {
            forward()
            return
        }
        val isAmap = AmapDock.matches(
            pixels.getPixel(7, 40), pixels.getPixel(10, 44), pixels.getPixel(12, 46))
        pixels.recycle()
        if (gesture == serial && isAttachedToWindow && service.state.value.pictureReady) {
            if (isAmap && fullAmapEnabled()) openAmap() else forward()
        }
    }

    private fun send(event: MotionEvent, action: Int): Boolean {
        if (width <= 0 || height <= 0) return false
        lastX = (event.x / width).coerceIn(0f, 1f)
        lastY = (event.y / height).coerceIn(0f, 1f)
        return service.touch(action, lastX, lastY)
    }

    private fun cancelTouch() {
        if (dockDown != null) {
            dockDown = null
            parent?.requestDisallowInterceptTouchEvent(false)
        }
        if (dragging) {
            service.touch(MotionEvent.ACTION_UP, lastX, lastY)
            parent?.requestDisallowInterceptTouchEvent(false)
            dragging = false
        }
    }
}
