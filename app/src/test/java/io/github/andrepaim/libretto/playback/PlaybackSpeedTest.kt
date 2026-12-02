package io.github.andrepaim.libretto.playback

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackSpeedTest {
    @Test fun speedsAreKeptBetweenHalfAndThreeTimes() {
        assertEquals(1f, PlaybackSpeed.clamp(1f))
        assertEquals(1.25f, PlaybackSpeed.clamp(1.25f))
        assertEquals(0.5f, PlaybackSpeed.clamp(0.1f))
        assertEquals(3f, PlaybackSpeed.clamp(4f))
    }

    @Test fun aSpeedThatIsNotANumberIsNormalSpeed() {
        assertEquals(1f, PlaybackSpeed.clamp(Float.NaN))
        assertEquals(1f, PlaybackSpeed.clamp(Float.POSITIVE_INFINITY))
        assertEquals(1f, PlaybackSpeed.clamp(0f))
    }
}
