package libretto.core.companion

import libretto.core.transcript.Phrase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What is taken out of a transcript before any of it is sent (formats.md section 14, "What is sent of a transcript"). */
class TranscriptCleaningTest {
    private fun clean(text: String, startMs: Long = 600_000) = TranscriptCleaning.phrase(text, startMs)

    @Test fun theRecognisersTagsForWhatIsNotSpeechAreTakenOut() {
        assertNull(clean("[BLANK_AUDIO]"))
        assertNull(clean("[MUSIC]"))
        assertNull(clean("[ Silence ]"))
        assertNull(clean("(music playing)"))
        assertNull(clean("(SOUND)"))
        assertNull(clean("♪ ♪"))
        assertNull(clean("*sighs*"))
        assertNull(clean("..."))
        assertEquals("Chapter one.", clean("[MUSIC] Chapter one."))
        assertEquals("She laughed and went on.", clean("She laughed (laughs) and went on."))
        // Brackets of the book's own words stay: only the recogniser's tags go.
        assertEquals("He said (to nobody) that it was late.", clean("He said (to nobody) that it was late."))
    }

    @Test fun theLibriVoxNoticeIsTakenOutAndWhatWasReadWithItStays() {
        assertEquals("Chapter three of The Crocodile.", clean("Chapter three of The Crocodile. This is a LibriVox recording. All LibriVox recordings are in the public domain.", 0))
        assertNull(clean("For more information or to volunteer, please visit librivox.org.", 5_000))
        assertNull(clean("Read by Anna Field.", 9_000))
        assertNull(clean("This recording is in the public domain."))
        assertNull(clean("Recording by Anna Field, in Lisbon."))
        assertEquals("End of chapter three.", clean("End of chapter three. Recording by Anna Field."))
        // Mis-heard as the recogniser often writes it.
        assertNull(clean("This is a Libri Vox recording.", 1_000))
        // "Read by" is a notice only at the start of a part.
        assertEquals("Read by the fire, the letter seemed shorter.", clean("Read by the fire, the letter seemed shorter."))
    }

    @Test fun aSentenceHeardSeveralTimesInARowIsKeptOnce() {
        assertEquals("I will go. Now.", clean("I will go. I will go. I will go. Now."))
    }

    @Test fun aPhraseThatRepeatsTheOneBeforeIsDropped() {
        val phrases = listOf(
            Phrase(0, 1000, "This is a LibriVox recording."),
            Phrase(1000, 2000, "The river ran brown."),
            Phrase(2000, 3000, "The river ran brown."),
            Phrase(3000, 4000, "the river, ran brown!"),
            Phrase(4000, 5000, "[BLANK_AUDIO]"),
            Phrase(5000, 6000, "Then the bell rang."),
            Phrase(6000, 7000, "The river ran brown."),
        )
        assertEquals(listOf(1 to "The river ran brown.", 5 to "Then the bell rang.", 6 to "The river ran brown."), TranscriptCleaning.rows(phrases))
    }
}
