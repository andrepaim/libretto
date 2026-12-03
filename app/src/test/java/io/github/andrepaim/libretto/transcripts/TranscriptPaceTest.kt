package io.github.andrepaim.libretto.transcripts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** How long the part being made will take: from the speed measured in this run, and said without false precision. */
class TranscriptPaceTest {
    @Test fun nothingIsEstimatedUntilEnoughHasBeenMeasured() {
        assertNull(Pace.NONE.workFor(600_000))
        // Half a minute of audio is too little to go by.
        assertNull(Pace.NONE.plus(30_000, 10_000).workFor(600_000))
        // Two minutes is enough.
        assertEquals(300_000L, Pace.NONE.plus(120_000, 60_000).workFor(600_000))
    }

    @Test fun theMeasurementsAddUp() {
        val p = Pace.NONE.plus(120_000, 60_000).plus(120_000, 180_000)
        assertEquals(240_000L, p.audioMs)
        assertEquals(240_000L, p.workMs)
        // One minute of work for each minute of audio.
        assertEquals(600_000L, p.workFor(600_000))
        // Nothing heard, or time running backwards, is no measurement.
        assertEquals(p, p.plus(0, 5_000).plus(10_000, -1))
    }

    @Test fun nothingLeftIsNoEstimate() {
        assertNull(Pace.NONE.plus(120_000, 60_000).workFor(0))
    }

    @Test fun theEstimateIsRoundedAsAPersonWouldSayIt() {
        assertEquals(Estimate.LessThanAMinute, Estimate.of(0))
        assertEquals(Estimate.LessThanAMinute, Estimate.of(59_000))
        assertEquals(Estimate.Minutes(1), Estimate.of(60_000))
        assertEquals(Estimate.Minutes(1), Estimate.of(89_000))
        assertEquals(Estimate.Minutes(2), Estimate.of(91_000))
        assertEquals(Estimate.Minutes(6), Estimate.of(5 * 60_000 + 40_000))
        assertEquals(Estimate.Minutes(9), Estimate.of(9 * 60_000 + 20_000))
        // From ten minutes on, to the nearest five.
        assertEquals(Estimate.Minutes(10), Estimate.of(9 * 60_000 + 40_000))
        assertEquals(Estimate.Minutes(15), Estimate.of(13 * 60_000))
        assertEquals(Estimate.Minutes(50), Estimate.of(52 * 60_000))
        // From 55 minutes on, in whole hours.
        assertEquals(Estimate.Hours(1), Estimate.of(55 * 60_000))
        assertEquals(Estimate.Hours(1), Estimate.of(89 * 60_000))
        assertEquals(Estimate.Hours(2), Estimate.of(95 * 60_000))
        assertEquals(Estimate.Hours(5), Estimate.of(5 * 3_600_000L + 10 * 60_000))
    }
}
