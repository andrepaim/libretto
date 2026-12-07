package libretto.core.companion

import libretto.core.transcript.Coverage
import libretto.core.transcript.RecordingTranscript
import libretto.core.transcript.TranscriptPlace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * The planted-facts check for a recording followed from its transcript: invented names are
 * planted in the transcript of *The Lantern Ferry* ([LanternFerry]), and nothing the app adds to a
 * request (transcript text, recaps, earlier conversation) holds a name heard after the place, for
 * every feature, at places inside phrases, at their ends and in the pauses between them, with
 * recaps stored from later places, and with parts that have no transcript. What the person
 * chose (the name pressed, the question typed) is taken out first, as in [PlantedFactsTest].
 */
class TranscriptPlantedFactsTest {
    private val budget = Budget(1200)
    private val words = LanternFerry.facts.keys

    private fun driver(rec: Recorder, recaps: RecapStore = InMemoryRecapStore(), talk: ConversationStore = InMemoryConversationStore()) =
        CompanionDriver(rec, recaps, talk, budget)

    private fun assertNothingLater(rec: Recorder, part: Int, ms: Long, what: String, userText: List<String> = emptyList(), from: Int = 0) {
        val later = LanternFerry.laterThan(part, ms)
        for ((n, call) in rec.calls.withIndex()) {
            if (n < from) continue
            var input = call.input
            for (u in userText) input = input.replace(u, "")
            val sent = (call.instructions + "\n" + input).lowercase()
            for (word in later) if (sent.contains(word)) fail("$what at part $part, $ms ms: request $n holds the later fact '$word':\n${call.input}")
            // A part's catalog title is read aloud at its phrase 4: not sent before that is heard (#147).
            for ((p, title) in LanternFerry.titles.withIndex()) {
                if (!LanternFerry.heard(p, 4, part, ms) && call.input.contains(title)) fail("$what at part $part, $ms ms: request $n holds part ${p + 1}'s title, not heard yet:\n${call.input}")
            }
        }
    }

    /** The last phrase of the transcript that ended by the place, as the test works it out. */
    private fun lastHeard(t: RecordingTranscript, part: Int, ms: Long): Pair<Int, Int>? {
        for (p in part downTo 0) {
            val phrases = t.part(p)?.phrases ?: continue
            val n = if (p == part) phrases.count { it.endMs <= ms } else phrases.size
            if (n > 0) return p to n - 1
        }
        return null
    }

    private fun everyFeature(t: RecordingTranscript, part: Int, ms: Long, rec: Recorder, recaps: RecapStore, talk: ConversationStore) {
        val book = LanternFerry.cut(t, part, ms)
        val d = driver(rec, recaps, talk)
        var mark = rec.calls.size
        fun check(what: String, vararg userText: String) {
            assertNothingLater(rec, part, ms, what, userText.toList(), from = mark)
            mark = rec.calls.size
        }

        runSync { d.storySoFar(book) }
        check("The story so far")
        val question = "What has happened so far, and who is the ferryman?"
        runSync { d.ask(book, question) }
        check("Ask", question)

        val (hp, hi) = lastHeard(t, part, ms)!!
        // Who is this? on a name pressed in the last phrase heard, and in the phrase after it.
        runSync { d.whoIsInPhrase(book, "Brindlecove", hp, hi) }
        check("Who is this? (Brindlecove, heard)", "Brindlecove")
        val next = t.part(hp)!!.phrases.size.let { n -> if (hi + 1 < n) hp to hi + 1 else (hp + 1).takeIf { it < 4 }?.let { it to 0 } }
        if (next != null && !LanternFerry.heard(next.first, next.second, part, ms)) {
            val calls = rec.calls.size
            assertTrue(runSync { d.whoIsInPhrase(book, "Vexholm", next.first, next.second) } is Reply.PastYourPlace)
            assertTrue(runSync { d.explainPhrase(book, next.first, next.second, "Português") } is Reply.PastYourPlace)
            assertEquals("a phrase not yet heard sends nothing", calls, rec.calls.size)
        }
        runSync { d.explainPhrase(book, hp, hi) }
        check("Explain (the last phrase heard)")
    }

    @Test fun nothingAddedHoldsALaterFactForAnyFeatureAtAnyPlace() {
        val t = LanternFerry.transcript()
        for (part in 0..3) for (ms in LanternFerry.places(part)) {
            if (lastHeard(t, part, ms) == null) continue
            everyFeature(t, part, ms, Recorder(words), InMemoryRecapStore(), InMemoryConversationStore())
        }
    }

    /** A name read from the page can run on past the place: only its words the book so far has are sent. */
    @Test fun ofANamePressedOnlyTheWordsHeardAreSent() {
        val t = LanternFerry.transcript()
        val (part, i) = LanternFerry.facts.getValue("ostrevane")
        val book = LanternFerry.cut(t, part, LanternFerry.end(i - 1))
        // The longest run of the name's words heard in that order goes ("of" was heard, but never after "Brindlecove").
        val heard = mapOf("Brindlecove Xu" to "Brindlecove", "Brindlecove of Ostrevane" to "Brindlecove", "Tobias Brindlecove Ostrevane" to "Tobias Brindlecove")
        for ((name, known) in heard) {
            val rec = Recorder(words)
            assertTrue(runSync { driver(rec).whoIs(book, name) } is Reply.Answered)
            val sent = rec.calls.last().input
            assertTrue(sent, sent.endsWith("== The name ==\n$known"))
            assertFalse(sent, Regex("\\bXu\\b").containsMatchIn(sent) || sent.lowercase().contains("ostrevane"))
        }
        // A name the book so far has none of sends nothing.
        val rec = Recorder(words)
        assertEquals(Reply.NotInBookYet("Ostrevane Xu"), runSync { driver(rec).whoIs(book, "Ostrevane Xu") })
        assertTrue(rec.calls.isEmpty())
    }

    @Test fun aPhraseStillBeingSpokenIsNotSent() {
        val t = LanternFerry.transcript()
        val (part, i) = LanternFerry.facts.getValue("zandrethil")
        val inside = Recorder(words)
        runSync { driver(inside).storySoFar(LanternFerry.cut(t, part, LanternFerry.end(i) - 1)) }
        assertTrue(inside.calls.none { "zandrethil" in it.input.lowercase() })
        // A millisecond later the phrase has ended, and is sent: the check above is not empty.
        val ended = Recorder(words)
        runSync { driver(ended).storySoFar(LanternFerry.cut(t, part, LanternFerry.end(i))) }
        assertTrue(ended.calls.last().input.lowercase().contains("zandrethil"))
    }

    @Test fun atTheEndEveryFactReachesTheRequestsThroughTheRecaps() {
        val t = LanternFerry.transcript()
        val rec = Recorder(words)
        val r = runSync { driver(rec).storySoFar(LanternFerry.cut(t, 3, LanternFerry.length(3))) } as Reply.Answered
        for (w in words) assertTrue("'$w' is in the final request", rec.calls.last().input.lowercase().contains(w))
        assertTrue(r.text, words.all { r.text.contains(it) })
    }

    @Test fun nothingAddedHoldsALaterFactWithRecapsStoredFromLaterPlaces() {
        val t = LanternFerry.transcript()
        val recaps = InMemoryRecapStore()
        val talk = InMemoryConversationStore()
        // Forward through the recording, then back, with the same stores: going back finds recaps
        // and turns made further on.
        runSync { driver(Recorder(words), recaps, talk).storySoFar(LanternFerry.cut(t, 3, LanternFerry.length(3))) }
        runSync { driver(Recorder(words), recaps, talk).ask(LanternFerry.cut(t, 3, LanternFerry.length(3)), "Who is everyone?") }
        val places = (0..3).flatMap { p -> LanternFerry.places(p).map { p to it } }.filter { (p, ms) -> lastHeard(t, p, ms) != null }
        for ((part, ms) in places.reversed() + places) everyFeature(t, part, ms, Recorder(words), recaps, talk)
        assertTrue(recaps.all().size > 10)
    }

    @Test fun nothingAddedHoldsALaterFactWhenFoldingLongRecaps() {
        val t = LanternFerry.transcript()
        val recaps = InMemoryRecapStore()
        var folded = false
        for (part in 0..3) for (ms in LanternFerry.places(part).filterIndexed { i, _ -> i % 3 == 0 }) {
            if (lastHeard(t, part, ms) == null) continue
            val rec = Recorder(words, pad = 12)
            runSync { driver(rec, recaps).storySoFar(LanternFerry.cut(t, part, ms)) }
            assertNothingLater(rec, part, ms, "The story so far, folding")
            folded = folded || recaps.all().any { it.kind == Recap.Kind.STORY }
        }
        assertTrue("some recaps were folded", folded)
    }

    // --- parts with no transcript -------------------------------------------------------------

    /** Part 1 has no transcript, part 2 only its first twelve phrases; parts 0 and 3 are complete. */
    private val gappy = LanternFerry.transcript(listOf(LanternFerry.part(0), LanternFerry.part(2, upTo = 12), LanternFerry.part(3)))

    @Test fun withMissingPartsNothingLaterIsSentAndTheMissingPartsAreNamed() {
        for (ms in LanternFerry.places(3)) {
            if (lastHeard(gappy, 3, ms) == null) continue
            everyFeature(gappy, 3, ms, Recorder(words), InMemoryRecapStore(), InMemoryConversationStore())
        }
        val book = LanternFerry.cut(gappy, 3, LanternFerry.end(20))
        assertEquals(listOf(1, 2), book.missing.map { it.part })
        assertEquals(Coverage.None, book.missing[0].coverage)
        assertTrue(book.missing[1].coverage is Coverage.Partly)
        assertEquals("Chapter Two: The Toll", book.missing[0].title)
        val rec = Recorder(words)
        runSync { driver(rec).storySoFar(book) }
        val final = rec.calls.last()
        assertTrue(final.input, final.input.contains("Part 2 (Chapter Two: The Toll): no transcript yet"))
        assertTrue(final.input, final.input.contains("Part 3 (Chapter Three: The Flood): transcribed only up to 0:49"))
        assertTrue(final.instructions, final.instructions.contains("no transcript yet"))
    }

    @Test fun thePlacesOwnPartNotYetTranscribedThatFarIsMissingToo() {
        val t = LanternFerry.transcript(listOf(LanternFerry.part(0), LanternFerry.part(1, upTo = 10)))
        val book = LanternFerry.cut(t, 1, LanternFerry.end(20))
        assertEquals(listOf(1), book.missing.map { it.part })
        // The limit is the last phrase there is: the transcript has not reached the place.
        assertEquals(TranscriptPlace(1, LanternFerry.end(20)), book.heard)
        assertTrue(book.label.opening, book.label.opening.startsWith("A cart went by"))
        everyFeature(t, 1, LanternFerry.end(20), Recorder(words), InMemoryRecapStore(), InMemoryConversationStore())
    }

    @Test fun explainAndWhoIsWorkOnAPhraseWhosePartHasATranscript() {
        val book = LanternFerry.cut(gappy, 3, LanternFerry.end(20))
        val rec = Recorder(words)
        val d = driver(rec)
        // Part 2 has its first twelve phrases: phrase 9 names Zandrethil.
        val explained = runSync { d.explainPhrase(book, 2, 9) }
        assertTrue(explained is Reply.Answered)
        assertTrue(rec.calls.last().input.contains("The flood carried away the house of old Zandrethil."))
        val who = runSync { d.whoIsInPhrase(book, "Zandrethil", 2, 9) }
        assertTrue(who is Reply.Answered)
        // Part 1 has none: nothing is sent.
        val calls = rec.calls.size
        assertEquals(Reply.NotInBookYet("Ostrevane"), runSync { d.whoIsInPhrase(book, "Ostrevane", 1, 7) })
        assertTrue(runSync { d.explainPhrase(book, 1, 7) } is Reply.NotInBookYet)
        assertEquals(calls, rec.calls.size)
    }

    @Test fun withNoTranscriptUpToThePlaceThereIsNoBook() {
        val onlyLater = LanternFerry.transcript(listOf(LanternFerry.part(3)))
        assertNull(BookSoFar.cut(onlyLater, TranscriptPlace(1, 30_000), LanternFerry.titles::getOrNull))
        // Before the first phrase of the first part has ended.
        assertNull(BookSoFar.cut(LanternFerry.transcript(), TranscriptPlace(0, 2_999), LanternFerry.titles::getOrNull))
        // A part the recording does not have.
        assertNull(BookSoFar.cut(LanternFerry.transcript(), TranscriptPlace(9, 0), LanternFerry.titles::getOrNull))
        assertNotNull(BookSoFar.cut(onlyLater, TranscriptPlace(3, 3_000), LanternFerry.titles::getOrNull))
    }

    // --- what is sent -------------------------------------------------------------------------

    @Test fun noArtefactOfTheRecogniserIsSent() {
        val t = LanternFerry.transcript()
        val rec = Recorder(words)
        val book = LanternFerry.cut(t, 3, LanternFerry.length(3))
        val d = driver(rec)
        runSync { d.storySoFar(book) }
        runSync { d.ask(book, "What did the heron do?") }
        runSync { d.whoIsInPhrase(book, "Brindlecove", 3, 15) }
        runSync { d.explainPhrase(book, 3, 4) }
        for (c in rec.calls) {
            val s = c.input.lowercase()
            for (a in listOf("[music]", "[blank_audio]", "librivox", "public domain", "please visit", "anna field")) assertFalse("'$a' was sent:\n${c.input}", s.contains(a))
        }
        // The line heard twice is sent once; the chapter's title, read before the notice, stays.
        val twice = LanternFerry.texts(0)[17]
        val part0 = rec.calls.filter { it.input.contains("Line 1.") }
        assertTrue(part0.isNotEmpty())
        for (c in part0) assertTrue(c.input.split(twice).size <= 2)
        assertTrue(rec.calls.any { it.input.contains("Chapter one of The Lantern Ferry.") })
    }

    @Test fun theInstructionsSayTheTextIsATranscriptAndThoseForAnEditionDoNot() {
        val rec = Recorder(words)
        val book = LanternFerry.cut(LanternFerry.transcript(), 2, LanternFerry.end(10))
        val d = driver(rec)
        runSync { d.storySoFar(book) }
        runSync { d.ask(book, "Who keeps the toll?") }
        runSync { d.whoIsInPhrase(book, "Brindlecove", 2, 10) }
        runSync { d.explainPhrase(book, 2, 10) }
        for (c in rec.calls) {
            assertTrue(c.instructions, c.instructions.contains("transcript made by speech recognition"))
            assertTrue(c.instructions, c.instructions.contains("Use only the text supplied"))
        }
        val edition = Recorder(SaltRoad.facts.keys)
        val e = SaltRoad.cut(SaltRoad.chapterSentences("CHAPTER II. The Inn at the Crossing").last())
        runSync { driver(edition).storySoFar(e) }
        runSync { driver(edition).explain(e, e.limit) }
        for (c in edition.calls) assertFalse(c.instructions, c.instructions.contains("transcript"))
    }

    @Test fun theLabelNamesThePartAndTheOpeningOfTheLastPhraseHeard() {
        val book = LanternFerry.cut(LanternFerry.transcript(), 1, LanternFerry.end(7) + 200)
        assertEquals(LimitLabel("Chapter Two: The Toll", "At the toll house a clerk…"), book.label)
        assertTrue(book.isTranscript)
        assertNull(book.edition)
        assertEquals(TranscriptPlace(1, LanternFerry.end(7) + 200), book.heard)
        assertEquals(listOf("Part 1 (Chapter One: The Lantern)", "Part 2 (Chapter Two: The Toll)"), book.sections().map { it.title })
    }
}
