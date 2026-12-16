package io.github.andrepaim.libretto.data

import io.github.andrepaim.libretto.download.LibrettoHttp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import java.util.concurrent.TimeUnit

/** The latest endpoint omits prereleases. Only offer a release that carries Libretto's APK. */
object AppUpdates {
    const val RELEASES = "https://github.com/andrepaim/libretto/releases"
    private const val FEED = "https://api.github.com/repos/andrepaim/libretto/releases?per_page=30"
    private val pattern = Regex("""(\d+)\.(\d+)\.(\d+)(?:-alpha\.(\d+))?""")

    private fun parts(version: String): List<Int> = requireNotNull(pattern.matchEntire(version))
        .groupValues.drop(1).map { if (it.isEmpty()) Int.MAX_VALUE else it.toInt() }

    fun newer(candidate: String, current: String): Boolean =
        parts(candidate).zip(parts(current)).firstOrNull { it.first != it.second }?.let { it.first > it.second } ?: false

    fun latest(json: String): String {
        val rows = JSONArray(json)
        var best: String? = null
        for (i in 0 until rows.length()) {
            val release = rows.getJSONObject(i)
            if (release.optBoolean("draft", true)) continue
            val tag = release.optString("tag_name")
            val version = tag.removePrefix("v")
            if (tag == version || !pattern.matches(version)) continue
            val assets = release.optJSONArray("assets") ?: continue
            val path = "$RELEASES/download/$tag/libretto-$version.apk"
            if ((0 until assets.length()).none { assets.getJSONObject(it).optString("browser_download_url") == path }) continue
            if (best == null || newer(version, best)) best = version
        }
        return checkNotNull(best)
    }

    suspend fun check(version: String): String = withContext(Dispatchers.IO) {
        val client = LibrettoHttp.client(version).newBuilder().callTimeout(25, TimeUnit.SECONDS).build()
        client.newCall(Request.Builder().url(FEED).build()).execute().use {
            check(it.isSuccessful)
            val source = requireNotNull(it.body).source()
            check(!source.request(2_000_001))
            latest(source.readUtf8())
        }
    }
}
