package com.example.carwithin

import android.content.Context
import android.net.ConnectivityManager
import android.net.wifi.WifiManager
import android.os.PowerManager
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

/** RC401 joins the phone hotspot. Only use the client address explicitly supplied by the rider. */
internal object Rc401Hotspot {
    internal fun parse(value: String): Inet4Address? {
        val parts = value.split('.')
        if (parts.size != 4 || parts.any { it.length !in 1..3 || it.any { ch -> ch !in '0'..'9' } ||
                it.toInt() > 255 || it.toInt().toString() != it }) return null
        return (InetAddress.getByAddress(ByteArray(4) { parts[it].toInt().toByte() }) as Inet4Address)
            .takeIf { it.isSiteLocalAddress }
    }

    internal fun accepts(local: Inet4Address, peer: Inet4Address, prefix: Int): Boolean {
        if (prefix !in 8..30 || !local.isSiteLocalAddress || local == peer) return false
        fun bits(ip: Inet4Address) = java.nio.ByteBuffer.wrap(ip.address).int
        val mask = -1 shl (32 - prefix)
        val host = bits(peer) and mask.inv()
        return (bits(local) and mask) == (bits(peer) and mask) && host != 0 && host != mask.inv()
    }

    fun route(context: Context, address: String): P2pController.Route? {
        val remote = parse(address) ?: return null
        return runCatching {
            val cm = context.getSystemService(ConnectivityManager::class.java)
            val active = cm.allNetworks.mapNotNull { cm.getLinkProperties(it)?.interfaceName }.toSet()
            NetworkInterface.getNetworkInterfaces().toList().filter {
                it.isUp && !it.isLoopback && it.name !in active &&
                    it.name.matches(Regex("(?:ap|swlan|softap|wlan|wifi)[0-9]+"))
            }.flatMap { nic ->
                nic.interfaceAddresses.mapNotNull { link ->
                    val local = link.address as? Inet4Address ?: return@mapNotNull null
                    if (!accepts(local, remote, link.networkPrefixLength.toInt())) return@mapNotNull null
                    P2pController.Route(null, nic.name, local, remote, null)
                }
            }.singleOrNull()
        }.getOrNull()
    }

    @Suppress("DEPRECATION")
    fun withPower(context: Context, tag: String = "CarWithin:RC401", project: () -> Unit) {
        val wake = runCatching {
            context.getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, tag).apply { acquire(2 * 3600_000L) }
        }.getOrNull()
        val wifi = runCatching {
            context.applicationContext.getSystemService(WifiManager::class.java)
                .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, tag).apply { acquire() }
        }.getOrNull()
        try {
            project()
        } finally {
            runCatching { wifi?.release() }
            runCatching { if (wake?.isHeld == true) wake.release() }
        }
    }
}
