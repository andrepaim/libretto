package libretto.core.transcript

import libretto.core.transcript.TranscriptFixtures.SHA1_A
import libretto.core.transcript.TranscriptFixtures.SHA1_B
import libretto.core.transcript.TranscriptFixtures.p
import libretto.core.transcript.TranscriptFixtures.part
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Lookups over a whole recording's transcript: four parts, part 1 missing, part 3 half made. */
class RecordingTranscriptTest {
    private val p0 = part(0, listOf(p(0, 1000, "The ferry left at dawn."), p(1500, 3000, "Nobody waved."), p(6000, 7000, "Later, rain.")), durationMs = 8000)
    private val p2 = part(2, listOf(p(500, 1500, "A second morning."), p(1500, 2500, "The ferry again.")), durationMs = 3000)
    private val p3 = part(3, listOf(p(0, 800, "Half."), p(900, 1900, "Made.")), throughMs = 2000, durationMs = 9000, complete = false)
    private val t = RecordingTranscript.of("90001", 4, listOf(p3, p0, p2)) { null }

    @Test fun partsAndGaps() {
        assertEquals(p0, t.part(0))
        assertNull(t.part(1))
        assertEquals(Coverage.Complete, t.coverage(0))
        assertEquals(Coverage.None, t.coverage(1))
        assertEquals(Coverage.Partly(2000, 9000), t.coverage(3))
        assertEquals(listOf(Gap(1, Coverage.None), Gap(3, Coverage.Partly(2000, 9000))), t.gaps)
        assertFalse(t.complete)
        assertEquals(7, t.phraseCount)
    }

    @Test fun thePhraseAtAPlace() {
        assertEquals(At(PhraseRef(0, 0), speaking = true, covered = true), t.at(0, 0))
        assertEquals(At(PhraseRef(0, 0), speaking = true, covered = true), t.at(0, 999))
        // In the pause after a phrase, the phrase is still the last one started, not being spoken.
        assertEquals(At(PhraseRef(0, 0), speaking = false, covered = true), t.at(0, 1200))
        assertEquals(At(PhraseRef(0, 1), speaking = true, covered = true), t.at(0, 1500))
        assertEquals(At(PhraseRef(0, 2), speaking = false, covered = true), t.at(0, 7900))
        // Before the first phrase of a part.
        assertEquals(At(null, speaking = false, covered = true), t.at(2, 100))
        // A part with no transcript, and a place past what is made of a part: gaps.
        assertEquals(At(null, speaking = false, covered = false), t.at(1, 500))
        assertEquals(At(PhraseRef(3, 1), speaking = false, covered = false), t.at(3, 5000))
        assertEquals(At(PhraseRef(3, 1), speaking = true, covered = true), t.at(3, 1000))
        // Outside the recording.
        assertEquals(At(null, speaking = false, covered = false), t.at(9, 0))
    }

    @Test fun placesNextAndPrevious() {
        assertEquals(TranscriptPlace(0, 1500), t.place(PhraseRef(0, 1)))
        assertEquals("Nobody waved.", t.phrase(PhraseRef(0, 1)).text)
        assertEquals(PhraseRef(0, 0), t.first())
        assertEquals(PhraseRef(3, 1), t.last())
        // Next and previous cross parts and pass over a part with no transcript.
        assertEquals(PhraseRef(0, 1), t.next(PhraseRef(0, 0)))
        assertEquals(PhraseRef(2, 0), t.next(PhraseRef(0, 2)))
        assertEquals(PhraseRef(3, 0), t.next(PhraseRef(2, 1)))
        assertNull(t.next(PhraseRef(3, 1)))
        assertEquals(PhraseRef(0, 2), t.previous(PhraseRef(2, 0)))
        assertNull(t.previous(PhraseRef(0, 0)))
    }

    @Test fun anEmptyTranscript() {
        val none = RecordingTranscript.of("90001", 2, emptyList()) { null }
        assertNull(none.first())
        assertEquals(listOf(Gap(0, Coverage.None), Gap(1, Coverage.None)), none.gaps)
        assertEquals(emptyList<Paragraph>(), none.paragraphs(0))
        assertEquals(emptyList<SearchHit>(), none.search("ferry"))
    }

    @Test fun aTranscriptOfOtherAudioIsNotUsed() {
        val now = mapOf(0 to AudioIdentity(1000, SHA1_B), 2 to AudioIdentity(1002, SHA1_A))
        val checked = RecordingTranscript.of("90001", 4, listOf(p0, p2, p3)) { now[it] }
        assertNull(checked.part(0))
        assertEquals(Coverage.OtherAudio, checked.coverage(0))
        assertEquals(p2, checked.part(2))
        // Part 3's audio is not known now: the transcript is used.
        assertEquals(p3, checked.part(3))
        assertEquals(PhraseRef(2, 0), checked.first())
    }

    @Test fun transcriptsOfAnotherRecordingOrPartAreLeftOut() {
        val other = part(1, listOf(p(0, 10, "Elsewhere.")), recording = "90002")
        val beyond = part(7, listOf(p(0, 10, "Beyond.")))
        val r = RecordingTranscript.of("90001", 4, listOf(p0, other, beyond)) { null }
        assertNull(r.part(1))
        assertEquals(1, r.gaps.count { it.part == 1 })
    }

    @Test fun audioIdentity() {
        val a = AudioIdentity(100, SHA1_A)
        assertEquals(AudioMatch.SAME, a.compare(AudioIdentity(100, SHA1_A)))
        assertEquals(AudioMatch.SAME, a.compare(AudioIdentity(null, SHA1_A)))
        assertEquals(AudioMatch.DIFFERENT, a.compare(AudioIdentity(100, SHA1_B)))
        assertEquals(AudioMatch.DIFFERENT, a.compare(AudioIdentity(101, null)))
        assertEquals(AudioMatch.DIFFERENT, a.compare(AudioIdentity(101, SHA1_A)))
        assertEquals(AudioMatch.UNKNOWN, a.compare(AudioIdentity(100, null)))
        assertEquals(AudioMatch.UNKNOWN, a.compare(AudioIdentity(null, null)))
        assertEquals(AudioMatch.UNKNOWN, a.compare(null))
        assertEquals(AudioMatch.UNKNOWN, AudioIdentity(null, null).compare(a))
    }

    @Test fun paragraphs() {
        // Part 0: a pause of 500 ms is not a new paragraph; one of 3000 ms is.
        val paras = t.paragraphs(0)
        assertEquals(2, paras.size)
        assertEquals(Paragraph(0, 0, 1, 0, 3000, "The ferry left at dawn. Nobody waved."), paras[0])
        assertEquals(Paragraph(0, 2, 2, 6000, 7000, "Later, rain."), paras[1])
        assertEquals(1, t.paragraphOf(PhraseRef(0, 2)))
        assertEquals(0, t.paragraphAt(0, 4000))
        assertEquals(-1, t.paragraphAt(2, 100))
        assertEquals(emptyList<Paragraph>(), t.paragraphs(1))
    }

    @Test fun searchFindsWordsAcrossPhrases() {
        assertEquals(listOf(SearchHit(PhraseRef(0, 0), 0), SearchHit(PhraseRef(2, 1), 0)), t.search("ferry"))
        // Case, accents and punctuation do not count; the last word may be a beginning.
        assertEquals(listOf(SearchHit(PhraseRef(0, 0), 0)), t.search("DAWN nob"))
        assertEquals(listOf(SearchHit(PhraseRef(3, 0), 0)), t.search("half, made"))
        assertEquals(emptyList<SearchHit>(), t.search("  "))
        assertEquals(emptyList<SearchHit>(), t.search("dragon"))
        assertEquals(1, t.search("the", limit = 1).size)
    }
}
