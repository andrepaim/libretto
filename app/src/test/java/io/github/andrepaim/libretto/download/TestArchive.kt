package io.github.andrepaim.libretto.download

import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/**
 * A local stand-in for the Internet Archive's download server: it serves files with an ETag and a
 * Last-Modified date, honours `Range` with `If-Range` as HTTP says, and can be told to misbehave.
 * It runs on the loopback interface only; nothing reaches the network.
 */
class TestArchive : Dispatcher() {
    class Entry(@Volatile var bytes: ByteArray, @Volatile var etag: String?, @Volatile var lastModified: String? = "Tue, 26 Jul 2016 15:45:28 GMT")

    val server = MockWebServer().also { it.dispatcher = this }
    private val files = ConcurrentHashMap<String, Entry>()

    /** Every request, in the order it arrived. */
    val requests = CopyOnWriteArrayList<RecordedRequest>()

    /** Answers served before any file, one per request, whatever is asked. */
    val scripted = ConcurrentLinkedQueue<MockResponse>()

    /** Paths whose next answer closes the connection half-way through the body; a path listed n times drops n answers. */
    val dropOnce: MutableList<String> = CopyOnWriteArrayList()

    /** Paths answered with a redirect to another path, as archive.org sends a download to one of its nodes. */
    val redirect: MutableMap<String, String> = ConcurrentHashMap()

    /** Paths whose body is sent slowly (1 KiB every 20 ms), so a test can stop the app mid-file. */
    val slow: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Called with the request's number (1 for the first) before it is answered, to change a file between requests. */
    @Volatile var onRequest: (Int) -> Unit = {}

    /** Added to the start a 206 answer names in Content-Range, to imitate a server that gets it wrong. */
    @Volatile var rangeOffsetError = 0

    /** False: every request gets the whole file with 200, as a server without range support. */
    @Volatile var honourRange = true

    /** False: a range is served from the current file even when `If-Range` names another version. */
    @Volatile var honourIfRange = true

    /** False: the body is sent without Content-Length (chunked). */
    @Volatile var sendLength = true

    fun put(path: String, bytes: ByteArray, etag: String? = "\"${path.hashCode()}\""): Entry =
        Entry(bytes, etag).also { files[path] = it }

    fun url(path: String): String = server.url(path).toString()

    fun shutdown() = server.shutdown()

    override fun dispatch(request: RecordedRequest): MockResponse {
        requests += request
        onRequest(requests.size)
        scripted.poll()?.let { return it }
        val path = request.path ?: return MockResponse().setResponseCode(400)
        redirect[path]?.let { return MockResponse().setResponseCode(302).setHeader("Location", it) }
        val entry = files[path] ?: return MockResponse().setResponseCode(404)
        val bytes = entry.bytes
        val validator = entry.etag?.takeUnless { it.startsWith("W/") } ?: entry.lastModified
        val range = request.getHeader("Range")?.let { Regex("bytes=(\\d+)-").matchEntire(it)?.groupValues?.get(1)?.toLong() }
        val ifRange = request.getHeader("If-Range")
        val partial = honourRange && range != null && (ifRange == null || !honourIfRange || ifRange == validator)
        val response = MockResponse()
        entry.etag?.let { response.setHeader("ETag", it) }
        entry.lastModified?.let { response.setHeader("Last-Modified", it) }
        response.setHeader("Accept-Ranges", "bytes")
        response.setHeader("Content-Type", "audio/mpeg")
        val body: ByteArray
        if (partial) {
            val start = range!!
            if (start >= bytes.size) return response.setResponseCode(416).setHeader("Content-Range", "bytes */${bytes.size}")
            body = bytes.copyOfRange(start.toInt(), bytes.size)
            response.setResponseCode(206).setHeader("Content-Range", "bytes ${start + rangeOffsetError}-${bytes.size - 1}/${bytes.size}")
        } else {
            body = bytes
            response.setResponseCode(200)
        }
        if (sendLength) response.setBody(Buffer().write(body)) else response.setChunkedBody(Buffer().write(body), 4096)
        if (dropOnce.remove(path)) response.socketPolicy = SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY
        if (path in slow) response.throttleBody(1024, 20, TimeUnit.MILLISECONDS)
        return response
    }
}
