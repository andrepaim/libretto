package libretto.core.companion

import libretto.core.EditionVersion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * The Phase 3 check (proposal section 11): later-chapter facts are planted in a test book, and
 * nothing the app adds to a request (book text, earlier conversation, stored recaps) contains
 * them, for every feature, at every place in the book, with recaps stored from later places, and
 * after going back to an earlier chapter with an older conversation. What the user types (the
 * question, the name chosen) is stripped before the check: it is not the app's to cut.
 */
class PlantedFactsTest {
    private val budget = Budget(1200)
    private val words = SaltRoad.facts.keys

    private fun driver(rec: Recorder, recaps: RecapStore = InMemoryRecapStore(), talk: ConversationStore = InMemoryConversationStore()) =
        CompanionDriver(rec, recaps, talk, budget)

    /**
     * Fails if anything the app added to the requests [rec] recorded from the [from]th on holds a
     * fact after [limit]; [userText] (what the person typed or chose) is taken out first.
     */
    private fun assertNothingLater(rec: Recorder, limit: Int, userText: List<String> = emptyList(), what: String, from: Int = 0) {
        val later = SaltRoad.laterThan(limit)
        for ((n, call) in rec.calls.withIndex()) {
            if (n < from) continue
            var input = call.input
            for (u in userText) input = input.replace(u, "")
            val sent = (call.instructions + "\n" + input).lowercase()
            for (word in later) {
                if (sent.contains(word)) fail("$what at sentence $limit: request $n holds the later fact '$word':\n${call.input}")
            }
        }
    }

    @Test fun theBookIsAValidPackWithAFactFirstPlantedInEveryChapter() {
        val pack = SaltRoad.pack
        assertEquals("90003", pack.recording.librivoxId)
        val chapters = SaltRoad.edition.included.chapters.filter { it.level == 2 }
        assertEquals(6, chapters.size)
        for ((word, chapter) in SaltRoad.facts) {
            val first = SaltRoad.firstAppearance.getValue(word)
            assertEquals("'$word' is first planted in chapter $chapter", chapters[chapter - 1].title, SaltRoad.edition.included.chapterOfSentence(first)?.title)
        }
        for (c in 1..6) assertTrue("chapter $c has a fact", SaltRoad.facts.values.contains(c))
        // Chapter III is longer than the tests' budget, and its facts lie in different parts of it.
        val third = SaltRoad.chapterSentences("CHAPTER III. The Bridge")
        val length = SaltRoad.edition.included.let { it.sentences.end(it.sentences.indexOf(third.last())) - it.sentences.start(it.sentences.indexOf(third.first())) }
        assertTrue("chapter III is $length characters", length > budget.chars)
        val parts = SaltRoad.cut(third.last()).pieces(budget.pieceChars).let { it.complete + it.current }.filter { it.section.title == "CHAPTER III. The Bridge" }
        assertTrue("chapter III splits into ${parts.size} parts", parts.size >= 3)
        val partOf = listOf("skellumbrae", "ossrinel", "plintavoc").map { w -> parts.indexOfFirst { SaltRoad.firstAppearance.getValue(w) in it.from..it.to } }
        assertEquals("the three facts of chapter III are in three parts", 3, partOf.toSet().size)
    }

    /** Every feature, with fresh stores, at one place; returns what each feature answered. */
    private fun everyFeature(limit: Int, rec: Recorder, recaps: RecapStore, talk: ConversationStore) {
        val book = SaltRoad.cut(limit)
        val d = driver(rec, recaps, talk)
        val before = rec.calls.size

        var mark = rec.calls.size
        fun check(what: String, vararg userText: String) {
            assertNothingLater(rec, limit, userText.toList(), what, from = mark)
            mark = rec.calls.size
        }

        runSync { d.storySoFar(book) }
        check("The story so far")

        val question = "What has happened so far, and who is Ossrinel?"
        runSync { d.ask(book, question) }
        check("Ask about the book", question)

        // A name known at every place after chapter I, pressed at the place.
        runSync { d.whoIs(book, "Quenneth", pressedAt = limit) }
        check("Who is this? (Quenneth)", "Quenneth")
        // A name pressed after the place: the name may go, its sentence and later text may not.
        val later = SaltRoad.firstAppearance.getValue("cormuldine")
        val who = runSync { d.whoIs(book, "Cormuldine", pressedAt = later) }
        check("Who is this? (Cormuldine)", "Cormuldine")
        if (limit < later) assertTrue(who is Reply.NotInBookYet)
        // A name read from the page that runs on past the place: the later word is not the
        // person's choice, so it is not taken out before the check.
        for (w in SaltRoad.laterThan(limit)) {
            runSync { d.whoIs(book, "Quenneth ${w.replaceFirstChar { it.uppercase() }}", pressedAt = limit) }
            check("Who is this? (a name running on past the place)", "Quenneth")
        }

        runSync { d.explain(book, limit) }
        check("Explain this passage (at the place)")
        val next = SaltRoad.sentenceIds.firstOrNull { it > limit }
        if (next != null) {
            val calls = rec.calls.size
            val r = runSync { d.explain(book, next, language = "Português") }
            assertEquals(Reply.PastYourPlace(next), r)
            assertEquals("a passage after the place sends nothing", calls, rec.calls.size)
        }
        assertTrue(rec.calls.size > before)
    }

    @Test fun nothingAddedHoldsALaterFactForAnyFeatureAtAnyPlace() {
        for (limit in SaltRoad.sentenceIds) {
            everyFeature(limit, Recorder(words), InMemoryRecapStore(), InMemoryConversationStore())
        }
    }

    @Test fun nothingAddedHoldsALaterFactWithRecapsStoredFromLaterPlaces() {
        val recaps = InMemoryRecapStore()
        val last = SaltRoad.sentenceIds.last()
        // Recaps made at the end of the book, by the driver, hold every fact.
        runSync { driver(Recorder(words), recaps).storySoFar(SaltRoad.cut(last)) }
        // And recaps stopping at every place, on and off the driver's part boundaries, each
        // holding every fact up to where it stops (an honest recap: the rule can only trust a
        // recap to hold nothing past the place it says it stops at).
        val e = SaltRoad.edition.version
        fun upTo(s: Int) = SaltRoad.firstAppearance.filter { it.value <= s }.keys.sorted().joinToString(" ")
        for (s in SaltRoad.sentenceIds) {
            recaps.put(Recap(e, Recap.Kind.STORY, SaltRoad.sentenceIds.first(), s + 1, "story ${upTo(s + 1)}"))
            recaps.put(Recap(e, Recap.Kind.PART, s, s + 1, "part ${upTo(s + 1)}"))
            recaps.put(Recap(e, Recap.Kind.PART, s, last, "part ${upTo(last)}"))
        }
        assertTrue(recaps.recaps(e).size > 100)
        for (limit in SaltRoad.sentenceIds) {
            everyFeature(limit, Recorder(words), recaps, InMemoryConversationStore())
        }
    }

    @Test fun nothingAddedHoldsALaterFactWhenFoldingLongRecaps() {
        // Long recaps (the fake pads them) do not fit the request beside the current text, so
        // older ones are folded into one recap of the story so far.
        val recaps = InMemoryRecapStore()
        var folded = false
        for (limit in SaltRoad.sentenceIds) {
            val rec = Recorder(words, pad = 12)
            runSync { driver(rec, recaps).storySoFar(SaltRoad.cut(limit)) }
            assertNothingLater(rec, limit, what = "The story so far, folding")
            for (c in rec.calls) assertTrue("an input of ${c.input.length} characters", c.input.length <= budget.chars + 600)
            folded = folded || recaps.recaps(SaltRoad.edition.version).any { it.kind == Recap.Kind.STORY }
        }
        assertTrue("some recaps were folded", folded)
        // And going back through the book with those stored recaps.
        for (limit in SaltRoad.sentenceIds.reversed()) {
            val rec = Recorder(words, pad = 12)
            runSync { driver(rec, recaps).storySoFar(SaltRoad.cut(limit)) }
            assertNothingLater(rec, limit, what = "The story so far, going back")
        }
    }

    @Test fun goingBackToAnEarlierChapterLeavesTheLaterConversationOut() {
        val talk = InMemoryConversationStore()
        val recaps = InMemoryRecapStore()
        val chapterOne = SaltRoad.chapterSentences("CHAPTER I. The Ferry").last()
        val chapterTwo = SaltRoad.chapterSentences("CHAPTER II. The Inn at the Crossing").last()
        val chapterFive = SaltRoad.chapterSentences("CHAPTER V. The White City").last()

        val early = "What did Quenneth find on the bench?"
        runSync { driver(Recorder(words), recaps, talk).ask(SaltRoad.cut(chapterOne), early) }
        val late = "What did the harbour master say?"
        val r = runSync { driver(Recorder(words), recaps, talk).ask(SaltRoad.cut(chapterFive), late) } as Reply.Answered
        assertTrue("the later answer echoes later facts", r.text.contains("cormuldine"))
        assertEquals(2, talk.turns(SaltRoad.edition.version).size)

        // Back in chapter II, asking again.
        val rec = Recorder(words)
        val again = "Who keeps the inn?"
        runSync { driver(rec, recaps, talk).ask(SaltRoad.cut(chapterTwo), again) }
        assertNothingLater(rec, chapterTwo, listOf(again), "Ask, after going back")
        val final = rec.calls.last().input
        assertTrue("the turn made in chapter I is used", final.contains(early))
        assertFalse("the turn made in chapter V is not", final.contains(late))
        // Every turn is kept, each with the limit it was made at.
        assertEquals(listOf(chapterOne, chapterFive, chapterTwo), talk.turns(SaltRoad.edition.version).map { it.limit })
    }

    /**
     * A turn kept by a build from before the rules of what is sent were recorded (a file of
     * version 3) may hold, in its answer, a fact from after its place (as a subtitle once was):
     * it is never sent again. Turns kept by this build, read back from their file, are (#150).
     */
    @Test fun aTurnKeptBeforeTheRulesWereRecordedSendsNothingOfItsAnswer() {
        val chapterOne = SaltRoad.chapterSentences("CHAPTER I. The Ferry").last()
        val chapterTwo = SaltRoad.chapterSentences("CHAPTER II. The Inn at the Crossing").last()
        val later = SaltRoad.laterThan(chapterTwo).first()
        val old = Turn(SaltRoad.edition.version, chapterOne, "What is coming?", "Soon, $later.", 1)
        val mine = Turn(SaltRoad.edition.version, chapterOne, "What did Quenneth find on the bench?", "A compass.", 2)
        val v3 = ConversationJson.encode(listOf(old)).replace("\"libretto_conversation\":4", "\"libretto_conversation\":3").replace(Regex(",\"rules\":\\d+"), "")
        val read = (ConversationJson.decode(v3) as ConversationJson.Decoded.Ok).turns +
            (ConversationJson.decode(ConversationJson.encode(listOf(mine))) as ConversationJson.Decoded.Ok).turns
        val rec = Recorder(words)
        val question = "Who keeps the inn?"
        runSync { driver(rec, InMemoryRecapStore(), InMemoryConversationStore(read)).ask(SaltRoad.cut(chapterTwo), question) }
        assertNothingLater(rec, chapterTwo, listOf(question), "Ask, with a turn kept before the rules were recorded")
        assertTrue("the turn kept by this build is used", rec.calls.last().input.contains(mine.question))
    }

    @Test fun aSecondRecapAtTheSamePlaceSendsNoChapterRequestsAgain() {
        val recaps = InMemoryRecapStore()
        val place = SaltRoad.chapterSentences("CHAPTER IV. The Ring")[2]
        val first = Recorder(words)
        runSync { driver(first, recaps).storySoFar(SaltRoad.cut(place)) }
        // Front matter, chapters I and II, chapter III in parts, then the final request.
        val pieces = SaltRoad.cut(place).pieces(budget.pieceChars).complete
        assertEquals(pieces.size + 1, first.calls.size)
        val second = Recorder(words)
        runSync { driver(second, recaps).storySoFar(SaltRoad.cut(place)) }
        assertEquals("only the final request", 1, second.calls.size)
        // Further on, only the chapters not yet recapped are sent.
        val further = SaltRoad.chapterSentences("CHAPTER VI. The Bell under the Water")[1]
        val third = Recorder(words)
        runSync { driver(third, recaps).storySoFar(SaltRoad.cut(further)) }
        val newPieces = SaltRoad.cut(further).pieces(budget.pieceChars).complete.size - pieces.size
        assertEquals(newPieces + 1, third.calls.size)
    }

    @Test fun aRecapStoredForAnotherEditionVersionIsNotReused() {
        val recaps = InMemoryRecapStore()
        val place = SaltRoad.chapterSentences("CHAPTER IV. The Ring")[2]
        runSync { driver(Recorder(words), recaps).storySoFar(SaltRoad.cut(place)) }
        val e = SaltRoad.edition.version
        val other = InMemoryRecapStore()
        for (v in listOf(EditionVersion(e.textSha256, "0.4.0"), EditionVersion("a".repeat(64), e.importer))) {
            for (r in recaps.recaps(e)) other.put(r.copy(edition = v, text = "MARKER-OTHER-EDITION"))
        }
        val rec = Recorder(words)
        runSync { driver(rec, other).storySoFar(SaltRoad.cut(place)) }
        assertEquals(SaltRoad.cut(place).pieces(budget.pieceChars).complete.size + 1, rec.calls.size)
        assertTrue(rec.calls.none { it.input.contains("MARKER-OTHER-EDITION") })
    }

    @Test fun onlyTheFinalAnswerIsStreamedToTheScreen() {
        val place = SaltRoad.chapterSentences("CHAPTER III. The Bridge").last()
        val rec = Recorder(words)
        val shown = StringBuilder()
        val progress = ArrayList<Progress>()
        val r = runSync { driver(rec).storySoFar(SaltRoad.cut(place), onDelta = { shown.append(it) }, onProgress = { progress += it }) } as Reply.Answered
        assertTrue(rec.calls.size > 1)
        assertEquals(r.text, shown.toString())
        assertNothingLater(Recorder(words).also { it.calls += Recorder.Call("", shown.toString()) }, place, what = "the streamed answer")
        assertEquals(rec.calls.size - 1, progress.last().done)
        assertEquals(progress.last().done, progress.last().total)
        assertEquals("Up to your place: CHAPTER III. The Bridge, ‘Then she closed the book, left…’", r.label.english())
    }
}
