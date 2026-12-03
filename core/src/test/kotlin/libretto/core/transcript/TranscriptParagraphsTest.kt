package libretto.core.transcript

import org.junit.Test
import org.junit.Assert.assertEquals

/**
 * The paragraphs of a part's phrases. Found on a real LibriVox recording: the recogniser's phrases
 * follow one another with no pause between them, so only the length started paragraphs, and more
 * than half of them began in the middle of a sentence ("he shouted, this time in a" / "positive
 * squeal.").
 */
class TranscriptParagraphsTest {
    private fun phrases(vararg texts: String): List<Phrase> {
        var t = 0L
        return texts.map { s -> Phrase(t, t + 1_000, s).also { t += 1_000 } }
    }

    private fun texts(ps: List<Phrase>, maxChars: Int) = TranscriptParagraphs.of(0, ps, maxChars = maxChars).map { it.text }

    @Test fun aLongParagraphEndsAtTheEndOfASentenceNotInsideOne() {
        val ps = phrases("One two three.", "Four five six", "seven eight.", "Nine ten.")
        // 20 characters: "One two three." fits, "Four five six" would pass it, but the sentence goes on into "seven eight.".
        assertEquals(listOf("One two three.", "Four five six seven eight.", "Nine ten."), texts(ps, maxChars = 20))
    }

    @Test fun aSentenceEndsAtClosingQuotesAndOtherMarks() {
        val ps = phrases("“Who is it?”", "he asked", "at once!", "“Nobody.”", "Wait…", "Then rain.")
        assertEquals(listOf("“Who is it?”", "he asked at once!", "“Nobody.”", "Wait…", "Then rain."), texts(ps, maxChars = 12))
    }

    @Test fun aSentenceThatNeverEndsIsCutAtTwiceTheLength() {
        val ps = phrases("aaaa bbbb", "cccc dddd", "eeee ffff", "gggg hhhh", "iiii jjjj")
        // 9 characters a phrase: past 10 the paragraph waits for a sentence's end, past 20 it is cut anyway.
        assertEquals(listOf("aaaa bbbb cccc dddd", "eeee ffff gggg hhhh", "iiii jjjj"), texts(ps, maxChars = 10))
    }

    @Test fun aPauseStillStartsAParagraphInsideASentence() {
        val ps = listOf(Phrase(0, 1_000, "And then"), Phrase(3_000, 4_000, "nothing."))
        assertEquals(listOf("And then", "nothing."), TranscriptParagraphs.of(0, ps).map { it.text })
    }

    @Test fun theParagraphsOfAGrowingTranscriptDoNotChangeButTheLast() {
        val ps = phrases("One two three.", "Four five six", "seven eight.", "Nine ten", "eleven", "twelve.", "Thirteen.")
        val whole = TranscriptParagraphs.of(0, ps, maxChars = 20)
        for (n in 1..ps.size) {
            val some = TranscriptParagraphs.of(0, ps.subList(0, n), maxChars = 20)
            assertEquals(whole.subList(0, some.size - 1), some.dropLast(1))
        }
    }
}
