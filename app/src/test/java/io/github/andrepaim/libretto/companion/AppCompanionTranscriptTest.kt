package io.github.andrepaim.libretto.companion

import io.github.andrepaim.libretto.ai.AccountState as AiAccount
import io.github.andrepaim.libretto.data.BookRepository
import io.github.andrepaim.libretto.data.BookState
import io.github.andrepaim.libretto.data.BundledPack
import io.github.andrepaim.libretto.data.DownloadState
import io.github.andrepaim.libretto.data.RulesBook
import io.github.andrepaim.libretto.fake.FakeAccount
import io.github.andrepaim.libretto.fake.FakeGateway
import io.github.andrepaim.libretto.fake.InMemoryPositionStore
import io.github.andrepaim.libretto.recordings.PartInfo
import io.github.andrepaim.libretto.recordings.RecordingInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import libretto.core.AudioPlace
import libretto.core.LastSet
import libretto.core.LocalFile
import libretto.core.Position
import libretto.core.PositionRules
import libretto.core.SetBy
import libretto.core.Which
import libretto.core.companion.Budget
import libretto.core.transcript.AudioIdentity
import libretto.core.transcript.PartTranscript
import libretto.core.transcript.Phrase
import libretto.core.transcript.RecordingTranscript
import libretto.core.transcript.SpeechModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The real companion behind the seam for a recording followed from its transcript: its limit and
 * label, the parts it lacks, the four features, and the switch between such a recording and one
 * with a prepared edition, which never uses a transcript.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AppCompanionTranscriptTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)

    @After fun tearDown() = Dispatchers.resetMain()

    // --- an invented recording, its parts and its transcript -----------------------------------

    private val id = "70002"
    private val titles = listOf("Chapter One", "Chapter Two", "Chapter Three")
    private fun sha1(part: Int) = "%040x".format(part + 7)

    /** Invented word -> (part, phrase) where it is first heard. */
    private val facts = mapOf("orlanzo" to (0 to 5), "mirelda" to (1 to 4), "quorvath" to (2 to 6))

    private fun text(part: Int, i: Int): String {
        facts.entries.firstOrNull { it.value == (part to i) }?.let { return "Here the name ${it.key.replaceFirstChar(Char::uppercase)} was first spoken." }
        return when (i) {
            0 -> "Chapter ${part + 1}. This is a LibriVox recording. All LibriVox recordings are in the public domain."
            1 -> "[MUSIC]"
            else -> "The road went on through the hills, mile ${part + 1}.$i."
        }
    }

    private fun start(i: Int) = 4000L * i
    private fun end(i: Int) = 4000L * i + 3000

    /** Part [part]'s transcript: its twelve phrases, complete, or only the first [upTo]. */
    private fun part(part: Int, upTo: Int = 12) = PartTranscript(
        id, part, "road_${part + 1}.mp3", AudioIdentity(5000L + part, sha1(part)), if (upTo == 12) end(11) else null, SpeechModel("base", null), "en", null,
        end(upTo - 1), upTo == 12, (0 until upTo).map { Phrase(start(it), end(it), text(part, it)) },
    )

    private fun transcript(vararg parts: PartTranscript) = RecordingTranscript.of(id, 3, parts.toList()) { null }

    private val info = RecordingInfo(id, "The Long Road", listOf("A. Writer"), listOf("A. Reader"), (0..2).map { PartInfo("road_${it + 1}.mp3", titles[it], "", 60_000, 5000L + it, sha1(it)) })
    private val onPhone = (0..2).map { LocalFile(sha1(it), 5000L + it) }

    private fun heardAt(part: Int, ms: Long) = Position(recording = id, audio = AudioPlace(id, part, sha1(part), ms), lastSet = LastSet(Which.AUDIO, SetBy.LISTENING, 1))

    // --- the rig -----------------------------------------------------------------------------

    private class Books : BookRepository {
        override val book = MutableStateFlow<BookState>(BookState.Loading)
        override val download = MutableStateFlow<DownloadState>(DownloadState.Checking)
        override val rulesBook = MutableStateFlow<RulesBook?>(null)
        override fun startDownload() {}
    }

    private inner class Rig(val test: TestScope) {
        val books = Books()
        val positions = InMemoryPositionStore()
        val gateway = FakeGateway().also { g ->
            g.respond = { r -> "Seen: " + facts.keys.filter { r.input.lowercase().contains(it) }.sorted().joinToString(" ") + "." }
        }
        val transcripts = HashMap<String, MutableStateFlow<RecordingTranscript?>>()
        val asked = ArrayList<String>()
        val scope = CoroutineScope(test.coroutineContext + Job())
        val dir = File(tmp.root, "companion")

        fun transcriptOf(id: String): StateFlow<RecordingTranscript?> {
            asked += id
            return transcripts.getOrPut(id) { MutableStateFlow(null) }
        }

        fun audioOnly() {
            books.book.value = BookState.Ready(info.bookInfo())
            books.rulesBook.value = info.rules(onPhone)
        }

        fun edition() {
            val ready = BundledPack.load(SaltRoadApp.files) as BookState.Ready
            books.book.value = ready
            books.rulesBook.value = ready.installed!!.rules(SaltRoadApp.onPhone)
        }

        val companion: AppCompanion by lazy {
            AppCompanion(
                books, positions, FakeAccount(AiAccount.SignedIn(FakeAccount.MODELS)), gateway,
                CompanionShelf(dir, dispatcher, scope, report = {}), scope, Budget(1200), dispatcher, { test.testScheduler.currentTime },
                transcriptOf = ::transcriptOf,
            ).also { test.advanceUntilIdle() }
        }

        suspend fun place(p: Position) {
            positions.save(p)
            test.advanceUntilIdle()
        }

        fun set(t: RecordingTranscript?) {
            transcripts.getOrPut(id) { MutableStateFlow(null) }.value = t
            test.advanceUntilIdle()
        }

        fun requests() = gateway.requests.toList()

        fun close() = scope.cancel()
    }

    /** Fails if anything the app sent holds a fact not heard at (part, ms); [typed] is taken out first. */
    private fun assertNothingLater(requests: List<FakeGateway.Request>, part: Int, ms: Long, what: String, typed: List<String> = emptyList()) {
        val later = facts.filter { (_, at) -> !(at.first < part || (at.first == part && end(at.second) <= ms)) }.keys
        for ((n, r) in requests.withIndex()) {
            var input = r.input
            for (u in typed) input = input.replace(u, "")
            for (w in later) if ((r.instructions + input).lowercase().contains(w)) fail("$what: request $n holds the later fact '$w':\n${r.input}")
        }
    }

    // --- a transcript recording ----------------------------------------------------------------

    @Test fun aRecordingWithoutAnEditionIsFollowedFromItsTranscript() = runTest(dispatcher) {
        val rig = Rig(this)
        rig.audioOnly()
        rig.place(heardAt(1, end(4) + 10))
        rig.set(transcript(part(0), part(1), part(2)))
        val c = rig.companion
        assertEquals(setOf(id), rig.asked.toSet())
        assertEquals(Limit.Heard(2, end(4) + 10, "Chapter Two", "Here the name Mirelda was first…", emptyList()), c.state.value.limit)
        assertEquals(Availability.ON, c.state.value.availability)

        val story = c.storySoFar().toList().last() as Answer.Done
        assertEquals(emptyList<MissingPart>(), story.missing)
        assertTrue(story.text, story.text.contains("mirelda") && story.text.contains("orlanzo"))
        val asked = c.ask("Who is on the road?").toList().last() as Answer.Done
        advanceUntilIdle()
        assertEquals(asked.ref, shown(c).single().ref)
        assertTrue(c.whoIsInPhrase("Orlanzo", 0, 5).toList().last() is Answer.Done)
        assertTrue(c.explainPhrase(1, 4, "pt-BR").toList().last() is Answer.Done)
        assertTrue(rig.requests().last().instructions.contains("Write in Portuguese (Brazil)."))
        assertNothingLater(rig.requests(), 1, end(4) + 10, "every feature", listOf("Orlanzo"))
        for (r in rig.requests()) {
            assertTrue(r.instructions.contains("transcript made by speech recognition"))
            assertFalse(r.input, r.input.contains("[MUSIC]") || r.input.contains("LibriVox"))
        }

        // A phrase not yet heard sends nothing.
        val sent = rig.requests().size
        assertEquals(Answer.PastYourPlace, c.whoIsInPhrase("Quorvath", 2, 6).toList().last())
        assertEquals(Answer.PastYourPlace, c.explainPhrase(1, 5, "en").toList().last())
        // A sentence of a text is not a place in a transcript.
        assertEquals(Answer.Failed(Problem.Failed), c.explain(3, "en").toList().last())
        assertEquals(sent, rig.requests().size)

        // The report names the place heard and the phrase.
        assertTrue(c.report(AnswerReport(story.ref, Feature.STORY_SO_FAR, ReportReason.WRONG, "")))
        val line = File(rig.dir, CompanionFiles.REPORTS).readLines().single()
        assertTrue(line, line.contains("\"heard\":{\"recording\":\"$id\",\"part\":1,\"ms\":${end(4) + 10}},\"limit\":{\"part\":1,\"phrase\":4}"))
        assertFalse(line, line.contains("\"edition\""))
        // The recaps and the turn are kept in the recording's files, as transcript entries.
        advanceUntilIdle()
        assertTrue(File(File(rig.dir, id), CompanionFiles.RECAPS).readText().contains("\"transcript\":{\"recording\":\"$id\""))
        assertTrue(File(File(rig.dir, id), CompanionFiles.CONVERSATION).readText().contains("Who is on the road?"))
        rig.close()
    }

    @Test fun partsMissingBeforeThePlaceAreNamedInTheStateAndInTheAnswer() = runTest(dispatcher) {
        val rig = Rig(this)
        rig.audioOnly()
        rig.place(heardAt(2, end(8)))
        // Recognition did the part being heard first: part 1 has nothing yet, part 0 only half.
        rig.set(transcript(part(0, upTo = 6), part(2)))
        val c = rig.companion
        val missing = listOf(MissingPart(0, "Chapter One", end(5)), MissingPart(1, "Chapter Two", null))
        assertEquals(missing, c.state.value.missingParts)
        val done = c.storySoFar().toList().last() as Answer.Done
        assertEquals("the recap says it is not complete", missing, done.missing)
        assertTrue(rig.requests().last().input.contains("Part 2 (Chapter Two): no transcript yet."))
        assertNothingLater(rig.requests(), 2, end(8), "The story so far, parts missing")
        // A phrase of the part with no transcript: nothing is sent.
        val sent = rig.requests().size
        assertEquals(Answer.NotInBookYet, c.explainPhrase(1, 2, "en").toList().last())
        assertEquals(sent, rig.requests().size)
        // The transcript grows: the missing part arrives, and the state follows.
        rig.set(transcript(part(0), part(1), part(2)))
        assertEquals(emptyList<MissingPart>(), c.state.value.missingParts)
        rig.close()
    }

    @Test fun withNoTranscriptUpToThePlaceThereIsNoLimitAndAClearReason() = runTest(dispatcher) {
        val rig = Rig(this)
        rig.audioOnly()
        val c = rig.companion
        assertEquals(NoPlace.NO_TEXT, c.state.value.noPlace)
        // A transcript, and no place yet.
        rig.set(transcript(part(2)))
        assertEquals(NoPlace.NOT_STARTED, c.state.value.noPlace)
        // A place, and nothing transcribed up to it.
        rig.place(heardAt(0, end(3)))
        assertNull(c.state.value.limit)
        assertEquals(NoPlace.TRANSCRIPT_NOT_SUPPORTED, c.state.value.noPlace)
        assertEquals(Answer.Failed(Problem.Failed), c.storySoFar().toList().last())
        assertEquals(0, rig.requests().size)
        // Part 0 is made: there is a limit now.
        rig.set(transcript(part(0), part(2)))
        assertEquals(1, (c.state.value.limit as Limit.Heard).part)
        rig.close()
    }

    @Test fun anAnswerStopsAtTheTranscriptAndPlaceOfTheMomentOfTheCall() = runTest(dispatcher) {
        val rig = Rig(this)
        rig.audioOnly()
        rig.place(heardAt(0, end(3)))
        rig.set(transcript(part(0), part(1), part(2)))
        val answer = rig.companion.storySoFar()
        rig.place(heardAt(2, end(11)))
        answer.toList()
        assertNothingLater(rig.requests(), 0, end(3), "The story so far called in part 0")
        rig.close()
    }

    // --- an edition recording, and the switch ----------------------------------------------------

    @Test fun aRecordingWithAPreparedEditionNeverUsesATranscriptAndTheSwitchFollowsTheOpenRecording() = runTest(dispatcher) {
        val rig = Rig(this)
        rig.edition()
        val c = rig.companion
        val one = SaltRoadApp.chapter(SaltRoadApp.firstWithTitle("CHAPTER I.")).last()
        rig.place(PositionRules.markPlace(Position(), rig.books.rulesBook.value!!, one, 1, playing = false).position)
        assertEquals(one, (c.state.value.limit as Limit.TextPlace).sentence)
        assertTrue("no transcript is asked for", rig.asked.isEmpty())
        val done = c.storySoFar().toList().last() as Answer.Done
        assertEquals(emptyList<MissingPart>(), done.missing)
        assertTrue(rig.requests().none { it.instructions.contains("transcript") })

        // The person opens the audio-only recording.
        rig.set(transcript(part(0), part(1), part(2)))
        rig.audioOnly()
        rig.place(heardAt(2, end(6)))
        assertEquals(Limit.Heard(3, end(6), "Chapter Three", "Here the name Quorvath was first…"), c.state.value.limit)
        assertEquals(setOf(id), rig.asked.toSet())
        assertTrue(c.explainPhrase(2, 6, "en").toList().last() is Answer.Done)
        assertTrue(rig.requests().last().instructions.contains("speech recognition"))
        assertTrue(shown(c).isEmpty())

        // And back: the edition again, its own limit, no transcript.
        rig.edition()
        rig.place(PositionRules.markPlace(Position(), rig.books.rulesBook.value!!, one, 2, playing = false).position)
        assertEquals(one, (c.state.value.limit as Limit.TextPlace).sentence)
        assertEquals(Answer.Failed(Problem.Failed), c.explainPhrase(2, 6, "en").toList().last())
        assertTrue(c.explain(one, "en").toList().last() is Answer.Done)
        assertFalse(rig.requests().last().instructions.contains("transcript"))
        assertEquals("the edition's recording was never asked for a transcript", setOf(id), rig.asked.toSet())
        rig.close()
    }

    /**
     * "Who is this?" on the transcript page reads the name across the place: the last phrase heard
     * ends "... was Alice", the next, not heard yet, begins "Li". The first answer sends only
     * "Alice" (issue 64); "Ask more" then writes the whole selection into the question, and Send
     * sends it as if the person had typed it.
     */
    @Test fun askMoreSendsNothingOfTheNameAfterThePlace() = runTest(dispatcher) {
        val rig = Rig(this)
        rig.audioOnly()
        val phrases = listOf(
            Phrase(0, 3_000, "Chapter one."),
            Phrase(4_000, 7_000, "The guest at the door was Alice"),
            Phrase(8_000, 11_000, "Li arrived with the post."),
        )
        val one = PartTranscript(id, 0, "road_1.mp3", AudioIdentity(5000L, sha1(0)), 11_000, SpeechModel("base", null), "en", null, 11_000, true, phrases)
        rig.set(RecordingTranscript.of(id, 3, listOf(one)) { null })
        // Heard up to just after "... was Alice", before "Li arrived ..." ended.
        rig.place(heardAt(0, 7_500))
        val vm = io.github.andrepaim.libretto.ui.companion.CompanionViewModel({ rig.companion })
        vm.whoIsInPhrase(libretto.core.transcript.PhraseRef(0, 1), "Alice Li") {}
        advanceUntilIdle()
        val sheet = vm.state.value.sheet as io.github.andrepaim.libretto.ui.companion.CompanionSheet.WhoIs
        assertTrue("the first answer came: ${sheet.answer}", sheet.answer is Answer.Done)
        val unheard = Regex("\\bLi\\b")
        assertFalse("the first request sent only what was heard", unheard.containsMatchIn(rig.requests().last().input))
        assertEquals("the sheet names what was asked about", "Alice", sheet.name)
        vm.askMore()
        assertEquals("Tell me more about Alice.", (vm.state.value.page as io.github.andrepaim.libretto.ui.companion.CompanionPage.Ask).draft)
        vm.send()
        advanceUntilIdle()
        val sent = rig.requests().last().input
        assertFalse("the question Ask more wrote sends the word not heard yet:\n$sent", unheard.containsMatchIn(sent))
        assertTrue(sent, sent.contains("Tell me more about Alice."))
        rig.close()
    }
}
