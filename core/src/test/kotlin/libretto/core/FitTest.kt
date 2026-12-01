package libretto.core

import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FitTest {
    private val pack = Fixtures.validPack()
    private val a = LocalFile("1".repeat(40), 480_000)
    private val b = LocalFile("2".repeat(40), 400_000)
    private val n = LocalFile("3".repeat(40), 160_000)

    @Test
    fun aDownloadedFileWithThePacksChecksumIsLinked() {
        assertEquals(FileFit.Linked, Fit.file(pack, 0, a))
        assertTrue(Fit.file(pack, 0, a).linked)
    }

    @Test
    fun anotherChecksumOrSizeIsNotLinked() {
        assertEquals(FileFit.ChecksumDiffers("1".repeat(40), "f".repeat(40)), Fit.file(pack, 0, LocalFile("f".repeat(40), 480_000)))
        assertEquals(FileFit.SizeDiffers(480_000, 479_999), Fit.file(pack, 0, LocalFile("1".repeat(40), 479_999)))
        assertFalse(Fit.file(pack, 0, LocalFile("1".repeat(39) + "2", 480_000)).linked)
        assertEquals(FileFit.NotInPack, Fit.file(pack, 3, a))
    }

    @Test
    fun theWholePackFitsWhenTheRecordingIsItsOwnAndTheFilesMatch() {
        val fit = Fit.recording(pack, "9001", listOf(a, b, n))
        assertEquals(PackFit.Verdict.FITS, fit.verdict)
        assertEquals(setOf(0, 1, 2), fit.linked)
        // Files not downloaded yet are neither linked nor held against the pack.
        val partial = Fit.recording(pack, "9001", listOf(a, null, null))
        assertEquals(PackFit.Verdict.FITS, partial.verdict)
        assertEquals(setOf(0), partial.linked)
    }

    @Test
    fun oneChangedFileLeavesThePackForTheOthers() {
        val fit = Fit.recording(pack, "9001", listOf(a, LocalFile("9".repeat(40), 400_000), n))
        assertEquals(PackFit.Verdict.PARTLY, fit.verdict)
        assertEquals(setOf(0, 2), fit.linked)
        assertEquals(listOf(1), fit.changed)
    }

    @Test
    fun aPackThatDoesNotFitTheAudioIsRefused() {
        assertEquals(listOf(PackFit.Reason.OTHER_RECORDING), Fit.recording(pack, "9002", listOf(a, b, n)).reasons)
        assertEquals(listOf(PackFit.Reason.FILE_COUNT), Fit.recording(pack, "9001", listOf(a, b)).reasons)
        val none = Fit.recording(pack, "9001", listOf(LocalFile("9".repeat(40), 1), LocalFile("8".repeat(40), 1), null))
        assertEquals(PackFit.Verdict.DOES_NOT_FIT, none.verdict)
        assertEquals(listOf(PackFit.Reason.NO_FILE_MATCHES), none.reasons)
        assertTrue(none.linked.isEmpty())
    }

    @Test
    fun theFactsOfADownloadComeFromTheStreamingChecksum() {
        val bytes = "not really an mp3".toByteArray()
        val local = LocalFile.of(Checksums.digest(ByteArrayInputStream(bytes)))
        assertEquals(LocalFile(Checksums.sha1Hex(bytes), bytes.size.toLong()), local)
    }
}
