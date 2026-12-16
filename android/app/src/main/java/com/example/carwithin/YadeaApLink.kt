package com.example.carwithin

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.MacAddress
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.ScanResult
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import java.io.Closeable
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal data class YadeaApCandidate(val ssid: String, val bssid: String, val password: String, val rssi: Int)

/** 扫描 Yadea 仪表热点（YD…ICM）并按抓包规则推算密码，参考 HyperCar 的 YadeaAp。 */
internal object YadeaAp {
    private const val PRIVACY_BSSID = "02:00:00:00:00:00"

    fun requiredPermissions(): Array<String> {
        val list = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            list.add(Manifest.permission.NEARBY_WIFI_DEVICES)
        }
        return list.toTypedArray()
    }

    fun missingPermissions(context: Context): Array<String> = requiredPermissions()
        .filter { context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        .toTypedArray()

    fun blockReason(context: Context): String? = when {
        Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ->
            "自动直连雅迪仪表热点需要 Android 10 及以上系统"
        context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED ->
            "请授予精确位置权限，再扫描雅迪仪表热点"
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.NEARBY_WIFI_DEVICES) != PackageManager.PERMISSION_GRANTED ->
            "请授予附近 Wi-Fi 设备权限，再扫描雅迪仪表热点"
        !locationEnabled(context) ->
            "请打开系统定位服务，再扫描雅迪仪表热点"
        else -> null
    }

    private fun locationEnabled(context: Context): Boolean {
        val manager = context.getSystemService(LocationManager::class.java) ?: return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) return manager.isLocationEnabled
        return runCatching {
            Settings.Secure.getInt(context.contentResolver, Settings.Secure.LOCATION_MODE) !=
                Settings.Secure.LOCATION_MODE_OFF
        }.getOrDefault(false)
    }

    private fun normalizedSsid(result: ScanResult): String? {
        val raw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching { result.wifiSsid?.toString() }.getOrNull()
        } else {
            @Suppress("DEPRECATION")
            runCatching { result.SSID }.getOrNull()
        }
        return raw?.trim()?.trim('"')?.takeIf { it.isNotEmpty() }
    }

    fun candidatesFrom(results: List<ScanResult>): List<YadeaApCandidate> = results.mapNotNull { result ->
        val ssid = normalizedSsid(result) ?: return@mapNotNull null
        if (!YadeaProtocol.matchesInstrumentName(ssid)) return@mapNotNull null
        val bssid = result.BSSID?.uppercase(Locale.US)
            ?.takeUnless { it.isBlank() || it == PRIVACY_BSSID } ?: return@mapNotNull null
        YadeaApCandidate(ssid, bssid, YadeaProtocol.passwordFromAP(ssid, bssid), result.level)
    }.distinctBy { it.bssid }.sortedByDescending { it.rssi }
}

/**
 * 通过 WifiNetworkSpecifier 直连仪表热点（Android 10+ 可用），无需用户在系统设置里输入密码。
 * 返回的 Network 交给 YadeaConnection 绑定 socket；请求在会话期间保持注册，close() 时释放。
 */
@SuppressLint("MissingPermission")
internal class YadeaApLink(
    context: Context,
    private val onNetworkLost: (Network) -> Unit = {},
) : Closeable {
    private val app = context.applicationContext
    private val connectivity = app.getSystemService(ConnectivityManager::class.java)
    private val lock = Any()
    private var active: ApCallback? = null
    @Volatile private var closed = false

    fun scan(windowMs: Long = 12_000L, onUpdate: (List<YadeaApCandidate>) -> Unit = {}): List<YadeaApCandidate> {
        YadeaAp.blockReason(app)?.let { throw IOException(it) }
        val wifi = app.getSystemService(WifiManager::class.java)
            ?: throw IOException("无法打开系统 Wi-Fi 服务")
        val fresh = AtomicBoolean(false)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == WifiManager.SCAN_RESULTS_AVAILABLE_ACTION) fresh.set(true)
            }
        }
        val filter = IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            app.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            app.registerReceiver(receiver, filter)
        }
        try {
            val requested = runCatching { wifi.startScan() }.getOrDefault(false)
            val started = SystemClock.elapsedRealtime()
            val deadline = started + windowMs
            var last: List<YadeaApCandidate>? = null
            while (true) {
                if (closed) throw IOException("雅迪热点连接已取消")
                val results = try {
                    wifi.scanResults ?: emptyList()
                } catch (error: SecurityException) {
                    throw IOException(YadeaAp.blockReason(app) ?: "系统拒绝读取 Wi-Fi 扫描结果", error)
                }
                val current = YadeaAp.candidatesFrom(results)
                if (current != last) {
                    last = current
                    onUpdate(current)
                }
                if (fresh.getAndSet(false) && current.isNotEmpty()) return current
                val now = SystemClock.elapsedRealtime()
                if (current.isNotEmpty() && now - started >= 2_500L) return current
                if (now >= deadline) {
                    if (current.isNotEmpty()) return current
                    throw IOException(
                        if (requested) "未扫描到雅迪仪表热点（YD…ICM），请确认仪表热点已开启后重试"
                        else "系统暂未启动 Wi-Fi 扫描，请稍后重试",
                    )
                }
                Thread.sleep(400L)
            }
        } finally {
            runCatching { app.unregisterReceiver(receiver) }
        }
    }

    fun connect(ssid: String, password: String, bssid: String? = null): Network {
        require(ssid.isNotBlank() && password.isNotBlank()) { "仪表热点名称或密码为空" }
        val specifier = WifiNetworkSpecifier.Builder().apply {
            setSsid(ssid)
            setWpa2Passphrase(password)
            if (!bssid.isNullOrBlank()) runCatching { setBssid(MacAddress.fromString(bssid)) }
        }.build()
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(specifier)
            .build()
        val callback = ApCallback()
        synchronized(lock) {
            if (closed) throw IOException("雅迪热点连接已关闭")
            if (active != null) throw IOException("已有雅迪热点连接请求进行中")
            active = callback
            try {
                connectivity.requestNetwork(request, callback, REQUEST_TIMEOUT_MS)
            } catch (error: SecurityException) {
                active = null
                throw IOException("连接雅迪仪表热点失败：缺少网络权限（" + (error.message ?: "SecurityException") + "）", error)
            } catch (error: RuntimeException) {
                active = null
                throw IOException("连接雅迪仪表热点失败：" + (error.message ?: error.javaClass.simpleName), error)
            }
        }
        if (!callback.latch.await(REQUEST_TIMEOUT_MS + 2_000L, TimeUnit.MILLISECONDS)) {
            close()
            throw IOException("连接雅迪仪表热点超时，请确认热点已开启并靠近仪表后重试")
        }
        callback.failure?.let {
            close()
            throw it
        }
        return callback.network ?: run {
            close()
            throw IOException("未能连接雅迪仪表热点")
        }
    }

    fun routeFor(network: Network): P2pController.Route {
        val properties = connectivity.getLinkProperties(network)
            ?: throw IOException("仪表热点已连接，但系统未返回网络参数")
        var local: Inet4Address? = null
        for (linkAddress in properties.linkAddresses) {
            val address = linkAddress.address
            if (address is Inet4Address) {
                local = address
                break
            }
        }
        if (local == null) throw IOException("仪表热点未给本机分配 IPv4 地址")
        var gateway: Inet4Address? = null
        for (route in properties.routes) {
            if (!route.isDefaultRoute) continue
            val address = route.gateway
            if (address is Inet4Address) {
                gateway = address
                break
            }
        }
        if (gateway == null) {
            gateway = InetAddress.getByName(YadeaProtocol.DEFAULT_ADDRESS) as Inet4Address
        }
        return P2pController.Route(null, properties.interfaceName.orEmpty(), local, gateway, network)
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            active?.let { callback ->
                active = null
                if (callback.network == null) callback.failure = IOException("雅迪热点连接已取消")
                runCatching { connectivity.unregisterNetworkCallback(callback) }
                callback.latch.countDown()
            }
        }
    }

    private inner class ApCallback : ConnectivityManager.NetworkCallback() {
        val latch = CountDownLatch(1)
        @Volatile var network: Network? = null
        @Volatile var failure: IOException? = null

        override fun onAvailable(network: Network) {
            synchronized(lock) {
                if (closed || active !== this || this.network != null) return
                this.network = network
                latch.countDown()
            }
        }

        override fun onUnavailable() {
            synchronized(lock) {
                if (active !== this) return
                active = null
                runCatching { connectivity.unregisterNetworkCallback(this) }
                failure = IOException("系统未能连接雅迪仪表热点，请确认热点已开启并靠近仪表")
                latch.countDown()
            }
        }

        override fun onLost(network: Network) {
            val lost: Boolean
            synchronized(lock) {
                if (this.network == network) {
                    this.network = null
                    if (active === this) {
                        active = null
                        runCatching { connectivity.unregisterNetworkCallback(this) }
                    }
                    lost = true
                } else {
                    lost = false
                }
            }
            if (lost) onNetworkLost(network)
        }
    }

    private companion object {
        const val REQUEST_TIMEOUT_MS = 30_000
    }
}
