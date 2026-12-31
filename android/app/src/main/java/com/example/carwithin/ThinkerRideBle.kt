// SPDX-License-Identifier: AGPL-3.0-only
// Ported from the iOS implementation adapted from MOTO-HUB ThinkerRideBleLink.kt (16b14b8).
// Copyright (C) 2026 Vincenzo Buonomano and the MOTO-HUB contributors.
package com.example.carwithin

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.function.Consumer

@SuppressLint("MissingPermission")
internal class ThinkerRideBle(
    private val context: Context,
    private val address: String,
    private val byteCat: Boolean,
    private val kove24: Boolean = false,
) {
    data class Device(val address: String, val name: String)
    data class ScanState(val devices: List<Device> = emptyList(), val status: String = "", val scanning: Boolean = false)

    class Scanner(private val context: Context) {
        private val main = Handler(Looper.getMainLooper())
        private val mutableState = MutableStateFlow(ScanState())
        val state = mutableState.asStateFlow()
        private var scanner: BluetoothLeScanner? = null
        private var callback: ScanCallback? = null
        private val timeout = Runnable { stop() }

        fun clear() {
            stop()
            mutableState.value = ScanState()
        }

        fun start(kove24: Boolean = false) {
            stop()
            mutableState.value = ScanState()
            if (!hasPermissions(context, scan = true)) {
                stop("请允许仪表蓝牙扫描权限")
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
                        main.post {
                            if (callback !== this) return@post
                            val device = result.device
                            val name = result.scanRecord?.deviceName ?: runCatching { device.name }.getOrNull()
                            val found = Device(device.address, name ?: "ThinkerRide")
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
                    ThinkerRideProtocol.services(kove24).map { ScanFilter.Builder().setServiceUuid(ParcelUuid(it)).build() },
                    ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), candidate,
                )
                main.postDelayed(timeout, 15_000)
            } catch (_: SecurityException) {
                stop("请允许仪表蓝牙扫描权限")
            } catch (_: IllegalStateException) {
                stop("请开启蓝牙后重新扫描仪表")
            }
        }

        fun stop(status: String? = null) {
            main.removeCallbacks(timeout)
            callback?.let { callback -> runCatching { scanner?.stopScan(callback) } }
            callback = null
            scanner = null
            val current = mutableState.value
            if (status != null || current.scanning) {
                mutableState.value = current.copy(scanning = false, status = status ?: if (current.devices.isEmpty())
                    "未找到仪表蓝牙，请打开仪表互联页面后重试" else "请选择自己的仪表蓝牙")
            }
        }
    }

    private data class Write(val bytes: ByteArray, val completed: (() -> Unit)?)

    // Serialize GATT operations, callbacks and timers on one looper.
    private val handler = Handler(Looper.getMainLooper())
    private val ended = CountDownLatch(1)
    private val pending = ArrayDeque<Write>()
    private val assembler = ThinkerRideProtocol.JsonStream()
    private val framed = ThinkerRideProtocol.ByteCat(0)
    private var link: BluetoothGatt? = null
    private var writeCharacteristic: BluetoothGattCharacteristic? = null
    private var writing: Write? = null
    private var pacing = false
    private var awaitingMtu = false
    private var maxWrite = 20
    private var confirmed = false
    private var stopping = false
    private var ready: Runnable? = null
    private var failed: Consumer<String>? = null
    private val pairingTimeout = Runnable { fail("仪表蓝牙配对未确认，请在仪表上确认并重试") }
    private val writeTimeout = Runnable { fail("仪表蓝牙写入超时") }
    private val mtuTimeout = Runnable { if (awaitingMtu) fail("仪表蓝牙 MTU 协商超时") }
    private val pumpAfterPacing = Runnable { pacing = false; pump() }
    private val heartbeat = object : Runnable {
        override fun run() {
            if (stopping || ended.count == 0L) return
            enqueue("""{"msg_id":25,"msg_type":24,"msg_source":2,"status":1}""")
            if (ended.count != 0L) handler.postDelayed(this, 5_000)
        }
    }

    fun start(ready: Runnable, failed: Consumer<String>) {
        handler.post {
            if (ended.count == 0L) return@post
            this.ready = ready
            this.failed = failed
            if (!hasPermissions(context, scan = false)) {
                fail("请允许仪表蓝牙连接权限")
                return@post
            }
            try {
                val bluetooth = adapter(context)
                if (bluetooth?.isEnabled != true) {
                    fail("请开启蓝牙后重新连接仪表")
                    return@post
                }
                link = bluetooth.getRemoteDevice(address).connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
                if (link == null) fail("仪表蓝牙连接失败")
                else handler.postDelayed(pairingTimeout, 35_000)
            } catch (_: RuntimeException) {
                fail("仪表蓝牙连接失败，请重新扫描并选择仪表")
            }
        }
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) = current(gatt) {
            if (status != BluetoothGatt.GATT_SUCCESS || newState == BluetoothProfile.STATE_DISCONNECTED) {
                fail("仪表蓝牙连接已断开（$status）")
            } else if (newState == BluetoothProfile.STATE_CONNECTED && !stopping) {
                awaitingMtu = gatt.requestMtu(185)
                if (awaitingMtu) handler.postDelayed(mtuTimeout, 8_000) else discover(gatt)
            }
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) = current(gatt) {
            if (!awaitingMtu || stopping) return@current
            awaitingMtu = false
            handler.removeCallbacks(mtuTimeout)
            if (status == BluetoothGatt.GATT_SUCCESS) maxWrite = (mtu - 3).coerceIn(20, 512)
            discover(gatt)
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) = current(gatt) {
            if (stopping) return@current
            val service = ThinkerRideProtocol.services(kove24).firstNotNullOfOrNull { id ->
                gatt.getService(id)?.takeIf { it.getCharacteristic(WRITE) != null && it.getCharacteristic(NOTIFY) != null }
            }
            if (status != BluetoothGatt.GATT_SUCCESS || service == null) {
                fail("未找到仪表投屏蓝牙服务")
                return@current
            }
            val write = service.getCharacteristic(WRITE)
            val notify = service.getCharacteristic(NOTIFY)
            val descriptor = notify?.getDescriptor(CCCD)
            if (write == null || notify == null || descriptor == null ||
                (write.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE == 0 &&
                    (!kove24 || write.properties and BluetoothGattCharacteristic.PROPERTY_WRITE == 0))) {
                fail("仪表蓝牙通道不完整")
                return@current
            }
            val value = when {
                notify.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0 -> BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                notify.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0 -> BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                else -> {
                    fail("仪表蓝牙通知不可用")
                    return@current
                }
            }
            writeCharacteristic = write
            if (!gatt.setCharacteristicNotification(notify, true) || !enableNotifications(gatt, descriptor, value)) {
                fail("无法订阅仪表蓝牙通知")
            }
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) = current(gatt) {
            if (stopping || descriptor.uuid != CCCD) return@current
            if (status != BluetoothGatt.GATT_SUCCESS) {
                fail("无法订阅仪表蓝牙通知（$status）")
                return@current
            }
            val time = localTime()
            enqueue("""{"msg_id":27,"func":"PAIR","act":"get_pairinfo"}""")
            enqueue("""{"msg_id":13}""")
            enqueue("""{"msg_id":25,"msg_type":18,"msg_source":2,"language":2}""")
            enqueue("""{"msg_id":11,"time":"$time","tag":-1}""")
            if (kove24) {
                // All three TCP listeners are ready before start(). This firmware
                // need not send a pairing result when already paired.
                enqueue("""{"msg_id":10,"item":2}""")
                heartbeat.run()
                beginMirror()
            } else handler.post(heartbeat)
        }

        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            if (characteristic.uuid == NOTIFY) received(gatt, value.copyOf())
        }

        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < 33 && characteristic.uuid == NOTIFY) {
                characteristic.value?.let { received(gatt, it.copyOf()) }
            }
        }

        override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) = current(gatt) {
            val sent = writing ?: return@current
            if (characteristic.uuid != WRITE) return@current
            handler.removeCallbacks(writeTimeout)
            writing = null
            if (status != BluetoothGatt.GATT_SUCCESS) {
                fail("仪表蓝牙写入失败（$status）")
                return@current
            }
            if (ended.count != 0L) {
                pacing = true
                handler.postDelayed(pumpAfterPacing, 150)
            }
            sent.completed?.invoke()
        }
    }

    private fun current(gatt: BluetoothGatt, action: () -> Unit) {
        handler.post {
            if (gatt !== link) return@post
            try { action() } catch (_: SecurityException) { fail("仪表蓝牙连接权限已撤销") }
        }
    }

    private fun discover(gatt: BluetoothGatt) {
        if (!gatt.discoverServices()) fail("无法发现仪表投屏蓝牙服务")
    }

    @Suppress("DEPRECATION")
    private fun enableNotifications(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, value: ByteArray): Boolean {
        if (Build.VERSION.SDK_INT >= 33) return gatt.writeDescriptor(descriptor, value) == BluetoothStatusCodes.SUCCESS
        descriptor.value = value
        return gatt.writeDescriptor(descriptor)
    }

    private fun received(gatt: BluetoothGatt, value: ByteArray) = current(gatt) {
        if (stopping || (confirmed && !kove24)) return@current
        for (message in assembler.append(value)) {
            if (kove24 && message.optInt("msg_id") == 10 && message.optInt("item") == 4) {
                enqueue("""{"msg_id":11,"time":"${localTime()}","tag":${message.optInt("tag", 0)}}""")
            }
            if (message.optString("act") != "send_pairresult") continue
            val result = (message.opt("result") as? Number)?.toInt() ?: continue
            if (kove24 && result != 1) {
                fail("仪表未同意配对，请在仪表确认后重试")
                return@current
            }
            if (!kove24 && result == 1) beginMirror()
        }
    }

    private fun localTime() = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())

    private fun beginMirror() {
        if (confirmed || ended.count == 0L) return
        confirmed = true
        handler.removeCallbacks(pairingTimeout)
        mirror(true) {
            if (!stopping) handler.postDelayed({ if (!stopping) ready?.run() }, 400)
        }
    }

    private fun mirror(active: Boolean, completed: (() -> Unit)? = null) {
        val status = if (active) 1 else 0
        enqueue("""{"msg_id":25,"msg_type":23,"msg_source":2,"status":$status}""")
        enqueue("""{"msg_id":25,"msg_type":21,"msg_source":2,"status":$status}""", completed)
    }

    private fun enqueue(json: String, completed: (() -> Unit)? = null) {
        if (ended.count == 0L) return
        val bytes = json.toByteArray(Charsets.UTF_8)
        val packets = if (byteCat) {
            if (!kove24 && maxWrite < ThinkerRideProtocol.ByteCat.FRAME_SIZE) {
                fail("仪表蓝牙写入长度不足")
                return
            }
            framed.encode(bytes).flatMap { if (it.size <= maxWrite) listOf(it) else ThinkerRideProtocol.rawChunks(it, maxWrite) }
        } else ThinkerRideProtocol.rawChunks(bytes, maxWrite)
        packets.forEachIndexed { index, packet -> pending.addLast(Write(packet, completed.takeIf { index == packets.lastIndex })) }
        pump()
    }

    @Suppress("DEPRECATION")
    private fun pump() {
        if (pacing || writing != null || pending.isEmpty()) return
        val gatt = link ?: return
        val characteristic = writeCharacteristic ?: return
        val packet = pending.removeFirst()
        val mode = if (characteristic.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0)
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE else BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        try {
            val accepted = if (Build.VERSION.SDK_INT >= 33) {
                gatt.writeCharacteristic(characteristic, packet.bytes, mode) == BluetoothStatusCodes.SUCCESS
            } else {
                characteristic.writeType = mode
                characteristic.value = packet.bytes
                gatt.writeCharacteristic(characteristic)
            }
            if (accepted) {
                writing = packet
                handler.postDelayed(writeTimeout, 3_000)
            } else fail("仪表蓝牙写入失败")
        } catch (_: SecurityException) {
            fail("仪表蓝牙连接权限已撤销")
        }
    }

    fun close() {
        handler.post {
            if (stopping || ended.count == 0L) return@post
            stopping = true
            handler.removeCallbacks(heartbeat)
            handler.removeCallbacks(pairingTimeout)
            // Finish the in-flight command's chunks before sending the stop commands.
            if (confirmed && link != null) {
                mirror(false) { handler.postDelayed(::finish, 150) }
                if (ended.count != 0L) handler.postDelayed(::finish, 2_500)
            } else finish()
        }
    }

    fun awaitClosed() {
        try { ended.await(3, TimeUnit.SECONDS) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
    }

    private fun fail(message: String) {
        val report = failed.takeUnless { stopping }
        finish()
        report?.accept(message)
    }

    private fun finish() {
        handler.removeCallbacksAndMessages(null)
        link?.let { gatt ->
            runCatching { gatt.disconnect() }
            runCatching { gatt.close() }
        }
        link = null
        ready = null
        failed = null
        pending.clear()
        writing = null
        ended.countDown()
    }

    companion object {
        private val WRITE = UUID.fromString("0000ffe1-0000-1000-8000-00805f9b34fb")
        private val NOTIFY = UUID.fromString("0000ffe2-0000-1000-8000-00805f9b34fb")
        private val CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        fun permissions(scan: Boolean): Array<String> = when {
            Build.VERSION.SDK_INT >= 31 && scan -> arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
            Build.VERSION.SDK_INT >= 31 -> arrayOf(Manifest.permission.BLUETOOTH_CONNECT)
            scan -> arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)
            else -> emptyArray()
        }

        fun hasPermissions(context: Context, scan: Boolean): Boolean =
            permissions(scan).all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

        private fun adapter(context: Context): BluetoothAdapter? = context.getSystemService(BluetoothManager::class.java)?.adapter
    }
}
