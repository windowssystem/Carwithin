package com.example.carwithin

import kotlinx.coroutines.*
import kotlinx.coroutines.selects.select
import org.json.JSONObject
import java.io.IOException
import java.net.URL
import java.net.URLEncoder
import javax.net.ssl.HttpsURLConnection

/** An unverified listing is a link, never an installable AndroidUpdates.Update. */
internal data class SharedApk(val version: String, val build: Int) {
    fun shouldNotify(installed: Int, ignored: Boolean) = build > installed && !ignored
    fun matches(update: AndroidUpdates.Update) = version == update.version && build == update.build
}

internal object QuarkListing {
    private const val SHARE = "4672153beb39"
    private const val ANDROID = "e7fdd123e4bb4d4683e178514c9678d8"
    const val LINK = "https://pan.quark.cn/s/$SHARE#/list/share/$ANDROID"
    private const val API = "https://drive-pc.quark.cn/1/clouddrive/share/sharepage/"
    private val versionName = Regex("""[0-9]{1,6}\.[0-9]{1,6}(?:\.[0-9]{1,6})?""")

    internal fun candidate(file: JSONObject): SharedApk? {
        if (!file.optBoolean("file") || file.optBoolean("ban") || file.optLong("size") <= 0 ||
            file.optString("pdir_fid") != ANDROID) return null
        val info = file.optJSONObject("apk_info") ?: return null
        val version = info.optString("version_name")
        val build = info.optString("version_code").toIntOrNull() ?: return null
        if (build <= 0 || info.optString("package_name") != "com.xmz28.carwithin" ||
            !versionName.matches(version) || file.optString("file_name") != "CarWithin-Android-$version.apk") return null
        return SharedApk(version, build)
    }

    suspend fun latest(): SharedApk = updateIo { active ->
        inspect { path, body ->
            active()
            request(path, body)
        }
    }

    internal fun inspect(fetch: (String, String?) -> JSONObject): SharedApk {
        val body = JSONObject().put("pwd_id", SHARE).put("passcode", "").toString()
        val token = fetch("token?pr=ucpro&fr=pc", body).getJSONObject("data").getString("stoken")
        require(token.isNotBlank() && token.length <= 8192)
        val query = "detail?pr=ucpro&fr=pc&pwd_id=$SHARE&pdir_fid=$ANDROID&stoken=" +
            URLEncoder.encode(token, "UTF-8")
        var best: SharedApk? = null
        for (page in 1..5) {
            val result = fetch("$query&_page=$page&_size=100", null)
            val list = result.getJSONObject("data").getJSONArray("list")
            for (i in 0 until list.length()) {
                val apk = candidate(list.getJSONObject(i)) ?: continue
                if (apk.build > (best?.build ?: 0)) best = apk
            }
            val total = result.optJSONObject("metadata")?.optInt("_total", -1) ?: -1
            if (if (total >= 0) total <= page * 100 else list.length() < 100) return checkNotNull(best)
        }
        error("夸克目录超出检查范围")
    }

    private fun request(path: String, body: String?): JSONObject {
        val http = URL(API + path).openConnection() as HttpsURLConnection
        try {
            http.instanceFollowRedirects = false
            http.connectTimeout = 3500
            http.readTimeout = 4000
            http.setRequestProperty("Referer", "https://pan.quark.cn/")
            http.setRequestProperty("Origin", "https://pan.quark.cn")
            if (body != null) {
                http.doOutput = true
                http.setRequestProperty("Content-Type", "application/json")
                http.outputStream.use { it.write(body.toByteArray()) }
            }
            check(http.responseCode == 200)
            val response = http.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    check(out.size() + n <= 1024 * 1024)
                    out.write(buffer, 0, n)
                }
                JSONObject(out.toString("UTF-8"))
            }
            check(response.getInt("code") == 0)
            return response
        } finally {
            http.disconnect()
        }
    }
}

// URLConnection can ignore interruption during DNS or reads. Let the caller stop waiting
// immediately, interrupt the worker and check cancellation before every subsequent request.
internal suspend fun <T> updateIo(block: (() -> Unit) -> T): T = suspendCancellableCoroutine { caller ->
    val task = java.util.concurrent.FutureTask<Unit> {
        caller.resumeWith(runCatching { block { caller.context.ensureActive() } })
    }
    caller.invokeOnCancellation { task.cancel(true) }
    Dispatchers.IO.asExecutor().execute(task)
}

private suspend fun <T> attemptCheck(block: suspend () -> T): Result<T> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Result.failure(e)
}

/** Keep GitHub running while a slow check offers the user a browser alternative. */
internal suspend fun checkWithMirror(
    primary: suspend () -> AndroidUpdates.Update? = AndroidUpdates::inspect,
    mirror: suspend () -> SharedApk = QuarkListing::latest,
    waitMs: Long = 5000L,
    totalMs: Long = 12_000L,
    onFallback: () -> Unit = {},
    onListing: (SharedApk) -> Unit,
): AndroidUpdates.Update? {
    val result = withTimeoutOrNull(totalMs) {
        raceChecks(primary, mirror, waitMs, onFallback, onListing)
    } ?: throw java.net.SocketTimeoutException("检查更新超时")
    return result.getOrThrow()
}

private suspend fun raceChecks(
    primary: suspend () -> AndroidUpdates.Update?,
    mirror: suspend () -> SharedApk,
    waitMs: Long,
    onFallback: () -> Unit,
    onListing: (SharedApk) -> Unit,
): Result<AndroidUpdates.Update?> = coroutineScope {
    val github = async { attemptCheck(primary) }
    val early = withTimeoutOrNull(waitMs) { github.await() }
    if (early != null && early.exceptionOrNull() !is IOException) return@coroutineScope early
    onFallback()
    val fallback = async { attemptCheck(mirror).getOrNull() }
    var offered = false
    val result = if (early != null) early else select {
        github.onAwait { it }
        fallback.onAwait { listing ->
            if (listing != null && !github.isCompleted) {
                offered = true
                onListing(listing)
            }
            github.await()
        }
    }
    if (!offered && result.exceptionOrNull() is IOException) fallback.await()?.let(onListing)
    else fallback.cancel()
    result
}
