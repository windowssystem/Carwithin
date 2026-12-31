package com.example.carwithin

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** 800NK Standard and 175V. Discovery may supply the port and package, never a new destination. */
internal object EasyConnDiscovery {
    data class Endpoint(val port: Int, val packageName: String)
    private const val TYPE = "_EasyConn._tcp."
    private val packagePattern = Regex("[A-Za-z][A-Za-z0-9_]*(?:[.][A-Za-z][A-Za-z0-9_]*)+")

    fun validated(expected: InetAddress, host: InetAddress?, port: Int, name: String?): Endpoint? {
        if (host != expected || host.isLoopbackAddress || port !in 1..65535) return null
        if (name == null || name.length > 255 || !packagePattern.matches(name)) return null
        return Endpoint(port, name)
    }

    // Called on the transport or probe worker. Older devices may have no working NSD on P2P.
    @JvmStatic
    @Suppress("DEPRECATION")
    fun find(context: Context, route: P2pController.Route): Endpoint? {
        val manager = context.getSystemService(NsdManager::class.java) ?: return null
        val result = AtomicReference<Endpoint?>()
        val done = CountDownLatch(1)
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) = Unit
            override fun onDiscoveryStopped(type: String) = done.countDown()
            override fun onStartDiscoveryFailed(type: String, error: Int) = done.countDown()
            override fun onStopDiscoveryFailed(type: String, error: Int) = Unit
            override fun onServiceLost(info: NsdServiceInfo) = Unit
            override fun onServiceFound(info: NsdServiceInfo) {
                if (done.count == 0L) return
                val resolver = object : NsdManager.ResolveListener {
                    override fun onResolveFailed(info: NsdServiceInfo, error: Int) = Unit
                    override fun onServiceResolved(service: NsdServiceInfo) {
                        if (done.count == 0L) return
                        val host = if (Build.VERSION.SDK_INT >= 34)
                            service.hostAddresses.firstOrNull { it == route.remote() } else service.host
                        val name = service.attributes["packagename"]?.toString(Charsets.UTF_8)
                        val endpoint = validated(route.remote(), host, service.port, name) ?: return
                        if (result.compareAndSet(null, endpoint)) done.countDown()
                    }
                }
                runCatching { manager.resolveService(info, resolver) }
            }
        }
        try {
            val network = route.network()
            if (Build.VERSION.SDK_INT >= 33 && network != null)
                manager.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, network, context.mainExecutor, listener)
            else manager.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
            done.await(1500, TimeUnit.MILLISECONDS)
        } catch (_: RuntimeException) {
            return null
        } finally {
            done.countDown()
            runCatching { manager.stopServiceDiscovery(listener) }
        }
        return result.get()
    }
}
