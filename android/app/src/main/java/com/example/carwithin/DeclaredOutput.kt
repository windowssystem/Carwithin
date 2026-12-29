package com.example.carwithin

import java.io.*
import java.net.*
import org.json.JSONObject

internal class DeclaredOutput(private val preset: VehicleProfile, private val route: P2pController.Route): Closeable {
    private val rules = requireNotNull(preset.rules)
    private val udp = rules.optBoolean("udpControl")
    private val stream = if (udp) null else Socket()
    private val control = if (udp) DatagramSocket(null) else null
    private val video = DatagramSocket(null)
    private val chunk = rules.getInt("chunkBytes")
    private val header = PacketTemplate(rules.getJSONArray("packetHeader"),256)
    private val trailer = PacketTemplate(rules.optJSONArray("packetTrailer"),256)
    private val useCrc = rules.toString().contains("frameCRC16Modbus")
    private var frame = rules.optLong("initialSequence").toInt()
    private var packet = 0
    private var counter = 0
    private var nextBeat = 0L
    private val beat = rules.optJSONObject("heartbeat")
    private var started = false
    private val closed = java.util.concurrent.atomic.AtomicBoolean()

    fun start(): IntArray {
        val port = preset.raw.getInt("controlPort")
        val videoPort = preset.raw.getInt("videoPort")
        fun bind(socket: DatagramSocket, localPort: Int, remotePort: Int) {
            route.network()?.bindSocket(socket)
            socket.bind(InetSocketAddress(route.local(),localPort))
            socket.connect(route.remote(),remotePort)
        }
        if (control != null) bind(control,port,port)
        stream?.let {
            route.network()?.bindSocket(it)
            it.bind(InetSocketAddress(route.local(),0))
            it.connect(InetSocketAddress(route.remote(),port),2000)
            it.tcpNoDelay = true
        }
        bind(video,if (udp) videoPort else 0,videoPort)
        val list = rules.getJSONArray("start")
        val display = rules.optJSONObject("displayReply")
        var width = preset.profile.width()
        var height = preset.profile.height()
        var fps = preset.profile.fps()
        var queued = byteArrayOf()
        repeat(list.length()) { i ->
            val step = list.getJSONObject(i)
            if (rules.optBoolean("coalesceStartWrites") && !udp && i < list.length()-1 &&
                !step.has("reply") && step.optInt("waitMilliseconds")==0) {
                queued += step.controlBytes(counter)
                return@repeat
            }
            val data = exchange(step,rules.optInt("startTimeoutMilliseconds",1500),queued)
            queued = byteArrayOf()
            if (display != null && display.getInt("step")==i) {
                fun dimension(key: String) = data.number(display.getInt(key),2,display.getBoolean("bigEndian"))
                width = dimension("widthOffset")
                height = dimension("heightOffset")
                if (display.has("fpsOffset")) fps = data.number(display.getInt("fpsOffset"),1,true)
                require(width in 160..1920 && height in 160..1920 && width*height <= 2073600 && fps in 1..30)
            }
        }
        started = true
        return intArrayOf(width,height,fps)
    }

    private fun ByteArray.number(offset: Int,n: Int,big: Boolean): Int {
        require(offset in 0..size-n)
        var v = 0
        repeat(n) { v = (v shl 8) or (get(offset + if (big) it else n-1-it).toInt() and 255) }
        return v
    }

    private fun exchange(step: JSONObject, timeout: Int, preceding: ByteArray = byteArrayOf()): ByteArray {
        val bytes = preceding + step.controlBytes(counter)
        val reply = step.optJSONObject("reply")
        if (control != null) control.send(DatagramPacket(bytes,bytes.size))
        else requireNotNull(stream).getOutputStream().write(bytes)
        var data = byteArrayOf()
        if (reply != null) {
            val n = reply.getInt("bytes")
            val limit = (System.nanoTime()/1000000L)+timeout
            fun timeLeft() = (limit-(System.nanoTime()/1000000L)).toInt().also { if (it<=0) throw SocketTimeoutException() }
            fun receive(count: Int): ByteArray {
                val tcp = requireNotNull(stream)
                val input = tcp.getInputStream()
                val b = ByteArray(count)
                var at = 0
                while (at<count) {
                    tcp.soTimeout = timeLeft()
                    val read = input.read(b,at,count-at)
                    if (read<0) throw EOFException()
                    at += read
                }
                return b
            }
            val f = reply.optJSONObject("lengthField")
            do {
                data = when {
                    control!=null -> {
                        val packet = DatagramPacket(ByteArray(577),577)
                        control.soTimeout = timeLeft()
                        control.receive(packet)
                        packet.data.copyOf(packet.length)
                    }
                    f!=null -> {
                        val head = receive(f.getInt("headerBytes"))
                        val length = head.number(f.getInt("offset"),f.getInt("bytes"),f.getBoolean("bigEndian"))
                        val body = length+f.optInt("adjustment")
                        require(length in 0..1024 && body in 0..512)
                        head+receive(body)
                    }
                    else -> receive(n)
                }
                fun match(at: Int, bytes: ByteArray) = at in 0..data.size-bytes.size &&
                    bytes.indices.all { data[at+it] == bytes[it] }
                val tail = reply.optString("suffixHex","").hexPacket()
                val extra = reply.optJSONArray("match")
                if ((data.size == n || reply.optBoolean("minimumBytes") && data.size in n..576) &&
                    match(0,reply.getString("prefixHex").hexPacket()) && match(data.size-tail.size,tail) &&
                    (!reply.has("counterOffset") || data.number(reply.getInt("counterOffset"),4,false) == counter) &&
                    (extra==null || (0 until extra.length()).all {
                        val m = extra.getJSONObject(it)
                        match(m.getInt("offset"),m.getString("hex").hexPacket())
                    })) break
                if (f == null && control == null) throw IOException("仪表应答不匹配")
            } while (true)
        }
        if (step.optInt("waitMilliseconds") > 0) Thread.sleep(step.getLong("waitMilliseconds"))
        return data
    }

    fun tick(now: Long) {
        if (beat == null || now < nextBeat) return
        counter++
        nextBeat = now + beat.getInt("intervalMilliseconds")
        exchange(beat.getJSONObject("exchange"),1500)
    }

    fun send(data: ByteArray, key: Boolean, time: Long) {
        require(data.size <= rules.getInt("frameLimit")) { "视频帧超出预设限制" }
        val count = (data.size+chunk-1)/chunk
        val crc = if (useCrc) checksum(data,true) else 0
        repeat(if (key && rules.optBoolean("repeatKeyframe")) 2 else 1) {
            repeat(count) { i ->
                val start = i*chunk
                val part = data.copyOfRange(start,minOf(data.size,start+chunk))
                val last = i+1==count
                val field: (String)->Int = {
                    when(it) {
                        "frame" -> frame
                        "packet" -> packet
                        "timestamp" -> time.toInt()
                        "timestampExtension" -> (time.toInt() and 1023) or 1024
                        "marker" -> if (last) 160 else 32
                        "pictureFlags" -> (if (key) 1 else 2) + (if (i==0) 16 else 0) + (if (last) 8 else 0)
                        "offset" -> start
                        "frameBytes" -> data.size
                        "chunkBytes" -> part.size
                        "chunkIndex" -> i
                        "chunkCount" -> count
                        "sum8" -> part.sumOf { b -> b.toInt() }
                        "crc16CCITT" -> checksum(part,false)
                        "frameCRC16Modbus" -> crc
                        else -> 0
                    }
                }
                val out = ByteArrayOutputStream(1472)
                header.write(out,field)
                out.write(part)
                trailer.write(out,field)
                val bytes = out.toByteArray()
                video.send(DatagramPacket(bytes,bytes.size))
                packet++
            }
        }
        frame++
    }

    private fun checksum(data: ByteArray,modbus: Boolean): Int {
        var crc = 65535
        data.forEach { b ->
            crc = crc xor ((b.toInt() and 255) shl if (modbus) 0 else 8)
            repeat(8) {
                crc = if (modbus) (crc ushr 1) xor (if (crc and 1 != 0) 0xa001 else 0)
                else ((crc shl 1) and 65535) xor (if (crc and 32768 != 0) 0x1021 else 0)
            }
        }
        return crc
    }

    override fun close() {
        if (!closed.compareAndSet(false,true)) return
        try {
            if (started) rules.optJSONObject("end")?.let {
                val data = it.controlBytes(counter)
                if (control!=null) control.send(DatagramPacket(data,data.size))
                else stream?.getOutputStream()?.write(data)
            }
        } catch (_: Exception) {
            // 清理不依赖仪表回应
        } finally {
            control?.close()
            video.close()
            runCatching { stream?.close() }
        }
    }
}
