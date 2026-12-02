package io.github.andrepaim.libretto.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** proposal.md section 7, "What each recording offers": the four labels, worked out from what a recording has. */
class OffersTest {
    @Test fun aRecordingWithNothingIsAudioOnlyAndNothingElse() {
        assertEquals(listOf(Label.AUDIO_ONLY), Offers().labels)
        assertTrue(Offers().audioOnly)
    }

    @Test fun readAlongReadyStandsAlone() {
        assertEquals(listOf(Label.READ_ALONG_READY), Offers(readAlong = true).labels)
        assertEquals(listOf(Label.READ_ALONG_READY), Offers(readAlong = true, text = true, transcript = true).labels)
    }

    @Test fun textAndTranscriptAppearOnlyWhenTheRecordingHasThem() {
        assertEquals(listOf(Label.TEXT_AVAILABLE, Label.TRANSCRIPT), Offers(text = true, transcript = true).labels)
        assertEquals(listOf(Label.TRANSCRIPT), Offers(transcript = true).labels)
        assertEquals(listOf(Label.TEXT_AVAILABLE), Offers(text = true).labels)
        assertFalse(Offers(transcript = true).audioOnly)
    }

    @Test fun aWorkShowsTheBestItsRecordingsOffer() {
        assertEquals(Offers(readAlong = true), Offers.best(listOf(Offers(), Offers(readAlong = true), Offers(transcript = true))))
        assertEquals(Offers(text = true, transcript = true), Offers.best(listOf(Offers(text = true), Offers(transcript = true), Offers())))
        assertEquals(listOf(Label.AUDIO_ONLY), Offers.best(listOf(Offers(), Offers())).labels)
    }

    @Test fun lengthBucketsMeetWithoutGaps() {
        assertTrue(119 * 60_000L in LengthBucket.UNDER_2_H)
        assertTrue(120 * 60_000L in LengthBucket.FROM_2_TO_5_H)
        assertTrue(37 * 3_600_000L in LengthBucket.OVER_10_H)
    }

    @Test fun aBlankQueryFindsNothingUnlessItAsksForEverything() {
        assertTrue(SearchQuery("  ").isBlank)
        assertFalse(SearchQuery("", Filters(language = "de")).isBlank)
        assertFalse(SearchQuery(everything = true).isBlank)
        assertEquals(2, Filters(language = "en", readAlongOnly = true).count)
    }
}
