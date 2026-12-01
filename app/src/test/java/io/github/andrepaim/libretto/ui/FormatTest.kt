package io.github.andrepaim.libretto.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/** The numbers as the mockups write them. */
class FormatTest {
    @Test fun clock() {
        assertEquals("0:00", Format.clock(0))
        assertEquals("1:41", Format.clock(101_999))
        assertEquals("11:56", Format.clock(716_000))
        assertEquals("1:02:03", Format.clock(3_723_000))
        assertEquals("0:00", Format.clock(-5))
    }

    @Test fun remaining() {
        // The scrubber's right-hand time: what is left of the part, with a minus sign.
        assertEquals("−8:44", Format.remaining(524_000))
    }

    @Test fun length() {
        assertEquals("1 h 31 min", Format.length(5_460_000))
        assertEquals("2 h", Format.length(7_200_000))
        assertEquals("45 min", Format.length(2_700_000))
        assertEquals("1 min", Format.length(20_000))
        assertEquals("1 h 1 min", Format.length(3_630_000))
    }

    @Test fun megabytes() {
        assertEquals("41 MB", Format.megabytes(41_000_000))
        assertEquals("61 MB", Format.megabytes(61_200_000))
        assertEquals("3.1 MB", Format.megabytes(3_100_000))
        assertEquals("0.2 MB", Format.megabytes(200_000))
    }

    @Test fun percent() {
        assertEquals(2, Format.percent(195_000, 8_640_000))
        assertEquals(0, Format.percent(5, 0))
        assertEquals(100, Format.percent(10, 10))
    }

    @Test fun readers() {
        assertEquals("Read by Reader A", Format.readBy(listOf("Reader A")))
        assertEquals("Read by Reader A and Reader B", Format.readBy(listOf("Reader A", "Reader B")))
        assertEquals("Read by A, B and C", Format.readBy(listOf("A", "B", "C")))
        assertEquals(null, Format.readBy(emptyList()))
    }
}
