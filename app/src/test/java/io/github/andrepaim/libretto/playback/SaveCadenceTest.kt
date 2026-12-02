package io.github.andrepaim.libretto.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** P4: while playing, the place is saved every 10 seconds of elapsed time, whatever the speed. */
class SaveCadenceTest {
    /**
     * Plays for [seconds] of elapsed time at [speed], ticking every 50 ms like the playback layer,
     * and returns the audio positions (ms) at which a periodic save was due.
     */
    private fun play(speed: Float, seconds: Int): List<Long> {
        val cadence = SaveCadence()
        val saves = mutableListOf<Long>()
        var now = 1_000_000L // an elapsed-realtime clock that does not start at zero
        var audio = 0L
        cadence.playing(now)
        repeat(seconds * 20) {
            now += 50
            audio += (50 * speed).toLong()
            if (cadence.tick(now)) {
                saves += audio
                cadence.saved(now)
            }
        }
        return saves
    }

    @Test fun atNormalSpeedEveryTenSecondsOfAudio() {
        assertEquals(listOf(10_000L, 20_000L, 30_000L), play(1f, 35))
    }

    @Test fun atDoubleSpeedEveryTenSecondsOfElapsedTimeWhichIsTwentyOfAudio() {
        assertEquals(listOf(20_000L, 40_000L, 60_000L), play(2f, 35))
    }

    @Test fun timeSpentPausedDoesNotCount() {
        val cadence = SaveCadence()
        cadence.playing(0)
        assertFalse(cadence.tick(6_000))
        cadence.paused(6_000)
        // A minute paused; then 3.9 s more of playing is still short of 10 s.
        cadence.playing(66_000)
        assertFalse(cadence.tick(69_900))
        assertTrue(cadence.tick(70_000))
    }

    @Test fun anyOtherSaveStartsTheTenSecondsAgain() {
        val cadence = SaveCadence()
        cadence.playing(0)
        assertFalse(cadence.tick(8_000))
        cadence.saved(8_000) // a seek was saved
        assertFalse(cadence.tick(17_000))
        assertTrue(cadence.tick(18_000))
    }

    @Test fun aTickWhileNotPlayingIsNeverDue() {
        val cadence = SaveCadence()
        assertFalse(cadence.tick(50_000))
        cadence.playing(50_000)
        cadence.paused(55_000)
        assertFalse(cadence.tick(90_000))
    }
}
