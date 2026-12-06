package io.github.andrepaim.libretto.ui.transcript

import io.github.andrepaim.libretto.data.AudioFile
import io.github.andrepaim.libretto.data.BookInfo
import io.github.andrepaim.libretto.data.BookRepository
import io.github.andrepaim.libretto.data.BookState
import io.github.andrepaim.libretto.data.DownloadState
import io.github.andrepaim.libretto.data.ReadAlong
import io.github.andrepaim.libretto.data.RulesBook
import io.github.andrepaim.libretto.fake.FakePlayer
import io.github.andrepaim.libretto.fake.FakeTranscripts
import io.github.andrepaim.libretto.fake.InMemoryPositionStore
import io.github.andrepaim.libretto.transcripts.PartState
import io.github.andrepaim.libretto.transcripts.TranscriptProgress
import io.github.andrepaim.libretto.transcripts.Wait
import io.github.andrepaim.libretto.transcripts.WholeState
import io.github.andrepaim.libretto.transcripts.Transcripts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import libretto.core.AudioPlace
import libretto.core.LastSet
import libretto.core.Position
import libretto.core.SetBy
import libretto.core.Which
import libretto.core.transcript.AudioIdentity
import libretto.core.transcript.PartTranscript
import libretto.core.transcript.Phrase
import libretto.core.transcript.PhraseRef
import libretto.core.transcript.RecordingTranscript
import libretto.core.transcript.SpeechModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The transcript page as its view model sees it: parts, paragraphs, gaps, the phrase spoken, following, a tap, the menu. */
@OptIn(ExperimentalCoroutinesApi::class)
class TranscriptViewModelTest {
    private class Books(initial: BookState) : BookRepository {
        override val book = MutableStateFlow(initial)
        override val download = MutableStateFlow<DownloadState>(DownloadState.Downloaded)
        override val rulesBook = MutableStateFlow<RulesBook?>(null)
        override fun startDownload() {}
    }

    private val book = BookInfo(
        librivoxId = "2", title = "The Crocodile Tale", author = "Iván Novelist", readers = listOf("Reader 11"),
        files = listOf(AudioFile("file_01_64kb.mp3", "Chapter 1", 0, "a".repeat(40), 60_000), AudioFile("file_02_64kb.mp3", "Chapter 2", 0, "b".repeat(40), 60_000)),
        readAlong = ReadAlong.AUDIO_ONLY, chapters = emptyList(),
    )

    private val transcripts = FakeTranscripts()
    private val player = FakePlayer()
    private val follow = MutableStateFlow(true)
    private var positions = InMemoryPositionStore()
    private val wall = 1_000_000L
    private lateinit var books: Books

    private val main = UnconfinedTestDispatcher()

    /** Where the tests watch the page, as the screen does while it is shown. */
    private val screen = CoroutineScope(main)

    @Before fun setUp() {
        Dispatchers.setMain(main)
        books = Books(BookState.Ready(book))
        player.load(book.files, null)
    }

    @After fun tearDown() {
        screen.cancel()
        Dispatchers.resetMain()
    }

    private fun part0(throughMs: Long = 60_000, complete: Boolean = true) = PartTranscript(
        "2", 0, "file_01_64kb.mp3", AudioIdentity(10, null), if (complete) 60_000 else null, SpeechModel("tiny", null), "en", null, throughMs, complete,
        listOf(
            Phrase(0, 1_000, "[BLANK_AUDIO]"),
            Phrase(1_000, 4_000, "Chapter one."),
            Phrase(4_000, 8_000, "The ferry left at dawn."),
            // A long pause: a new paragraph.
            Phrase(12_000, 15_000, "Nobody waved."),
        ).filter { it.endMs <= throughMs },
    )

    /** The page's view model, watched as the open page watches it. */
    private fun vm(over: Transcripts = transcripts) = TranscriptViewModel(over, books, player, follow, positions, wallClock = { wall }, work = main).also { vm ->
        screen.launch { vm.state.collect {} }
        screen.launch { vm.lit.collect {} }
    }

    /** [transcripts], with the flows the page watches counted. */
    private class Watched(private val inner: FakeTranscripts) : Transcripts by inner {
        val texts = MutableStateFlow<RecordingTranscript?>(null)
        val progress = MutableStateFlow(TranscriptProgress("2", known = true))
        override fun transcript(id: String): StateFlow<RecordingTranscript?> = texts
        override fun status(id: String): StateFlow<TranscriptProgress> = progress
    }

    /** #39: a page not on the screen watches nothing and makes no rows; once shown, it does. */
    @Test fun aClosedPageWatchesNothing() {
        val watched = Watched(transcripts)
        watched.texts.value = RecordingTranscript.of("2", 2, listOf(part0())) { null }
        val vm = TranscriptViewModel(watched, books, player, follow, positions, work = main)
        assertEquals(0, watched.texts.subscriptionCount.value)
        assertEquals(0, watched.progress.subscriptionCount.value)
        assertEquals(TranscriptUiState.Loading, vm.state.value)
        val shown = screen.launch { vm.state.collect {} }
        assertTrue(watched.texts.subscriptionCount.value > 0)
        assertTrue(vm.state.value is TranscriptUiState.Ready)
        shown.cancel()
    }

    /** #39: progress alone (a part's percent, a gap's words) keeps the paragraphs already made. */
    @Test fun progressAloneKeepsTheParagraphs() {
        transcripts.set("2", RecordingTranscript.of("2", 2, listOf(part0())) { null })
        transcripts.set(TranscriptProgress("2", listOf(PartState.Done, PartState.Running(40)), true, 70, WholeState.Running(1, 70), known = true))
        val vm = vm()
        val before = ready(vm).items
        transcripts.set(TranscriptProgress("2", listOf(PartState.Done, PartState.Running(45)), true, 72, WholeState.Running(1, 72), known = true))
        val after = ready(vm).items
        assertEquals(PartGap.Making(45), (after.last() as TranscriptItem.Gap).gap)
        val paras = before.filterIsInstance<TranscriptItem.Para>()
        assertEquals(2, paras.size)
        assertTrue("the same paragraphs, not made again", paras.zip(after.filterIsInstance<TranscriptItem.Para>()).all { (a, b) -> a === b })
    }

    private fun ready(vm: TranscriptViewModel) = vm.state.value as TranscriptUiState.Ready

    @Test fun partsHeadingsParagraphsAndGaps() {
        transcripts.set("2", RecordingTranscript.of("2", 2, listOf(part0())) { null })
        transcripts.set(TranscriptProgress("2", listOf(PartState.Done, PartState.Running(40)), true, 70, WholeState.Running(1, 70), known = true))
        val s = ready(vm())
        assertEquals(
            listOf("h0", "p0-1", "p0-3", "h1", "g1"),
            s.items.map { it.key },
        )
        assertEquals("Chapter 1", (s.items[0] as TranscriptItem.Heading).title)
        // The tag is not shown; the paragraph starts at the first phrase that is.
        assertEquals(listOf("Chapter one.", "The ferry left at dawn."), (s.items[1] as TranscriptItem.Para).phrases.map { it.text })
        assertEquals(PartGap.Making(40), (s.items[4] as TranscriptItem.Gap).gap)
        assertFalse(s.empty)
    }

    @Test fun eachGapOfAPart() {
        fun gap(state: PartState) = TranscriptViewModel.items(listOf(null), null, TranscriptProgress("2", listOf(state), known = true)).filterIsInstance<TranscriptItem.Gap>().single().gap
        assertEquals(PartGap.None, gap(PartState.None()))
        assertEquals(PartGap.OtherAudio, gap(PartState.None(otherAudio = true)))
        assertEquals(PartGap.WaitsForAudio, gap(PartState.Queued(Wait.DOWNLOAD, 0)))
        assertEquals(PartGap.Waits(10), gap(PartState.Queued(Wait.TURN, 10)))
        assertEquals(PartGap.Waits(0, Wait.MODEL), gap(PartState.Queued(Wait.MODEL, 0)))
        // The part being made, with the estimate once the pace is measured.
        val measured = TranscriptViewModel.items(listOf(null), null, TranscriptProgress("2", listOf(PartState.Running(40)), known = true, estimateMs = 6 * 60_000))
        assertEquals(PartGap.Making(40, io.github.andrepaim.libretto.transcripts.Estimate.Minutes(6)), measured.filterIsInstance<TranscriptItem.Gap>().single().gap)
        assertEquals(PartGap.Stopped(30), gap(PartState.Partly(30)))
        assertEquals(PartGap.Failed, gap(PartState.Failed(libretto.core.transcript.PartFailure(libretto.core.transcript.FailReason.RECOGNISER, "x"), 0)))
        assertTrue(TranscriptViewModel.items(listOf(null), null, TranscriptProgress("2", listOf(PartState.Done), known = true)).none { it is TranscriptItem.Gap })
    }

    @Test fun textArrivingKeepsTheKeysOfWhatWasThere() {
        val vm = vm()
        transcripts.set("2", RecordingTranscript.of("2", 2, listOf(part0(throughMs = 9_000, complete = false))) { null })
        val before = ready(vm).items.map { it.key }
        transcripts.set("2", RecordingTranscript.of("2", 2, listOf(part0())) { null })
        val after = ready(vm).items.map { it.key }
        assertTrue(after.containsAll(before.filter { it.startsWith("p") || it.startsWith("h") }))
    }

    @Test fun thePhraseSpokenIsLitAndATapMovesTheAudio() {
        transcripts.set("2", RecordingTranscript.of("2", 2, listOf(part0())) { null })
        val vm = vm()
        player.seekTo(0, 5_000)
        assertEquals(PhraseRef(0, 2), vm.lit.value)
        // Over the tag at the start: nothing is lit.
        player.seekTo(0, 500)
        assertNull(vm.lit.value)
        // In part 2, not transcribed: nothing is lit.
        player.seekTo(1, 500)
        assertNull(vm.lit.value)
        vm.tap(PhraseRef(0, 3))
        assertEquals(0, player.state.value.fileIndex)
        assertEquals(12_000L, player.state.value.positionMs)
        assertEquals(PhraseRef(0, 3), vm.lit.value)
    }

    @Test fun aScrollByHandStopsFollowingAndBackToTheVoiceReturns() {
        transcripts.set("2", RecordingTranscript.of("2", 2, listOf(part0())) { null })
        val vm = vm()
        player.seekTo(0, 5_000)
        assertTrue(ready(vm).following)
        assertFalse(ready(vm).pill)
        vm.scrolledByHand()
        assertFalse(ready(vm).following)
        assertTrue(ready(vm).pill)
        val serial = ready(vm).scrollSerial
        vm.backToTheVoice()
        assertTrue(ready(vm).following)
        assertEquals(serial + 1, ready(vm).scrollSerial)
        // Follow the voice switched off in the text sheet.
        follow.value = false
        assertFalse(ready(vm).following)
    }

    @Test fun aLongPressOpensTheMenuAndPlayFromHerePlays() {
        transcripts.set("2", RecordingTranscript.of("2", 2, listOf(part0())) { null })
        val vm = vm()
        vm.longPress(PhraseRef(0, 2))
        assertEquals(PhraseMenu(PhraseRef(0, 2), "The ferry left at dawn."), ready(vm).menu)
        vm.playFrom(PhraseRef(0, 2))
        assertNull(ready(vm).menu)
        assertTrue(player.state.value.isPlaying)
        assertEquals(4_000L, player.state.value.positionMs)
    }

    @Test fun nothingMadeYetIsEmptyAndNoRecordingIsNoBook() {
        transcripts.set(TranscriptProgress("2", listOf(PartState.Queued(Wait.MODEL, 0), PartState.Queued(Wait.TURN, 0)), true, 0, WholeState.Queued(Wait.MODEL), known = true))
        val vm = vm()
        assertTrue(ready(vm).empty)
        assertEquals(listOf("h0", "g0", "h1", "g1"), ready(vm).items.map { it.key })
        books.book.value = BookState.NoBook
        assertEquals(TranscriptUiState.NoBook, vm.state.value)
    }

    /**
     * The companion's "Move my place here" for a phrase not heard yet (#35): the place goes to the
     * end of the phrase, so the companion's cut (phrases that ended at or before the place) holds
     * it and not the one after; playback does not start (P13).
     */
    @Test fun moveMyPlaceHereLetsTheCompanionHaveThePhrase() {
        val t = RecordingTranscript.of("2", 2, listOf(part0())) { null }
        transcripts.set("2", t)
        val vm = vm()
        player.seekTo(0, 2_000)
        val asked = PhraseRef(0, 2) // "The ferry left at dawn.", 4 to 8 s, not heard yet
        vm.moveHereToAsk(asked)
        val p = player.state.value
        assertEquals(0 to 8_000L, p.fileIndex to p.positionMs)
        assertFalse("the move does not play", p.isPlaying)
        assertEquals(8_000L, positions.position.value?.audio?.ms)
        val cut = libretto.core.transcript.TranscriptSoFar.cut(t, libretto.core.transcript.TranscriptPlace(p.fileIndex, p.positionMs))!!
        assertEquals("the phrase asked about is now within the place, the next one is not", asked, cut.last)
        assertNull("no Undo chip: the companion's sheet is the way back", ready(vm).chip)
    }

    /** P7: a tap on a phrase plays from it, with an Undo for 5 seconds (P12) that puts the place and the pause back. */
    @Test fun aTapOnAPhrasePlaysFromItAndUndoPutsThePlaceBack() {
        transcripts.set("2", RecordingTranscript.of("2", 2, listOf(part0())) { null })
        positions = InMemoryPositionStore(Position(recording = "2", audio = AudioPlace("2", 0, "a".repeat(40), 5_000), lastSet = LastSet(Which.AUDIO, SetBy.LISTENING, 0)))
        val vm = vm()
        player.seekTo(0, 5_000)
        assertFalse(player.state.value.isPlaying)
        vm.tap(PhraseRef(0, 3))
        assertEquals(12_000L, player.state.value.positionMs)
        assertTrue("P7: playback runs from the phrase", player.state.value.isPlaying)
        assertEquals(AudioPlace("2", 0, "a".repeat(40), 12_000), positions.position.value?.audio)
        assertEquals(LastSet(Which.AUDIO, SetBy.READING, wall), positions.position.value?.lastSet)
        assertEquals(TranscriptChip(fromPart = 1, fromMs = 5_000, undo = true), ready(vm).chip)
        vm.undo()
        assertEquals(0 to 5_000L, player.state.value.fileIndex to player.state.value.positionMs)
        assertFalse("paused again, as before the tap", player.state.value.isPlaying)
        assertEquals(5_000L, positions.position.value?.audio?.ms)
        assertNull(ready(vm).chip)
    }

    /** P7 while playing: it plays on from the phrase, and Undo plays on from where it was. */
    /** P12 after the first tap, with no place stored before it: Undo pauses again, as it was. */
    @Test fun undoAfterTheFirstTapPausesAgain() {
        transcripts.set("2", RecordingTranscript.of("2", 2, listOf(part0())) { null })
        val vm = vm()
        vm.tap(PhraseRef(0, 2))
        assertTrue(player.state.value.isPlaying)
        vm.undo()
        assertFalse(player.state.value.isPlaying)
    }

    @Test fun aTapWhilePlayingAndUndoPlayOn() {
        transcripts.set("2", RecordingTranscript.of("2", 2, listOf(part0())) { null })
        val vm = vm()
        player.seekTo(0, 5_000)
        player.play()
        vm.tap(PhraseRef(0, 1))
        assertEquals(1_000L, player.state.value.positionMs)
        assertTrue(player.state.value.isPlaying)
        vm.undo()
        assertEquals(5_000L, player.state.value.positionMs)
        assertTrue(player.state.value.isPlaying)
    }

    /** P6: the lit phrase is the one whose time span holds the place; in a silence none is. */
    @Test fun inASilenceBetweenPhrasesNothingIsLit() {
        transcripts.set("2", RecordingTranscript.of("2", 2, listOf(part0())) { null })
        val vm = vm()
        player.seekTo(0, 7_999)
        assertEquals(PhraseRef(0, 2), vm.lit.value)
        player.seekTo(0, 10_000) // "The ferry left at dawn." ended at 8 s; "Nobody waved." starts at 12 s
        assertNull(vm.lit.value)
        player.seekTo(0, 12_000)
        assertEquals(PhraseRef(0, 3), vm.lit.value)
        player.seekTo(0, 40_000) // after the last phrase of the part
        assertNull(vm.lit.value)
    }

    /**
     * P6's tolerance: a phrase stays lit through a gap shorter than [TranscriptViewModel.LIT_GAP_MS]
     * to the next phrase, so the highlight does not blink between phrases; a gap that long or
     * longer is a silence, and nothing is lit in it.
     */
    @Test fun aPhraseStaysLitThroughAShortGapOnly() {
        val gap = TranscriptViewModel.LIT_GAP_MS
        val phrases = listOf(
            Phrase(0, 3_000, "It was a wonderful night."),
            Phrase(3_000 + gap - 1, 6_000, "The sky was so starry."), // just under the tolerance: bridged
            Phrase(6_000 + gap, 9_000, "Nastenka laughed."), // exactly the tolerance: a silence
        )
        val part = PartTranscript("2", 0, "file_01_64kb.mp3", AudioIdentity(10, null), 60_000, SpeechModel("tiny", null), "en", null, 60_000, true, phrases)
        transcripts.set("2", RecordingTranscript.of("2", 2, listOf(part)) { null })
        val vm = vm()
        player.seekTo(0, 3_000 + gap - 2)
        assertEquals("in the short gap, the phrase before stays lit", PhraseRef(0, 0), vm.lit.value)
        player.seekTo(0, 6_000 + gap / 2)
        assertNull("in a gap of the tolerance, nothing is lit", vm.lit.value)
        player.seekTo(0, 6_000 + gap)
        assertEquals(PhraseRef(0, 2), vm.lit.value)
    }
}
