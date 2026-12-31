package com.example.carwithin

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.Socket
import org.json.JSONObject
import kotlin.random.Random

internal val InstrumentModel.canProbe get() = supportsVehicleBle ||
    profile?.easyConn() == true && !usesEasyConnBle && supportsPeer ||
    profile?.isZeeho() == true || this == InstrumentModel.VOGE_250RR || this == InstrumentModel.TAILING

internal fun verifyInstrument(model: InstrumentModel, route: P2pController.Route, app: String, context: android.content.Context? = null) =
    runCatching {
        require(model.canProbe)
        if (model.supportsVehicleBle) {
            val counter = Random.nextInt(1, Int.MAX_VALUE)
            val packet = if (model == InstrumentModel.NINEBOT_JPEG) NinebotJpegProtocol.heartbeat(counter)
                else NinebotProtocol.heartbeat(counter)
            DatagramSocket(null).use { socket ->
                route.network()?.bindSocket(socket)
                socket.bind(InetSocketAddress(route.local(),5013))
                socket.connect(route.remote(),5013)
                socket.soTimeout = 600
                socket.send(DatagramPacket(packet,packet.size))
                val reply = DatagramPacket(ByteArray(64),64)
                socket.receive(reply)
                reply.length == (if (model == InstrumentModel.NINEBOT_SEVEN) 24 else 20) &&
                    NinebotProtocol.heartbeatReply(reply.data.copyOf(reply.length)) == counter
            }
        } else {
            val profile = requireNotNull(model.profile)
            val service = if (profile.discoversEasyConn() && context != null) EasyConnDiscovery.find(context, route) else null
            fun probe(port: Int, packageName: String) = Socket().use { socket ->
                val hello = JSONObject().put("phoneType",if (profile.zontes150D()) "iOS" else "Android")
                    .put("packageName",packageName)
                route.network()?.bindSocket(socket)
                socket.bind(InetSocketAddress(route.local(),0))
                socket.connect(InetSocketAddress(route.remote(),port),700)
                socket.soTimeout = 700
                socket.getOutputStream().write(TailingProtocol.message(0x70000010,hello.toString()))
                val reply = TailingProtocol.read(socket.getInputStream(),true)
                reply.command() == 0x70000011 && reply.payload().size <= 1024 &&
                    JSONObject(String(reply.payload(),Charsets.UTF_8)).opt("status") == true
            }
            (service != null && runCatching { probe(service.port, service.packageName) }.getOrDefault(false)) ||
                probe(10930, profile.pxcPackage(app))
        }
    }.getOrDefault(false)

internal fun cachedInstrumentSize(encoded: String?): Pair<Int,Int>? {
    val parts = encoded?.split('x') ?: return null
    if (parts.size != 2) return null
    val w = parts.first().toIntOrNull() ?: return null
    val h = parts.last().toIntOrNull() ?: return null
    return (w to h).takeIf { w in 128..2560 && h in 128..2560 && w%2 == 0 && h%2 == 0 && w*h <= 2560*1440 }
}
