package com.example.carwithin

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager

// Host entry points adapted from contributions #118 and #92.
//
// Besides "where to launch", each host also defines the protocol traits the phone side expects:
//   protocolMinor      CarLife minor version to announce (OPPO 4.0, Xiaomi 4.1)
//   defersChannels     true when the host keeps VIDEO..DATA closed until it has seen the HU version
//   officialDeviceInfo true when 0x18003 must follow CarlifeDeviceInfo field numbers
//                      (also implies a fixed canvas for Xiaomi, see keepExactCanvas)
//   keepExactCanvas    true when DISABLE_RESOLUTION_OPTION must be sent so the downstream Baidu
//                      component keeps the instrument-proportional canvas instead of forcing 16:9
internal enum class LocalCarLifeHost(
    val title: String,
    private val packageName: String,
    val protocolMinor: Int = 0,
    val defersChannels: Boolean = false,
    val officialDeviceInfo: Boolean = false,
    val keepExactCanvas: Boolean = false,
) {
    OPPO("OPPO Car+", "com.oplus.ocar", keepExactCanvas = true),
    XIAOMI("小米 CarWith", "com.miui.carlink", protocolMinor = 1, defersChannels = true, officialDeviceInfo = true),
    VIVO_JOVI("vivo Jovi InCar", "com.vivo.carlauncher"),
    BAIDU_CARLIFE("百度 CarLife+", "com.baidu.carlife", keepExactCanvas = true),
    HONOR("荣耀车联（实验）", "com.hihonor.auto");

    fun launch(activity: Activity, log: (String) -> Unit) {
        fun open(intent: Intent?) = intent != null && runCatching { activity.startActivity(intent) }.isSuccess
        fun action(name: String) = open(Intent(name).setPackage(packageName))
        fun component(name: String) = open(Intent().setComponent(ComponentName(packageName, name)))
        fun menu() = open(activity.packageManager.getLaunchIntentForPackage(packageName))

        when (this) {
            OPPO -> {
                if (component("com.oplus.ocar.CarlifeActivity")) return
                if (menu()) log("已打开 OPPO Car+，请进入 CarLife 连接界面")
                else log("请手动打开 OPPO Car+ 的 CarLife 连接界面")
            }
            XIAOMI -> {
                // Verified on HyperOS (CarWith 4.0.23): the wireless CarLife UI is exported as
                // CarlifeAdbActivity. UCAR_CONNECT_SETTINGS only opens the Bluetooth pairing sheet on
                // older builds and is not exported at all on newer ones, so it is the fallback.
                val opened = component("com.miui.carlink.castfwk.usb.CarlifeAdbActivity") ||
                    action("miui.intent.action.UCAR_CONNECT_SETTINGS") ||
                    component("com.carwith.launcher.settings.phone.UCarScreenSettingsActivity") ||
                    menu()
                if (opened) {
                    log("已打开小米 CarWith，请进入百度 CarLife 无线连接")
                } else log("请手动打开小米 CarWith 的百度 CarLife 无线连接")
            }
            VIVO_JOVI -> {
                val opened = action("vivo.carlauncher.intent.action.CARLIFE_WLAN") ||
                    component("com.vivo.connectguide.activity.connect.CarLifeWlanConnectActivity") ||
                    action("vivo.carlauncher.intent.action.WIRELESS_CONNECT_GUIDE")
                if (opened) log("已打开 vivo Jovi InCar，请连接蓝牙设备并点击「开始连接」")
                else log("请在 vivo 智能车载中手动打开无线连接")
            }
            HONOR -> {
                val opened = component("com.hihonor.auto.settings.ManagerActivity") ||
                    action("com.hihonor.auto.action.CAR_LIFE_MANAGER_VIEW") || menu()
                if (opened) log("已打开荣耀车联，请按提示安装增强版或选择「无线 WLAN 连接」")
                else {
                    log("无法直接打开荣耀车联，请从系统设置进入荣耀车联")
                    android.widget.Toast.makeText(activity, "请在系统设置中打开荣耀车联", android.widget.Toast.LENGTH_LONG).show()
                }
            }
            BAIDU_CARLIFE -> {
                if (component("com.baidu.carlife.CarlifeActivity") || menu()) {
                    log("已打开百度 CarLife+，等待本机连接")
                } else log("请手动打开百度 CarLife+，再返回 CarWithin")
            }
        }
    }

    /** Open the host's own car/device settings page (Xiaomi CarWith keeps resolution and portrait display there). */
    fun openDeviceSettings(activity: Activity): Boolean {
        if (this != XIAOMI) return false
        fun open(intent: Intent) = runCatching { activity.startActivity(intent) }.isSuccess
        return open(Intent().setComponent(ComponentName(
            packageName, "com.carwith.launcher.settings.phone.UCarConnectInfoActivity"
        ))) || open(Intent("miui.intent.action.UCAR_CONNECT_SETTINGS").setPackage(packageName))
    }

    @Suppress("DEPRECATION")
    fun installedVersion(manager: PackageManager): String? = runCatching {
        manager.getPackageInfo(packageName, 0).versionName
    }.getOrNull()

    companion object {
        private const val HONOR_CARLIFE_ADAPTER = "com.baidu.carlife.honor"

        @Suppress("DEPRECATION")
        fun installed(activity: Activity): List<LocalCarLifeHost> = installed { name ->
            try {
                activity.packageManager.getApplicationInfo(name, 0).enabled
            } catch (_: PackageManager.NameNotFoundException) {
                false
            }
        }

        fun installed(hasPackage: (String) -> Boolean): List<LocalCarLifeHost> = entries.filter {
            hasPackage(it.packageName) && (it != VIVO_JOVI || hasPackage("com.baidu.carlife.vivo"))
        }

        fun honorAdapterNeedsSeparateHost(hasPackage: (String) -> Boolean): Boolean =
            hasPackage(HONOR_CARLIFE_ADAPTER) && installed(hasPackage).isEmpty()

        fun needsHonorSetup(hasPackage: (String) -> Boolean): Boolean =
            hasPackage(HONOR.packageName) && !hasPackage(HONOR_CARLIFE_ADAPTER)

        fun resolve(preferred: LocalCarLifeHost?, available: List<LocalCarLifeHost>): LocalCarLifeHost? =
            preferred?.takeIf { it in available } ?: available.firstOrNull { it != HONOR }
    }
}
