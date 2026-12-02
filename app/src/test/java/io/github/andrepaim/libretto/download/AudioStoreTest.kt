package io.github.andrepaim.libretto.download

import libretto.core.Checksums
import libretto.core.FileFit
import libretto.core.Fit
import libretto.core.LocalFile
import libretto.core.PackFit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AudioStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private val pack = Fixtures.pack()
    private var hashes = 0
    private val counting: (File) -> Checksums.Digest = { f -> hashes++; f.inputStream().use { Checksums.digest(it) } }

    private fun place(store: AudioStore, index: Int, bytes: ByteArray) {
        store.file(pack, index).parentFile!!.mkdirs()
        store.file(pack, index).writeBytes(bytes)
        store.remember(pack, index, LocalFile(Checksums.sha1Hex(bytes), bytes.size.toLong()))
    }

    @Test
    fun `nothing on the phone`() {
        val store = AudioStore(File(tmp.root, "audio"), counting)
        assertEquals(listOf(OnPhone.Absent, OnPhone.Absent), store.inventory(pack))
        assertEquals(listOf(null, null), store.facts(pack))
        assertEquals(PackFit.Verdict.FITS, Fit.recording(pack, "90001", store.facts(pack)).verdict)
    }

    @Test
    fun `a verified file is known at the next start without reading its bytes again`() {
        val dir = tmp.newFolder("audio")
        place(AudioStore(dir), 0, Fixtures.first)
        val store = AudioStore(dir, counting)
        val inv = store.inventory(pack)
        assertEquals(OnPhone.Present(LocalFile(Checksums.sha1Hex(Fixtures.first), Fixtures.first.size.toLong()), FileFit.Linked), inv[0])
        assertEquals(OnPhone.Absent, inv[1])
        assertEquals(0, hashes)
        val fit = Fit.recording(pack, "90001", store.facts(pack))
        assertEquals(PackFit.Verdict.FITS, fit.verdict)
        assertEquals(setOf(0), fit.linked)
    }

    @Test
    fun `a verified file whose bytes were later altered is read again and reported changed`() {
        val dir = tmp.newFolder("audio")
        place(AudioStore(dir), 0, Fixtures.first)
        place(AudioStore(dir), 1, Fixtures.second)
        val f = AudioStore(dir).file(pack, 0)
        val altered = Fixtures.first.copyOf().also { it[100] = (it[100] + 1).toByte() }
        val time = f.lastModified()
        f.writeBytes(altered)
        f.setLastModified(time + 5_000)

        val store = AudioStore(dir, counting)
        val inv = store.inventory(pack)
        val present = inv[0] as OnPhone.Present
        assertTrue(present.fit is FileFit.ChecksumDiffers)
        assertEquals(1, hashes)
        val fit = Fit.recording(pack, "90001", store.facts(pack))
        assertEquals(PackFit.Verdict.PARTLY, fit.verdict)
        assertEquals(listOf(0), fit.changed)

        // What was read is remembered too: the next start does not read it again, and still says changed.
        val again = AudioStore(dir, counting).inventory(pack)
        assertEquals(1, hashes)
        assertTrue((again[0] as OnPhone.Present).fit is FileFit.ChecksumDiffers)
    }

    @Test
    fun `a file of another size is read again whatever its time`() {
        val dir = tmp.newFolder("audio")
        place(AudioStore(dir), 0, Fixtures.first)
        val f = AudioStore(dir).file(pack, 0)
        val time = f.lastModified()
        f.writeBytes(Fixtures.first.copyOf(100))
        f.setLastModified(time)
        val inv = AudioStore(dir, counting).inventory(pack)
        assertEquals(1, hashes)
        assertEquals(FileFit.SizeDiffers(Fixtures.first.size.toLong(), 100), (inv[0] as OnPhone.Present).fit)
    }

    @Test
    fun `a final file that was never remembered (killed after the move) is read once`() {
        val dir = tmp.newFolder("audio")
        val store = AudioStore(dir, counting)
        store.file(pack, 0).parentFile!!.mkdirs()
        store.file(pack, 0).writeBytes(Fixtures.first)
        assertEquals(FileFit.Linked, (store.inventory(pack)[0] as OnPhone.Present).fit)
        assertEquals(1, hashes)
        AudioStore(dir, counting).inventory(pack)
        assertEquals(1, hashes)
    }

    @Test
    fun `a damaged record is ignored and the files are read again`() {
        val dir = tmp.newFolder("audio")
        place(AudioStore(dir), 0, Fixtures.first)
        AudioStore(dir).recordFile(pack).writeText("\u0000garbage\nmore\tgarbage")
        assertEquals(FileFit.Linked, (AudioStore(dir, counting).inventory(pack)[0] as OnPhone.Present).fit)
        assertEquals(1, hashes)
    }

    @Test
    fun `a partial file is reported with its length and never as present`() {
        val store = AudioStore(tmp.newFolder("audio"))
        store.partial(pack, 1).parentFile!!.mkdirs()
        store.partial(pack, 1).writeBytes(ByteArray(1234))
        assertEquals(OnPhone.Partial(1234), store.inventory(pack)[1])
        assertEquals(listOf(null, null), store.facts(pack))
    }

    @Test
    fun `deleting the audio removes the files, the partials and what was remembered`() {
        val dir = tmp.newFolder("audio")
        val store = AudioStore(dir)
        place(store, 0, Fixtures.first)
        store.partial(pack, 1).writeBytes(ByteArray(10))
        store.partialMeta(pack, 1).writeText("url=x\n")
        store.deleteAll(pack)
        assertEquals(listOf(OnPhone.Absent, OnPhone.Absent), store.inventory(pack))
        assertTrue(dir.listFiles().isNullOrEmpty())
    }

    @Test
    fun `file names stay inside the folder whatever the list calls them`() {
        val store = AudioStore(tmp.newFolder("audio"))
        val name = store.fileName(3, "../../etc/passwd")
        assertFalse(name.contains('/'))
        assertFalse(name.startsWith("."))
        assertEquals("003-lantern_01_example_64kb.mp3", store.fileName(3, "lantern_01_example_64kb.mp3"))
        assertNotEquals(store.fileName(0, "a b.mp3"), store.fileName(1, "a b.mp3"))
    }
}
