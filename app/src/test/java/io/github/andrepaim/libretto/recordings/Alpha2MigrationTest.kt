package io.github.andrepaim.libretto.recordings

import libretto.core.AudioPlace
import libretto.core.LastSet
import libretto.core.Position
import libretto.core.PositionCodec
import libretto.core.SetBy
import libretto.core.Which
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Alpha 2's files, laid out as alpha 2 writes them in the app's `files/`, moved into alpha 3's
 * per-recording layout: the place under `places/`, the companion's recaps and conversation under
 * `companion/<id>/`. The audio, the settings, the mobile-data answers and the ChatGPT connection
 * stay where they are, because alpha 3 reads them from the same places.
 */
class Alpha2MigrationTest {
    @get:Rule val tmp = TemporaryFolder()

    private val sha = "a".repeat(40)
    private val place = Position(
        recording = "11117", audio = AudioPlace("11117", 3, sha, 754_000),
        lastSet = LastSet(Which.AUDIO, SetBy.LISTENING, 1_764_600_000_000), changedAt = 1_764_600_000_000,
    )

    /** files/ as alpha 2 leaves it after a download, some listening, a sign-in and a companion session. */
    private fun alpha2(dir: File = tmp.newFolder("files")): File {
        File(dir, "position.json").writeText(PositionCodec.encode(place))
        File(dir, "settings.properties").writeText("skipNotices=false\nreaderTextSize=4\ntheme=DARK\nfollowVoice=true\n")
        File(dir, "download-answers.properties").writeText("11117=ALLOWED\n")
        File(dir, "chatgpt.properties").writeText("model=x\n")
        File(dir, "audio/11117").mkdirs()
        File(dir, "audio/11117/000-crocodile_01_dostoevsky_64kb.mp3").writeBytes(ByteArray(1000) { it.toByte() })
        File(dir, "audio/11117/verified.tsv").writeText("000-crocodile_01_dostoevsky_64kb.mp3\t$sha\t1000\t1\n")
        File(dir, "companion").mkdirs()
        File(dir, "companion/recaps.json").writeText("{\"libretto_recaps\":1,\"recaps\":[]}")
        File(dir, "companion/conversation.json").writeText("{\"libretto_conversation\":1,\"turns\":[]}")
        File(dir, "companion/reports.jsonl").writeText("{\"libretto_report\":1}\n")
        return dir
    }

    @org.junit.Ignore("issue pending: An interrupted alpha 2 migration moves the companion files to another recording")
    @Test fun aMigrationStoppedAfterThePlaceMovedSendsTheRestToTheSameRecording() {
        // Review round 2, area A, finding 5. The recording is taken from position.json, which is
        // moved first. If the migration stops after that move (a kill; here an obstacle where the
        // companion's folder goes), the next run no longer finds the place and takes the build's
        // recording, so the companion files go under another recording than the place.
        val files = alpha2() // the place names 11117
        val obstacle = File(files, "companion/11117").apply { writeText("not a folder") }
        runCatching { Alpha2Migration.run(files, bundled = "90001") }
        assertTrue("the place moved", File(files, "places/11117.json").isFile)
        assertTrue("the companion's files did not", File(files, "companion/recaps.json").isFile)
        obstacle.delete()

        Alpha2Migration.run(files, bundled = "90001")

        assertTrue(File(files, "companion/11117/recaps.json").isFile)
        assertTrue(File(files, "companion/11117/conversation.json").isFile)
        assertFalse(File(files, "companion/90001").exists())
    }

    @Test fun alpha2sPlaceAndCompanionFilesMoveUnderTheRecordingAndTheRestStays() {
        val files = alpha2()
        val before = files.walkTopDown().filter { it.isFile }.associate { it.relativeTo(files).path to it.readBytes().toList() }

        val moved = Alpha2Migration.run(files, bundled = "11117")

        assertEquals("11117", moved.recording)
        assertFalse(File(files, "position.json").exists())
        assertEquals(PositionCodec.Decoded.Ok(place), PositionCodec.decode(File(files, "places/11117.json").readText()))
        assertTrue(File(files, "companion/11117/recaps.json").isFile)
        assertTrue(File(files, "companion/11117/conversation.json").isFile)
        assertFalse(File(files, "companion/recaps.json").exists())
        // Kept for the whole installation, and read where alpha 2 wrote them.
        for (same in listOf(
            "settings.properties", "download-answers.properties", "chatgpt.properties", "companion/reports.jsonl",
            "audio/11117/000-crocodile_01_dostoevsky_64kb.mp3", "audio/11117/verified.tsv",
        )) assertEquals(same, before[same], File(files, same).readBytes().toList())
    }

    @Test fun runningItAgainChangesNothing() {
        val files = alpha2()
        Alpha2Migration.run(files, bundled = "11117")
        val after = files.walkTopDown().filter { it.isFile }.associate { it.relativeTo(files).path to it.readBytes().toList() }
        assertEquals(null, Alpha2Migration.run(files, bundled = "11117").recording)
        assertEquals(after, files.walkTopDown().filter { it.isFile }.associate { it.relativeTo(files).path to it.readBytes().toList() })
    }

    @Test fun aPlaceThatNamesNoRecordingGoesToTheBundledOne() {
        val files = tmp.newFolder("files")
        File(files, "position.json").writeText(PositionCodec.encode(Position()))
        Alpha2Migration.run(files, bundled = "11117")
        assertTrue(File(files, "places/11117.json").isFile)
    }

    @Test fun aDamagedPlaceIsMovedTooSoThatItIsSetAsideWhereItIsRead() {
        val files = tmp.newFolder("files")
        File(files, "position.json").writeText("{ torn")
        Alpha2Migration.run(files, bundled = "11117")
        assertEquals("{ torn", File(files, "places/11117.json").readText())
    }

    @Test fun aFreshInstallationHasNothingToMove() {
        val files = tmp.newFolder("files")
        assertEquals(null, Alpha2Migration.run(files, bundled = "11117").recording)
        assertTrue(files.listFiles()!!.isEmpty())
    }

    @Test fun anAlpha3PlaceIsNeverOverwritten() {
        val files = alpha2()
        File(files, "places").mkdirs()
        File(files, "places/11117.json").writeText("newer")
        Alpha2Migration.run(files, bundled = "11117")
        assertEquals("newer", File(files, "places/11117.json").readText())
        assertTrue("the old one is left, not lost", File(files, "position.json").isFile)
    }
}
