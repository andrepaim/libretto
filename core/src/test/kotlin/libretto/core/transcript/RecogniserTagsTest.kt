package libretto.core.transcript

import libretto.core.transcript.TranscriptFixtures.p
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What whisper.cpp writes that is not speech: its tags, music signs, and phrases with nothing in them. */
class RecogniserTagsTest {
    @Test fun aTagAloneIsNotShown() {
        for (t in listOf("[BLANK_AUDIO]", "[MUSIC]", "[Music]", "[ Silence ]", "[SOUND]", "[inaudible]", " [BLANK_AUDIO] ", "[MUSIC] [MUSIC]")) {
            assertNull(t, RecogniserTags.clean(t))
        }
    }

    @Test fun aSoundDescribedInBracketsOrStarsAloneIsNotShown() {
        for (t in listOf("(music)", "(upbeat music)", "*laughs*", "(Applause)", "♪", "♪ ♪", "(music) [BLANK_AUDIO]", "- (sighs)")) {
            assertNull(t, RecogniserTags.clean(t))
        }
    }

    @Test fun emptyAndPunctuationOnlyPhrasesAreNotShown() {
        for (t in listOf("", "   ", ".", "...", "-", ">>", "…")) assertNull("'$t'", RecogniserTags.clean(t))
    }

    @Test fun aTagInsideSpeechIsTakenOutAndTheWordsStay() {
        assertEquals("Chapter one.", RecogniserTags.clean("[MUSIC] Chapter one."))
        assertEquals("The ferry left at dawn.", RecogniserTags.clean("The ferry left [BLANK_AUDIO] at dawn."))
        assertEquals("Read by Tess.", RecogniserTags.clean(">> Read by Tess."))
        assertEquals("La la.", RecogniserTags.clean("♪ La la. ♪"))
    }

    @Test fun speechWithRoundBracketsOrStarsKeepsThem() {
        // Only a phrase that is nothing but a described sound is left out: the reader's words stay as heard.
        assertEquals("He said (to no one) that it was late.", RecogniserTags.clean("He said (to no one) that it was late."))
        assertEquals("A *very* long night.", RecogniserTags.clean("A *very* long night."))
    }

    @Test fun ordinarySpeechIsUnchanged() {
        val s = "Nobody waved, and the gulls followed us out."
        assertEquals(s, RecogniserTags.clean(s))
        assertEquals("Two  spaces.".replace("  ", " "), RecogniserTags.clean("Two  spaces."))
    }

    @Test fun shownSaysWhetherAPhraseIsShown() {
        assertTrue(RecogniserTags.shown(p(0, 1000, "Chapter one.")))
        assertFalse(RecogniserTags.shown(p(0, 1000, "[BLANK_AUDIO]")))
    }
}
