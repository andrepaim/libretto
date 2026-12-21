package io.github.andrepaim.libretto.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BookTimeTest {
    @Test fun adjustsTheCurrentAndFollowingPartsForListeningSpeed() {
        val lengths = listOf(600_000L, 900_000L, 3_600_000L)
        assertEquals(2_800_000L, bookTimeLeftMs(lengths, 1, 300_000, 1.5f))
        assertEquals(8_400_000L, bookTimeLeftMs(lengths, 1, 300_000, 0.5f))
    }

    @Test fun onlyUnknownLengthsAtOrAfterThePlayheadPreventAnEstimate() {
        val lengths = listOf(600_000L, 0L, 900_000L)
        assertNull(bookTimeLeftMs(lengths, 0, 0, 1f))
        assertNull(bookTimeLeftMs(lengths, 1, 0, 1f))
        assertEquals(800_000L, bookTimeLeftMs(lengths, 2, 100_000, 1f))
    }

    @Test fun overshootingAPartNeverBorrowsFromTheNextOne() {
        val lengths = listOf(600_000L, 900_000L)
        assertEquals(900_000L, bookTimeLeftMs(lengths, 0, 601_000, 1f))
        assertEquals(0L, bookTimeLeftMs(lengths, 1, 900_000, 1f))
    }
}
