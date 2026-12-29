package com.example.carwithin

import java.io.*
import java.net.*
import java.security.MessageDigest
import java.util.Calendar
import org.json.JSONArray
import org.json.JSONObject

private const val PROFILE_LIMIT = 32768
private val repoPattern = Regex("https://github\\.com/([a-zA-Z0-9_-]+/[a-zA-Z0-9_.-]+)/*")
private val idPattern = Regex("[a-z0-9][a-z0-9.-]{2,79}")

internal fun InputStream.readBounded(limit: Int = PROFILE_LIMIT): ByteArray = use {
    val out = ByteArrayOutputStream()
    val block = ByteArray(4096)
    while (true) {
        val count = read(block)
        if (count < 0) break
        require(out.size()+count <= limit) { "文件过大" }
        out.write(block,0,count)
    }
    out.toByteArray()
}

internal data class ProfileAsset(val name: String, val href: String, val digest: String, val size: Int) {
    fun load(): String {
        val data = readRelease(href,PROFILE_LIMIT)
        val hash = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
        require(size == data.size && digest == "sha256:" + hash) { "下载校验失败" }
        return String(data,Charsets.UTF_8)
    }
}

private fun readRelease(link: String, limit: Int): ByteArray {
    var url = URL(link)
    repeat(4) {
        require(url.protocol == "https" && url.userInfo == null && url.port == -1 &&
            url.host in setOf("api.github.com","github.com","release-assets.githubusercontent.com","objects.githubusercontent.com"))
        val connection = url.openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 10000
            connection.readTimeout = 15000
            if (connection.responseCode == 200) return connection.inputStream.readBounded(limit)
            require(connection.responseCode in listOf(301,302,303,307,308))
            url = URL(url,requireNotNull(connection.getHeaderField("Location")))
        } finally { connection.disconnect() }
    }
    error("下载重定向过多")
}

internal fun profileAssets(input: String): List<ProfileAsset> {
    val link = input.trim().let { if (it.startsWith("github.com/")) "https://" + it else it }
    val repo = requireNotNull(repoPattern.matchEntire(link)).groupValues[1]
    require(!repo.contains(".."))
    val releases = JSONArray(String(readRelease("https://api.github.com/repos/" + repo + "/releases?per_page=15",1048576)))
    for (i in 0 until releases.length()) {
        val release = releases.getJSONObject(i)
        if (release.optBoolean("draft") || release.optBoolean("prerelease")) continue
        val items = release.getJSONArray("assets")
        val assets = (0 until items.length()).mapNotNull {
            val a = items.getJSONObject(it)
            val name = a.getString("name")
            val size = a.getInt("size")
            val url = a.getString("browser_download_url")
            if (size !in 1..PROFILE_LIMIT || !name.endsWith(".cwprofile") ||
                !url.startsWith("https://github.com/" + repo + "/releases/download/") ||
                !a.optString("digest").startsWith("sha256:")) null
            else ProfileAsset(name,url,a.getString("digest"),size)
        }
        if (assets.isNotEmpty()) return assets
    }
    error("未找到带校验值的预设")
}

internal class VehicleProfile(val raw: JSONObject) {
    val id = raw.getString("id")
    val revision = raw.getInt("revision")
    val name = raw.getString("name").trim()
    val address = raw.getString("address")
    val engine = raw.getString("engine")
    val rules = raw.optJSONObject("protocolRules")
    val wifi = if (raw.has("wifi")) ProfileWifi(raw.getJSONObject("wifi")) else null
    val profile: StreamProfile
    val sourceSize: Pair<Int,Int>

    init {
        require(raw.getInt("schemaVersion")==1 && revision > 0 && id.matches(idPattern))
        require(name.length in 1..60 && name.none { it.isISOControl() || it in '\u202a'..'\u202e' })
        val ip = address.split('.').map { it.toInt() }
        require(ip.size == 4 && ip.all { it in 0..255 } && ip.last() in 1..254 && ip.joinToString(".") == address)
        require(InetAddress.getByAddress(ip.map { it.toByte() }.toByteArray()).isSiteLocalAddress)
        require(!raw.has("updateRepository") || repoPattern.matches(raw.getString("updateRepository")))
        if (engine == "declared-jpeg-v1") {
            require(raw.getInt("controlPort") in 1024..65535 && raw.getInt("videoPort") in 1024..65535)
            val r = requireNotNull(rules)
            validateRules(r)
            val output = r.getJSONObject("output")
            val (w,h) = output.dimensions()
            val fps = output.getInt("fps")
            val h264 = r.has("h264Bitrate") || r.optBoolean("passthroughH264")
            val rate = r.optInt("h264Bitrate",2000000)
            require(rate in 100000..12000000 && fps in 1..30)
            require(!h264 || w%2 == 0 && h%2 == 0)
            sourceSize = raw.optJSONObject("sourceCanvas")?.dimensions() ?: (w to h)
            profile = StreamProfile(w,h,fps,rate,0,StreamProfile.Scale.FIT,
                if (h264) StreamProfile.Codec.H264 else StreamProfile.Codec.JPEG,80)
        } else {
            require(wifi == null && rules == null && !raw.has("controlPort") && !raw.has("videoPort") && !raw.has("sourceCanvas"))
            profile = when(engine) {
                "ninebot-five-v1" -> StreamProfile.defaults()
                "ninebot-seven-v1" -> StreamProfile.sevenInch()
                else -> error("不支持的引擎")
            }
            sourceSize = profile.width() to profile.height()
        }
    }
}

private fun JSONObject.dimensions(): Pair<Int,Int> {
    val w = getInt("width")
    val h = getInt("height")
    require(w in 160..1920 && h in 160..1920 && w*h <= 1920*1080)
    return w to h
}

internal fun readVehicleProfiles(text: String): List<VehicleProfile> {
    require(text.toByteArray().size <= PROFILE_LIMIT)
    val root = JSONObject(text)
    require(root.getInt("schemaVersion")==1)
    val group = root.optJSONArray("profiles") ?: return listOf(VehicleProfile(root))
    require(!root.has("wifi") && group.length() in 1..24 && idPattern.matches(root.getString("id")))
    return (0 until group.length()).map { VehicleProfile(group.getJSONObject(it)) }
        .also { require(it.distinctBy { item -> item.id }.size == it.size) }
}

internal fun String.hexPacket(): ByteArray {
    val text = filterNot { it.isWhitespace() }
    require(text.length % 2 == 0 && text.length <= 1024 && text.all { it.digitToIntOrNull(16) != null })
    return ByteArray(text.length / 2) { text.substring(2*it,2*it+2).toInt(16).toByte() }
}

internal class PacketTemplate(array: JSONArray?, max: Int) {
    private val fields = listOf("frame","offset","frameBytes","chunkBytes","chunkIndex","chunkCount",
        "sum8","packetSum8","crc16CCITT","counter","packet","timestamp","timestampExtension","marker",
        "pictureFlags","frameCRC16Modbus","year","fullYear","month","day","hour","minute","second")
    private val pieces = buildList<(ByteArrayOutputStream,(String)->Int)->Unit> {
        val count = array?.length() ?: 0
        require(count <= 24)
        repeat(count) { i ->
            val item = requireNotNull(array).getString(i)
            val word = item.substringBefore(':')
            val expr = item.substringAfter(':')
            if (word == "hex") {
                val data = expr.hexPacket()
                add { out,_ -> out.write(data) }
            } else {
                require(word in listOf("u8","u16le","u16be","u32le","u32be"))
                val name = expr.substringBefore('+').substringBefore('@')
                val addend = if ('+' in expr) expr.substringAfter('+').toInt() else 0
                val skip = if ('@' in expr) expr.substringAfter('@').toInt() else 0
                require(name in fields && addend in 0..65535 && skip in 0..512 && (skip==0 || name=="packetSum8"))
                val n = if (word=="u8") 1 else if (word.startsWith("u16")) 2 else 4
                add { out,field ->
                    val number = (if (name == "packetSum8") out.toByteArray().drop(skip).sumOf { it.toInt() } else field(name)) + addend
                    repeat(n) { index -> out.write(number ushr (8 * if (word.endsWith("be")) n-index-1 else index)) }
                }
            }
        }
    }
    val size = ByteArrayOutputStream().also { write(it) { 0 } }.size().also { require(it <= max) }
    fun write(out: ByteArrayOutputStream, field: (String)->Int) = pieces.forEach { it(out,field) }
}

internal fun JSONObject.controlBytes(counter: Int): ByteArray {
    val parts = optJSONArray("sendTemplate") ?: return getString("sendHex").hexPacket()
    val now = Calendar.getInstance()
    return ByteArrayOutputStream().also { out ->
        PacketTemplate(parts,512).write(out) {
            when(it) {
                "counter" -> counter
                "fullYear" -> now[Calendar.YEAR]
                "year" -> now[Calendar.YEAR] % 100
                "month" -> now[Calendar.MONTH]+1
                "day" -> now[Calendar.DAY_OF_MONTH]
                "hour" -> now[Calendar.HOUR_OF_DAY]
                "minute" -> now[Calendar.MINUTE]
                "second" -> now[Calendar.SECOND]
                else -> error("未知控制字段")
            }
        }
    }.toByteArray()
}

private fun validateRules(r: JSONObject) {
    val chunk = r.getInt("chunkBytes")
    val start = r.getJSONArray("start")
    val beat = r.optJSONObject("heartbeat")
    val avc = r.has("h264Bitrate") || r.optBoolean("passthroughH264")
    require(r.getInt("version")==1 && start.length() <= 6 && (start.length()>0 || beat!=null))
    require(chunk in 256..1452 && r.getInt("frameLimit") in 1024..(if (avc) 2097152 else 131072))
    require(r.optInt("startTimeoutMilliseconds",1500) in 1500..8000)
    if (beat != null) require(beat.getInt("intervalMilliseconds") in 200..60000)
    val header = PacketTemplate(r.getJSONArray("packetHeader"),256)
    val tail = PacketTemplate(r.optJSONArray("packetTrailer"),256)
    require(chunk + header.size + tail.size <= 1472)
    val steps = (0 until start.length()).map { start.getJSONObject(it) }
    (steps + listOfNotNull(beat?.getJSONObject("exchange"),r.optJSONObject("end"))).forEach { step ->
        require(step.controlBytes(1).size in 1..512 && step.optInt("waitMilliseconds") in 0..1000)
        step.optJSONObject("reply")?.let { reply ->
            val n = reply.getInt("bytes")
            require(n in 1..512 && reply.getString("prefixHex").hexPacket().size in 1..n)
            require(reply.optString("suffixHex","").hexPacket().size <= n)
            if (reply.has("counterOffset")) require(reply.getInt("counterOffset") in 0..n-4)
            reply.optJSONObject("lengthField")?.let { f ->
                require(!r.optBoolean("udpControl") && f.getInt("headerBytes") in 1..minOf(64,n))
                require(f.getInt("bytes") in listOf(1,2,4) && f.getInt("offset") in 0..f.getInt("headerBytes")-f.getInt("bytes"))
                require(f.optInt("adjustment") in -64..64)
            }
            reply.optJSONArray("match")?.let { match ->
                require(match.length() <= 8)
                repeat(match.length()) {
                    val m = match.getJSONObject(it)
                    require(m.getInt("offset") in 0..n-m.getString("hex").hexPacket().size)
                }
            }
        }
    }
    r.optJSONObject("displayReply")?.let { spec ->
        val n = steps[spec.getInt("step")].getJSONObject("reply").getInt("bytes")
        require(spec.getInt("widthOffset") in 0..n-2 && spec.getInt("heightOffset") in 0..n-2)
        if (spec.has("fpsOffset")) require(spec.getInt("fpsOffset") in 0 until n)
    }
}
