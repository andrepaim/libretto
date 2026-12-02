package io.github.andrepaim.libretto.reader

import io.github.andrepaim.libretto.data.PlayerState
import libretto.core.Gap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What is lit at a moment and when that next changes, worked out from one state of the player
 * and the clock. The lantern pack: part 1 has a notice to 18 s and sentences 0 to 5 at 20–25 s,
 * 26–31 s, … 50–55 s, and lasts 150 s; part 2 has a notice to 12 s and sentences 6 to 8 at
 * 15–20 s, 21–26 s and 27–32 s.
 */
class LitScheduleTest {
    private val lantern = TestPacks.lantern
    private val linked = TestPacks.rules(lantern, linked = 2)
    private val durations = listOf(150_000L, 95_000L)

    private fun sample(file: Int, ms: Long, playing: Boolean = true, speed: Float = 1f, at: Long = 1_000) =
        PlayerSample(PlayerState(loaded = true, isPlaying = playing, fileIndex = file, positionMs = ms, fileDurationsMs = durations, speed = speed), at)

    private fun step(file: Int, ms: Long, now: Long = 1_000, playing: Boolean = true, speed: Float = 1f, book: io.github.andrepaim.libretto.data.RulesBook? = linked) =
        LitSchedule.step(book, sample(file, ms, playing, speed), now)

    @Test fun theSentenceSpokenNowIsLitAndItsEndIsTheNextChange() {
        val s = step(0, 21_000)
        assertEquals(0, s.view.sentence)
        assertTrue(s.view.linked)
        assertEquals(1_000L + 4_000, s.wakeAt)
    }

    @Test fun atTwiceTheSpeedTheChangeComesInHalfTheTime() {
        assertEquals(1_000L + 2_000, step(0, 21_000, speed = 2f).wakeAt)
        // 4 s of audio at 1.5× is 2,666.7 ms: the wake is never early.
        assertEquals(1_000L + 2_667, step(0, 21_000, speed = 1.5f).wakeAt)
    }

    @Test fun thePlayheadMovesOnWithTheClockWhilePlaying() {
        // The state was seen at 1 s; at 5.5 s the player is 4.5 s further on, in the gap after sentence 0.
        val s = step(0, 21_000, now = 5_500)
        assertNull(s.view.sentence)
        assertEquals(Gap.NOT_IN_TEXT, s.view.gap)
        assertNull("a pause of one second between sentences has no marker", s.view.markerBefore)
        assertEquals(5_500L + 500, s.wakeAt) // sentence 1 starts at 26 s
        assertEquals(1, step(0, 21_000, now = 6_000).view.sentence)
        assertEquals(1, step(0, 21_000, now = 3_500, speed = 2f).view.sentence)
    }

    @Test fun pausedNothingChangesUntilThePlayerDoesSomething() {
        val s = step(0, 21_000, now = 60_000, playing = false)
        assertEquals(0, s.view.sentence)
        assertNull(s.wakeAt)
    }

    @Test fun aCheckedNoticeShowsItsMarkerUntilItEnds() {
        val s = step(0, 5_000)
        assertNull(s.view.sentence)
        assertEquals(Gap.NOTICE, s.view.gap)
        assertEquals(0, s.view.markerBefore)
        assertEquals(1_000L + 13_000, s.wakeAt) // the notice ends at 18 s
        val after = step(0, 18_000)
        assertEquals(Gap.NOT_IN_TEXT, after.view.gap)
        assertEquals(1_000L + 2_000, after.wakeAt)
    }

    @Test fun afterTheLastSentenceOfAPartTheNextChangeIsTheEndOfThePart() {
        val s = step(0, 56_000)
        assertNull(s.view.sentence)
        assertEquals(1_000L + 94_000, s.wakeAt)
        assertEquals(6, s.view.markerBefore) // the audio left is before the next part's first sentence
    }

    @Test fun thePlayheadGoesOnIntoTheNextPartAndLightsItsFirstSentence() {
        val inNotice = step(0, 149_000, now = 3_000) // 2 s later: part 2 at 1 s
        assertEquals(1, inNotice.view.file)
        assertEquals(Gap.NOTICE, inNotice.view.gap)
        assertEquals(3_000L + 11_000, inNotice.wakeAt)
        assertEquals(6, step(0, 149_000, now = 1_000 + 1_000 + 15_000).view.sentence)
        // The last part does not run past its end.
        val end = step(1, 94_000, now = 10_000)
        assertEquals(1, end.view.file)
        assertNull(end.wakeAt)
    }

    @Test fun inAPartThatIsNotLinkedNothingIsLitAndReadAlongWaits() {
        val s = step(0, 21_000, book = TestPacks.rules(lantern, linked = 0))
        assertNull(s.view.sentence)
        assertNull(s.view.gap)
        assertFalse(s.view.linked)
        assertTrue(s.view.waiting) // P21: the part has timings but is not on the phone
        assertEquals(1_000L + 129_000, s.wakeAt) // only the end of the part can change that
        // Part 1 linked, part 2 not: running on into part 2 stops the read-along.
        val into = step(0, 149_000, now = 2_500, book = TestPacks.rules(lantern, linked = 1))
        assertEquals(1, into.view.file)
        assertTrue(into.view.waiting)
        assertNull(into.wakeAt)
    }

    @Test fun withoutABookOrAPlaylistNothingIsLit() {
        assertEquals(LitView(), LitSchedule.step(null, sample(0, 21_000), 1_000).view)
        // Before the player has its playlist nothing is lit, but whether its first file is linked is known.
        val notLoaded = LitSchedule.step(linked, PlayerSample(PlayerState(), 0), 1_000)
        assertEquals(LitView(linked = true), notLoaded.view)
        assertNull(notLoaded.wakeAt)
        assertEquals(LitView(waiting = true), LitSchedule.step(TestPacks.rules(lantern, linked = 0), PlayerSample(PlayerState(), 0), 1_000).view)
    }

    // The bell pack: sentences that abut, a 3 s gap and a closing notice.

    private val bell = TestPacks.bell
    private val bellLinked = TestPacks.rules(bell, linked = 2)
    private fun bellStep(file: Int, ms: Long) = LitSchedule.step(
        bellLinked,
        PlayerSample(PlayerState(loaded = true, isPlaying = true, fileIndex = file, positionMs = ms, fileDurationsMs = listOf(120_000L, 60_000L)), 0),
        0,
    )

    @Test fun sentencesThatAbutHandOverWithoutAGap() {
        val s = bellStep(0, 20_000)
        assertEquals(4, s.view.sentence)
        assertEquals(1_000L, s.wakeAt) // sentence 4 ends, and 5 begins, at 21 s
        assertEquals(5, bellStep(0, 21_000).view.sentence)
    }

    @Test fun aLongGapShowsWhereTheAudioIsInTheText() {
        val s = bellStep(0, 35_000) // sentence 7 ended at 34 s, sentence 8 starts at 37 s
        assertNull(s.view.sentence)
        assertEquals(Gap.NOT_IN_TEXT, s.view.gap)
        assertEquals(8, s.view.markerBefore)
        assertEquals(2_000L, s.wakeAt)
    }

    @Test fun theClosingNoticeIsMarkedBeforeTheNextPart() {
        val s = bellStep(0, 42_000)
        assertEquals(Gap.CLOSING, s.view.gap)
        assertEquals(10, s.view.markerBefore)
        assertEquals(4_000L, s.wakeAt)
    }

    @Test fun aSentenceNeverReadAloudIsNeverLit() {
        // Sentence 9 is not in the recording: after sentence 8 (37–40 s) nothing is lit until part 2.
        assertEquals(8, bellStep(0, 39_999).view.sentence)
        assertNull(bellStep(0, 40_500).view.sentence)
    }
}
