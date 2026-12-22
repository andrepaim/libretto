package io.github.andrepaim.libretto.covers

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.ByteString.Companion.encodeUtf8
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

private const val MAX_IMAGE = 1_048_576L

/** Bound even a compressed or chunked response before asking Android to decode it. */
internal fun fetchCover(client: OkHttpClient, url: HttpUrl, limit: Long = MAX_IMAGE): ByteArray? {
    client.newCall(Request.Builder().url(url).build()).execute().use { response ->
        if (response.code != 200) return null
        val body = response.body ?: return null
        if (body.contentLength() > limit || body.source().request(limit + 1)) return null
        return body.bytes()
    }
}

/** One image for every size, shared by the UI and playback. All file and decode work stays on IO. */
internal class CoverCache<T : Any>(
    private val dir: File,
    index: () -> Map<String, String>,
    private val fetch: (String) -> ByteArray?,
    private val decode: (ByteArray) -> T?,
    private val maxBytes: Long = 64L * 1024 * 1024,
) {
    private val paths by lazy(index)
    private val memory = object : LinkedHashMap<String, T>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, T>) = size > 24
    }
    private val locks = Array(64) { Mutex() }
    private val downloads = Semaphore(3)
    private val diskLock = Any()
    private var used: Long? = null

    suspend fun load(id: String, online: Boolean): T? = withContext(Dispatchers.IO) {
        try {
            val path = paths[id] ?: return@withContext null
            locks[Math.floorMod(path.hashCode(), locks.size)].withLock {
                synchronized(memory) { memory[path] }?.let { return@withLock it }
                val file = File(dir, path.encodeUtf8().sha256().hex() + ".jpg")
                val cached = try {
                    if (file.length() in 1..MAX_IMAGE) decode(file.readBytes()) else null
                } catch (_: IOException) { null }
                val image = if (cached != null) {
                    file.setLastModified(System.currentTimeMillis())
                    cached
                } else {
                    if (!online) return@withLock null
                    val bytes = downloads.withPermit {
                        currentCoroutineContext().ensureActive()
                        fetch(path)
                    } ?: return@withLock null
                    val fresh = decode(bytes) ?: return@withLock null
                    // A full or unavailable cache must not prevent showing a good image.
                    try { save(file, bytes) } catch (_: IOException) { }
                    fresh
                }
                synchronized(memory) { memory[path] = image }
                image
            }
        } catch (_: IOException) { null }
    }

    /** Publish only decoded images. Scan on first write and at the high water mark, not per tile. */
    private fun save(file: File, bytes: ByteArray) = synchronized(diskLock) {
        if (bytes.size > maxBytes) return@synchronized
        dir.mkdirs()
        val temp = File(dir, "pending")
        try {
            val old = file.length()
            temp.writeBytes(bytes)
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            val estimate = used?.let { it - old + bytes.size }
            if (estimate == null || estimate > maxBytes) {
                val files = dir.listFiles()?.filter { it.extension == "jpg" } ?: return@synchronized
                var total = files.sumOf { it.length() }
                if (total > maxBytes) {
                    for (victim in files.filter { it != file }.sortedBy { it.lastModified() }) {
                        val size = victim.length()
                        if (victim.delete()) total -= size
                        if (total <= maxBytes * 9 / 10) break
                    }
                }
                used = total
            } else used = estimate
        } finally {
            temp.delete()
        }
    }
}
