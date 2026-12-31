// SPDX-License-Identifier: AGPL-3.0-only
package com.example.carwithin

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import java.net.NetworkInterface
import android.net.wifi.WifiManager
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.Inet4Address
import java.net.InetAddress
import java.util.Collections
import java.util.UUID

/**
 * Erya (领骑摩托 / 亿连) BLE provisioning for 天鹰 TA150: connects to the instrument's
 * `0000aaa0` BLE service (advertised as BXEY_xxx), reads MAC/active key (aaa5), asks the
 * instrument which Wi-Fi mode it expects (aaa4), brings up a phone hotspot (LocalOnlyHotspot
 * or Wi-Fi Direct group owner), hands SSID/password over BLE (aaa2/aaa3/aaa4) and finally
 * reads the instrument IP from aaa1 so the Erya H.264 link can connect to it.
 */
@SuppressLint("MissingPermission")
internal class TianYin150BleLink(
    private val context: Context,
    private val device: Device,
    private val onStatus: (String, Boolean) -> Unit,
    private val onLog: (String) -> Unit,
    private val onRoute: (P2pController.Route) -> Unit,
    private val onFailed: (String) -> Unit,
    private val onDeviceResolved: (Device) -> Unit = {},
) {
    data class Device(val address: String, val name: String)
    data class ScanState(val devices: List<Device> = emptyList(), val status: String = "", val scanning: Boolean = false)

    class Scanner(private val context: Context) {
        private val main = Handler(Looper.getMainLooper())
        private val mutableState = MutableStateFlow(ScanState())
        val state = mutableState.asStateFlow()
        private var scanner: BluetoothLeScanner? = null
        private var callback: ScanCallback? = null
        private var showAll = false
        private val timeout = Runnable { stop() }

        fun start(includeAllNamed: Boolean = false) {
            stop()
            showAll = includeAllNamed
            mutableState.value = ScanState()
            if (!hasPermissions(context, scan = true)) {
                stop("请允许蓝牙与附近设备权限")
                return
            }
            try {
                val bleScanner = adapter(context)?.bluetoothLeScanner
                if (bleScanner == null) {
                    stop("请开启蓝牙后重新扫描仪表")
                    return
                }
                val candidate = object : ScanCallback() {
                    override fun onScanResult(callbackType: Int, result: ScanResult) {
                        val bleDevice = result.device ?: return
                        val name = (result.scanRecord?.deviceName ?: runCatching { bleDevice.name }.getOrNull()).orEmpty().trim()
                        val hasEryaService = result.scanRecord?.serviceUuids?.contains(ParcelUuid(SERVICE_UUID)) == true
                        val matchesName = TianYin150BleProtocol.matchesDeviceName(name)
                        if (!hasEryaService && !matchesName && !(showAll && name.isNotEmpty())) return
                        val found = Device(bleDevice.address, name.ifEmpty { "仪表 (${bleDevice.address.takeLast(5)})" })
                        main.post {
                            if (callback !== this) return@post
                            val current = mutableState.value
                            if (current.devices.none { it.address == found.address }) {
                                mutableState.value = current.copy(devices = current.devices + found)
                            }
                        }
                    }

                    override fun onScanFailed(errorCode: Int) {
                        main.post { if (callback === this) stop("仪表蓝牙扫描失败（$errorCode）") }
                    }
                }
                scanner = bleScanner
                callback = candidate
                mutableState.value = ScanState(status = "正在扫描仪表蓝牙…", scanning = true)
                bleScanner.startScan(
                    null,
                    ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(),
                    candidate,
                )
                main.postDelayed(timeout, 15_000)
            } catch (_: SecurityException) {
                stop("请允许蓝牙扫描权限")
            } catch (_: IllegalStateException) {
                stop("请开启蓝牙后重新扫描仪表")
            }
        }

        fun stop(status: String? = null) {
            main.removeCallbacks(timeout)
            callback?.let { cb -> runCatching { scanner?.stopScan(cb) } }
            callback = null
            scanner = null
            val current = mutableState.value
            if (status != null || current.scanning) {
                mutableState.value = current.copy(
                    scanning = false,
                    status = status ?: if (current.devices.isEmpty())
                        "未找到仪表蓝牙，请打开仪表蓝牙并进入手机互联页面后重试"
                    else "点击下方仪表蓝牙开始配网",
                )
            }
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val chars = HashMap<UUID, BluetoothGattCharacteristic>()
    private var gatt: BluetoothGatt? = null
    private var closed = false
    private var connected = false
    private var connectAttempt = 0
    private var routeDelivered = false
    private var discovered = false
    private var readCallback: ((String?) -> Unit)? = null
    private var writeCallback: ((Boolean) -> Unit)? = null
    private var macRetries = 0
    private var modeRetries = 0
    private var ipRetries = 0
    private var routeRetries = 0
    private var p2pMode = false
    private var p2pWantedSsid = ""
    private var p2pCreated = false
    private var p2pCreateAttempts = 0
    private var p2pGroupChecked = false
    private var p2pDefaultBand = false
    private var p2pPollRetries = 0
    private var p2pInterface: String? = null
    private var p2pLocalIp: Inet4Address? = null
    private var p2pManager: WifiP2pManager? = null
    private var p2pChannel: WifiP2pManager.Channel? = null
    private var hotspotReservation: WifiManager.LocalOnlyHotspotReservation? = null

    private var targetAddress = device.address
    private var scanBeforeConnect = false
    private var connectScanner: BluetoothLeScanner? = null
    private var connectScanCallback: ScanCallback? = null
    private val connectScanTimeout = Runnable {
        if (closed || routeDelivered) return@Runnable
        stopConnectScan()
        retryConnect("未扫描到仪表蓝牙")
    }
    private val connectTimeout = Runnable {
        fail("蓝牙配网超时，请确认仪表已打开蓝牙并停留在手机互联页面后重试")
    }
    private val connectWatchdog = Runnable { retryConnect("连接超时") }
    private val mtuFallback = Runnable { discoverServicesOnce() }
    private val discoverTimeout = Runnable {
        if (closed || routeDelivered || chars.isNotEmpty()) return@Runnable
        retryConnect("发现仪表蓝牙服务超时")
    }
    private val readTimeout = Runnable {
        val pending = readCallback ?: return@Runnable
        readCallback = null
        pending(null)
    }
    private val writeTimeout = Runnable {
        val pending = writeCallback ?: return@Runnable
        writeCallback = null
        pending(false)
    }
    private val hotspotTimeout = Runnable {
        if (!closed && !routeDelivered) fail("开启手机热点超时，请关闭其他热点应用后重试")
    }
    private val p2pPollGroup: Runnable = object : Runnable {
        override fun run() {
            if (closed || routeDelivered || !p2pMode) return
            val manager = p2pManager ?: return
            val channel = p2pChannel ?: return
            manager.requestGroupInfo(channel) { group ->
                if (closed || routeDelivered || group == null || !group.isGroupOwner) return@requestGroupInfo
                val ssid = group.networkName.orEmpty()
                val pwd = group.passphrase.orEmpty()
                val iface = group.`interface`.orEmpty()
                if (ssid.isEmpty() || iface.isEmpty()) return@requestGroupInfo
                val local = findLocalIpv4(iface) ?: return@requestGroupInfo
                p2pInterface = iface
                p2pLocalIp = local
                main.removeCallbacks(p2pPollGroup)
                onLog("Erya P2P：热点就绪 ssid=$ssid iface=$iface ip=${local.hostAddress}")
                sendCredentials(ssid, pwd)
            }
            if (++p2pPollRetries < P2P_POLL_MAX) {
                main.postDelayed(this, 250)
            } else {
                onLog("Erya P2P：Wi-Fi Direct 热点未就绪，改用手机热点")
                stopP2pGroup()
                startHotspotMode()
            }
        }
    }

    fun start() {
        main.post {
            if (closed) return@post
            if (!hasPermissions(context, scan = false)) {
                fail("请先授予蓝牙及附近 Wi-Fi 设备权限")
                return@post
            }
            val bluetooth = adapter(context)
            if (bluetooth?.isEnabled != true) {
                fail("请开启蓝牙后重试")
                return@post
            }
            onStatus("正在连接仪表蓝牙 ${device.name}…", true)
            onLog("Erya BLE：开始连接 ${device.name} ($targetAddress)")
            main.postDelayed(connectTimeout, CONNECT_TIMEOUT_MS)
            connectAttempt = 0
            val closedAt = lastClosedAt.remove(targetAddress)
            scanBeforeConnect = closedAt != null
            val elapsed = SystemClock.elapsedRealtime() - (closedAt ?: 0L)
            val grace = (RECONNECT_GRACE_MS - elapsed).coerceAtLeast(0L)
            if (grace > 0L) main.postDelayed({ beginConnect() }, grace) else beginConnect()
        }
    }

    private fun beginConnect() {
        if (closed || routeDelivered) return
        val bluetooth = adapter(context)
        if (bluetooth?.isEnabled != true) {
            fail("请开启蓝牙后重试")
            return
        }
        if (connectAttempt > 0) onLog("Erya BLE：重新发起蓝牙连接（第 ${connectAttempt + 1} 次）")
        releaseGatt()
        // 首次连接直接连缓存的仪表地址（刚扫描选中，省去扫描等待）；断开后的重连/重试先短扫描一次
        // 让系统刷新广播与缓存，扫到仪表后立即连接，避免断开后直连失败（status 133 或卡在连接中）。
        if ((scanBeforeConnect || connectAttempt > 0) &&
            hasPermissions(context, scan = true) && startConnectScan(bluetooth)) return
        connectGattTo(bluetooth.getRemoteDevice(targetAddress))
    }

    private fun startConnectScan(bluetooth: BluetoothAdapter): Boolean {
        val bleScanner = runCatching { bluetooth.bluetoothLeScanner }.getOrNull() ?: return false
        stopConnectScan()
        val candidate = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val found = result.device ?: return
                val name = (result.scanRecord?.deviceName ?: runCatching { found.name }.getOrNull()).orEmpty().trim()
                val addressMatch = found.address.equals(targetAddress, ignoreCase = true)
                val nameMatch = device.name.isNotEmpty() && name == device.name
                if (!addressMatch && !nameMatch) return
                main.post {
                    if (closed || routeDelivered || connectScanCallback !== this) return@post
                    stopConnectScan()
                    if (!addressMatch) {
                        onLog("Erya BLE：仪表蓝牙地址已更新 ${device.address} → ${found.address}")
                        targetAddress = found.address
                        onDeviceResolved(Device(found.address, device.name))
                    }
                    connectGattTo(found)
                }
            }

            override fun onScanFailed(errorCode: Int) {
                main.post {
                    if (closed || routeDelivered || connectScanCallback !== this) return@post
                    stopConnectScan()
                    onLog("Erya BLE：连接前扫描失败（$errorCode），直接尝试连接")
                    adapter(context)?.let { connectGattTo(it.getRemoteDevice(targetAddress)) }
                }
            }
        }
        return try {
            bleScanner.startScan(
                null,
                ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(),
                candidate,
            )
            connectScanner = bleScanner
            connectScanCallback = candidate
            onLog("Erya BLE：扫描定位仪表 ${device.name} ($targetAddress)")
            main.removeCallbacks(connectScanTimeout)
            main.postDelayed(connectScanTimeout, CONNECT_SCAN_TIMEOUT_MS)
            true
        } catch (_: SecurityException) {
            false
        } catch (_: IllegalStateException) {
            false
        }
    }

    private fun stopConnectScan() {
        main.removeCallbacks(connectScanTimeout)
        connectScanCallback?.let { cb -> runCatching { connectScanner?.stopScan(cb) } }
        connectScanCallback = null
        connectScanner = null
    }

    private fun connectGattTo(target: BluetoothDevice) {
        if (closed || routeDelivered) return
        try {
            val next = target.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
            if (next == null) {
                retryConnect("无法发起仪表蓝牙连接")
                return
            }
            gatt = next
            main.removeCallbacks(connectWatchdog)
            main.postDelayed(connectWatchdog, CONNECT_ATTEMPT_TIMEOUT_MS)
        } catch (e: RuntimeException) {
            retryConnect("仪表蓝牙连接异常：${e.message}")
        }
    }

    private fun retryConnect(reason: String) {
        if (closed || routeDelivered) return
        main.removeCallbacks(connectWatchdog)
        stopConnectScan()
        releaseGatt()
        connectAttempt++
        if (connectAttempt >= MAX_CONNECT_ATTEMPTS) {
            fail("仪表蓝牙连接失败：$reason（已尝试 $MAX_CONNECT_ATTEMPTS 次），请确认仪表已打开蓝牙并停留在手机互联页面后重试")
            return
        }
        val delay = (CONNECT_RETRY_DELAY_MS * connectAttempt).coerceAtMost(MAX_CONNECT_RETRY_DELAY_MS)
        onLog("Erya BLE：$reason，${delay}ms 后重试（第 ${connectAttempt + 1} 次）")
        onStatus("正在连接仪表蓝牙 ${device.name}（重试 ${connectAttempt + 1}/$MAX_CONNECT_ATTEMPTS）…", true)
        main.postDelayed({ beginConnect() }, delay)
    }

    private fun releaseGatt() {
        val active = gatt ?: return
        gatt = null
        connected = false
        discovered = false
        chars.clear()
        main.removeCallbacks(connectWatchdog)
        main.removeCallbacks(mtuFallback)
        main.removeCallbacks(discoverTimeout)
        runCatching { active.disconnect() }
        runCatching { active.close() }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) = onMain(g) {
            if (status != BluetoothGatt.GATT_SUCCESS || newState == BluetoothProfile.STATE_DISCONNECTED) {
                if (!routeDelivered) {
                    if (!connected) {
                        retryConnect("蓝牙连接失败（status=$status）")
                    } else {
                        fail("仪表蓝牙已断开（status=$status）")
                    }
                } else {
                    onLog("Erya BLE：蓝牙通道已断开（status=$status），保持当前 Wi-Fi 投屏")
                    releaseGatt()
                }
                return@onMain
            }
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                connected = true
                connectAttempt = 0
                main.removeCallbacks(connectWatchdog)
                onStatus("蓝牙已连接，正在发现服务…", true)
                onLog("Erya BLE：已连接，请求 MTU 512")
                val requested = runCatching { g.requestMtu(512) }.getOrDefault(false)
                if (!requested) onLog("Erya BLE：MTU 请求未受理，直接发现服务")
                // 重连时部分机型 requestMtu 返回 true 却不再回调 onMtuChanged；
                // 无论是否受理都兜底发现服务，避免一直停在“正在发现服务”。
                main.removeCallbacks(mtuFallback)
                main.postDelayed(mtuFallback, if (requested) MTU_FALLBACK_MS else 300L)
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) = onMain(g) {
            onLog("Erya BLE：MTU=$mtu")
            discoverServicesOnce()
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) = onMain(g) {
            main.removeCallbacks(discoverTimeout)
            if (status != BluetoothGatt.GATT_SUCCESS) {
                retryConnect("发现仪表蓝牙服务失败（$status）")
                return@onMain
            }
            setupCharacteristics(g)
        }

        override fun onCharacteristicRead(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
            status: Int,
        ) = onMain(g) {
            handleRead(characteristic.uuid, if (status == BluetoothGatt.GATT_SUCCESS) value else null)
        }

        @Deprecated("Deprecated in Java")
        override fun onCharacteristicRead(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int,
        ) = onMain(g) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                handleRead(
                    characteristic.uuid,
                    if (status == BluetoothGatt.GATT_SUCCESS) characteristic.value else null,
                )
            }
        }

        override fun onCharacteristicWrite(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int,
        ) = onMain(g) {
            handleWrite(characteristic.uuid, status == BluetoothGatt.GATT_SUCCESS)
        }
    }

    private fun discoverServicesOnce() {
        if (closed || discovered) return
        val g = gatt ?: return
        discovered = true
        main.removeCallbacks(mtuFallback)
        val started = try {
            g.discoverServices()
        } catch (_: SecurityException) {
            fail("仪表蓝牙权限已撤销")
            return
        }
        if (!started) {
            retryConnect("无法发现仪表蓝牙服务")
            return
        }
        main.removeCallbacks(discoverTimeout)
        main.postDelayed(discoverTimeout, DISCOVER_TIMEOUT_MS)
    }

    private fun setupCharacteristics(g: BluetoothGatt) {
        val service = g.getService(SERVICE_UUID)
        if (service == null) {
            fail("未找到仪表蓝牙服务 (0000aaa0)")
            return
        }
        chars.clear()
        for (uuid in ALL_UUIDS) {
            val ch = service.getCharacteristic(uuid) ?: continue
            chars[uuid] = ch
        }
        if (chars[MAC_UUID] == null || chars[IP_UUID] == null || chars[OK_UUID] == null) {
            fail("仪表缺少配网特征值 (aaa1/aaa4/aaa5)")
            return
        }
        onLog("Erya BLE：已发现服务 aaa0，特征 ${chars.keys.joinToString { it.toString().takeLast(12).take(4) }}")
        beginReadMac()
    }

    private fun beginReadMac() {
        if (closed) return
        onStatus("正在读取仪表蓝牙密钥…", true)
        readChar(MAC_UUID) { value ->
            val parsed = TianYin150BleProtocol.parseMacAndKey(value)
            if (parsed == null) {
                if (++macRetries < MAC_MAX_RETRIES) {
                    main.postDelayed({ beginReadMac() }, 700)
                } else {
                    fail("未读取到仪表蓝牙 MAC/密钥 (aaa5)")
                }
                return@readChar
            }
            val (mac, key) = parsed
            onLog("Erya BLE：仪表 MAC=$mac" + if (key.isNotEmpty()) " key=${key.take(6)}…" else "")
            writeChar(MAC_UUID, byteArrayOf(0x00)) { ok ->
                if (!ok) {
                    fail("无法写入仪表蓝牙特征 (aaa5)")
                    return@writeChar
                }
                main.postDelayed({ beginReadMode() }, 150)
            }
        }
    }

    private fun beginReadMode() {
        if (closed) return
        readChar(OK_UUID) { value ->
            val mode = TianYin150BleProtocol.parseMode(value)
            if (mode != null) onLog("Erya BLE：仪表返回连接方式 $mode")
            when (mode) {
                "-3" -> {
                    fail("仪表要求纯蓝牙模式（-3），无法开启 H.264 投屏")
                    return@readChar
                }
                "-4" -> {
                    ensureWifiEnabled { startP2pMode() }
                    return@readChar
                }
                "-1" -> {
                    ensureWifiEnabled { startHotspotMode() }
                    return@readChar
                }
                else -> {
                    if (++modeRetries < MODE_MAX_RETRIES) {
                        main.postDelayed({ beginReadMode() }, 350)
                    } else {
                        onLog("Erya BLE：未识别连接方式，改用手机热点配网")
                        ensureWifiEnabled { startHotspotMode() }
                    }
                }
            }
        }
    }

    /** LocalOnlyHotspot requires Wi-Fi enabled (and returns incompatible mode while off). */
    private fun ensureWifiEnabled(next: () -> Unit) {
        if (closed) return
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        if (wifi == null) {
            fail("无法读取手机 Wi-Fi 状态，请先打开 Wi-Fi 后重试")
            return
        }
        if (wifi.isWifiEnabled) {
            next()
            return
        }
        onLog("Erya BLE：检测到手机 Wi-Fi 未开启，尝试打开 Wi-Fi…")
        @Suppress("DEPRECATION")
        val accepted = runCatching { wifi.setWifiEnabled(true) }.getOrDefault(false)
        if (!accepted) onLog("Erya BLE：系统限制应用直接打开 Wi-Fi，请从控制中心或设置开启 Wi-Fi")
        waitForWifi(wifi, SystemClock.elapsedRealtime() + WIFI_WAIT_MS, next)
    }

    private fun waitForWifi(wifi: WifiManager, deadline: Long, next: () -> Unit) {
        if (closed) return
        if (wifi.isWifiEnabled) {
            onLog("Erya BLE：Wi-Fi 已开启")
            next()
            return
        }
        if (SystemClock.elapsedRealtime() >= deadline) {
            fail("手机 Wi-Fi 未开启，请先打开 Wi-Fi（无需连接网络，也不要开启个人热点）后重试")
            return
        }
        main.postDelayed({ waitForWifi(wifi, deadline, next) }, 250)
    }

    private fun startHotspotMode() {
        if (closed) return
        p2pMode = false
        onStatus("正在开启手机热点…", true)
        onLog("Erya BLE：以手机热点模式配网")
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        if (wifi == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            fail("此设备不支持手机热点配网")
            return
        }
        main.postDelayed(hotspotTimeout, 15_000)
        val callback = object : WifiManager.LocalOnlyHotspotCallback() {
            override fun onStarted(reservation: WifiManager.LocalOnlyHotspotReservation) {
                if (closed) {
                    runCatching { reservation.close() }
                    return
                }
                main.removeCallbacks(hotspotTimeout)
                hotspotReservation = reservation
                val (ssid, psk) = hotspotCredentials(reservation)
                if (ssid.isNullOrEmpty()) {
                    fail("无法读取手机热点名称")
                    return
                }
                onLog("Erya BLE：手机热点已开启 ssid=$ssid psk=${if (psk.isNullOrEmpty()) "(无)" else "***"}")
                sendCredentials(ssid, psk.orEmpty())
            }

            override fun onFailed(reason: Int) {
                main.removeCallbacks(hotspotTimeout)
                if (closed) return
                val detail = when (reason) {
                    WifiManager.LocalOnlyHotspotCallback.ERROR_NO_CHANNEL ->
                        "没有可用信道，请关闭系统个人热点或其他热点应用"
                    WifiManager.LocalOnlyHotspotCallback.ERROR_INCOMPATIBLE_MODE ->
                        "当前 Wi-Fi 模式不兼容，请保持本应用在前台，并关闭系统个人热点或已有 Wi-Fi Direct 连接"
                    4 -> "共享接口不可用，请关闭 USB 网络共享后重试"
                    else -> "系统热点服务异常"
                }
                fail("开启手机热点失败（$reason：$detail）")
            }

            override fun onStopped() {
                if (!closed && !routeDelivered) fail("手机热点已关闭")
            }
        }
        try {
            wifi.startLocalOnlyHotspot(callback, Handler(Looper.getMainLooper()))
        } catch (e: Exception) {
            main.removeCallbacks(hotspotTimeout)
            fail("无法开启手机热点：${e.message}")
        }
    }

    private fun hotspotCredentials(reservation: WifiManager.LocalOnlyHotspotReservation): Pair<String?, String?> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val config = reservation.softApConfiguration
            config?.ssid to config?.passphrase
        } else {
            @Suppress("DEPRECATION")
            val config = reservation.wifiConfiguration
            config?.SSID?.trim('"') to config?.preSharedKey
        }
    }

    private fun startP2pMode() {
        if (closed) return
        p2pMode = true
        p2pGroupChecked = false
        p2pDefaultBand = false
        p2pCreateAttempts = 0
        onStatus("正在创建 Wi-Fi Direct 热点…", true)
        onLog("Erya BLE：仪表要求 Wi-Fi Direct 5G 模式（-4）")
        val manager = context.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
        if (manager == null) {
            onLog("Erya P2P：不支持 Wi-Fi Direct，改用手机热点")
            startHotspotMode()
            return
        }
        p2pManager = manager
        val channel = manager.initialize(context, Looper.getMainLooper()) {
            if (!closed) {
                onLog("Erya P2P：系统通道已关闭，改用手机热点")
                startHotspotMode()
            }
        }
        if (channel == null) {
            onLog("Erya P2P：无法初始化通道，改用手机热点")
            startHotspotMode()
            return
        }
        p2pChannel = channel
        createP2pGroup()
    }

    private fun createP2pGroup() {
        if (closed) return
        val manager = p2pManager ?: return
        val channel = p2pChannel ?: return
        val ssid = p2pWantedSsid.ifEmpty { "DIRECT-EY-${TianYin150BleProtocol.randomDigits(4)}" }
        p2pWantedSsid = ssid
        val pwd = "12345678"
        if (!p2pGroupChecked) {
            p2pGroupChecked = true
            var proceeded = false
            fun proceed() {
                if (proceeded || closed) return
                proceeded = true
                createP2pGroupInternal(manager, channel, ssid, pwd)
            }
            val fallback = Runnable { proceed() }
            main.postDelayed(fallback, 600)
            try {
                manager.requestGroupInfo(channel) { group ->
                    main.post {
                        if (closed) return@post
                        main.removeCallbacks(fallback)
                        if (proceeded) return@post
                        val name = group?.networkName.orEmpty()
                        if (group != null && group.isGroupOwner &&
                            (name == ssid || name.startsWith("DIRECT-EY-"))) {
                            onLog("Erya P2P：清理残留组主 $name")
                            manager.removeGroup(channel, object : WifiP2pManager.ActionListener {
                                override fun onSuccess() = proceed()
                                override fun onFailure(reason: Int) {
                                    onLog("Erya P2P：清理残留组主失败（$reason）")
                                    proceed()
                                }
                            })
                        } else {
                            if (group != null) onLog("Erya P2P：检测到已有 Wi-Fi Direct 组 ${name.ifEmpty { "(未知)" }}")
                            proceed()
                        }
                    }
                }
            } catch (_: RuntimeException) {
                main.removeCallbacks(fallback)
                proceed()
            }
            return
        }
        createP2pGroupInternal(manager, channel, ssid, pwd)
    }

    private fun createP2pGroupInternal(
        manager: WifiP2pManager,
        channel: WifiP2pManager.Channel,
        ssid: String,
        pwd: String,
    ) {
        if (closed) return
        val listener = object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                if (closed) return
                p2pCreated = true
                p2pPollRetries = 0
                onLog("Erya P2P：组主创建请求成功，等待接口就绪")
                main.postDelayed(p2pPollGroup, 200)
            }

            override fun onFailure(reason: Int) {
                if (closed) return
                val busy = reason == WifiP2pManager.BUSY
                val maxAttempts = if (busy) 3 else 1
                if (reason != WifiP2pManager.P2P_UNSUPPORTED && p2pCreateAttempts < maxAttempts) {
                    p2pCreateAttempts++
                    main.postDelayed({ createP2pGroupInternal(manager, channel, ssid, pwd) }, if (busy) 600 else 150)
                    return
                }
                if (!p2pDefaultBand && reason != WifiP2pManager.P2P_UNSUPPORTED) {
                    p2pDefaultBand = true
                    p2pCreateAttempts = 0
                    onLog("Erya P2P：5GHz 组主创建失败（$reason），回退默认频段")
                    createP2pGroupInternal(manager, channel, ssid, pwd)
                    return
                }
                onLog("Erya P2P：创建 Wi-Fi Direct 热点失败（$reason），改用手机热点")
                stopP2pGroup()
                main.postDelayed({ if (!closed) startHotspotMode() }, 300)
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !p2pDefaultBand) {
            val config = runCatching {
                WifiP2pConfig.Builder()
                    .setNetworkName(ssid)
                    .setPassphrase(pwd)
                    .setGroupOperatingBand(WifiP2pConfig.GROUP_OWNER_BAND_5GHZ)
                    .build()
            }.getOrNull()
            if (config != null) {
                onLog("Erya P2P：创建 5GHz 组主 $ssid")
                manager.createGroup(channel, config, listener)
                return
            }
        }
        onLog("Erya P2P：创建默认频段组主 $ssid")
        manager.createGroup(channel, listener)
    }

    private fun sendCredentials(ssid: String, psk: String) {
        if (closed || routeDelivered) return
        onStatus("已建热点，正在通知仪表连接…", true)
        writeChar(SSID_UUID, ssid.toByteArray(Charsets.UTF_8)) { ok1 ->
            if (!ok1) {
                fail("无法下发热点名称 (aaa2)")
                return@writeChar
            }
            writeChar(PSK_UUID, psk.toByteArray(Charsets.UTF_8)) { ok2 ->
                if (!ok2) {
                    fail("无法下发热点密码 (aaa3)")
                    return@writeChar
                }
                writeChar(OK_UUID, "1".toByteArray(Charsets.UTF_8)) { ok3 ->
                    if (!ok3) {
                        fail("无法通知仪表连接热点 (aaa4)")
                        return@writeChar
                    }
                    onLog("Erya BLE：已下发热点信息 ssid=$ssid，等待仪表入网并上报 IP")
                    onStatus("等待仪表连接热点…", true)
                    pollInstrumentIp()
                }
            }
        }
    }

    private fun pollInstrumentIp() {
        if (closed || routeDelivered) return
        readChar(IP_UUID) { value ->
            if (closed || routeDelivered) return@readChar
            val ip = TianYin150BleProtocol.extractIpv4(value)
            if (ip != null) {
                onLog("Erya BLE：仪表上报 IP $ip")
                deliverRoute(ip)
            } else if (++ipRetries < IP_POLL_MAX) {
                main.postDelayed({ pollInstrumentIp() }, 500)
            } else {
                fail("仪表未上报 Wi-Fi IP (aaa1)，请确认仪表已进入手机互联页面后重试")
            }
        }
    }

    private fun deliverRoute(remoteIp: String) {
        if (closed || routeDelivered) return
        val remote = TianYin150BleProtocol.parseIpv4(remoteIp)
        if (remote == null) {
            fail("仪表返回的 IPv4 无效：$remoteIp")
            return
        }
        val route = resolveRoute(remote)
        if (route == null) {
            if (++routeRetries <= ROUTE_MAX_RETRIES) {
                main.postDelayed({ deliverRoute(remoteIp) }, 300)
            } else {
                fail("未找到与仪表 ${remote.hostAddress} 同网段的手机热点接口，请关闭个人热点后重试")
            }
            return
        }
        routeDelivered = true
        main.removeCallbacks(connectTimeout)
        onLog("Erya 链路就绪：${route.iface()} ${route.local().hostAddress} → ${route.remote().hostAddress}")
        onLog("Erya BLE：保持蓝牙连接以接收仪表状态")
        onRoute(route)
    }

    private fun resolveRoute(remote: Inet4Address): P2pController.Route? {
        val target = Target(device.name, device.address)
        val p2pIface = p2pInterface
        if (p2pIface != null) {
            val local = p2pLocalIp ?: findLocalIpv4(p2pIface)
            if (local != null) {
                // Android 16 marks P2P Group Owner interfaces as LOCAL_NETWORK where bindSocket() can fail;
                // bind the local IP and let the kernel route 192.168.49.0/24 directly.
                return P2pController.Route(target, p2pIface, local, remote, null)
            }
        }
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (cm != null) {
            @Suppress("DEPRECATION")
            for (net in cm.allNetworks) {
                val lp = cm.getLinkProperties(net) ?: continue
                val iface = lp.interfaceName ?: continue
                for (link in lp.linkAddresses) {
                    val address = link.address as? Inet4Address ?: continue
                    if (!address.isLoopbackAddress && sameSubnet(address, remote, link.prefixLength)) {
                        return P2pController.Route(target, iface, address, remote, net)
                    }
                }
            }
        }
        val interfaces = runCatching { Collections.list(NetworkInterface.getNetworkInterfaces()) }.getOrNull() ?: return null
        for (ni in interfaces) {
            if (!ni.isUp) continue
            val addresses = Collections.list(ni.inetAddresses).filterIsInstance<Inet4Address>()
            for (address in addresses) {
                if (!address.isLoopbackAddress && sameSubnet(address, remote, 24)) {
                    return P2pController.Route(target, ni.name, address, remote, null)
                }
            }
        }
        return null
    }

    private fun sameSubnet(local: Inet4Address, remote: Inet4Address, prefixLength: Int): Boolean {
        if (prefixLength !in 1..32) return false
        val a = local.address
        val b = remote.address
        if (a.size != 4 || b.size != 4) return false
        val mask = if (prefixLength == 32) -1 else (-1 shl (32 - prefixLength))
        val la = ((a[0].toInt() and 0xff) shl 24) or ((a[1].toInt() and 0xff) shl 16) or
            ((a[2].toInt() and 0xff) shl 8) or (a[3].toInt() and 0xff)
        val lb = ((b[0].toInt() and 0xff) shl 24) or ((b[1].toInt() and 0xff) shl 16) or
            ((b[2].toInt() and 0xff) shl 8) or (b[3].toInt() and 0xff)
        return (la and mask) == (lb and mask)
    }

    private fun findLocalIpv4(iface: String): Inet4Address? = runCatching {
        val ni = NetworkInterface.getByName(iface) ?: return@runCatching null
        Collections.list(ni.inetAddresses)
            .filterIsInstance<Inet4Address>()
            .firstOrNull { !it.isLoopbackAddress }
    }.getOrNull()

    private fun readChar(uuid: UUID, callback: (String?) -> Unit) {
        if (closed) return
        val g = gatt ?: return
        val ch = chars[uuid]
        if (ch == null) {
            callback(null)
            return
        }
        readCallback = callback
        val ok = try {
            @Suppress("DEPRECATION")
            g.readCharacteristic(ch)
        } catch (_: SecurityException) {
            false
        }
        if (!ok) {
            readCallback = null
            main.post { if (!closed) callback(null) }
            return
        }
        main.postDelayed(readTimeout, 5_000)
    }

    private fun writeChar(uuid: UUID, value: ByteArray, callback: (Boolean) -> Unit) {
        if (closed) return
        val g = gatt ?: return
        val ch = chars[uuid]
        if (ch == null) {
            callback(false)
            return
        }
        writeCallback = callback
        val ok = try {
            val writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                g.writeCharacteristic(ch, value, writeType) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                run {
                    ch.writeType = writeType
                    ch.value = value
                    g.writeCharacteristic(ch)
                }
            }
        } catch (_: SecurityException) {
            false
        }
        if (!ok) {
            writeCallback = null
            main.post { if (!closed) callback(false) }
            return
        }
        main.postDelayed(writeTimeout, 5_000)
    }

    private fun handleRead(uuid: UUID, value: ByteArray?) {
        val pending = readCallback ?: return
        readCallback = null
        main.removeCallbacks(readTimeout)
        pending(value?.let { TianYin150BleProtocol.decodeText(it) })
    }

    private fun handleWrite(uuid: UUID, ok: Boolean) {
        val pending = writeCallback ?: return
        writeCallback = null
        main.removeCallbacks(writeTimeout)
        pending(ok)
    }

    private fun onMain(g: BluetoothGatt, action: () -> Unit) {
        main.post {
            if (closed || g !== gatt) return@post
            try {
                action()
            } catch (_: SecurityException) {
                fail("仪表蓝牙权限已撤销")
            }
        }
    }

    private fun fail(reason: String) {
        if (closed) return
        onLog("Erya BLE 结束：$reason")
        cleanup()
        onFailed(reason)
    }

    fun close() {
        if (Looper.myLooper() == Looper.getMainLooper()) cleanup()
        else main.post(::cleanup)
    }

    private fun stopP2pGroup() {
        val manager = p2pManager
        val channel = p2pChannel
        p2pManager = null
        p2pChannel = null
        p2pCreated = false
        if (manager != null && channel != null) {
            runCatching {
                manager.requestGroupInfo(channel) { group ->
                    if (group != null && group.isGroupOwner &&
                        (p2pWantedSsid.isEmpty() || group.networkName == p2pWantedSsid)) {
                        runCatching {
                            manager.removeGroup(channel, object : WifiP2pManager.ActionListener {
                                override fun onSuccess() = Unit
                                override fun onFailure(reason: Int) = Unit
                            })
                        }
                    }
                }
            }
            main.postDelayed({ if (Build.VERSION.SDK_INT >= 27) runCatching { channel.close() } }, 2_000)
        }
    }

    private fun cleanup() {
        if (closed) return
        closed = true
        main.removeCallbacksAndMessages(null)
        connectScanCallback?.let { cb -> runCatching { connectScanner?.stopScan(cb) } }
        connectScanCallback = null
        connectScanner = null
        readCallback = null
        writeCallback = null
        chars.clear()
        val reservation = hotspotReservation
        hotspotReservation = null
        runCatching { reservation?.close() }
        stopP2pGroup()
        releaseGatt()
        connected = false
        lastClosedAt[targetAddress] = SystemClock.elapsedRealtime()
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 90_000L
        private const val CONNECT_ATTEMPT_TIMEOUT_MS = 6_000L
        private const val CONNECT_SCAN_TIMEOUT_MS = 2_500L
        private const val CONNECT_RETRY_DELAY_MS = 450L
        private const val MAX_CONNECT_RETRY_DELAY_MS = 2_000L
        private const val MAX_CONNECT_ATTEMPTS = 3
        private const val MTU_FALLBACK_MS = 800L
        private const val DISCOVER_TIMEOUT_MS = 4_000L
        // 给系统蓝牙栈留出释放旧 GATT 的时间；只在主动断开后的重连生效，首次连接不受影响。
        private const val RECONNECT_GRACE_MS = 450L
        private val lastClosedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()
        private const val WIFI_WAIT_MS = 2_500L
        private const val MAC_MAX_RETRIES = 12
        private const val MODE_MAX_RETRIES = 3
        private const val IP_POLL_MAX = 90
        private const val P2P_POLL_MAX = 30
        private const val ROUTE_MAX_RETRIES = 10

        private val SERVICE_UUID = UUID.fromString("0000aaa0-0000-1000-8000-00805f9b34fb")
        private val IP_UUID = UUID.fromString("0000aaa1-0000-1000-8000-00805f9b34fb")
        private val SSID_UUID = UUID.fromString("0000aaa2-0000-1000-8000-00805f9b34fb")
        private val PSK_UUID = UUID.fromString("0000aaa3-0000-1000-8000-00805f9b34fb")
        private val OK_UUID = UUID.fromString("0000aaa4-0000-1000-8000-00805f9b34fb")
        private val MAC_UUID = UUID.fromString("0000aaa5-0000-1000-8000-00805f9b34fb")
        private val CAR_UUID = UUID.fromString("0000aaa7-0000-1000-8000-00805f9b34fb")
        private val ALL_UUIDS = listOf(
            IP_UUID, SSID_UUID, PSK_UUID, OK_UUID, MAC_UUID,
            UUID.fromString("0000aaa6-0000-1000-8000-00805f9b34fb"),
            CAR_UUID,
            UUID.fromString("0000aaa8-0000-1000-8000-00805f9b34fb"),
            UUID.fromString("0000aaa9-0000-1000-8000-00805f9b34fb"),
            UUID.fromString("0000aaaa-0000-1000-8000-00805f9b34fb"),
        )

        fun permissions(scan: Boolean): Array<String> = when {
            Build.VERSION.SDK_INT >= 33 -> if (scan) {
                arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.NEARBY_WIFI_DEVICES)
            } else {
                arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.NEARBY_WIFI_DEVICES)
            }
            Build.VERSION.SDK_INT >= 31 -> if (scan) {
                arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.ACCESS_FINE_LOCATION)
            } else {
                arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.ACCESS_FINE_LOCATION)
            }
            else -> arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

        fun hasPermissions(context: Context, scan: Boolean): Boolean =
            permissions(scan).all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

        private fun adapter(context: Context): BluetoothAdapter? =
            context.getSystemService(BluetoothManager::class.java)?.adapter
    }
}

/** Pure parsing helpers shared by the BLE provisioning flow and unit tests. */
internal object TianYin150BleProtocol {
    private val IPV4 = Regex("(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})")

    fun decodeText(bytes: ByteArray): String = cleanText(String(bytes, Charsets.ISO_8859_1))

    fun cleanText(value: String?): String =
        value.orEmpty().trimEnd { it == '\u0000' || it <= ' ' || it == '\u00ff' }.trim()

    fun matchesDeviceName(name: String): Boolean {
        val upper = name.trim().uppercase()
        return upper.startsWith("BXEY") || upper.startsWith("EY") || upper.startsWith("ITE") ||
            upper.startsWith("KTEY") || upper.startsWith("QJMT") || upper.startsWith("DTY")
    }

    /** aaa4: instrument expected link mode, "-1" phone hotspot, "-4" Wi-Fi Direct 5G, "-3" BLE only. */
    fun parseMode(value: String?): String? {
        val text = cleanText(value)
        if (text.isEmpty()) return null
        return Regex("-[0-9]{1,2}").find(text)?.value
    }

    /** aaa5: "MAC&activeKey", e.g. "B82D28C32AC1&446d82e07". */
    fun parseMacAndKey(value: String?): Pair<String, String>? {
        val text = cleanText(value)
        if (text.isEmpty()) return null
        val sep = text.indexOf('&')
        val macPart = (if (sep >= 0) text.substring(0, sep) else text).take(12)
        if (!macPart.matches(Regex("[0-9A-Fa-f]{12}"))) return null
        val keyPart = if (sep >= 0) text.substring(sep + 1).take(32) else ""
        return macPart.uppercase() to keyPart
    }

    /** aaa1: instrument IPv4, possibly padded with NULs or duplicated in a ring buffer. */
    fun extractIpv4(value: String?): String? {
        val text = cleanText(value)
        if (text.isEmpty()) return null
        for (match in IPV4.findAll(text)) {
            val octets = (1..4).map { match.groupValues[it].toIntOrNull() ?: -1 }
            if (octets.any { it !in 0..255 }) continue
            val ip = octets.joinToString(".")
            if (ip == "0.0.0.0" || ip == "255.255.255.255") continue
            return ip
        }
        return null
    }

    fun parseIpv4(ip: String): Inet4Address? {
        val parts = ip.trim().split('.')
        if (parts.size != 4) return null
        val bytes = ByteArray(4)
        for (i in 0 until 4) {
            val value = parts[i].toIntOrNull() ?: return null
            if (value !in 0..255) return null
            bytes[i] = value.toByte()
        }
        return runCatching { InetAddress.getByAddress(bytes) as? Inet4Address }.getOrNull()
    }

    fun randomDigits(count: Int): String = buildString(count) { repeat(count) { append((0..9).random()) } }
}
