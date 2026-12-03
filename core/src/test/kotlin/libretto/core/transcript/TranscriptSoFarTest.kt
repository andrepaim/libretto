package libretto.core.transcript

import libretto.core.transcript.TranscriptFixtures.p
import libretto.core.transcript.TranscriptFixtures.part
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The transcript cut at the place heard: everything that ended by then, nothing after, and what is missing. */
class TranscriptSoFarTest {
    private val p0 = part(0, listOf(p(0, 1000, "The ferry left at dawn."), p(1500, 3000, "Nobody waved."), p(6000, 7000, "Later, rain.")), durationMs = 8000)
    private val p2 = part(2, listOf(p(500, 1500, "A second morning."), p(1500, 2500, "The lantern broke."), p(2600, 2900, "Silence.")), durationMs = 3000)
    private val p3 = part(3, listOf(p(0, 800, "Half."), p(900, 1900, "Made.")), throughMs = 2000, durationMs = 9000, complete = false)
    private val all = RecordingTranscript.of("90001", 4, listOf(p0, p2, p3)) { null }

    @Test fun cutsAfterTheLastPhraseThatEnded() {
        // At 2400 ms into part 2 "The lantern broke." is still being spoken: it is not included.
        val s = TranscriptSoFar.cut(all, TranscriptPlace(2, 2400))!!
        assertEquals(PhraseRef(2, 0), s.last)
        assertEquals(listOf(0, 2), s.parts.map { it.part })
        assertEquals(listOf("A second morning."), s.parts[1].phrases.map { it.text })
        assertFalse("lantern" in s.text())
        assertTrue("dawn" in s.text())
        // A phrase ending exactly at the place is heard.
        val exact = TranscriptSoFar.cut(all, TranscriptPlace(2, 2500))!!
        assertEquals(PhraseRef(2, 1), exact.last)
        assertTrue("lantern" in exact.text())
        assertFalse("Silence" in exact.text())
    }

    @Test fun namesWhatIsMissingBeforeThePlace() {
        val s = TranscriptSoFar.cut(all, TranscriptPlace(2, 2400))!!
        assertEquals(listOf(Gap(1, Coverage.None)), s.missing)
        // In part 3, past what is made of it: the part itself is missing from 2000 ms on.
        val later = TranscriptSoFar.cut(all, TranscriptPlace(3, 5000))!!
        assertEquals(listOf(Gap(1, Coverage.None), Gap(3, Coverage.Partly(2000, 9000))), later.missing)
        assertEquals(PhraseRef(3, 1), later.last)
        // Within what is made of part 3: nothing of part 3 is missing.
        val within = TranscriptSoFar.cut(all, TranscriptPlace(3, 1950))!!
        assertEquals(listOf(Gap(1, Coverage.None)), within.missing)
        // Parts after the place are never named.
        val early = TranscriptSoFar.cut(all, TranscriptPlace(0, 1200))!!
        assertEquals(emptyList<Gap>(), early.missing)
    }

    @Test fun textIsParagraphsInOrder() {
        val s = TranscriptSoFar.cut(all, TranscriptPlace(2, 3000))!!
        assertEquals(
            "The ferry left at dawn. Nobody waved.\n\nLater, rain.\n\nA second morning. The lantern broke. Silence.",
            s.text(),
        )
        assertEquals(listOf("The ferry left at dawn. Nobody waved.", "Later, rain."), s.parts[0].paragraphs)
        assertTrue(s.parts[0].whole)
    }

    @Test fun theStartAndOutside() {
        val start = TranscriptSoFar.cut(all, TranscriptPlace(0, 0))!!
        assertNull(start.last)
        assertTrue(start.isEmpty)
        assertEquals("", start.text())
        assertNull(TranscriptSoFar.cut(all, TranscriptPlace(4, 0)))
        assertNull(TranscriptSoFar.cut(all, TranscriptPlace(-1, 0)))
    }

    @Test fun nothingAfterThePlaceIsReachable() {
        val s = TranscriptSoFar.cut(all, TranscriptPlace(0, 3500))!!
        val words = s.parts.flatMap { it.phrases }.map { it.text } + s.parts.flatMap { it.paragraphs } + s.text()
        for (w in listOf("rain", "morning", "lantern", "Half", "Made")) assertTrue(words.none { w in it })
    }
}
