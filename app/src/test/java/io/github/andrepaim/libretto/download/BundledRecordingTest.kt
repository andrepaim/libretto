package io.github.andrepaim.libretto.download

import io.github.andrepaim.libretto.data.PackFiles
import libretto.core.PackFit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class BundledRecordingTest {
    private val resources = File(requireNotNull(javaClass.classLoader!!.getResource("pack")).toURI())
    private val pack = File(resources, "90001.edition-pack.json").readText()
    private val recording = File(resources, "recording.json").readText()

    private fun assets(vararg files: Pair<String, String>) = object : PackFiles {
        override fun list(): List<String> = files.map { it.first }
        override fun read(name: String): String? = files.firstOrNull { it.first == name }?.second
    }

    @Test
    fun `the bundled pack and its recording list are what is downloaded`() {
        val s = BundledRecording.load(assets("90001.edition-pack.json" to pack, "recording.json" to recording))
        s as RecordingSource.Ready
        assertEquals("90001", s.pack.recording.librivoxId)
        assertEquals(2, s.list.files.size)
        assertEquals(PackFit.Verdict.FITS, s.list.fit(s.pack).verdict)
    }

    @Test
    fun `an unreviewed pack can still be downloaded for`() {
        val unreviewed = pack.replace("\"reviewed\": true", "\"reviewed\": false")
        val s = BundledRecording.load(assets("90001.edition-pack.json" to unreviewed, "recording.json" to recording))
        assertTrue(s.toString(), s is RecordingSource.Ready)
    }

    @Test
    fun `without recording json the build cannot download, and says why`() {
        val s = BundledRecording.load(assets("90001.edition-pack.json" to pack)) as RecordingSource.Unavailable
        assertTrue(s.reason, s.reason.contains("recording.json"))
    }

    @Test
    fun `no pack, a broken pack or a broken list each say so`() {
        assertTrue(BundledRecording.load(assets()) is RecordingSource.Unavailable)
        val broken = BundledRecording.load(assets("90001.edition-pack.json" to "{}", "recording.json" to recording)) as RecordingSource.Unavailable
        assertTrue(broken.reason, broken.reason.contains("prepared edition"))
        val badList = BundledRecording.load(assets("90001.edition-pack.json" to pack, "recording.json" to "[]")) as RecordingSource.Unavailable
        assertTrue(badList.reason, badList.reason.contains("list"))
    }
}
