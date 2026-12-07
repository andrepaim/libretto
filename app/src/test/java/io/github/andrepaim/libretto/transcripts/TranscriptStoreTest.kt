package io.github.andrepaim.libretto.transcripts

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import libretto.core.transcript.AudioIdentity
import libretto.core.transcript.PartTranscript
import libretto.core.transcript.Phrase
import libretto.core.transcript.SpeechModel
import libretto.core.transcript.TranscriptJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Ignore
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/** The transcripts kept in files: written atomically, read back, a damaged file set aside, removed. */
class TranscriptStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private val reports = ArrayList<String>()
    private fun store(root: File = File(tmp.root, "transcripts")) = TranscriptStore(root, Dispatchers.IO) { reports += it }

    private fun t(part: Int, through: Long, vararg phrases: Phrase, recording: String = "90001") =
        PartTranscript.begin(recording, part, "$part.mp3", AudioIdentity(10, "a".repeat(40)), SpeechModel("base", null), "en")
            .withWindow(phrases.toList(), through, 10_000)

    @Test fun writesAndReadsBack() = runBlocking {
        val s = store()
        val a = t(0, 2_000, Phrase(0, 900, "One."), Phrase(1_000, 1_900, "Two."))
        val b = t(2, 1_000, Phrase(0, 500, "Three."))
        assertTrue(s.write(a))
        assertTrue(s.write(b))
        assertEquals(listOf(a, b), s.observe("90001").first())
        assertEquals(setOf("part-000.json", "part-002.json"), File(tmp.root, "transcripts/90001").list()!!.toSet())
        // A fresh store (a new process) reads the same.
        val again = store()
        assertEquals(mapOf(0 to a, 2 to b), again.load("90001"))
        assertEquals(b, again.get("90001", 2))
        assertNull(again.get("90001", 1))
        assertEquals(mapOf(0 to a, 2 to b), again.cached("90001"))
        assertNull(again.cached("90002"))
    }

    @Test fun aLaterWindowReplacesTheFileInOneStep() = runBlocking {
        val s = store()
        val first = t(0, 1_000, Phrase(0, 900, "One."))
        s.write(first)
        val more = first.withWindow(listOf(Phrase(1_000, 1_900, "Two.")), 2_000)
        s.write(more)
        val dir = File(tmp.root, "transcripts/90001")
        assertEquals(listOf("part-000.json"), dir.list()!!.toList())
        assertEquals(more, (TranscriptJson.decode(File(dir, "part-000.json").readText()) as TranscriptJson.Decoded.Ok).transcript)
    }

    @Test fun aDamagedFileIsSetAsideAndTheOthersAreRead() = runBlocking {
        val s = store()
        val good = t(1, 1_000, Phrase(0, 900, "One."))
        s.write(good)
        val dir = File(tmp.root, "transcripts/90001")
        File(dir, "part-000.json").writeText(TranscriptJson.encode(t(0, 1_000, Phrase(0, 900, "Zero."))).dropLast(3))
        File(dir, "part-002.json").writeBytes(byteArrayOf(0xff.toByte(), 0xfe.toByte()))
        File(dir, "part-003.json").writeText(TranscriptJson.encode(t(4, 1_000, Phrase(0, 900, "Four."))))
        File(dir, "notes.txt").writeText("not a transcript")
        val fresh = store()
        assertEquals(mapOf(1 to good), fresh.load("90001"))
        assertTrue(File(dir, "part-000.json.refused").isFile)
        assertTrue(File(dir, "part-002.json.refused").isFile)
        assertTrue(File(dir, "part-003.json.refused").isFile)
        assertFalse(File(dir, "part-000.json").exists())
        assertTrue(File(dir, "notes.txt").isFile)
        assertEquals(3, reports.size)
        assertTrue(reports.joinToString(), reports.any { "UTF-8" in it } && reports.any { "belongs to part 4" in it })
    }

    @Test fun aFileThatCannotBeReadIsNeverWrittenOverAndIsReadOnceItCanBe() = runBlocking {
        val a = t(0, 2_000, Phrase(0, 900, "One."))
        assertTrue(store().write(a))
        val file = File(tmp.root, "transcripts/90001/part-000.json")
        val before = file.readBytes()
        file.setReadable(false)
        try {
            assumeFalse("the test runs as a user who can read any file", file.canRead())
            val s = store()
            assertNull(s.get("90001", 0))
            assertEquals(setOf(0), s.unreadable("90001"))
            // A new transcript of that part is not written over the file it could not read (issue #75).
            assertFalse(s.write(t(0, 1_000, Phrase(0, 500, "Other."))))
            file.setReadable(true)
            assertTrue(before.contentEquals(file.readBytes()))
            // Once it can be read, the next load reads it.
            assertEquals(a, s.load("90001")[0])
            assertEquals(emptySet<Int>(), s.unreadable("90001"))
        } finally {
            file.setReadable(true)
        }
        assertTrue(before.contentEquals(file.readBytes()))
    }

    // Issue #86. The folder can be listed but its entries cannot be looked at (no search
    // permission, or an I/O error on the entry's metadata): File.isFile is then false, which read
    // as "no file", and the made part was taken as absent and written over once the folder could be
    // reached again. It is now unreadable, as a file that cannot be read is (issue #75).
    @Test fun aPartFileThatCannotBeLookedAtIsNotWrittenOver() = runBlocking {
        val a = t(0, 2_000, Phrase(0, 900, "One."))
        assertTrue(store().write(a))
        val dir = File(tmp.root, "transcripts/90001")
        val file = File(dir, "part-000.json")
        val before = file.readBytes()
        val s = store()
        dir.setExecutable(false, false)
        try {
            assumeFalse("the test runs as a user who can look into any folder", file.isFile)
            assertTrue("the folder can still be listed", dir.list()!!.contains("part-000.json"))
            assertNull(s.load("90001")[0])
            assertTrue("taken as unreadable, not as absent", s.isUnreadable("90001", 0))
        } finally {
            dir.setExecutable(true, false)
        }
        // The folder can be looked into again: the queue's next look at the part (before it would
        // write a first window) finds it made, and its bytes are unchanged.
        assertEquals(a, s.get("90001", 0))
        assertFalse(s.isUnreadable("90001", 0))
        assertTrue("the made part's bytes are unchanged", before.contentEquals(file.readBytes()))
    }

    // Round 2, area C, finding 14. While one part cannot be read, every write of another part
    // reads the whole recording's folder again (and tries the unreadable file twice each time).
    @Test fun aCheckpointBesideAnUnreadablePartDoesNotReadTheRecordingAgain() = runBlocking {
        val s0 = store()
        assertTrue(s0.write(t(0, 2_000, Phrase(0, 900, "One."))))
        assertTrue(s0.write(t(1, 2_000, Phrase(0, 900, "Two."))))
        val file = File(tmp.root, "transcripts/90001/part-000.json")
        file.setReadable(false)
        try {
            assumeFalse("the test runs as a user who can read any file", file.canRead())
            val s = store()
            s.load("90001")
            reports.clear()
            var part = t(2, 1_000, Phrase(0, 500, "Three."))
            for (window in 2..5) {
                part = part.withWindow(listOf(Phrase(window * 1_000L - 500, window * 1_000L - 100, "More $window.")), window * 1_000L)
                assertTrue(s.write(part))
            }
            assertEquals("the folder is not read again at each checkpoint: $reports", 0, reports.count { "could not be read" in it })
            // A healthy part that cannot be read now is not read again by a load either: it is known.
            val one = File(tmp.root, "transcripts/90001/part-001.json")
            one.setReadable(false)
            try {
                s.load("90001")
                assertFalse(s.isUnreadable("90001", 1))
            } finally {
                one.setReadable(true)
            }
            // Once part 0 can be read, the next load reads it, and nothing written since is lost.
            file.setReadable(true)
            val all = s.load("90001")
            assertEquals(setOf(0, 1, 2), all.keys)
            assertEquals(part, all[2])
        } finally {
            file.setReadable(true)
        }
    }

    @Test fun aWriteThatFailsChangesNothing() = runBlocking {
        val root = File(tmp.root, "transcripts")
        val s = store(root)
        val first = t(0, 1_000, Phrase(0, 900, "One."))
        s.write(first)
        // The recording's folder becomes unwritable: the next write throws and keeps the old file and memory.
        val dir = File(root, "90001")
        dir.setWritable(false)
        try {
            assumeFalse("the tests run as a user who can write anywhere", runCatching { File(dir, "probe").createNewFile() }.getOrDefault(false))
            var threw = false
            try {
                s.write(first.withWindow(listOf(Phrase(1_000, 1_900, "Two.")), 2_000))
            } catch (e: IOException) {
                threw = true
            }
            assertTrue(threw)
            assertEquals(mapOf(0 to first), s.load("90001"))
        } finally {
            dir.setWritable(true)
        }
        assertEquals(first, store(root).get("90001", 0))
    }

    @Test fun aWriteNoLongerWantedIsNotMade() = runBlocking {
        val s = store()
        assertFalse(s.write(t(0, 1_000, Phrase(0, 900, "One.")), still = { false }))
        assertFalse(File(tmp.root, "transcripts/90001/part-000.json").exists())
        assertEquals(emptyMap<Int, PartTranscript>(), s.load("90001"))
    }

    @Test fun removeDeletesARecordingsTranscriptsOnly() = runBlocking {
        val s = store()
        s.write(t(0, 1_000, Phrase(0, 900, "One.")))
        s.write(t(0, 1_000, Phrase(0, 900, "Other."), recording = "90002"))
        s.remove("90001")
        assertFalse(File(tmp.root, "transcripts/90001").exists())
        assertEquals(emptyList<PartTranscript>(), s.observe("90001").first())
        assertEquals(1, store().load("90002").size)
    }
}
