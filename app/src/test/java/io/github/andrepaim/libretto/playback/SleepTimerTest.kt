package io.github.andrepaim.libretto.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The sleep timer: a countdown of playing time, or "end of chapter" at a boundary the pack gives. */
class SleepTimerTest {
    // File 0 is 150 s and its chapter ends with it; file 1 (95 s) holds a chapter end at 60 s.
    private val clock = RecordingClock(listOf(150_000L, 95_000L))
    private val stops = ChapterStops(listOf(FilePoint(0, 150_000), FilePoint(1, 60_000)), clock)

    @Test fun aCountdownPausesWhenItsPlayingTimeIsUsedUp() {
        val timer = SleepTimer()
        timer.start(10 * 60_000L)
        assertEquals(SleepStep.Play(1f), timer.advance(9 * 60_000L))
        val fading = timer.advance(50_000) as SleepStep.Play
        assertTrue("fades in the last 15 s", fading.volume < 1f && fading.volume > 0f)
        assertEquals(SleepStep.Pause, timer.advance(10_000))
        assertFalse(timer.active)
        assertNull(timer.advance(1_000))
    }

    @Test fun aCountdownCountsOnlyPlayingTime() {
        val timer = SleepTimer()
        timer.start(60_000)
        // The playback layer feeds only time spent playing; a pause feeds nothing.
        assertEquals(SleepStep.Play(1f), timer.advance(0))
        assertEquals(60_000L, timer.remainingMs)
    }

    @Test fun aCountdownCanBeExtendedAndCancelled() {
        val timer = SleepTimer()
        timer.start(60_000)
        timer.advance(50_000)
        assertTrue(timer.extend(5 * 60_000L))
        assertEquals(310_000L, timer.remainingMs)
        timer.cancel()
        assertFalse(timer.active)
    }

    @Test fun endOfChapterInsideAFileStopsAtTheBoundary() {
        val timer = SleepTimer()
        timer.startEndOfChapter(FilePoint(1, 10_000), stops)
        assertEquals(FilePoint(1, 60_000), timer.chapterStop)
        assertFalse(timer.chapterStopIsFileEnd(clock))
        assertEquals(SleepStep.Play(1f), timer.check(FilePoint(1, 59_950)))
        assertEquals(SleepStep.PauseAt(FilePoint(1, 60_000)), timer.check(FilePoint(1, 60_020)))
        assertFalse(timer.active)
    }

    @Test fun endOfChapterAtTheEndOfAFileStopsThere() {
        val timer = SleepTimer()
        timer.startEndOfChapter(FilePoint(0, 30_000), stops)
        assertEquals(FilePoint(0, 150_000), timer.chapterStop)
        assertTrue(timer.chapterStopIsFileEnd(clock))
        assertEquals(SleepStep.Play(1f), timer.check(FilePoint(0, 149_990)))
        // The player's own pause at the file's end is the exact stop; a tick that already sees the
        // next file still stops, at the boundary.
        assertEquals(SleepStep.PauseAt(FilePoint(0, 150_000)), timer.check(FilePoint(1, 30)))
    }

    @Test fun theFileEndingIsTheStopWhenTheStopIsThatFilesEnd() {
        val timer = SleepTimer()
        timer.startEndOfChapter(FilePoint(0, 30_000), stops)
        assertTrue(timer.fileEnded(0))
        assertFalse(timer.active)
        // A countdown or a mid-file stop is not ended by a file ending.
        val other = SleepTimer()
        other.startEndOfChapter(FilePoint(1, 10_000), stops)
        assertFalse(other.fileEnded(0))
        assertTrue(other.active)
    }

    @Test fun atABoundaryTheStopIsTheNextOne() {
        val timer = SleepTimer()
        timer.startEndOfChapter(FilePoint(1, 0), stops)
        assertEquals(FilePoint(1, 60_000), timer.chapterStop)
    }

    @Test fun aSeekMovesTheStopToTheEndOfTheChapterNowPlaying() {
        val timer = SleepTimer()
        timer.startEndOfChapter(FilePoint(0, 30_000), stops)
        timer.moved(FilePoint(1, 30_000), stops)
        assertEquals(FilePoint(1, 60_000), timer.chapterStop)
        // Past the last boundary, the stop is the end of the recording.
        timer.moved(FilePoint(1, 70_000), stops)
        assertEquals(FilePoint(1, 95_000), timer.chapterStop)
        timer.moved(FilePoint(0, 1_000), stops)
        assertEquals(FilePoint(0, 150_000), timer.chapterStop)
    }

    @Test fun startingOneKindReplacesTheOther() {
        val timer = SleepTimer()
        timer.startEndOfChapter(FilePoint(0, 30_000), stops)
        timer.start(60_000)
        assertNull(timer.chapterStop)
        assertEquals(SleepStep.Play(1f), timer.check(FilePoint(1, 0)))
        timer.startEndOfChapter(FilePoint(0, 30_000), stops)
        assertEquals(0L, timer.remainingMs)
        assertEquals(SleepStep.Play(1f), timer.advance(120_000))
    }

    @Test fun theStatusSaysWhatIsSet() {
        val timer = SleepTimer()
        assertNull(timer.status(counting = false, nowMs = 0))
        timer.start(60_000)
        assertEquals(SleepStatus.Countdown(60_000, counting = true, anchorMs = 5), timer.status(counting = true, nowMs = 5))
        assertEquals(40_000L, SleepStatus.Countdown(60_000, true, 5).remainingAt(20_005))
        assertEquals(60_000L, SleepStatus.Countdown(60_000, false, 5).remainingAt(20_005))
        timer.startEndOfChapter(FilePoint(1, 10_000), stops)
        assertEquals(SleepStatus.EndOfChapter(FilePoint(1, 60_000)), timer.status(counting = true, nowMs = 5))
    }

    @Test fun withoutBoundariesTheChapterEndsWithTheFile() {
        // A pack without chapter times: every file's end is a stop, so the timer still stops.
        val fileEnds = ChapterStops.fileEnds(clock)
        val timer = SleepTimer()
        timer.startEndOfChapter(FilePoint(1, 70_000), fileEnds)
        assertEquals(FilePoint(1, 95_000), timer.chapterStop)
    }
}
