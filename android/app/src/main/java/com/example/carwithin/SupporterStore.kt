package com.example.carwithin

import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

internal enum class SupportColor { STANDARD, GREEN, BLUE, PURPLE, GOLD }
internal data class Supporter(val id: String, val name: String, val color: SupportColor)
internal data class SupportContributor(val name: String, val contribution: String, val github: String? = null)
internal data class SupporterDirectory(
    val revision: Long,
    val updatedAt: String,
    val people: List<Supporter>,
    val contributors: List<SupportContributor>,
)

internal val appContributors = listOf(
    SupportContributor("yiquchangge1", "极核 SE+ 5/5.5 寸适配", "yiquchangge1"),
    SupportContributor("武汉", "极核 AE2 Pro 5 寸适配", "yuliang-shuji"),
    SupportContributor("Boos4721", "多品牌 BMS、卡片布局、电岭只读与小哈广播电量", "Boos4721"),
    SupportContributor("扫毒单位", "春风 5/6.2 寸适配", "SDDW007"),
    SupportContributor("ranchen-love", "春风 5 寸协商、断线恢复与自动启动", "ranchen-love"),
    SupportContributor("飞扬大大", "极核 AE4i Pro+ 6.2 寸适配与实车测试", "F31C-73BD"),
    SupportContributor("ZaNgVVB", "九号 4.3 寸蓝牙配对与自动唤醒适配", "ZaNgVVB"),
    SupportContributor("Margele", "九号本机车辆配对与自动导航的原始实现", "Margele"),
    SupportContributor("chang797", "九号发帧、首帧重试、ANT 通道与实时帧兼容、重连及车辆蓝牙快捷指令，另有 九号 4.3 寸心跳校验与失联停发", "chang797"),
    SupportContributor("idkdnsnsjs", "自定义 CarPlay 显示区域", "idkdnsnsjs"),
    SupportContributor("windinvade", "张雪 500RR 25／26 款实验预设", "windinvade"),
    SupportContributor("ajian862813451", "ANT BMS 容量显示与极核实车测试", "ajian862813451"),
    SupportContributor("yin8086", "本田 NS150LA 适配与实车测试", "yin8086"),
    SupportContributor("gan-jibamao", "本田 NS125LA iOS 适配与实车测试", "gan-jibamao"),
    SupportContributor("zs1211", "本田 NS125LA 协议资料", "zs1211"),
    SupportContributor("DavidPisces", "画中画关闭后重开与恢复修复", "DavidPisces"),
    SupportContributor("圖圖🚗📱", "首驱仪表适配与实车测试"),
    SupportContributor("lnuygah", "本田 NS150GX（25 款）适配与实车测试", "lnuygah"),
    SupportContributor("CoolTian20", "赛科龙 RT150E 竖屏档位", "CoolTian20"),
    SupportContributor("shado1111w", "极核 AE5i Pro 6.2 寸档位", "shado1111w"),
    SupportContributor("xxjtong", "凯越 800X 硬汉仪表适配源码与实车测试", "xxjtong"),
    SupportContributor("qwer2y", "凯越 450RR 曼岛Ⅱ H.264 适配、断线恢复与实车测试", "qwer2y"),
    SupportContributor("jm9h5z47tm-dev", "极核 AE4i Pro+ 握手修复与 AE6 Pro 车把按键实测", "jm9h5z47tm-dev"),
    SupportContributor("Leon", "提供 10 个实验仪表档位的适配源码"),
    SupportContributor("XiAn-JackMa", "车把音量键映射、自动拨回与春风 150SCF 实测", "XiAn-JackMa"),
    SupportContributor("JerryFake", "张雪 820R 仪表适配与实车测试", "JerryFake"),
    SupportContributor("nfx3636245877-dotcom", "BMS 后台卡片渲染、ANT 回前台重连与实车反馈", "nfx3636245877-dotcom"),
    SupportContributor("kanen321", "春风 800MT-X 仪表适配、双通道保活、竖屏画幅与视频转码优化", "kanen321"),
    SupportContributor("flymess", "Android 无极 250RR 仪表 PXC 协议适配投稿", "flymess"),
    SupportContributor("silas-zones", "无极 250RR 仪表适配及实车测试图案验证", "silas-zones"),
    SupportContributor("FANpingan", "Android 荣耀 CarLife 转换盒连接修复", "FANpingan"),
    SupportContributor("colyandtomy", "Android 光阳 H150 实车适配、OPPO Car+ 画布、共享预览与全屏侧栏", "colyandtomy"),
    SupportContributor("ShuaiXYu", "荣 250 豪华版蓝牙握手适配与实车验证", "ShuaiXYu"),
    SupportContributor("xshaowenruix-ctrl", "春风 800MT 横屏兼容档实车反馈与日志", "xshaowenruix-ctrl"),
    SupportContributor("wirket", "Android 小牛 NX 风速 Pro 视频协议与编码适配参考", "wirket"),
    SupportContributor("SHIQI-q", "Android 力刻戈壁 250 仪表适配与实车验证", "SHIQI-q"),
    SupportContributor("tudou213-e", "三阳哈士奇 150 车型适配与二维码配网参考", "tudou213-e"),
    SupportContributor("ZhyGitHu", "Android 三阳巡弋 250 七寸仪表适配与实车验证", "ZhyGitHu"),
    SupportContributor("Yont502", "极核 AE3／AE3i 五寸档位、协议验证与 Android 握手修复", "Yont502"),
    SupportContributor("zhanxin-xu", "Android 凯越 450RR 曼岛一代、450R 2024 款、亿连蓝牙、高德完整地图、全屏预览及音频缓冲优化", "zhanxin-xu"),
    SupportContributor("lzmdps", "Android OPPO Car+ 的高德完整地图适配", "lzmdps"),
    SupportContributor("zzw757026112-oss", "CarWithinPro 的 iOS 16 启动时序修复参考", "zzw757026112-oss"),
    SupportContributor("KAWS-mate", "Android 小米 CarWith 4.1 协商与通道重试适配", "KAWS-mate"),
    SupportContributor("gengetsurin-hub", "Android 凯越 625X 实车测试与 20 FPS 档位调整", "gengetsurin-hub"),
    SupportContributor("wxj612", "赛科龙 RT250 适配、Android 转码与 OPPO 音频路由参考", "wxj612"),
    SupportContributor("大肥鱼", "赛科龙 RC401 双控制通道与保活适配参考", "148569suanni"),
    SupportContributor("Tudou-Burger", "Android 无极 SR250GT 二代 Pro 实车验证、协议与断线恢复参考", "Tudou-Burger"),
    SupportContributor("majinyi913-hub", "Android 张雪 500RR 双年款适配参考与 26 款实车反馈", "majinyi913-hub"),
    SupportContributor("mx3353672833-debug", "春风 800NK 标准版 5 寸适配与实车验证参考", "mx3353672833-debug"),
    SupportContributor("zzk597", "升仕 175V 2026 款仪表协议与实验档参考", "zzk597"),
    SupportContributor("MapaX", "凯越 800X 24 款旅行版控制与蓝牙协议参考", "MapaX"),
    SupportContributor("rou1-rou", "Android 钱江赛 550ES 实验档适配与实车测试", "rou1-rou"),
)

internal class SupporterStore(context: Context) {
    private val assets = context.applicationContext.assets
    private val cache = AtomicFile(File(context.filesDir, "supporters.json"))

    suspend fun local(): SupporterDirectory? = withContext(Dispatchers.IO) { latestLocal() }

    suspend fun refresh(): SupporterDirectory? = withContext(Dispatchers.IO) {
        val bytes = runCatching { download() }.getOrNull() ?: return@withContext null
        val next = decode(bytes) ?: return@withContext null
        synchronized(cacheLock) {
            if (next.revision <= (latestLocal()?.revision ?: 0L)) return@synchronized null
            runCatching {
                val stream = cache.startWrite()
                try {
                    stream.write(bytes)
                    cache.finishWrite(stream)
                } catch (failure: Exception) {
                    cache.failWrite(stream)
                    throw failure
                }
            }
            next
        }
    }

    private fun latestLocal(): SupporterDirectory? = synchronized(cacheLock) {
        val bundled = runCatching { assets.open("supporters.json").use { decode(it.readBytes()) } }.getOrNull()
        val saved = runCatching { decode(cache.readFully()) }.getOrNull()
        listOfNotNull(bundled, saved).maxByOrNull { it.revision }
    }

    private fun download(): ByteArray {
        val request = URL("https://raw.githubusercontent.com/xmz28/support/main/supporters.json")
            .openConnection() as HttpURLConnection
        try {
            request.connectTimeout = 10_000
            request.readTimeout = 10_000
            request.instanceFollowRedirects = false
            request.setRequestProperty("Accept", "application/json")
            check(request.responseCode == HttpURLConnection.HTTP_OK)
            return request.inputStream.use { input ->
                val result = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    check(result.size() + count <= MAX_BYTES)
                    result.write(buffer, 0, count)
                }
                result.toByteArray()
            }
        } finally {
            request.disconnect()
        }
    }

    private fun decode(bytes: ByteArray): SupporterDirectory? = runCatching {
        require(bytes.size <= MAX_BYTES)
        val json = JSONObject(bytes.toString(Charsets.UTF_8))
        require(json.get("schema_version") == 2)
        val revision = json.get("revision")
        require(revision is Int || revision is Long)
        val number = (revision as Number).toLong()
        val date = json.get("updated_at") as String
        require(number > 0 && DATE.matches(date))
        val entries = json.getJSONArray("supporters")
        require(entries.length() <= 5000)
        val ids = mutableSetOf<String>()
        val people = List(entries.length()) { index ->
            val entry = entries.getJSONObject(index)
            val id = entry.get("id") as String
            val name = entry.get("name") as String
            val color = entry.get("color") as String
            require(id.isNotBlank() && ids.add(id) && name.isNotBlank() && name.codePointCount(0, name.length) <= 120)
            Supporter(id, name, SupportColor.entries.first { it.name.lowercase() == color })
        }
        val contributors = if (json.has("contributors")) {
            val entries = json.getJSONArray("contributors")
            require(entries.length() <= 1000)
            List(entries.length()) { index ->
                val entry = entries.getJSONObject(index)
                val name = entry.get("name") as String
                val contribution = entry.get("contribution") as String
                require(name.isNotBlank() && name.length <= 120 && contribution.isNotBlank() && contribution.length <= 500)
                val login = if (entry.isNull("github")) null else entry.get("github") as String
                SupportContributor(name, contribution, login?.takeIf(GITHUB_LOGIN::matches))
            }
        } else emptyList()
        SupporterDirectory(number, date, people, contributors)
    }.getOrNull()

    private companion object {
        const val MAX_BYTES = 1_048_576
        val DATE = Regex("""\d{4}-\d{2}-\d{2}""")
        val GITHUB_LOGIN = Regex("[A-Za-z0-9-]{1,39}")
        val cacheLock = Any()
    }
}
