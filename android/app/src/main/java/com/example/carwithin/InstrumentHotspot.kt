package com.example.carwithin

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import java.net.Inet4Address

// WifiManager.UNKNOWN_SSID is public from API 30. Earlier Android versions return the same sentinel.
private const val UNKNOWN_NETWORK = "<unknown ssid>"

internal data class Hotspot(
    val route: P2pController.Route,
    val ssid: String?,
    val bssid: String?,
    val gateway: String,
    val validatedInternet: Boolean = false,
) {
    // Internet validation can change without a Wi-Fi handover. Never use a hidden
    // identity to acquire a route, only to monitor a previously verified Network.
    fun sameNetwork(current: Hotspot?, allowRedacted: Boolean = false): Boolean {
        if (current == null || gateway != current.gateway || route.network() != current.route.network() ||
            route.iface() != current.route.iface() || route.local() != current.route.local() ||
            route.remote() != current.route.remote()) return false
        if (ssid == current.ssid && bssid.equals(current.bssid, true)) return true
        return allowRedacted && route.network() != null && identity != null && current.identity == null &&
            (current.ssid == null || current.ssid == ssid) &&
            (current.bssid == null || current.bssid == "02:00:00:00:00:00" || current.bssid.equals(bssid, true))
    }

    val label get() = "${ssid ?: "名称不可见"} · 仪表地址 $gateway"
    // Never remember an AP by a common gateway, SSID prefix or interface alone.
    val identity get() = hotspotIdentity(ssid, bssid, gateway)
}

internal fun hotspotIdentity(ssid: String?, bssid: String?, gateway: String): String? {
    if (ssid.isNullOrBlank() || ssid == UNKNOWN_NETWORK || gateway.isBlank()) return null
    if (bssid.isNullOrBlank()) return null
    return runCatching { Target(ssid, bssid) }.getOrNull()?.let { "$ssid/${it.mac()}/$gateway" }
}

internal fun InstrumentModel.acceptsHotspot(ssid: String?, gateway: String, requested: String?): Boolean =
    supportsAp && (!usesNamedAp || matches(ssid)) && gateway.isNotBlank() &&
        (if (usesManualGateway) !requested.isNullOrBlank() && gateway == requested
         else apGateway == null || gateway == apGateway)

// A local-only instrument network need not advertise a default route.
internal fun instrumentEndpoint(
    local: Inet4Address, prefix: Int, gateway: Inet4Address?, dhcp: Inet4Address?,
    declared: String?, configured: String?,
): Inet4Address? {
    fun valid(ip: Inet4Address) = ip.isSiteLocalAddress && Rc401Hotspot.accepts(local, ip, prefix)
    // An imported profile must never silently redirect to a router or a DHCP server.
    if (declared != null) return Rc401Hotspot.parse(declared)?.takeIf(::valid)
    if (gateway != null) return gateway.takeIf(::valid)
    return configured?.let(Rc401Hotspot::parse)?.takeIf(::valid) ?: dhcp?.takeIf(::valid)
}

internal fun instrumentApEndpoint(
    model: InstrumentModel, ssid: String?, bssid: String?, local: Inet4Address, prefix: Int,
    gateway: Inet4Address?, dhcp: Inet4Address?, declared: String?, configured: String?,
): Inet4Address? {
    val endpoint = instrumentEndpoint(local, prefix, gateway, dhcp, declared, configured)
    if (endpoint != null) return endpoint
    // These SYM dashboards use 192.168.4.1. Only use the documented
    // address on a matching instrument network without a default route.
    if (!model.usesSymHotspot || gateway != null ||
        !model.matches(ssid) || hotspotIdentity(ssid, bssid, "192.168.4.1") == null) return null
    return instrumentEndpoint(local, prefix, null, null, null, "192.168.4.1")
}

private fun Int.asWifiAddress() = java.net.InetAddress.getByAddress(
    ByteArray(4) { (this ushr (8 * it)).toByte() }) as Inet4Address

// Connectivity is visible without requesting a scan. Keep station Wi-Fi separate from P2P and VPN.
@Suppress("DEPRECATION")
private fun Context.stationNetworks(): List<Triple<android.net.Network, NetworkCapabilities, android.net.LinkProperties>> {
    val cm = getSystemService(ConnectivityManager::class.java)
    return cm.allNetworks.mapNotNull { network ->
        val caps = cm.getNetworkCapabilities(network) ?: return@mapNotNull null
        if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_WIFI_P2P)) return@mapNotNull null
        val link = cm.getLinkProperties(network) ?: return@mapNotNull null
        val iface = link.interfaceName ?: return@mapNotNull null
        if (iface.contains("p2p", ignoreCase = true)) return@mapNotNull null
        Triple(network, caps, link)
    }
}

internal data class CurrentWifi(val count: Int, val name: String? = null) {
    val title get() = when {
        count > 1 -> "已连接多个 Wi-Fi"
        count == 0 -> "未检测到已连接的 Wi-Fi"
        name == null -> "Wi-Fi 已连接 · 名称不可见"
        else -> "已连接 · $name"
    }
}

private fun WifiInfo?.visibleName() = this?.ssid?.removeSurrounding("\"")
    ?.takeUnless { it == UNKNOWN_NETWORK || it.isBlank() }

@Suppress("DEPRECATION")
private fun Context.stationInfo(caps: NetworkCapabilities, local: Inet4Address): WifiInfo? {
    val info = if (Build.VERSION.SDK_INT >= 29) caps.transportInfo as? WifiInfo else null
    if (info.visibleName() != null) return info
    return runCatching { applicationContext.getSystemService(WifiManager::class.java).connectionInfo }.getOrNull()
        ?.takeIf { wifiInfo ->
            local.address.withIndex().all { (index, byte) ->
                ((wifiInfo.ipAddress ushr (index * 8)) and 255) == (byte.toInt() and 255)
            }
        }
}

internal fun Context.currentWifiSummary(): CurrentWifi {
    val networks = stationNetworks()
    val (_, caps, link) = networks.singleOrNull() ?: return CurrentWifi(networks.size)
    val local = link.linkAddresses.mapNotNull { it.address as? Inet4Address }.singleOrNull()
    return CurrentWifi(1, local?.let { stationInfo(caps, it).visibleName() })
}

@Suppress("DEPRECATION")
internal fun Context.currentHotspot(model: InstrumentModel, declared: String?, configured: String?): Hotspot? {
    if (!model.supportsAp) return null
    // A global WifiInfo cannot identify one of several simultaneous station networks.
    val (network, caps, link) = stationNetworks().singleOrNull() ?: return null
    val defaultRouter = link.routes.firstNotNullOfOrNull { if (it.isDefaultRoute) it.gateway as? Inet4Address else null }
    val ip = link.linkAddresses.singleOrNull { it.address is Inet4Address && it.address.isSiteLocalAddress } ?: return null
    val local = ip.address as Inet4Address
    val dhcp = if (Build.VERSION.SDK_INT >= 30) link.dhcpServerAddress as? Inet4Address else
        runCatching { applicationContext.getSystemService(WifiManager::class.java).dhcpInfo }.getOrNull()
            ?.takeIf { it.ipAddress.asWifiAddress() == local }?.serverAddress?.asWifiAddress()
    val visible = stationInfo(caps, local)
    val ssid = visible.visibleName()
    val bssid = visible?.bssid
    val gateway = instrumentApEndpoint(model, ssid, bssid, local, ip.prefixLength,
        defaultRouter, dhcp, declared, configured) ?: return null
    val address = gateway.hostAddress ?: return null
    val peer = if (hotspotIdentity(ssid, bssid, address) != null) Target(ssid, bssid) else null
    // ThinkerRide discovers the display via BLE. Zeeho verifies HUName against the selected SSID.
    val route = P2pController.Route(peer, link.interfaceName, local, if (model.usesThinkerRide) null else gateway, network)
    return Hotspot(route, ssid, bssid, address, caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))
}
