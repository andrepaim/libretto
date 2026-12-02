package io.github.andrepaim.libretto.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** P20: checked skips are jumped over in linked files when the setting is on; a person's seek into one is not. */
class NoticeSkipsTest {
    // File 0: an opening notice 0..18 s, a closing notice 140..150 s at its end. File 1: a notice 0..12 s.
    private val clock = RecordingClock(listOf(150_000L, 95_000L))
    private val intro0 = SkipRange(0, 18_000, "notice")
    private val closing0 = SkipRange(140_000, 150_000, "closing")
    private val intro1 = SkipRange(0, 12_000, "notice")
    private val skips = listOf(listOf(intro0, closing0), listOf(intro1))

    private fun decide(at: FilePoint, last: LastAction = LastAction.Playback, enabled: Boolean = true, linked: Boolean = true) =
        skipDecision(at, skips[at.file], enabled = enabled, linked = linked, last = last, clock = clock)

    @Test fun reachingTheStartOfACheckedSkipJumpsToItsEnd() {
        val jump = decide(FilePoint(0, 0))!!
        assertEquals(FilePoint(0, 18_000), jump.to)
        assertEquals(SkippedNotice(0, 0, 18_000, "notice"), jump.skipped)
    }

    @Test fun playbackThatStartsInsideASkipJumpsToItsEnd() {
        assertEquals(FilePoint(0, 18_000), decide(FilePoint(0, 9_000))!!.to)
    }

    @Test fun outsideEverySkipNothingHappens() {
        assertNull(decide(FilePoint(0, 18_000)))
        assertNull(decide(FilePoint(0, 70_000)))
        assertNull(decide(FilePoint(1, 12_000)))
    }

    @Test fun withTheSettingOffNothingIsEverSkipped() {
        assertNull(decide(FilePoint(0, 0), enabled = false))
        assertNull(decide(FilePoint(1, 5_000), enabled = false))
    }

    @Test fun inAFileThatIsNotLinkedNothingIsSkipped() {
        assertNull(decide(FilePoint(0, 0), linked = false))
    }

    @Test fun aSkipThatEndsAtTheEndOfItsFileGoesOnToTheNextFile() {
        val jump = decide(FilePoint(0, 140_000))!!
        assertEquals(FilePoint(1, 0), jump.to)
        assertEquals(SkippedNotice(0, 140_000, 150_000, "closing"), jump.skipped)
    }

    @Test fun aSkipThatEndsTheRecordingGoesToItsEnd() {
        val clock = RecordingClock(listOf(30_000L))
        val jump = skipDecision(FilePoint(0, 25_000), listOf(SkipRange(20_000, 30_000, "closing")), true, true, LastAction.Playback, clock)!!
        assertEquals(FilePoint(0, 30_000), jump.to)
    }

    @Test fun skipsThatTouchAreJumpedInOneGo() {
        val ranges = listOf(SkipRange(0, 10_000, "notice"), SkipRange(10_000, 15_000, "notice"))
        val jump = skipDecision(FilePoint(0, 2_000), ranges, true, true, LastAction.Playback, clock)!!
        assertEquals(FilePoint(0, 15_000), jump.to)
        assertEquals(SkippedNotice(0, 0, 15_000, "notice"), jump.skipped)
    }

    @Test fun aSeekByThePersonIntoASkipIsNotJumped() {
        assertNull(decide(FilePoint(0, 5_000), last = LastAction.PersonSeeked(FilePoint(0, 4_000))))
    }

    @Test fun aSeekByThePersonSparesOnlyTheSkipItLandedIn() {
        // Seeked into the opening notice; the closing notice of the same file still applies.
        assertEquals(FilePoint(1, 0), decide(FilePoint(0, 141_000), last = LastAction.PersonSeeked(FilePoint(0, 4_000)))!!.to)
        // A seek that landed outside every skip spares nothing.
        assertEquals(FilePoint(0, 18_000), decide(FilePoint(0, 1_000), last = LastAction.PersonSeeked(FilePoint(0, 30_000)))!!.to)
    }

    @Test fun playItSparesThatSkip() {
        assertNull(decide(FilePoint(0, 1_000), last = LastAction.PlayIt(SkippedNotice(0, 0, 18_000, "notice"))))
        assertEquals(FilePoint(1, 12_000), decide(FilePoint(1, 0), last = LastAction.PlayIt(SkippedNotice(0, 0, 18_000, "notice")))!!.to)
    }

    // The memory that tracks the last action between decisions.

    @Test fun aSkipSparedByASeekAppliesAgainOnceThePlaceLeftIt() {
        val skipper = NoticeSkipper()
        skipper.personSeeked(FilePoint(0, 4_000))
        assertNull(skipper.decide(FilePoint(0, 4_000), skips[0], true, true, clock))
        assertNull(skipper.decide(FilePoint(0, 17_950), skips[0], true, true, clock))
        // Played on out of it: the seek is forgotten, and the skip applies when playback next reaches it.
        assertNull(skipper.decide(FilePoint(0, 18_050), skips[0], true, true, clock))
        assertEquals(LastAction.Playback, skipper.last)
        assertEquals(FilePoint(0, 18_000), skipper.decide(FilePoint(0, 0), skips[0], true, true, clock)!!.to)
    }

    @Test fun choosingThePartAgainForgetsASeekIntoIt() {
        val skipper = NoticeSkipper()
        skipper.personSeeked(FilePoint(0, 4_000))
        skipper.fileStarted(FilePoint(0, 0))
        assertEquals(FilePoint(0, 18_000), skipper.decide(FilePoint(0, 0), skips[0], true, true, clock)!!.to)
    }

    @Test fun aSeekWithinTheSameSkipKeepsItSpared() {
        val skipper = NoticeSkipper()
        skipper.personSeeked(FilePoint(0, 4_000))
        skipper.personSeeked(FilePoint(0, 1_000))
        assertNull(skipper.decide(FilePoint(0, 1_000), skips[0], true, true, clock))
    }

    @Test fun aSkipPlayedOnPurposeIsNotAppliedAgainUntilAnotherFileHasPlayed() {
        val skipper = NoticeSkipper()
        skipper.playIt(SkippedNotice(0, 0, 18_000, "notice"))
        assertNull(skipper.decide(FilePoint(0, 0), skips[0], true, true, clock))
        assertNull(skipper.decide(FilePoint(0, 20_000), skips[0], true, true, clock))
        // Back into it in the same file (a −15 s seek, say): still not applied.
        skipper.personSeeked(FilePoint(0, 10_000))
        assertNull(skipper.decide(FilePoint(0, 10_000), skips[0], true, true, clock))
        // Another file played; coming back to file 0, the skip applies again.
        skipper.fileStarted(FilePoint(1, 0))
        assertEquals(FilePoint(1, 12_000), skipper.decide(FilePoint(1, 0), skips[1], true, true, clock)!!.to)
        skipper.fileStarted(FilePoint(0, 0))
        assertEquals(FilePoint(0, 18_000), skipper.decide(FilePoint(0, 0), skips[0], true, true, clock)!!.to)
    }

    @Test fun aNewFileForgetsASeekIntoTheOldOne() {
        val skipper = NoticeSkipper()
        skipper.personSeeked(FilePoint(0, 4_000))
        skipper.fileStarted(FilePoint(1, 0))
        assertEquals(FilePoint(1, 12_000), skipper.decide(FilePoint(1, 0), skips[1], true, true, clock)!!.to)
    }

    @Test fun afterAJumpTheLastActionIsPlaybackAgain() {
        val skipper = NoticeSkipper()
        val jump = skipper.decide(FilePoint(0, 0), skips[0], true, true, clock)!!
        assertEquals(FilePoint(0, 18_000), jump.to)
        assertEquals(LastAction.Playback, skipper.last)
    }
}
