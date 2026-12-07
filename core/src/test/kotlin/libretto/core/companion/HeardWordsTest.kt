package libretto.core.companion

import libretto.core.transcript.AudioIdentity
import libretto.core.transcript.PartTranscript
import libretto.core.transcript.Phrase
import libretto.core.transcript.RecordingTranscript
import libretto.core.transcript.SpeechModel
import libretto.core.transcript.TranscriptPlace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Ignore
import org.junit.Test

/**
 * Words the listener has not heard yet that reach a request by another path than the transcript
 * text itself: a part's title from the catalog, and a pressed name whose words were each heard
 * somewhere before but not in that order.
 */
class HeardWordsTest {
    private fun driver(rec: Recorder) = CompanionDriver(rec, InMemoryRecapStore(), InMemoryConversationStore(), Budget(1200))

    /**
     * LibriVox's section title of the part being heard ("Chapter Three: The Flood") is read aloud
     * a few phrases into the part (phrase 4 of each part of The Lantern Ferry), and the word
     * "flood" is first heard there. Before that, neither the heading of the part's text nor the
     * notice of a part with no transcript may name it.
     */
    @Test fun thePartTitleIsNotSentBeforeItIsHeard() {
        val title = LanternFerry.titles[2]
        assertTrue(title.endsWith("The Flood"))
        assertTrue("the title is read aloud at phrase 4", LanternFerry.texts(2)[4].startsWith(title))
        for (p in 0..1) assertFalse(LanternFerry.texts(p).any { it.contains("flood", ignoreCase = true) })

        // Part 3 (index 2) transcribed, the place after its second phrase: the title is not heard yet.
        val heading = Recorder(emptyList())
        runSync { driver(heading).storySoFar(LanternFerry.cut(LanternFerry.transcript(), 2, LanternFerry.end(1))) }
        // Part 3 not transcribed yet (recognition behind the listener), the place five seconds in.
        val notice = Recorder(emptyList())
        val behind = LanternFerry.transcript((0..1).map { LanternFerry.part(it) })
        runSync { driver(notice).storySoFar(LanternFerry.cut(behind, 2, 5_000)) }
        val sent = (heading.calls.map { "in the heading of the part's text" to it.input } + notice.calls.map { "in the notice of a part with no transcript" to it.input })
            .filter { it.second.contains("flood", ignoreCase = true) }
        assertTrue("a part title not yet heard was sent: " + sent.joinToString("\n\n") { "${it.first}:\n${it.second.lines().filter { l -> l.contains("Flood") }.joinToString("\n")}" }, sent.isEmpty())
        // The part is named by its number; the parts before it, heard through, by their titles.
        assertTrue(heading.calls.last().input, heading.calls.last().input.contains("== The text of Part 3, from its start"))
        assertTrue(notice.calls.last().input, notice.calls.last().input.contains("Part 3: no transcript yet."))
        assertTrue(heading.calls.last().input, heading.calls.last().input.contains("Part 2 (Chapter Two: The Toll)"))
        // Once the reader has said it, the title is the part's name.
        val after = Recorder(emptyList())
        runSync { driver(after).storySoFar(LanternFerry.cut(LanternFerry.transcript(), 2, LanternFerry.end(4))) }
        assertTrue(after.calls.last().input, after.calls.last().input.contains("== The text of Part 3 (Chapter Three: The Flood), from its start"))
    }

    /**
     * The last phrase heard ends "... was Alice"; the next, not heard yet, begins "Li". "Li" was
     * heard earlier as someone else. Who is this? on "Alice Li" (as the page reads the name across
     * the two phrases) must not send the name joined to the word not heard yet.
     */
    @Test fun aNameWhoseLastWordWasHeardOnlyElsewhereIsNotSentWhole() {
        val phrases = listOf(
            Phrase(0, 3_000, "Chapter one."),
            Phrase(4_000, 7_000, "Li kept the inn by the river."),
            Phrase(8_000, 11_000, "The guest at the door was Alice"),
            Phrase(12_000, 15_000, "Li arrived with the post."),
        )
        val part = PartTranscript("80001", 0, "part_1.mp3", AudioIdentity(1_000, "a".repeat(40)), 15_000, SpeechModel("base", "b".repeat(64)), "en", null, 15_000, true, phrases)
        val transcript = RecordingTranscript.of("80001", 1, listOf(part)) { null }
        val book = BookSoFar.cut(transcript, TranscriptPlace(0, 11_500)) { null }!!
        val rec = Recorder(emptyList())
        runSync { driver(rec).whoIsInPhrase(book, "Alice Li", 0, 2) }
        assertTrue("the name was asked about", rec.calls.isNotEmpty())
        for (c in rec.calls) assertFalse("the name was sent joined to the word not heard yet:\n${c.input}", c.input.contains("Alice Li"))
        assertTrue(rec.calls.last().input, rec.calls.last().input.endsWith("== The name ==\nAlice"))
        // Heard whole, in that order, the name goes whole; words heard only out of order do not.
        assertEquals("Alice", book.knownPartOf("Alice Li"))
    }

    @Test fun aNameHeardWholeInOrderIsSentWhole() {
        val phrases = listOf(
            Phrase(0, 3_000, "Alice Li kept the inn by the river."),
            Phrase(4_000, 7_000, "The guest at the door was Li, not Alice."),
        )
        val part = PartTranscript("80001", 0, "part_1.mp3", AudioIdentity(1_000, "a".repeat(40)), 7_000, SpeechModel("base", "b".repeat(64)), "en", null, 7_000, true, phrases)
        val book = BookSoFar.cut(RecordingTranscript.of("80001", 1, listOf(part)) { null }, TranscriptPlace(0, 7_000)) { null }!!
        assertEquals("Alice Li", book.knownPartOf("Alice Li"))
        // The longest run heard in order: "Li Alice" never was, so the first word alone.
        assertEquals("Li", book.knownPartOf("Li Alice Gray"))
        assertEquals(null, book.knownPartOf("Gray"))
    }
}
