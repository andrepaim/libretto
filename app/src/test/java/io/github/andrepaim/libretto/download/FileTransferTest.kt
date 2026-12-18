package io.github.andrepaim.libretto.download

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import libretto.core.Checksums
import libretto.core.FileFit
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream

/** One file, against a local server: every way the transfer can end. */
class FileTransferTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var archive: TestArchive
    private lateinit var store: AudioStore
    private val waits = mutableListOf<Long>()
    private val pack = Fixtures.pack()

    @Before
    fun setUp() {
        archive = TestArchive()
        archive.put("/a.mp3", Fixtures.first, etag = "\"e0\"")
        archive.put("/b.mp3", Fixtures.second, etag = "\"e1\"")
        store = AudioStore(tmp.newFolder("audio"))
    }

    @After
    fun tearDown() = archive.close()

    private fun transfer(
        usableSpace: (File) -> Long = { it.usableSpace },
        openOutput: (File, Boolean) -> OutputStream = { f, append -> FileOutputStream(f, append) },
        politeness: Politeness = Politeness(),
    ) = FileTransfer(LibrettoHttp.client("9.9.9-test"), politeness, sleep = { waits += it }, usableSpace = usableSpace, openOutput = openOutput)

    private fun remote(index: Int = 0, path: String = if (index == 0) "/a.mp3" else "/b.mp3"): RemoteFile =
        RecordingList.parse(Fixtures.recordingJson(listOf(archive.url(path), archive.url(path)))).files[index]

    private fun fetch(t: FileTransfer = transfer(), file: RemoteFile = remote()) = runBlocking { t.fetch(pack, file, store) }

    private inline fun <reified T : DownloadFailure> fails(block: () -> Unit): T {
        try {
            block()
        } catch (e: DownloadFailure) {
            if (e is T) return e
            throw AssertionError("expected ${T::class.simpleName}, got $e", e)
        }
        fail("expected ${T::class.simpleName}, the download succeeded")
        throw AssertionError()
    }

    private fun nothingLeftFor(index: Int) {
        assertFalse("final file", store.file(pack, index).exists())
        assertFalse("partial file", store.partial(pack, index).exists())
        assertFalse("partial's validators", store.partialMeta(pack, index).exists())
    }

    @Test
    fun `a clean download is verified and only then given its final name`() {
        val progress = mutableListOf<Long>()
        val local = runBlocking { transfer().fetch(pack, remote(), store) { progress += it } }
        assertEquals(Checksums.sha1Hex(Fixtures.first), local.sha1)
        assertEquals(Fixtures.first.size.toLong(), local.size)
        assertArrayEquals(Fixtures.first, store.file(pack, 0).readBytes())
        assertFalse(store.partial(pack, 0).exists())
        assertFalse(store.partialMeta(pack, 0).exists())
        assertEquals(Fixtures.first.size.toLong(), progress.last())
        assertTrue("progress only grows", progress.zipWithNext().all { (a, b) -> b >= a })
        assertEquals(1, archive.requests.size)
        assertNull(archive.requests[0].getHeader("Range"))
    }

    @Test
    fun `requests name the app and its version, ask for the bytes as they are, and nothing personal`() {
        fetch()
        val r = archive.requests.single()
        assertEquals("Libretto/9.9.9-test (Android)", r.getHeader("User-Agent"))
        assertEquals("identity", r.getHeader("Accept-Encoding"))
        assertNull(r.getHeader("Cookie"))
        assertNull(r.getHeader("Authorization"))
    }

    @Test
    fun `bytes of the right size but another checksum are not the audio, and are deleted`() {
        archive.put("/a.mp3", Fixtures.bytes(99, Fixtures.first.size))
        val e = fails<DownloadFailure.NotTheAudio> { fetch() }
        assertEquals(0, e.index)
        assertTrue(e.fit is FileFit.ChecksumDiffers)
        nothingLeftFor(0)
    }

    @Test
    fun `a file of another size is not the audio, found out from the length before the body`() {
        archive.put("/a.mp3", Fixtures.bytes(1, Fixtures.first.size + 500))
        val e = fails<DownloadFailure.NotTheAudio> { fetch() }
        assertEquals(FileFit.SizeDiffers(Fixtures.first.size.toLong(), Fixtures.first.size + 500L), e.fit)
        nothingLeftFor(0)
    }

    @Test
    fun `a longer file sent without a length is stopped once it passes the pack's size`() {
        archive.sendLength = false
        archive.put("/a.mp3", Fixtures.bytes(1, Fixtures.first.size * 3))
        val e = fails<DownloadFailure.NotTheAudio> { fetch() }
        assertTrue(e.fit is FileFit.SizeDiffers)
        nothingLeftFor(0)
    }

    @Test
    fun `a shorter file sent without a length is not the audio`() {
        archive.sendLength = false
        archive.put("/a.mp3", Fixtures.first.copyOf(1000))
        val e = fails<DownloadFailure.NotTheAudio> { fetch() }
        assertEquals(FileFit.SizeDiffers(Fixtures.first.size.toLong(), 1000), e.fit)
        nothingLeftFor(0)
    }

    @Test
    fun `a dropped connection resumes with a range tied to the validator, and the checksum covers both halves`() {
        archive.dropOnce += "/a.mp3"
        val local = fetch()
        assertEquals(Checksums.sha1Hex(Fixtures.first), local.sha1)
        assertArrayEquals(Fixtures.first, store.file(pack, 0).readBytes())
        assertEquals(2, archive.requests.size)
        val resumed = archive.requests[1]
        val from = Regex("bytes=(\\d+)-").matchEntire(resumed.getHeader("Range")!!)!!.groupValues[1].toInt()
        assertTrue("resumed part-way: $from", from in 1 until Fixtures.first.size)
        assertEquals("\"e0\"", resumed.getHeader("If-Range"))
        assertEquals(1, waits.size)
    }

    @Test
    fun `without an ETag the resume is tied to Last-Modified`() {
        archive.put("/a.mp3", Fixtures.first, etag = null)
        archive.dropOnce += "/a.mp3"
        fetch()
        assertEquals("Tue, 26 Jul 2016 15:45:28 GMT", archive.requests[1].getHeader("If-Range"))
    }

    @Test
    fun `a weak ETag is not used as a range validator`() {
        archive.put("/a.mp3", Fixtures.first, etag = "W/\"weak\"")
        archive.dropOnce += "/a.mp3"
        fetch()
        assertEquals("Tue, 26 Jul 2016 15:45:28 GMT", archive.requests[1].getHeader("If-Range"))
    }

    @Test
    fun `with no validator at all an interrupted file starts again from its beginning`() {
        archive.put("/a.mp3", Fixtures.first, etag = null).lastModified = null
        archive.dropOnce += "/a.mp3"
        val local = fetch()
        assertEquals(Checksums.sha1Hex(Fixtures.first), local.sha1)
        assertNull(archive.requests[1].getHeader("Range"))
    }

    @Test
    fun `a server that ignores the range sends the whole file again, and the file starts over`() {
        archive.dropOnce += "/a.mp3"
        archive.honourRange = false
        val local = fetch()
        assertEquals(Checksums.sha1Hex(Fixtures.first), local.sha1)
        assertArrayEquals(Fixtures.first, store.file(pack, 0).readBytes())
        assertTrue(archive.requests[1].getHeader("Range") != null)
    }

    @Test
    fun `a file changed between the two halves is never stitched, If-Range gets the new file whole, and it does not verify`() {
        archive.dropOnce += "/a.mp3"
        archive.onRequest = { n -> if (n == 2) archive.put("/a.mp3", Fixtures.bytes(42, Fixtures.first.size), etag = "\"e0-new\"") }
        val e = fails<DownloadFailure.NotTheAudio> { fetch() }
        assertTrue(e.fit is FileFit.ChecksumDiffers)
        assertEquals("\"e0\"", archive.requests[1].getHeader("If-Range"))
        nothingLeftFor(0)
    }

    @Test
    fun `a server that answers a range from a changed file anyway is caught by the ETag and the file starts over`() {
        archive.dropOnce += "/a.mp3"
        archive.honourIfRange = false
        // The archive changes the ETag between the halves, but the bytes are back to the pack's.
        archive.onRequest = { n -> if (n == 2) archive.put("/a.mp3", Fixtures.first, etag = "\"e0-regenerated\"") }
        val local = fetch()
        assertEquals(Checksums.sha1Hex(Fixtures.first), local.sha1)
        assertEquals(3, archive.requests.size)
        assertNull("the third request starts over", archive.requests[2].getHeader("Range"))
    }

    @Test
    fun `a range answered with a Content-Range that does not start at the partial's end starts over`() {
        archive.dropOnce += "/a.mp3"
        archive.rangeOffsetError = 10
        val local = fetch()
        assertEquals(Checksums.sha1Hex(Fixtures.first), local.sha1)
        assertNull(archive.requests.last().getHeader("Range"))
    }

    @Test
    fun `404 says the archive does not have the file, without retrying`() {
        val e = fails<DownloadFailure.Unavailable> { fetch(file = remote(path = "/missing.mp3")) }
        assertEquals(404, e.code)
        assertEquals(1, archive.requests.size)
        assertTrue(waits.isEmpty())
        nothingLeftFor(0)
    }

    @Test
    fun `an address Android refuses as plain HTTP is not available, without retrying`() {
        // A release build refuses cleartext to any host (no network security exception): OkHttp
        // throws UnknownServiceException, which is no broken connection to try again.
        val client = LibrettoHttp.client("9.9.9-test").newBuilder()
            .addInterceptor { throw java.net.UnknownServiceException("CLEARTEXT communication to example.org not permitted by network security policy") }
            .build()
        val e = fails<DownloadFailure.Unavailable> {
            runBlocking { FileTransfer(client, Politeness(), sleep = { waits += it }).fetch(pack, remote(), store) }
        }
        assertEquals(0, e.code)
        assertTrue(waits.isEmpty())
        nothingLeftFor(0)
    }

    @Test
    fun `429 waits as long as Retry-After asks, then continues`() {
        archive.scripted += MockResponse().setResponseCode(429).setHeader("Retry-After", "7")
        val local = fetch()
        assertEquals(Checksums.sha1Hex(Fixtures.first), local.sha1)
        assertEquals(listOf(7_000L), waits)
        assertEquals(2, archive.requests.size)
    }

    @Test
    fun `Retry-After as a date is honoured too`() {
        val inTenSeconds = java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME.format(
            java.time.ZonedDateTime.now(java.time.ZoneOffset.UTC).plusSeconds(10),
        )
        archive.scripted += MockResponse().setResponseCode(503).setHeader("Retry-After", inTenSeconds)
        fetch()
        assertEquals(1, waits.size)
        assertTrue("waited ${waits[0]}", waits[0] in 8_000L..11_000L)
    }

    @Test
    fun `503 without Retry-After backs off, and gives up after a few tries instead of a storm`() {
        repeat(10) { archive.scripted += MockResponse().setResponseCode(503) }
        val e = fails<DownloadFailure.ArchiveBusy> { fetch() }
        val p = Politeness()
        assertEquals(p.busyBackoffMs, waits)
        assertEquals(p.busyBackoffMs.size + 1, archive.requests.size)
        assertNull(e.retryAfterMs)
    }

    @Test
    fun `a Retry-After longer than the patience allowed fails at once, saying how long`() {
        archive.scripted += MockResponse().setResponseCode(429).setHeader("Retry-After", "7200")
        val e = fails<DownloadFailure.ArchiveBusy> { fetch() }
        assertEquals(7_200_000L, e.retryAfterMs)
        assertTrue(waits.isEmpty())
        assertEquals(1, archive.requests.size)
    }

    @Test
    fun `a network that keeps failing gives up after a few spaced tries, keeping the partial`() {
        repeat(10) { archive.dropOnce += "/a.mp3" }
        val e = fails<DownloadFailure.Network> { fetch() }
        assertEquals(Politeness().networkBackoffMs, waits)
        assertTrue(e.cause is IOException)
        assertTrue("the bytes so far are kept to resume", store.partial(pack, 0).length() > 0)
        assertFalse(store.file(pack, 0).exists())
    }

    @Test
    fun `not enough free space fails before any request, saying how much is needed`() {
        val e = fails<DownloadFailure.Storage> { fetch(transfer(usableSpace = { 1000 })) }
        assertTrue(e.noSpace)
        assertTrue(e.neededBytes >= Fixtures.first.size)
        assertTrue(archive.requests.isEmpty())
    }

    @Test
    fun `a disk that fills up while writing is a storage failure, not a network one`() {
        val full = { f: File, append: Boolean ->
            object : FilterOutputStream(FileOutputStream(f, append)) {
                var written = 0
                override fun write(b: ByteArray, off: Int, len: Int) {
                    if (written + len > 10_000) throw IOException("No space left on device")
                    written += len
                    out.write(b, off, len)
                }
            }
        }
        val e = fails<DownloadFailure.Storage> { fetch(transfer(openOutput = full)) }
        assertTrue(e.noSpace)
        assertEquals(1, archive.requests.size)
        assertTrue(waits.isEmpty())
        assertFalse(store.file(pack, 0).exists())
    }

    @Test
    fun `a folder that cannot be written is a storage failure`() {
        val dir = tmp.newFolder("locked")
        assertTrue(dir.setWritable(false))
        try {
            store = AudioStore(File(dir, "audio"))
            val e = fails<DownloadFailure.Storage> { fetch() }
            assertFalse(e.noSpace)
            assertTrue(archive.requests.isEmpty())
        } finally {
            dir.setWritable(true)
        }
    }

    @Test
    fun `killed mid-file, the next start resumes from the partial and the checksum is still right`() {
        archive.slow += "/a.mp3"
        runBlocking {
            val job = async(Dispatchers.IO) { transfer().fetch(pack, remote(), store) }
            withTimeout(10_000) { while (store.partial(pack, 0).length() < 8 * 1024) delay(10) }
            job.cancelAndJoin()
        }
        val kept = store.partial(pack, 0).length()
        assertTrue(kept in 8 * 1024 until Fixtures.first.size)
        assertFalse(store.file(pack, 0).exists())

        archive.slow.clear()
        // A new process: new store and transfer over the same folder.
        store = AudioStore(store.root)
        val local = fetch()
        assertEquals(Checksums.sha1Hex(Fixtures.first), local.sha1)
        assertArrayEquals(Fixtures.first, store.file(pack, 0).readBytes())
        val from = Regex("bytes=(\\d+)-").matchEntire(archive.requests.last().getHeader("Range")!!)!!.groupValues[1].toLong()
        assertTrue("resumed at or before what was kept ($from, $kept)", from in 1..kept)
    }

    @Test
    fun `a partial left for another version of the pack is not resumed`() {
        val part = store.partial(pack, 0)
        part.parentFile!!.mkdirs()
        part.writeBytes(Fixtures.bytes(5, 1000))
        store.partialMeta(pack, 0).writeText("url=${remote().url}\nsha1=0000000000000000000000000000000000000000\netag=\"e0\"\n")
        val local = fetch()
        assertEquals(Checksums.sha1Hex(Fixtures.first), local.sha1)
        assertNull(archive.requests.single().getHeader("Range"))
    }

    @Test
    fun `a partial without its validators is not resumed`() {
        val part = store.partial(pack, 0)
        part.parentFile!!.mkdirs()
        part.writeBytes(Fixtures.first.copyOf(1000))
        fetch()
        assertNull(archive.requests.single().getHeader("Range"))
    }

    @Test
    fun `a redirect to an archive node keeps the range and its validator`() {
        archive.dropOnce += "/a.mp3"
        archive.redirect["/start/a.mp3"] = "/a.mp3"
        val local = fetch(file = remote(path = "/start/a.mp3"))
        assertEquals(Checksums.sha1Hex(Fixtures.first), local.sha1)
        val resumed = archive.requests.last()
        assertEquals("/a.mp3", resumed.path)
        assertTrue(resumed.getHeader("Range") != null)
        assertEquals("\"e0\"", resumed.getHeader("If-Range"))
    }

    @Test
    fun `a web page instead of the audio (a Wi-Fi sign-in page) is a network failure and keeps nothing`() {
        repeat(5) { archive.scripted += MockResponse().setResponseCode(200).setHeader("Content-Type", "text/html").setBody("<html>sign in</html>") }
        fails<DownloadFailure.Network> { fetch() }
        assertFalse(store.file(pack, 0).exists())
    }

    // Review round 1, area A, finding 5: a file of an audio-only recording, whose size the catalog
    // may know but whose checksum it does not, so nothing but HTTP's validators tells two versions apart.
    private val v2 = Fixtures.bytes(42, Fixtures.first.size)
    private fun noChecksum() = DownloadTarget("70009", listOf(TargetFile(0, "a.mp3", archive.url("/a.mp3"), Fixtures.first.size.toLong(), null)))

    @Test
    fun `killed after a new version's validators are written, the old partial is never continued with the new version`() {
        val target = noChecksum()
        archive.dropOnce += "/a.mp3"
        fails<DownloadFailure.Network> { runBlocking { transfer(politeness = Politeness(networkBackoffMs = emptyList())).fetch(target, 0, store) } }
        assertTrue(store.partial(target, 0).length() in 1 until Fixtures.first.size)
        // The archive replaces the file with another version of the same length.
        archive.put("/a.mp3", v2, etag = "\"e0-new\"")
        // The next start: If-Range no longer matches, so the new version comes whole (200); the
        // process is killed just before the partial is truncated for it.
        val killed = transfer(openOutput = { f, append -> if (!append) throw IllegalStateException("killed") else FileOutputStream(f, append) })
        runCatching { runBlocking { killed.fetch(target, 0, store) } }
        // The start after that.
        runCatching { runBlocking { transfer().fetch(target, 0, store) } }
        val f = store.file(target, 0)
        assertTrue("never a file made of two versions", !f.exists() || f.readBytes().contentEquals(v2) || f.readBytes().contentEquals(Fixtures.first))
    }

    @Test
    fun `with a weak ETag, a range answered from a file whose date changed is not stitched`() {
        val target = noChecksum()
        val entry = archive.put("/a.mp3", Fixtures.first, etag = "W/\"weak\"")
        archive.dropOnce += "/a.mp3"
        archive.honourIfRange = false // a server or cache that answers the range anyway
        archive.onRequest = { n ->
            if (n == 2) {
                entry.bytes = v2
                entry.lastModified = "Wed, 27 Jul 2016 10:00:00 GMT" // the validator If-Range was sent with
            }
        }
        runCatching { runBlocking { transfer().fetch(target, 0, store) } }
        assertEquals("Tue, 26 Jul 2016 15:45:28 GMT", archive.requests[1].getHeader("If-Range"))
        val f = store.file(target, 0)
        assertTrue("never a file made of two versions", !f.exists() || f.readBytes().contentEquals(v2) || f.readBytes().contentEquals(Fixtures.first))
    }
}
