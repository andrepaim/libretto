package io.github.andrepaim.libretto.download

import libretto.core.PackFit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class RecordingListTest {
    private val urls = listOf("https://example.invalid/a.mp3", "https://example.invalid/b.mp3")

    @Test
    fun `reads each file's address, size, checksum and validators`() {
        val list = RecordingList.parse(Fixtures.recordingJson(urls))
        assertEquals("90001", list.librivoxId)
        assertEquals(2, list.files.size)
        val f = list.files[0]
        assertEquals(0, f.index)
        assertEquals(Fixtures.NAMES[0], f.name)
        assertEquals(urls[0], f.url)
        assertEquals(Fixtures.first.size.toLong(), f.size)
        assertEquals("\"e0\"", f.etag)
        assertEquals("Tue, 26 Jul 2016 15:45:28 GMT", f.lastModified)
    }

    @Test
    fun `the bundled test recording json is read too`() {
        val text = Fixtures::class.java.classLoader!!.getResource("pack/recording.json")!!.readText()
        val list = RecordingList.parse(text)
        assertEquals(listOf("lantern_01_example_64kb.mp3", "lantern_02_example_64kb.mp3"), list.files.map { it.name })
        assertEquals("\"5797-1\"", list.files[0].etag)
        assertNull("a JSON null is no validator, not the word null", list.files[1].etag)
        assertEquals(800000L, list.files[1].size)
    }

    @Test
    fun `a list without files or with a broken entry is refused in words`() {
        for (bad in listOf("{}", """{"librivox_id": 1, "files": []}""", """{"librivox_id": 1, "files": [{"name": "a.mp3"}]}""", "not json")) {
            try {
                RecordingList.parse(bad)
                fail("accepted $bad")
            } catch (e: IllegalArgumentException) {
                assertTrue(e.message!!.isNotBlank())
            }
        }
    }

    @Test
    fun `a partial fetch is refused`() {
        val partial = Fixtures.recordingJson(urls).replace("\"partial\": false", "\"partial\": true")
        try {
            RecordingList.parse(partial)
            fail("accepted a partial list")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("partial"))
        }
    }

    @Test
    fun `the pack is fitted to the list before anything is downloaded`() {
        val pack = Fixtures.pack()
        assertEquals(PackFit.Verdict.FITS, RecordingList.parse(Fixtures.recordingJson(urls)).fit(pack).verdict)

        val other = RecordingList.parse(Fixtures.recordingJson(urls, librivoxId = "90002")).fit(pack)
        assertEquals(PackFit.Verdict.DOES_NOT_FIT, other.verdict)
        assertEquals(listOf(PackFit.Reason.OTHER_RECORDING), other.reasons)

        val changed = RecordingList.parse(Fixtures.recordingJson(urls, files = listOf(Fixtures.bytes(7, 100), Fixtures.bytes(8, 100)))).fit(pack)
        assertEquals(PackFit.Verdict.DOES_NOT_FIT, changed.verdict)
    }
}
