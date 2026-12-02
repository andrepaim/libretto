package io.github.andrepaim.libretto.reader

import io.github.andrepaim.libretto.data.RulesBook
import io.github.andrepaim.libretto.fake.FakePlayer
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import libretto.core.AudioPlace
import libretto.core.Gap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The highlight against [FakePlayer] and the test's virtual clock. The fake reports a position only
 * when told to, like a real player between its reports: the highlight must still change on time.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LitTrackerTest {
    private val lantern = TestPacks.lantern

    private class Rig(scope: TestScope, book: RulesBook) {
        val player = FakePlayer()
        val book = MutableStateFlow<RulesBook?>(book)
        val tracker = LitTracker(scope.backgroundScope, { scope.testScheduler.currentTime }, this.book, player.state)
        val lit get() = tracker.view.value
    }

    private fun TestScope.rig(linked: Int = 2, file: Int = 0, ms: Long = 21_000, play: Boolean = true): Rig {
        val r = Rig(this, TestPacks.rules(lantern, linked))
        r.player.load(lantern.files, AudioPlace("90001", file, lantern.files[file].sha1, ms))
        if (play) r.player.play()
        runCurrent()
        return r
    }

    /** Lets [ms] of the virtual clock pass and runs what is due. */
    private fun TestScope.after(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    @Test fun theHighlightChangesAtTheSentenceBoundaryWithoutANewPlayerState() = runTest {
        val r = rig()
        assertEquals(0, r.lit.sentence)
        after(3_999)
        assertEquals(0, r.lit.sentence)
        after(1)
        assertNull(r.lit.sentence) // 25 s: the pause between sentences 0 and 1
        after(1_000)
        assertEquals(1, r.lit.sentence) // 26 s
        after(6_000)
        assertEquals(2, r.lit.sentence) // 32 s
    }

    @Test fun atTwiceTheSpeed() = runTest {
        val r = rig()
        r.player.setSpeed(2f)
        runCurrent()
        after(1_999)
        assertEquals(0, r.lit.sentence)
        after(1)
        assertNull(r.lit.sentence)
        after(500)
        assertEquals(1, r.lit.sentence)
    }

    @Test fun pausedTheHighlightStaysAndPlayingAgainGoesOn() = runTest {
        val r = rig()
        after(2_000)
        r.player.advance(2_000) // the player reports 23 s, then pauses there
        r.player.pause()
        runCurrent()
        after(60_000)
        assertEquals(0, r.lit.sentence)
        r.player.play()
        runCurrent()
        after(2_000)
        assertNull(r.lit.sentence)
        after(1_000)
        assertEquals(1, r.lit.sentence)
    }

    @Test fun aSeekMovesTheHighlightAtOnce() = runTest {
        val r = rig()
        r.player.seekTo(0, 44_500)
        runCurrent()
        assertEquals(4, r.lit.sentence)
        after(4_500)
        assertNull(r.lit.sentence)
    }

    @Test fun eachReportOfThePlayerCorrectsTheClock() = runTest {
        val r = rig()
        after(1_000)
        // The real player is a little behind the clock's guess: it reports 21.5 s, not 22 s.
        r.player.advance(500)
        runCurrent()
        after(3_000) // 24.5 s by the report
        assertEquals(0, r.lit.sentence)
        after(500)
        assertNull(r.lit.sentence)
    }

    @Test fun aCheckedNoticeThenTheFirstSentence() = runTest {
        val r = rig(ms = 3_000)
        assertEquals(Gap.NOTICE, r.lit.gap)
        after(15_000)
        assertEquals(Gap.NOT_IN_TEXT, r.lit.gap)
        after(2_000)
        assertEquals(0, r.lit.sentence)
    }

    @Test fun theEndOfAPartAndTheNextPartsFirstSentence() = runTest {
        val r = rig(ms = 148_000)
        after(2_000)
        assertEquals(1, r.lit.file) // before the player has said so
        assertEquals(Gap.NOTICE, r.lit.gap)
        // The player reports the new part half a second later; nothing jumps.
        after(500)
        r.player.advance(2_500)
        runCurrent()
        assertEquals(1, r.lit.file)
        after(14_499)
        assertNull(r.lit.sentence)
        after(1)
        assertEquals(6, r.lit.sentence) // part 2 at 15 s
    }

    @Test fun aPartNotOnThePhoneLightsNothingUntilItIsLinked() = runTest {
        val r = rig(linked = 0)
        assertNull(r.lit.sentence)
        assertTrue(r.lit.waiting)
        after(2_000)
        assertNull(r.lit.sentence)
        // The download is checked: the same moment is now lit (P22), 23 s into part 1.
        r.book.value = TestPacks.rules(lantern, linked = 2)
        runCurrent()
        assertEquals(0, r.lit.sentence)
        after(2_000)
        assertNull(r.lit.sentence)
    }

    @Test fun thePlayheadCanBeAskedForAtAnyMoment() = runTest {
        val r = rig()
        after(1_234)
        assertEquals(Playhead(0, 22_234), r.tracker.playheadNow())
    }
}
