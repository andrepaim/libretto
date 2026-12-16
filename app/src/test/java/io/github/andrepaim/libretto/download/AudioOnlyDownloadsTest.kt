package io.github.andrepaim.libretto.download

import io.github.andrepaim.libretto.data.DownloadState
import io.github.andrepaim.libretto.data.PartStatus
import io.github.andrepaim.libretto.recordings.PartInfo
import io.github.andrepaim.libretto.recordings.RecordingInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import libretto.core.Checksums
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * A recording with no prepared edition, described as the catalog will describe it: its parts with
 * their addresses and lengths, and a size and checksum only where the catalog knows them. Against a
 * local server; nothing reaches the network.
 */
class AudioOnlyDownloadsTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var archive: TestArchive
    private lateinit var root: File
    private val scopes = mutableListOf<CoroutineScope>()
    private val one = Fixtures.bytes(11, 30 * 1024 + 5)
    private val two = Fixtures.bytes(12, 12 * 1024 + 1)

    @Before fun setUp() {
        archive = TestArchive()
        archive.put("/one.mp3", one, etag = "\"o1\"")
        archive.put("/two.mp3", two, etag = "\"o2\"")
        root = File(tmp.root, "audio")
    }

    @After fun tearDown() {
        scopes.forEach { it.cancel() }
        archive.close()
    }

    /** Part 1 with its size and checksum, part 2 with neither, as a catalog that lacks them would give it. */
    private fun info(sha1One: String? = Checksums.sha1Hex(one)) = RecordingInfo(
        id = "70001", title = "Short Pieces", authors = listOf("An Author"), readers = listOf("A Reader"),
        parts = listOf(
            PartInfo("one.mp3", "Part One", archive.url("/one.mp3"), 60_000, one.size.toLong(), sha1One),
            PartInfo("two.mp3", "Part Two", archive.url("/two.mp3"), 30_000, null, null),
        ),
    )

    private fun downloads(info: RecordingInfo = info()): AudioDownloads {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it }
        return AudioDownloads(
            source = { RecordingSource.of(info) },
            store = AudioStore(root),
            transfer = FileTransfer(LibrettoHttp.client("test"), sleep = {}),
            network = { NetworkAccess(blocked = false, metered = false) },
            answers = MobileDataAnswers(File(tmp.root, "answers.properties")),
            scope = scope,
        )
    }

    private fun AudioDownloads.await(predicate: (DownloadState) -> Boolean): DownloadState =
        runBlocking { withTimeout(10_000) { state.first(predicate) } }

    private fun AudioDownloads.settled(): BookDownload =
        runBlocking { withTimeoutOrNull(10_000) { detail.first { !it.checking && !it.running } } } ?: error("not settled: ${detail.value}")

    @Test fun installingAPackRechecksTheAudioAlreadyOnTheShelf() = runBlocking {
        val d = downloads()
        d.settled()
        d.start(emptyList())
        d.await { it == DownloadState.Downloaded }
        val requests = archive.requests.size
        d.upgrade(RecordingSource.of(info(sha1One = "a".repeat(40))))
        withTimeout(10_000) { d.detail.first { it.files.firstOrNull()?.state == FileState.CHANGED } }
        assertEquals(requests, archive.requests.size)
        assertEquals(listOf(null, Checksums.sha1Hex(two)), d.verifiedFiles().map { it?.readBytes()?.let(Checksums::sha1Hex) })
    }

    @Test fun anAudioOnlyRecordingDownloadsAndAPartOfUnknownSizeAndChecksumIsKeptWithTheChecksumOfItsBytes() {
        val d = downloads()
        d.settled()
        d.start(emptyList())
        d.await { it == DownloadState.Downloaded }
        assertArrayEquals(two, File(root, "70001/001-two.mp3").readBytes())
        assertEquals(listOf(PartStatus.VERIFIED, PartStatus.VERIFIED), d.parts.value.map { it.status })
        // The size learned from the bytes now counts, and the checksum of the bytes is what the phone has.
        assertEquals(two.size.toLong(), d.parts.value[1].sizeBytes)
        assertEquals(Checksums.sha1Hex(two), d.onPhone.value[1]?.sha1)
        // At the next start the files are found again without a request.
        val before = archive.requests.size
        assertEquals(DownloadState.Downloaded, downloads().await { it == DownloadState.Downloaded })
        assertEquals(before, archive.requests.size)
    }

    @Test fun aPartWhoseChecksumTheCatalogKnowsIsRefusedWhenTheBytesDiffer() {
        val d = downloads(info(sha1One = "0".repeat(40)))
        d.settled()
        d.start(emptyList())
        d.await { it is DownloadState.Partly }
        val end = d.settled()
        assertEquals(PartStatus.NOT_THE_AUDIO, end.files[0].state)
        assertEquals(PartStatus.VERIFIED, end.files[1].state)
        assertFalse(File(root, "70001/000-one.mp3").exists())
    }

    @Test fun aFileOfUnknownChecksumChangedOnThePhoneIsFoundOut() {
        val d = downloads()
        d.settled()
        d.start(emptyList())
        d.await { it == DownloadState.Downloaded }
        val f = File(root, "70001/001-two.mp3")
        f.writeBytes(two.copyOf().also { it[100] = (it[100] + 1).toByte() })
        f.setLastModified(f.lastModified() + 5_000)
        val again = downloads().settled()
        assertEquals(PartStatus.CHANGED, again.files[1].state)
    }

    @Test fun aPartOfUnknownSizeResumesAfterABrokenConnection() {
        archive.dropOnce += "/two.mp3"
        val d = downloads()
        d.settled()
        d.start(emptyList())
        d.await { it == DownloadState.Downloaded }
        assertArrayEquals(two, File(root, "70001/001-two.mp3").readBytes())
        val ranged = archive.requests.filter { it.path == "/two.mp3" }.mapNotNull { it.getHeader("Range") }
        assertTrue("the second request continued the first: $ranged", ranged.isNotEmpty())
    }

    @Test fun cancelKeepsThePartsAlreadyDownloadedAndCheckedAndDeletesThePartUnderWay() {
        archive.slow += "/two.mp3"
        val d = downloads()
        d.settled()
        d.start(emptyList())
        runBlocking { withTimeout(10_000) { d.detail.first { it.files.getOrNull(1)?.let { f -> f.state == PartStatus.DOWNLOADING && f.bytesOnPhone > 0 } == true } } }
        runBlocking { d.cancel() }
        val after = d.settled()
        assertEquals(PartStatus.VERIFIED, after.files[0].state)
        assertEquals(PartStatus.NOT_DOWNLOADED, after.files[1].state)
        assertTrue(File(root, "70001/000-one.mp3").isFile)
        assertFalse(File(root, "70001/001-two.mp3.part").exists())
        assertEquals(one.size.toLong(), after.bytesOnPhone)
        assertTrue(d.state.value is DownloadState.Partly)
    }
}
