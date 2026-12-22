package io.github.andrepaim.libretto.data

import io.github.andrepaim.libretto.download.RecordingList
import io.github.andrepaim.libretto.download.RemoteFile
import io.github.andrepaim.libretto.recordings.RecordingInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import libretto.core.JsonReader
import libretto.core.JsonValue
import libretto.core.PackReader
import libretto.core.PackResult
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

private const val BASE = "https://github.com/andrepaim/libretto/releases/download/read-along-v1/"
private const val INDEX = "index.json"
private const val MAX_INDEX = 512L * 1024
private const val MAX_PACK = 32L * 1024 * 1024
private val digestPattern = Regex("[a-f0-9]{64}")

/** No credentials, arbitrary links or remote paths. GitHub redirects release assets to HTTPS storage. */
internal fun githubAssets(http: OkHttpClient, base: String = BASE, allowBook: () -> Boolean = { true }): (String, Long, OutputStream) -> Unit {
    val client = http.newBuilder().followSslRedirects(false).callTimeout(90, TimeUnit.SECONDS).build()
    return { name, limit, output ->
        if (name != INDEX && !allowBook()) throw WifiRequired()
        client.newCall(Request.Builder().url(base + name).build()).execute().use { response ->
            check(response.code == 200)
            val body = requireNotNull(response.body)
            check(body.contentLength() <= limit)
            val input = body.byteStream()
            val buffer = ByteArray(16384)
            var total = 0L
            while (true) {
                if (name != INDEX && !allowBook()) throw WifiRequired()
                val n = input.read(buffer)
                if (n < 0) break
                total += n
                check(total <= limit)
                output.write(buffer, 0, n)
            }
        }
    }
}

data class LocalEdition(val sha256: String, val preview: Boolean)

data class PackOffer(val id: String, val size: Long, val sha256: String, val preview: Boolean = false) {
    /** A preview may replace another preview, never a reviewed edition. */
    fun canInstallOver(copy: LocalEdition?) =
        copy == null || (copy.sha256 != sha256 && (!preview || copy.preview))

    fun isNew(seen: Map<String, String>) = seen[id] != sha256
    val name get() = "$id-$sha256" + (if (preview) ".preview" else "") + BundledPack.SUFFIX
}

private fun index(file: File): Map<String, PackOffer> {
    require(file.length() in 1..MAX_INDEX)
    val root = file.inputStream().buffered().use {
        val r = JsonReader.fromStream(it)
        (r.readValue() as JsonValue.Obj).also { r.endDocument() }
    }
    fun JsonValue.Obj.number(key: String) = (get(key) as JsonValue.Num).also { require(it.isInt) }.long
    require(root.number("format") == 1L)
    return buildMap {
        fun addRows(rows: JsonValue.Arr, preview: Boolean) {
            for (item in rows.items) {
                val row = item as JsonValue.Obj
                val id = row.number("id").also { require(it in 1..Int.MAX_VALUE.toLong()) }.toString()
                val size = row.number("size").also { require(it in 1..MAX_PACK) }
                val hash = (row["sha256"] as JsonValue.Str).value
                require(digestPattern.matches(hash) && !containsKey(id))
                put(id, PackOffer(id, size, hash, preview))
            }
        }
        addRows(root["books"] as JsonValue.Arr, false)
        root["previews"]?.let { addRows(it as JsonValue.Arr, true) }
    }
}

private fun File.digest(): String {
    val hash = MessageDigest.getInstance("SHA-256")
    inputStream().use { input ->
        val buffer = ByteArray(32768)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            hash.update(buffer, 0, n)
        }
    }
    return hash.digest().joinToString("") { "%02x".format(it) }
}

/** One content-addressed file per recording. An interrupted transfer cannot replace a good copy. */
class PackStore(
    private val dir: File,
    private val bundled: BookSource? = null,
    private val fetch: (String, Long, OutputStream) -> Unit,
) {
    private val mutex = Mutex()
    private val installed = mutableMapOf<String, File>()
    private var scanned = false
    private val last = MutableStateFlow(0L)
    val lastSync = last.asStateFlow()
    private val bytes = MutableStateFlow(0L)
    val installedBytes = bytes.asStateFlow()
    private val ids = MutableStateFlow(emptySet<String>())
    val local = ids.asStateFlow()
    private var asset: Pair<String, LocalEdition>? = null
    private val current = MutableStateFlow(emptyMap<String, LocalEdition>())
    val copies = current.asStateFlow()
    private val available = MutableStateFlow(emptyMap<String, PackOffer>())
    val offers = available.asStateFlow()

    // A new digest must reach the UI even when the set of downloaded IDs stays the same.
    private fun publishInstalled() {
        current.value = buildMap {
            asset?.let { put(it.first, it.second) }
            for ((id, file) in installed) {
                put(id, LocalEdition(file.name.substringAfter('-').substringBefore('.'), file.name.endsWith(".preview" + BundledPack.SUFFIX)))
            }
        }
        bytes.value = installed.values.sumOf { it.length() }
        ids.value = installed.keys.toSet()
    }

    suspend fun scan() = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (scanned) return@withLock
            val book = (bundled?.load() as? BookState.Ready)?.installed
            asset = book?.bundledSha256?.let { book.recording to LocalEdition(it, preview = false) }
            val pattern = Regex("""([1-9][0-9]{0,9})-([a-f0-9]{64})(?:\.preview)?\.edition-pack\.json""")
            val files = dir.listFiles().orEmpty().sortedByDescending { it.lastModified() }
            for (file in files) {
                // All transfers wait for this one scan, so leftovers here belong to a dead process.
                if (file.name.startsWith("download-") && file.extension == "part") file.delete()
                val (id, sha) = pattern.matchEntire(file.name)?.destructured ?: continue
                if (id !in installed && file.length() in 1..MAX_PACK && runCatching { file.digest() }.getOrNull() == sha) {
                    installed[id] = file
                }
            }
            publishInstalled()
            val cached = File(dir, INDEX)
            available.value = runCatching { index(cached).also { last.value = cached.lastModified() } }.getOrDefault(emptyMap())
            scanned = true
        }
    }

    private fun <T> transfer(name: String, limit: Long, check: (File) -> T): T {
        dir.mkdirs()
        val temp = File.createTempFile("download-", ".part", dir)
        try {
            temp.outputStream().buffered().use { fetch(name, limit, it) }
            val result = check(temp)
            Files.move(temp.toPath(), File(dir, name).toPath(), ATOMIC_MOVE)
            return result
        } finally {
            temp.delete()
        }
    }

    suspend fun refresh() = withContext(Dispatchers.IO) {
        scan()
        available.value = transfer(INDEX, MAX_INDEX, ::index)
        last.value = File(dir, INDEX).lastModified()
    }

    suspend fun install(info: RecordingInfo): BookState.Ready = withContext(Dispatchers.IO) {
        scan()
        val offer = requireNotNull(offers.value[info.id])
        require(offer.canInstallOver(copies.value[info.id]))
        val book = transfer(offer.name, offer.size) {
            require(it.length() == offer.size && it.digest() == offer.sha256)
            read(it, info, offer.preview)
        }
        mutex.withLock {
            val file = File(dir, offer.name)
            installed.put(info.id, file)?.takeUnless { it == file }?.delete()
            publishInstalled()
        }
        book
    }

    suspend fun load(info: RecordingInfo): BookState.Ready? = withContext(Dispatchers.IO) {
        scan()
        mutex.withLock {
            val file = installed[info.id] ?: return@withLock null
            try {
                require(file.length() in 1..MAX_PACK && file.digest() == file.name.substringAfter('-').substringBefore('.'))
                read(file, info, file.name.endsWith(".preview" + BundledPack.SUFFIX))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                installed.remove(info.id)
                publishInstalled()
                null
            }
        }
    }

    // Addresses always come from the phone's own catalog. A pack cannot direct audio requests.
    private fun read(file: File, info: RecordingInfo, preview: Boolean): BookState.Ready {
        val result = file.inputStream().buffered().use { PackReader.read(it, allowUnreviewed = preview) }
        require(result is PackResult.Valid) { "The edition failed validation" }
        val pack = result.pack
        if (preview) {
            // Never use a preview to override a failed check or to skip any of the recording.
            val review = pack.review
            require(!review.reviewed && review.verdict == null && review.recordSha256 == null && !review.hasReviewEdits)
            require(review.checklist == null && review.reviewedAt == null && review.minutes == null)
            require(review.problems == listOf("No check was done: there is no review record for this timing file."))
            require(pack.timing.files.size == pack.recording.files.size)
            require(pack.timing.files.all { it.state == "matched" && it.sentences.size > 0 && it.skips.isEmpty() })
        }
        require(pack.recording.librivoxId == info.id && pack.text.included != null)
        require(pack.recording.files.size == info.parts.size)
        val files = pack.recording.files.mapIndexed { i, f ->
            val p = info.parts[i]
            require(p.name == f.name && (p.sha1 == null || p.sha1 == f.sha1) && (p.sizeBytes == null || p.sizeBytes == f.size))
            RemoteFile(i, p.name, p.url, f.size, f.sha1, null, null, p.title, info.readers)
        }
        return BundledPack.ready(pack, RecordingList(info.id, files, info.title))
    }
}

enum class PackStatus { DOWNLOADING, FAILED, WIFI_REQUIRED }
enum class SyncStatus { IDLE, CHECKING, CURRENT, FAILED }
internal class WifiRequired : java.io.IOException()

/** The foreground checks the small index at most every six hours after success. Packs are opt-in. */
class BookPacks(private val store: PackStore, private val scope: CoroutineScope) {
    val offers = store.offers
    val copies = store.copies
    private val jobs = MutableStateFlow(emptyMap<String, PackStatus>())
    val status = jobs.asStateFlow()
    private var nextCheck = 0L
    private val refreshing = MutableStateFlow(SyncStatus.IDLE)
    val sync = refreshing.asStateFlow()
    val lastSync = store.lastSync
    val installedBytes = store.installedBytes

    /** Settings and the foreground callback both run on main. An explicit retry ignores the timer. */
    fun refresh(settings: Settings, manual: Boolean = false): Job? {
        if (sync.value == SyncStatus.CHECKING) return null
        return scope.launch {
            settings.loaded.first { it }
            val now = System.currentTimeMillis()
            if (!manual && (!settings.autoRefresh.value || now < nextCheck)) return@launch
            if (sync.value == SyncStatus.CHECKING) return@launch
            refreshing.value = SyncStatus.CHECKING
            try {
                store.refresh()
                nextCheck = now + TimeUnit.HOURS.toMillis(6)
                refreshing.value = SyncStatus.CURRENT
            } catch (e: CancellationException) {
                refreshing.value = SyncStatus.IDLE
                throw e
            } catch (_: Exception) {
                nextCheck = now + TimeUnit.MINUTES.toMillis(1)
                refreshing.value = SyncStatus.FAILED
            }
        }
    }

    fun download(id: String, lookup: suspend (String) -> RecordingInfo?, activate: suspend (BookState.Ready) -> Unit) {
        if (jobs.value[id] == PackStatus.DOWNLOADING) return
        jobs.update { it + (id to PackStatus.DOWNLOADING) }
        scope.launch {
            try {
                val info = requireNotNull(lookup(id))
                require(info.id == id)
                activate(store.install(info))
                jobs.update { it - id }
            } catch (e: CancellationException) {
                throw e
            } catch (_: WifiRequired) {
                jobs.update { it + (id to PackStatus.WIFI_REQUIRED) }
            } catch (_: Exception) {
                jobs.update { it + (id to PackStatus.FAILED) }
            }
        }
    }
}
