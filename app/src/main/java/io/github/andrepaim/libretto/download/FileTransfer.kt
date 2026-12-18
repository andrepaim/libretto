// Adapted from DistillPod's app/src/main/java/dev/distillpod/android/data/ResumableDownloader.kt at
// commit 8b204f715d3d175b49089420c0f31e17b79effee (GPL-3.0-only): a partial file resumed only with
// a strong validator (If-Range on the ETag, else Last-Modified), the checks on a 206 answer
// (Content-Range start and total, the validator unchanged), the call cancelled when the coroutine
// is, Accept-Encoding identity, the free-space check and the fsync before the file is finished.
// New here: the SHA-1 is computed while the bytes are written (with the partial's bytes read
// once when resuming), the file is checked against its TargetFile (the pack's size and checksum, or what the catalog knows), a file that does not verify is
// deleted, the partial's validators are kept in a file so that a restarted app can resume, and
// the back-off on 429/5xx with Retry-After.
package io.github.andrepaim.libretto.download

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import libretto.core.Checksums
import libretto.core.FileFit
import libretto.core.LocalFile
import libretto.core.Pack
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.UnknownServiceException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Properties
import kotlin.coroutines.coroutineContext

/**
 * Downloads one audio file of a recording into an [AudioStore], verifying it against its
 * [TargetFile]: the pack's size and SHA-1 for a prepared recording, what the catalog knows for an
 * audio-only one.
 *
 * The bytes go to `<name>.part`; their SHA-1 and count are computed as they are written. Only when
 * [TargetFile.check] accepts them is the partial moved to its final name, so a partial or failed
 * file never looks like a finished one. When neither the size nor the checksum is known, what is
 * checked is what HTTP gives: the body's length against `Content-Length`, a resumed answer's
 * `Content-Range` against the total first served and the validator unchanged; the SHA-1 is
 * recorded for the file on the phone, so a later change to it is found. Before the first byte of a fresh download the
 * server's validators are written to `<name>.part.meta`; a later start (even after the app was
 * killed) resumes from the partial's length with `Range` and `If-Range`, reading the partial's
 * bytes once into the digest first, so the checksum always covers every byte of the file.
 *
 * Every failure is a [DownloadFailure]; cancelling the coroutine stops the transfer and keeps the
 * partial for the next start.
 */
class FileTransfer(
    private val http: OkHttpClient,
    private val politeness: Politeness = Politeness(),
    private val sleep: suspend (Long) -> Unit = { delay(it) },
    private val usableSpace: (File) -> Long = { it.usableSpace },
    private val openOutput: (File, Boolean) -> OutputStream = { f, append -> FileOutputStream(f, append) },
    private val now: () -> Long = System::currentTimeMillis,
) {
    /** What one request came to, short of a [DownloadFailure]. */
    private sealed interface Attempt {
        data class Finished(val local: LocalFile) : Attempt
        data class Busy(val retryAfterMs: Long?) : Attempt
        data class Interrupted(val cause: IOException) : Attempt

        /** The answer to a resumed request does not fit the partial: drop it and start the file again. */
        data object StartOver : Attempt
    }

    /** The validators of the bytes in a partial file, and what they were fetched as. */
    private data class Meta(val url: String, val sha1: String, val etag: String?, val lastModified: String?, val total: Long? = null) {
        /** `If-Range` needs a strong validator: a weak ETag is not one, so Last-Modified stands in. */
        val validator: String? get() = etag?.takeUnless { it.startsWith("W/") } ?: lastModified

        fun write(f: File) {
            val p = Properties()
            p["url"] = url
            p["sha1"] = sha1
            etag?.let { p["etag"] = it }
            lastModified?.let { p["lastModified"] = it }
            total?.let { p["total"] = it.toString() }
            f.outputStream().use { p.store(it, null) }
        }

        companion object {
            fun read(f: File): Meta? {
                if (!f.isFile) return null
                val p = Properties()
                runCatching { f.inputStream().use { p.load(it) } }.getOrElse { return null }
                return Meta(
                    p.getProperty("url") ?: return null, p.getProperty("sha1") ?: return null, p.getProperty("etag"), p.getProperty("lastModified"),
                    p.getProperty("total")?.toLongOrNull(),
                )
            }
        }
    }

    /**
     * Fetches file [file] of the recording, unless an earlier attempt left part of it, in which case
     * it continues. [progress] gets the number of the file's bytes on the phone.
     */
    suspend fun fetch(pack: Pack, file: RemoteFile, store: AudioStore, progress: (Long) -> Unit = {}): LocalFile {
        val layout = DownloadTarget.layout(pack)
        if (file.index !in layout.files.indices) throw DownloadFailure.NotTheAudio(file.index, FileFit.NotInPack)
        val files = layout.files.map { if (it.index == file.index) it.copy(url = file.url) else it }
        return fetch(layout.copy(files = files), file.index, store, progress)
    }

    /**
     * Fetches file [index] of [target], or continues it when an earlier attempt left part of it.
     * Before a broken connection is tried again, [mayGoOn] is asked whether the network the phone
     * has now may be used (the mobile-data rule); if not, [NetworkWithheld] is thrown, the partial kept.
     */
    suspend fun fetch(target: DownloadTarget, index: Int, store: AudioStore, progress: (Long) -> Unit = {}, mayGoOn: () -> Boolean = { true }): LocalFile {
        val expected = target.files.getOrNull(index) ?: throw DownloadFailure.NotTheAudio(index, FileFit.NotInPack)
        // Targets refuse such an address before (DownloadTarget); the HTTP client is never given one.
        if (!io.github.andrepaim.libretto.playback.StreamAddress.isWeb(expected.url)) throw DownloadFailure.Unavailable(index, 0)
        try {
            withContext(Dispatchers.IO) { store.prepare(target) }
        } catch (e: IOException) {
            throw DownloadFailure.Storage(index, noSpace = false, neededBytes = expected.size ?: 0, cause = e)
        }
        var busy = 0
        var broken = 0
        var restarts = 0
        while (true) {
            coroutineContext.ensureActive()
            val attempt = withContext(Dispatchers.IO) { attempt(target, expected, store, progress) }
            when (attempt) {
                is Attempt.Finished -> return attempt.local
                is Attempt.Busy -> {
                    val asked = attempt.retryAfterMs
                    if (asked != null && asked > politeness.maxWaitMs) throw DownloadFailure.ArchiveBusy(index, asked)
                    val wait = asked ?: politeness.busyBackoffMs.getOrNull(busy)
                    busy++
                    if (busy > politeness.busyBackoffMs.size || wait == null) throw DownloadFailure.ArchiveBusy(index, asked)
                    sleep(wait)
                }
                is Attempt.Interrupted -> {
                    val wait = politeness.networkBackoffMs.getOrNull(broken) ?: throw DownloadFailure.Network(index, attempt.cause)
                    broken++
                    sleep(wait)
                    // The connection broke when the phone changed networks, perhaps to one this file may not use.
                    if (!mayGoOn()) throw NetworkWithheld(index)
                }
                Attempt.StartOver -> {
                    store.partial(target, index).delete()
                    store.partialMeta(target, index).delete()
                    if (++restarts > politeness.maxRestarts) {
                        throw DownloadFailure.Network(index, IOException("the server's answers to a resumed download did not fit together"))
                    }
                }
            }
        }
    }

    /** One request, on an IO thread. Cancelling the coroutine cancels the call, which ends a blocked read. */
    private suspend fun attempt(target: DownloadTarget, expected: TargetFile, store: AudioStore, progress: (Long) -> Unit): Attempt {
        val index = expected.index
        val part = store.partial(target, index)
        val metaFile = store.partialMeta(target, index)
        val partLength = if (part.isFile) part.length() else 0L
        val meta = Meta.read(metaFile)?.takeIf {
            val total = expected.size ?: it.total ?: Long.MAX_VALUE
            it.url == expected.url && it.sha1 == (expected.sha1 ?: "") && it.validator != null && partLength in 1 until total
        }
        if (meta == null) {
            part.delete()
            metaFile.delete()
        }
        val offset = if (meta != null) partLength else 0L
        val known = expected.size ?: meta?.total
        if (known != null) {
            val needed = known - offset + politeness.spaceMarginBytes
            if (usableSpace(store.dir(target)) < needed) throw DownloadFailure.Storage(index, noSpace = true, neededBytes = needed)
        }

        // An address isWeb accepts but the HTTP client cannot parse (a space in the host) cannot be fetched.
        val url = expected.url.toHttpUrlOrNull() ?: throw DownloadFailure.Unavailable(index, 0)
        val request = Request.Builder().url(url).header("Accept-Encoding", "identity").apply {
            if (meta != null) {
                header("Range", "bytes=$offset-")
                header("If-Range", meta.validator!!)
            }
        }.build()
        val call = http.newCall(request)
        return cancellable(call) {
            try {
                call.execute().use { response -> answer(response, target, expected, store, meta, offset, progress, call) }
            } catch (e: UnknownServiceException) {
                // Android refuses plain HTTP to this host: trying again cannot help.
                throw DownloadFailure.Unavailable(index, 0)
            } catch (e: IOException) {
                if (call.isCanceled()) throw CancellationException("the download was stopped").apply { initCause(e) }
                Attempt.Interrupted(e)
            }
        }
    }

    private fun answer(
        response: Response, target: DownloadTarget, expected: TargetFile, store: AudioStore,
        meta: Meta?, offset: Long, progress: (Long) -> Unit, call: Call,
    ): Attempt {
        val index = expected.index
        val part = store.partial(target, index)
        val metaFile = store.partialMeta(target, index)
        val code = response.code
        when {
            code == 429 || code in 500..599 -> return Attempt.Busy(retryAfter(response.header("Retry-After")))
            code == 416 -> return Attempt.StartOver
            code != 200 && code != 206 -> {
                if (code !in 200..299) throw DownloadFailure.Unavailable(index, code)
                return Attempt.Interrupted(IOException("unexpected HTTP $code"))
            }
        }
        if (response.header("Content-Type")?.startsWith("text/html", ignoreCase = true) == true) {
            return Attempt.Interrupted(IOException("the network answered with a web page instead of the audio (a Wi-Fi sign-in page?)"))
        }
        val body = response.body ?: return Attempt.Interrupted(IOException("empty answer"))
        val etag = response.header("ETag")
        val lastModified = response.header("Last-Modified")
        val append = code == 206
        // The size the file must have: the target's, else the total first served (a resumed answer must agree with it).
        var size: Long? = expected.size ?: meta?.total
        if (append) {
            if (meta == null) return Attempt.StartOver
            val range = CONTENT_RANGE.matchEntire(response.header("Content-Range") ?: "") ?: return Attempt.StartOver
            val start = range.groupValues[1].toLong()
            val end = range.groupValues[2].toLong()
            val total = range.groupValues[3].toLong()
            // The version is the one If-Range named: its strong ETag, else its Last-Modified (with a
            // weak ETag, that too must not have changed).
            val strong = meta.etag?.takeUnless { it.startsWith("W/") }
            val same = if (strong != null) {
                etag == null || etag == strong
            } else {
                (meta.lastModified == null || lastModified == null || meta.lastModified == lastModified) &&
                    (meta.etag == null || etag == null || meta.etag == etag)
            }
            val length = body.contentLength()
            if (start != offset || (size != null && total != size) || end != total - 1 || !same || (length >= 0 && length != end - start + 1)) return Attempt.StartOver
            size = total
        } else {
            val total = body.contentLength()
            size = expected.size ?: total.takeIf { it >= 0 }
            if (total >= 0) {
                notTheAudioIf(target, expected, LocalFile("", total), store)
                if (expected.size == null && usableSpace(store.dir(target)) < total + politeness.spaceMarginBytes) {
                    throw DownloadFailure.Storage(index, noSpace = true, neededBytes = total + politeness.spaceMarginBytes)
                }
            }
            try {
                // The bytes of an earlier version go before the new version's validators are written:
                // killed in between, the next start finds no partial to continue, never old bytes
                // labelled as the new version.
                if (part.exists() && !part.delete()) throw IOException("the earlier partial file could not be deleted")
                Meta(expected.url, expected.sha1 ?: "", etag, lastModified, size).write(metaFile)
            } catch (e: IOException) {
                throw DownloadFailure.Storage(index, noSpace = isNoSpace(e), neededBytes = size ?: 0, cause = e)
            }
        }

        val sink = Checksums.Sink()
        var bytes = 0L
        val buffer = ByteArray(64 * 1024)
        if (append) {
            // The digest cannot outlive the process, so the partial's bytes are read into it again.
            part.inputStream().use { input ->
                while (bytes < offset) {
                    val n = input.read(buffer, 0, minOf(buffer.size.toLong(), offset - bytes).toInt())
                    if (n < 0) return Attempt.StartOver
                    sink.update(buffer, 0, n)
                    bytes += n
                }
            }
        }
        progress(bytes)
        val output = try {
            openOutput(part, append)
        } catch (e: IOException) {
            throw DownloadFailure.Storage(index, noSpace = isNoSpace(e), neededBytes = (size ?: bytes) - bytes, cause = e)
        }
        output.use { out ->
            body.byteStream().use { input ->
                while (true) {
                    val n = try {
                        input.read(buffer)
                    } catch (e: IOException) {
                        if (call.isCanceled()) throw CancellationException("the download was stopped").apply { initCause(e) }
                        return Attempt.Interrupted(e)
                    }
                    if (n < 0) break
                    if (expected.size != null && bytes + n > expected.size) {
                        out.close()
                        notTheAudioIf(target, expected, LocalFile("", bytes + n), store)
                    }
                    try {
                        out.write(buffer, 0, n)
                    } catch (e: IOException) {
                        throw DownloadFailure.Storage(index, noSpace = isNoSpace(e), neededBytes = (size ?: bytes) - bytes, cause = e)
                    }
                    sink.update(buffer, 0, n)
                    bytes += n
                    progress(bytes)
                }
            }
            try {
                out.flush()
                (out as? FileOutputStream)?.fd?.sync()
            } catch (e: IOException) {
                throw DownloadFailure.Storage(index, noSpace = isNoSpace(e), neededBytes = (size ?: bytes) - bytes, cause = e)
            }
        }
        val local = LocalFile.of(sink.finish())
        // Without a known size, a body shorter than the total served is a broken connection, not a file.
        if (expected.size == null && size != null && local.size != size) return Attempt.Interrupted(IOException("the answer ended after ${local.size} of $size bytes"))
        notTheAudioIf(target, expected, local, store)
        try {
            store.promote(target, index)
        } catch (e: IOException) {
            throw DownloadFailure.Storage(index, noSpace = isNoSpace(e), neededBytes = 0, cause = e)
        }
        runCatching { store.remember(target, index, local) }
        metaFile.delete()
        return Attempt.Finished(local)
    }

    /**
     * Throws [DownloadFailure.NotTheAudio], deleting the partial, unless [local] is the file
     * expected. With an empty checksum only the size is compared, which [TargetFile.check] does first.
     */
    private fun notTheAudioIf(target: DownloadTarget, expected: TargetFile, local: LocalFile, store: AudioStore) {
        val fit = expected.check(local)
        if (!fit.linked) {
            store.partial(target, expected.index).delete()
            store.partialMeta(target, expected.index).delete()
            throw DownloadFailure.NotTheAudio(expected.index, fit)
        }
    }

    /** `Retry-After` in seconds or as an HTTP date, in milliseconds from now. */
    private fun retryAfter(value: String?): Long? {
        val v = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        v.toLongOrNull()?.let { return (it * 1000).coerceAtLeast(0) }
        return runCatching { ZonedDateTime.parse(v, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() - now() }
            .getOrNull()?.coerceAtLeast(0)
    }

    /**
     * Runs the blocking [block] on an IO thread; if the coroutine is cancelled meanwhile, the call is
     * cancelled, which makes a read blocked on the socket fail at once, and the cancellation goes on.
     */
    private suspend fun <T> cancellable(call: Call, block: () -> T): T = coroutineScope {
        val work = async(Dispatchers.IO) { block() }
        try {
            work.await()
        } catch (e: CancellationException) {
            call.cancel()
            throw e
        }
    }

    private fun isNoSpace(e: IOException): Boolean {
        val m = e.message ?: return false
        return "ENOSPC" in m || "No space left" in m
    }

    private companion object {
        val CONTENT_RANGE = Regex("bytes (\\d+)-(\\d+)/(\\d+)")
    }
}

/** The network the phone has now may not be used for file [index] (mobile data not allowed): the transfer stopped, its partial kept. */
class NetworkWithheld(val index: Int) : Exception("file $index: the network now may not be used")
