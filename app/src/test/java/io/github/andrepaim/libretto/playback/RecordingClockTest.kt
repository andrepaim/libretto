package io.github.andrepaim.libretto.playback

import org.junit.Assert.assertEquals
import org.junit.Test

/** Mapping between (file, ms) and a place in the whole recording, and seeking by an amount. */
class RecordingClockTest {
    // Three files: 0..60 s, 60..100 s, 100..130 s of the recording.
    private val clock = RecordingClock(listOf(60_000L, 40_000L, 30_000L))

    @Test fun aFilePlaceIsTheSumOfTheFilesBeforeItPlusItsMilliseconds() {
        assertEquals(0L, clock.toRecording(FilePoint(0, 0)))
        assertEquals(59_999L, clock.toRecording(FilePoint(0, 59_999)))
        assertEquals(60_000L, clock.toRecording(FilePoint(1, 0)))
        assertEquals(125_000L, clock.toRecording(FilePoint(2, 25_000)))
        assertEquals(130_000L, clock.totalMs)
    }

    @Test fun aRecordingPlaceIsTheFileThatHoldsIt() {
        assertEquals(FilePoint(0, 0), clock.at(0))
        assertEquals(FilePoint(0, 59_999), clock.at(59_999))
        // A boundary belongs to the file that starts there.
        assertEquals(FilePoint(1, 0), clock.at(60_000))
        assertEquals(FilePoint(2, 29_000), clock.at(129_000))
    }

    @Test fun beyondEitherEndIsTheEndItself() {
        assertEquals(FilePoint(0, 0), clock.at(-5_000))
        assertEquals(FilePoint(2, 30_000), clock.at(130_000))
        assertEquals(FilePoint(2, 30_000), clock.at(500_000))
    }

    @Test fun theTwoMappingsAreInverse() {
        for (ms in listOf(0L, 1L, 59_999L, 60_000L, 60_001L, 99_999L, 100_000L, 129_999L)) {
            assertEquals(ms, clock.toRecording(clock.at(ms)))
        }
    }

    @Test fun seekingByAnAmountStaysInTheFileWhenItCan() {
        assertEquals(FilePoint(0, 45_000), clock.seekBy(FilePoint(0, 15_000), 30_000))
        assertEquals(FilePoint(1, 5_000), clock.seekBy(FilePoint(1, 20_000), -15_000))
    }

    @Test fun seekingForwardCrossesIntoTheNextFile() {
        assertEquals(FilePoint(1, 10_000), clock.seekBy(FilePoint(0, 40_000), 30_000))
        // Over a whole file at once.
        assertEquals(FilePoint(2, 5_000), clock.seekBy(FilePoint(0, 55_000), 50_000))
    }

    @Test fun seekingBackCrossesIntoThePreviousFile() {
        assertEquals(FilePoint(0, 50_000), clock.seekBy(FilePoint(1, 5_000), -15_000))
        assertEquals(FilePoint(0, 45_000), clock.seekBy(FilePoint(1, 0), -15_000))
    }

    @Test fun seekingBackFromTheStartOfTheRecordingStopsAtItsStart() {
        assertEquals(FilePoint(0, 0), clock.seekBy(FilePoint(0, 10_000), -15_000))
        assertEquals(FilePoint(0, 0), clock.seekBy(FilePoint(0, 0), -15_000))
    }

    @Test fun seekingForwardPastTheEndOfTheRecordingStopsAtItsEnd() {
        assertEquals(FilePoint(2, 30_000), clock.seekBy(FilePoint(2, 10_000), 30_000))
        assertEquals(FilePoint(2, 30_000), clock.seekBy(FilePoint(2, 30_000), 30_000))
    }

    @Test fun aPlaceOutsideItsFileIsClampedFirst() {
        // A player may report a little past the pack's duration; that is the file's end, not the next file.
        assertEquals(60_000L, clock.toRecording(FilePoint(0, 61_000)))
        assertEquals(FilePoint(1, 0), clock.seekBy(FilePoint(0, 70_000), 0))
        assertEquals(FilePoint(0, 0), clock.clamp(FilePoint(-1, 5)))
        assertEquals(FilePoint(2, 30_000), clock.clamp(FilePoint(7, 5)))
    }

    @Test fun anEmptyRecordingHasOnePlace() {
        val empty = RecordingClock(emptyList())
        assertEquals(0L, empty.totalMs)
        assertEquals(FilePoint(0, 0), empty.at(1_000))
        assertEquals(FilePoint(0, 0), empty.seekBy(FilePoint(0, 0), 30_000))
    }

    @Test fun aPartTheCatalogGivesNoLengthKeepsItsPlaceAndCanBeSeekedIn() {
        // Review round 1, area A, finding 10. The catalog says 0 s for a section LibriVox gives no
        // playtime for. The playback service clamps the place it loads at (PlaybackDirector.load)
        // and every seek (personSeek, seekBy) with this clock.
        val clock = Recording.of("70002", "T", null, listOf(io.github.andrepaim.libretto.data.AudioFile("one.mp3", "One", 0, "", 0, "https://example.invalid/one.mp3")), null, locate = { _, _ -> null }).clock
        assertEquals("a place saved two minutes in is loaded there", FilePoint(0, 120_000), clock.clamp(FilePoint(0, 120_000)))
        assertEquals("30 s forward from 1:00 is 1:30", FilePoint(0, 90_000), clock.seekBy(FilePoint(0, 60_000), 30_000))
        assertEquals("back past its start stops there", FilePoint(0, 0), clock.seekBy(FilePoint(0, 10_000), -30_000))
    }

    @Test fun aPartOfUnknownLengthBetweenKnownOnesIsEnteredForwardsAndNeverCrossedByAnAmount() {
        // Issue #52: 60 s, unknown, 30 s.
        val mixed = RecordingClock(listOf(60_000L, 0L, 30_000L))
        assertEquals(FilePoint(1, 10_000), mixed.seekBy(FilePoint(0, 50_000), 20_000))
        assertEquals("not crossed into the next part", FilePoint(1, 400_000), mixed.seekBy(FilePoint(1, 370_000), 30_000))
        assertEquals("not entered backwards: its length is not known", FilePoint(2, 0), mixed.seekBy(FilePoint(2, 10_000), -30_000))
        assertEquals("back from it into a known part", FilePoint(0, 50_000), mixed.seekBy(FilePoint(1, 5_000), -15_000))
        assertEquals(false, mixed.known(1))
    }
}
