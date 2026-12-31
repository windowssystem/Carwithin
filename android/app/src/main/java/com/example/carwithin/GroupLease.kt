package com.example.carwithin

/** Never disclose or release a group merely because the phone happens to be its owner. */
internal class GroupLease {
    private var created = false
    private var name: String? = null
    private var secret: String? = null
    private var iface: String? = null

    fun created(ssid: String? = null, password: String? = null) {
        created = true
        name = ssid
        secret = password
    }

    fun confirm(ssid: String, password: String, device: String): Boolean {
        if (!created || ssid.isBlank() || password.isBlank() || device.isBlank()) return false
        if (name != null && (name != ssid || secret != password)) return false
        if (iface != null && iface != device) return false
        name = ssid
        secret = password
        iface = device
        return true
    }

    fun confirmed(ssid: String, password: String, device: String) =
        iface != null && owns(ssid, password, device)

    fun owns(ssid: String?, password: String?, device: String?) =
        created && name != null && name == ssid && secret == password && (iface == null || iface == device)
}

/** Main thread only. Never persist credentials or infer ownership from a name prefix. */
internal class FailedGroupCleanup {
    private var last: Pair<String, GroupLease>? = null

    fun remember(address: String, lease: GroupLease) { last = address to lease }

    fun clear(lease: GroupLease) {
        if (last?.second === lease) last = null
    }

    fun claim(address: String, ssid: String, password: String, iface: String): Boolean {
        val (previous, lease) = last ?: return false
        if (address.isBlank() || previous != address || !lease.confirmed(ssid, password, iface)) return false
        last = null
        return true
    }
}
