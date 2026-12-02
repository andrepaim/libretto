package libretto.core.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What each feature sends: the instructions, and the input built from the book so far. */
class RequestsTest {
    private val budget = Budget(1200)
    private val words = SaltRoad.facts.keys
    private val chapterTwo = SaltRoad.chapterSentences("CHAPTER II. The Inn at the Crossing")

    private fun driver(rec: Recorder) = CompanionDriver(rec, InMemoryRecapStore(), InMemoryConversationStore(), budget)

    @Test fun everyInstructionKeepsToTheSuppliedTextAndSaysWhenTheBookHasNotToldYet() {
        val rec = Recorder(words)
        val book = SaltRoad.cut(chapterTwo.last())
        val d = driver(rec)
        runSync { d.storySoFar(book) }
        runSync { d.ask(book, "Where is the map?") }
        runSync { d.whoIs(book, "Morvagh", pressedAt = chapterTwo[2]) }
        runSync { d.explain(book, chapterTwo[5]) }
        for (c in rec.calls) {
            assertTrue(c.instructions, c.instructions.contains("Use only the text supplied"))
            assertTrue(c.instructions, c.instructions.contains("has not told"))
        }
    }

    @Test fun theStorySoFarEndsWithTheTextUpToThePlace() {
        val rec = Recorder(words)
        val place = chapterTwo[3]
        runSync { driver(rec).storySoFar(SaltRoad.cut(place)) }
        val final = rec.calls.last().input
        assertTrue(final, final.contains(SaltRoad.sentenceText(place)))
        assertFalse(final, final.contains(SaltRoad.sentenceText(place + 1)))
        // Chapter I was recapped in its own request, and only the recap is in the final one.
        assertTrue(rec.calls.any { it.input.contains("CHAPTER I. The Ferry") && it.input.contains("bench") })
        assertFalse(final.contains("bench"))
        assertTrue(final, final.contains("Recap of CHAPTER I. The Ferry"))
    }

    @Test fun askSearchesTheBookSoFarAndAddsWhatItFinds() {
        val rec = Recorder(words)
        val place = SaltRoad.chapterSentences("CHAPTER IV. The Ring").last()
        val question = "What was engraved on the compass?"
        runSync { driver(rec).ask(SaltRoad.cut(place), question) }
        val final = rec.calls.last().input
        // The sentences of chapter I about the compass come back as an excerpt, with a neighbour.
        assertTrue(final, final.contains("[CHAPTER I. The Ferry] His daughter Quenneth worked the ropes"))
        assertTrue(final, final.contains("It was engraved with one word, Vellisandre"))
        assertTrue(final, final.endsWith("== The reader's question ==\n$question"))
    }

    @Test fun whoIsANameNotYetInTheBookSendsNothing() {
        val rec = Recorder(words)
        val r = runSync { driver(rec).whoIs(SaltRoad.cut(chapterTwo.last()), "Ossrinel", pressedAt = null) }
        assertEquals(Reply.NotInBookYet("Ossrinel"), r)
        assertEquals(0, rec.calls.size)
    }

    @Test fun whoIsSendsThePassagesThatNameThePerson() {
        val rec = Recorder(words)
        val place = SaltRoad.chapterSentences("CHAPTER III. The Bridge").last()
        runSync { driver(rec).whoIs(SaltRoad.cut(place), "Morvagh", pressedAt = chapterTwo[5]) }
        val final = rec.calls.last().input
        assertTrue(final, final.contains("He hid a folded map inside a jar of Tarrowind pickles"))
        assertTrue(final, final.contains("Morvagh"))
    }

    @Test fun explainSendsThePassageWithTextAroundItAndTheLanguage() {
        val rec = Recorder(words)
        val passage = chapterTwo[4]
        val r = runSync { driver(rec).explain(SaltRoad.cut(chapterTwo.last()), passage, language = "Português") }
        assertTrue(r is Reply.Answered)
        assertEquals(1, rec.calls.size)
        val c = rec.calls.single()
        assertTrue(c.input.contains(SaltRoad.sentenceText(passage)))
        assertTrue(c.input.contains(SaltRoad.sentenceText(passage - 1)))
        assertTrue(c.instructions, c.instructions.contains("Português"))
        // In English unless asked.
        val en = Recorder(words)
        runSync { driver(en).explain(SaltRoad.cut(chapterTwo.last()), passage) }
        assertTrue(en.calls.single().instructions.contains("in English"))
    }

    @Test fun aPassageReachingPastThePlaceIsNotSent() {
        val rec = Recorder(words)
        val place = chapterTwo[3]
        assertEquals(Reply.PastYourPlace(place + 1), runSync { driver(rec).explain(SaltRoad.cut(place), place, place + 1) })
        assertEquals(0, rec.calls.size)
    }
}
