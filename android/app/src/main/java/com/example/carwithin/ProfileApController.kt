package com.example.carwithin

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.MacAddress
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.net.Inet4Address

/**
 * Android 10+ 应用内局部旁路 Wi-Fi AP 连接控制器。
 *
 * 使用 WifiNetworkSpecifier 向系统申请一条仅本应用可见、不带互联网能力的旁路网络，
 * 仅将获得的 Network 放入 Route 供投屏 Socket 绑定。实际 Wi-Fi 并发能力取决于手机。
 */
@SuppressLint("MissingPermission")
internal class ProfileApController(
    context: Context,
    private val onLog: (String) -> Unit,
    private val onStatus: (String, Boolean) -> Unit,
    private val onRoute: (P2pController.Route?) -> Unit,
) {
    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val wifi = appContext.getSystemService(WifiManager::class.java)
    private val connectivity = appContext.getSystemService(ConnectivityManager::class.java)

    private var callback: ConnectivityManager.NetworkCallback? = null
    private var network: Network? = null
    private var target: Target? = null
    private var declaredAddress: String? = null
    private var route: P2pController.Route? = null
    private var generation = 0
    private var connecting = false
    private var closed = false

    val isActive: Boolean get() = connecting || route != null || callback != null

    fun connect(wanted: Target, passphrase: String, address: String) {
        if (closed) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            fail("应用内直连热点需要 Android 10 及以上，请在系统 Wi-Fi 中连接")
            return
        }
        if (wifi == null || connectivity == null) {
            fail("此设备的 Wi-Fi 服务不可用")
            return
        }
        if (!wifi.isWifiEnabled) {
            fail("请先打开手机 Wi-Fi")
            return
        }
        if (!validWpa2(passphrase)) {
            fail("Wi-Fi 密码须为 8–63 位可见 ASCII 字符")
            return
        }
        if (Rc401Hotspot.parse(address) == null) {
            fail("预设中的仪表地址无效：$address")
            return
        }
        if (connecting) return
        if (route != null && route?.target() == wanted) return

        val gen = ++generation
        release()
        invalidate()
        target = wanted
        declaredAddress = address
        connecting = true
        updateStatus("正在连接 ${wanted.name()}，请在系统提示里允许")

        val specifier = WifiNetworkSpecifier.Builder()
            .setSsid(wanted.name())
            .setBssid(MacAddress.fromString(wanted.mac()))
            .setWpa2Passphrase(passphrase)
            .build()
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(specifier)
            .build()

        val pending = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(available: Network) {
                main.post {
                    if (!current(gen) || callback !== this) return@post
                    if (network == available) return@post
                    if (network != null) {
                        fail("仪表热点连接已改变，请重新确认")
                        return@post
                    }
                    network = available
                    onLog("仪表热点已连接：${wanted.name()}，正在等待分配 IPv4")
                    resolve(gen, SystemClock.elapsedRealtime() + LINK_TIMEOUT_MS)
                }
            }

            override fun onLinkPropertiesChanged(changed: Network, properties: LinkProperties) {
                main.post {
                    if (!current(gen) || callback !== this || network != changed) return@post
                    val active = route ?: return@post
                    // The pending resolution is already polling for its IPv4.
                    // An established route must remain on the same interface and subnet.
                    val stillValid = properties.interfaceName == active.iface() &&
                        properties.linkAddresses.any {
                            it.address == active.local() &&
                                Rc401Hotspot.accepts(active.local(), active.remote(), it.prefixLength)
                        }
                    if (!stillValid) fail("仪表热点地址已改变，请重新连接")
                }
            }

            override fun onUnavailable() {
                main.post {
                    if (!current(gen) || callback !== this) return@post
                    fail("仪表热点连接失败或被取消，请核对密码与仪表 Wi-Fi 状态后重试")
                }
            }

            override fun onLost(lost: Network) {
                main.post {
                    if (!current(gen) || callback !== this || network != lost) return@post
                    fail("仪表热点已断开")
                }
            }
        }
        callback = pending
        try {
            connectivity.requestNetwork(request, pending, REQUEST_TIMEOUT_MS)
        } catch (denied: SecurityException) {
            callback = null
            fail("系统拒绝连接仪表热点：${denied.message}")
        } catch (error: RuntimeException) {
            callback = null
            fail("无法发起仪表热点连接：${error.message}")
        }
    }

    private fun resolve(gen: Int, deadline: Long) {
        if (!current(gen) || route != null) return
        val currentNetwork = network ?: return
        val currentTarget = target ?: return
        val address = declaredAddress ?: return
        val properties = connectivity?.getLinkProperties(currentNetwork)
        val linkAddress = properties?.linkAddresses?.firstOrNull {
            val ip = it.address
            ip is Inet4Address && ip.isSiteLocalAddress && !ip.isLoopbackAddress && !ip.isAnyLocalAddress
        }
        if (linkAddress == null) {
            if (SystemClock.elapsedRealtime() >= deadline) {
                fail("仪表热点已连接但未分配 IPv4，请重新连接")
                return
            }
            main.postDelayed({ resolve(gen, deadline) }, LINK_RETRY_MS)
            return
        }
        val local = linkAddress.address as Inet4Address
        val remote = instrumentEndpoint(local, linkAddress.prefixLength, null, null, address, null)
        if (remote == null) {
            fail("热点网段（${local.hostAddress}/${linkAddress.prefixLength}）与预设仪表地址 $address 不匹配")
            return
        }
        val iface = properties.interfaceName ?: "wlan"
        val next = P2pController.Route(currentTarget, iface, local, remote, currentNetwork)
        if (route == next) return
        connecting = false
        route = next
        onLog("仪表热点就绪：${currentTarget.name()} / ${currentTarget.mac()}，$iface ${local.hostAddress} → ${remote.hostAddress}")
        onRoute(next)
    }

    fun disconnect() {
        if (!isActive) return
        fail("已断开仪表热点")
    }

    private fun fail(message: String) {
        generation++
        target = null
        declaredAddress = null
        connecting = false
        release()
        invalidate()
        updateStatus(message)
    }

    private fun release() {
        val previous = callback
        callback = null
        network = null
        if (previous != null && connectivity != null) {
            runCatching { connectivity.unregisterNetworkCallback(previous) }
        }
    }

    private fun invalidate() {
        if (route != null) {
            route = null
            onRoute(null)
        }
    }

    private fun updateStatus(message: String) {
        onStatus(message, connecting)
        onLog(message)
    }

    private fun current(gen: Int) = !closed && generation == gen

    fun close() {
        generation++
        closed = true
        main.removeCallbacksAndMessages(null)
        release()
        route = null
    }

    companion object {
        private const val REQUEST_TIMEOUT_MS = 120_000
        private const val LINK_TIMEOUT_MS = 20_000L
        private const val LINK_RETRY_MS = 300L
    }
}
