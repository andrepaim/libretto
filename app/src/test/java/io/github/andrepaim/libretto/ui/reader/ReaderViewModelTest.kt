package io.github.andrepaim.libretto.ui.reader

import io.github.andrepaim.libretto.data.AudioFile
import io.github.andrepaim.libretto.data.BookRepository
import io.github.andrepaim.libretto.data.BookState
import io.github.andrepaim.libretto.data.BundledBookRepository
import io.github.andrepaim.libretto.data.DownloadState
import io.github.andrepaim.libretto.data.InstalledBook
import io.github.andrepaim.libretto.data.PackFiles
import io.github.andrepaim.libretto.data.Player
import io.github.andrepaim.libretto.data.RulesBook
import io.github.andrepaim.libretto.fake.FakePlayer
import io.github.andrepaim.libretto.fake.InMemoryPositionStore
import io.github.andrepaim.libretto.fake.SimulatedDownloads
import io.github.andrepaim.libretto.reader.TestPacks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import androidx.lifecycle.viewModelScope
import libretto.core.AudioPlace
import libretto.core.LastSet
import libretto.core.Pill
import libretto.core.Position
import libretto.core.PositionRules
import libretto.core.SetBy
import libretto.core.ViewKey
import libretto.core.ViewPlace
import libretto.core.Which
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * The reader's view model against [FakePlayer], the real repository with [SimulatedDownloads]
 * (whose `onPhone` says which files are linked) and the test's virtual clock. Every place it moves
 * is moved by core's [PositionRules]; these tests check that what each outcome asks is done.
 *
 * The lantern pack: part 1 (150 s) has sentences 0 to 5 at 20–25 s, 26–31 s, 32–37 s, 38–43 s,
 * 44–49 s, 50–55 s; part 2 (95 s) has 6 to 8 at 15–20 s, 21–26 s, 27–32 s.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ReaderViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    /** The fake player, with every command the reader gives it written down. */
    private class Recording(val fake: FakePlayer = FakePlayer()) : Player by fake {
        val commands = mutableListOf<String>()
        override fun play() { commands += "play"; fake.play() }
        override fun pause() { commands += "pause"; fake.pause() }
        override fun seekTo(fileIndex: Int, positionMs: Long) { commands += "seek $fileIndex $positionMs"; fake.seekTo(fileIndex, positionMs) }
        override fun seekBy(deltaMs: Long) { commands += "seekBy $deltaMs"; fake.seekBy(deltaMs) }
    }

    private class Rig(val vm: ReaderViewModel, val player: Recording, val positions: InMemoryPositionStore, val book: InstalledBook) {
        val ui get() = vm.state.value as ReaderUiState.Ready
        val lit get() = vm.lit.value
        val position get() = positions.position.value
    }

    private fun folder(name: String) = File(requireNotNull(javaClass.classLoader!!.getResource(name)).toURI()).let { dir ->
        object : PackFiles {
            override fun list() = dir.list()!!.toList()
            override fun read(name: String) = File(dir, name).takeIf { it.isFile }?.readText()
        }
    }

    private val wall0 = 1_000_000L

    /** The reader over [pack] with its first [linked] files on the phone, the player at [file] and [ms]. */
    private fun TestScope.rig(
        pack: String = "pack",
        linked: Int = 2,
        file: Int = 0,
        ms: Long = 21_000,
        playing: Boolean = false,
        position: Position? = null,
        repository: ((InstalledBook) -> BookRepository)? = null,
        followVoice: kotlinx.coroutines.flow.StateFlow<Boolean> = kotlinx.coroutines.flow.MutableStateFlow(true),
    ): Rig {
        val installed = TestPacks.installed(pack)
        val books = repository?.invoke(installed)
            ?: BundledBookRepository(io.github.andrepaim.libretto.data.BookSource.once(folder(pack), dispatcher), SimulatedDownloads(backgroundScope, onPhone = TestPacks.onPhone(installed, linked)), backgroundScope)
        val player = Recording()
        val positions = InMemoryPositionStore(position)
        val vm = ReaderViewModel(books, player, positions, wallClock = { wall0 + testScheduler.currentTime }, ticks = { testScheduler.currentTime }, followVoice = followVoice)
        runCurrent()
        player.fake.load(installed.files, AudioPlace(installed.recording, file, installed.files[file].sha1, ms))
        if (playing) player.fake.play()
        runCurrent()
        return Rig(vm, player, positions, installed)
    }

    private fun TestScope.after(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    private fun TestScope.done(r: Rig) {
        r.vm.viewModelScope.cancel()
        runCurrent()
    }

    /** The Position the lantern's listening would have saved at [ms] of part 1, set by listening. */
    private fun listened(r: InstalledBook, rules: RulesBook, file: Int, ms: Long) =
        PositionRules.listen(Position(), rules, file, ms, 0, libretto.core.Playback(false), PositionRules.ListenEvent.PAUSE).position

    // ------------------------------------------------------------------ the text and the lit sentence

    @Test fun theReaderShowsTheBooksTextAndTheDock() = runTest(dispatcher) {
        val r = rig()
        val ui = r.ui
        assertEquals("The Lantern", ui.bookTitle)
        assertNotNull(ui.text)
        assertEquals(6, ui.text!!.blockCount)
        assertEquals("The lantern hung by the door. Nobody in the village could say who had lit it first.", ui.text!!.text(2))
        assertEquals(ReadAlongMode.LINKED, ui.readAlong)
        assertEquals(1, ui.partNumber)
        assertEquals(21_000L, ui.positionMs)
        done(r)
    }

    @Test fun theSentenceSpokenIsLitAndTheNextOneOnTime() = runTest(dispatcher) {
        val r = rig(playing = true)
        assertEquals(0, r.lit.sentence)
        after(4_000)
        assertNull(r.lit.sentence) // the pause between sentences: nothing lit (P19)
        after(1_000)
        assertEquals(1, r.lit.sentence)
        done(r)
    }

    @Test fun pausedInALinkedFileTheSentenceStaysLitAsThePlace() = runTest(dispatcher) {
        val r = rig(ms = 33_000)
        assertEquals(2, r.lit.sentence)
        after(60_000)
        assertEquals(2, r.lit.sentence)
        done(r)
    }

    @Test fun waitingForTheAudioLightsNothingAndSaysSo() = runTest(dispatcher) {
        // P21: the file has timings but is not on the phone.
        val r = rig(linked = 0, playing = true)
        assertEquals(ReadAlongMode.WAITING, r.ui.readAlong)
        assertNull(r.lit.sentence)
        after(10_000)
        assertNull(r.lit.sentence)
        assertEquals(DownloadState.NotDownloaded, r.ui.download)
        done(r)
    }

    @Test fun withPartOneOnThePhoneItIsLinkedAndPartTwoWaits() = runTest(dispatcher) {
        val r = rig(linked = 1, file = 1, ms = 16_000, playing = true)
        assertEquals(ReadAlongMode.WAITING, r.ui.readAlong)
        r.player.fake.seekTo(0, 33_000)
        runCurrent()
        assertEquals(ReadAlongMode.LINKED, r.ui.readAlong)
        assertEquals(2, r.lit.sentence)
        done(r)
    }

    @Test fun aPackWithoutItsTextGivesTheNoTextState() = runTest(dispatcher) {
        val r = rig(repository = { installed ->
            object : BookRepository {
                override val book = MutableStateFlow<BookState>(BookState.Ready(installed.info))
                override val download = MutableStateFlow<DownloadState>(DownloadState.NotDownloaded)
                override val rulesBook = MutableStateFlow<RulesBook?>(RulesBook(installed.recording, installed.rules(emptyList()).files, installed.timeline, null))
                override fun startDownload() {}
            }
        })
        assertNull(r.ui.text)
        assertEquals(ReadAlongMode.NO_TEXT, r.ui.readAlong)
        r.vm.opened()
        runCurrent()
        assertNull(r.ui.scroll)
        done(r)
    }

    @Test fun aTextWithNoTimingsForThisRecordingKeepsItsOwnPlace() = runTest(dispatcher) {
        val r = rig(repository = { installed ->
            object : BookRepository {
                override val book = MutableStateFlow<BookState>(BookState.Ready(installed.info, installed))
                override val download = MutableStateFlow<DownloadState>(DownloadState.NotDownloaded)
                override val rulesBook = MutableStateFlow<RulesBook?>(RulesBook(installed.recording, installed.rules(emptyList()).files, null, installed.edition))
                override fun startDownload() {}
            }
        })
        assertEquals(ReadAlongMode.NO_TIMINGS, r.ui.readAlong)
        r.vm.tap(4)
        runCurrent()
        assertFalse(r.ui.controlsVisible) // P11
        r.vm.markPlace(4) // P13: the margin bar
        runCurrent()
        assertEquals(4, r.position!!.text!!.sentence)
        assertEquals(PlaceMarkView(4, PositionRules.PlaceMark.MARGIN_BAR), r.ui.place)
        assertTrue(r.player.commands.none { it.startsWith("seek") })
        done(r)
    }

    // ------------------------------------------------------------------ P10, P11, P12: tap and undo

    @Test fun aTapOnATimedSentencePlaysFromItsStoredStart() = runTest(dispatcher) {
        val r = rig()
        r.vm.tap(4)
        runCurrent()
        assertEquals(listOf("seek 0 44000", "play"), r.player.commands)
        assertTrue(r.player.state.value.isPlaying)
        val p = r.position!!
        assertEquals(4, p.text!!.sentence)
        assertEquals(AudioPlace("90001", 0, r.book.files[0].sha1, 44_000), p.audio)
        assertEquals(LastSet(Which.TEXT, SetBy.READING, wall0), p.lastSet)
        assertEquals(4, r.lit.sentence)
        assertTrue(r.ui.following)
        assertEquals(ReaderChip.Moved(fromPart = null, fromMs = null, fromChapter = null), r.ui.chip?.chip)
        assertTrue(r.ui.chip!!.undo)
        done(r)
    }

    @Test fun everyTimedSentenceSeeksToExactlyItsTimeInTheMap() = runTest(dispatcher) {
        val r = rig()
        val times = r.book.timeline
        for (s in listOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 8, 2, 6, 0, 5, 7, 1, 3, 4, 8, 6)) { // twenty taps
            r.player.commands.clear()
            r.vm.tap(s)
            runCurrent()
            val t = times.timeOf(s)!!
            assertEquals("tap on $s", "seek ${t.file} ${t.startMs}", r.player.commands.first())
            assertEquals(t.file, r.player.state.value.fileIndex)
            assertEquals(t.startMs, r.player.state.value.positionMs)
        }
        done(r)
    }

    @Test fun theMovedChipNamesWhereTheAudioWas() = runTest(dispatcher) {
        val rules = TestPacks.rules(TestPacks.lantern, 2)
        val r = rig(ms = 33_000, position = listened(TestPacks.lantern, rules, 0, 33_000))
        r.vm.tap(7)
        runCurrent()
        assertEquals(ReaderChip.Moved(fromPart = 1, fromMs = 33_000, fromChapter = "I"), r.ui.chip?.chip)
        done(r)
    }

    @Test fun aTapOnASentenceWithoutTimingsChangesNothingAndShowsOrHidesTheControls() = runTest(dispatcher) {
        val r = rig(linked = 0)
        r.vm.tap(4)
        runCurrent()
        assertTrue(r.player.commands.isEmpty())
        assertNull(r.position)
        assertFalse(r.ui.controlsVisible)
        r.vm.tap(5)
        runCurrent()
        assertTrue(r.ui.controlsVisible)
        done(r)
    }

    @Test fun aPassageNeverReadAloudIsNotPlayedByATap() = runTest(dispatcher) {
        val r = rig(pack = "bell")
        r.vm.tap(9) // left out by the reader of the recording
        runCurrent()
        assertTrue(r.player.commands.isEmpty())
        assertFalse(r.ui.controlsVisible)
        assertTrue(r.ui.text!!.neverReadAloud(9))
        done(r)
    }

    @Test fun undoPutsThePlaceAndThePlaybackBack() = runTest(dispatcher) {
        val rules = TestPacks.rules(TestPacks.lantern, 2)
        val before = listened(TestPacks.lantern, rules, 0, 33_000)
        val r = rig(ms = 33_000, position = before)
        r.vm.tap(7)
        runCurrent()
        after(2_000)
        r.player.commands.clear()
        r.vm.undo()
        runCurrent()
        // It was paused: back at 33 s, paused (P12).
        assertEquals(listOf("seek 0 33000", "pause"), r.player.commands)
        assertFalse(r.player.state.value.isPlaying)
        assertEquals(before.audio, r.position!!.audio)
        assertEquals(before.text, r.position!!.text)
        assertEquals(before.lastSet, r.position!!.lastSet)
        assertNull(r.ui.chip)
        done(r)
    }

    @Test fun undoingTheFirstTapInABookPausesThePlaybackItStarted() = runTest(dispatcher) {
        val r = rig() // no Position yet
        r.vm.tap(7)
        runCurrent()
        assertTrue(r.player.state.value.isPlaying)
        r.player.commands.clear()
        r.vm.undo()
        runCurrent()
        assertEquals(listOf("pause"), r.player.commands)
        assertFalse(r.player.state.value.isPlaying)
        assertNull(r.position?.audio)
        assertNull(r.position?.text)
        done(r)
    }

    @Test fun undoWhilePlayingPlaysFromTheOldPlace() = runTest(dispatcher) {
        val rules = TestPacks.rules(TestPacks.lantern, 2)
        val r = rig(ms = 33_000, playing = true, position = listened(TestPacks.lantern, rules, 0, 33_000))
        r.vm.tap(7)
        runCurrent()
        r.player.commands.clear()
        r.vm.undo()
        runCurrent()
        assertEquals(listOf("seek 0 33000", "play"), r.player.commands)
        done(r)
    }

    @Test fun theUndoChipGoesAfterFiveSecondsAndUndoThenDoesNothing() = runTest(dispatcher) {
        val r = rig()
        r.vm.tap(4)
        runCurrent()
        after(4_999)
        assertNotNull(r.ui.chip)
        after(2)
        assertNull(r.ui.chip)
        val p = r.position
        r.player.commands.clear()
        r.vm.undo()
        runCurrent()
        assertEquals(p, r.position)
        assertTrue(r.player.commands.isEmpty())
        done(r)
    }

    // ------------------------------------------------------------------ P13: long press, mark my place

    @Test fun aLongPressWhilePausedOffersPlayFromHereAndMarkMyPlace() = runTest(dispatcher) {
        val r = rig()
        r.vm.longPress(7)
        runCurrent()
        val menu = r.ui.menu!!
        assertEquals(7, menu.sentence)
        assertEquals(listOf(SentenceAction.PLAY_FROM_HERE, SentenceAction.MARK_MY_PLACE), menu.actions)
        assertEquals("She stopped, read the sign, and smiled.", r.ui.text!!.edition.included.sentenceText(8))
        assertEquals("In the spring a traveller came up the road.", menu.opening)
        done(r)
    }

    @Test fun aLongPressWhileALinkedFilePlaysOffersOnlyPlayFromHere() = runTest(dispatcher) {
        val r = rig(playing = true)
        r.vm.longPress(7)
        runCurrent()
        assertEquals(listOf(SentenceAction.PLAY_FROM_HERE), r.ui.menu!!.actions)
        r.vm.playFrom(7)
        runCurrent()
        assertNull(r.ui.menu)
        assertEquals("seek 1 21000", r.player.commands.first())
        done(r)
    }

    @Test fun markMyPlaceHereMovesThePlaceAndThePausedPlayerWithoutPlaying() = runTest(dispatcher) {
        val r = rig()
        r.vm.longPress(7)
        r.vm.markPlace(7)
        runCurrent()
        assertNull(r.ui.menu)
        val p = r.position!!
        assertEquals(7, p.text!!.sentence)
        assertEquals(LastSet(Which.TEXT, SetBy.READING, wall0), p.lastSet)
        assertEquals(AudioPlace("90001", 1, r.book.files[1].sha1, 21_000), p.audio)
        assertEquals("seek 1 21000", r.player.commands.first())
        assertFalse(r.player.state.value.isPlaying)
        assertEquals(7, r.lit.sentence) // in a linked recording the paused sentence is lit
        assertEquals(PlaceMarkView(7, PositionRules.PlaceMark.LIT_SENTENCE), r.ui.place)
        assertEquals(ReaderChip.PlaceMarked("II"), r.ui.chip?.chip)
        done(r)
    }

    @Test fun markMyPlaceWithoutALinkKeepsTheAudioWhereItWasAndShowsTheBar() = runTest(dispatcher) {
        val r = rig(linked = 0)
        r.vm.markPlace(5)
        runCurrent()
        assertEquals(5, r.position!!.text!!.sentence)
        assertTrue(r.player.commands.isEmpty())
        assertEquals(PlaceMarkView(5, PositionRules.PlaceMark.MARGIN_BAR), r.ui.place)
        // Undo takes it away again.
        r.vm.undo()
        runCurrent()
        assertNull(r.position!!.text)
        done(r)
    }

    @Test fun moveMyPlaceHereIsOfferedFarFromThePlaceAndUsesTheReadingLine() = runTest(dispatcher) {
        val rules = TestPacks.rules(TestPacks.lantern, 2)
        val r = rig(ms = 33_000, position = listened(TestPacks.lantern, rules, 0, 33_000))
        r.vm.viewMoved(ReaderViewport(readingLine = 7, placeOnScreen = false, screensAway = 0.5))
        runCurrent()
        assertFalse(r.ui.offerMoveHere) // half a screen away
        assertEquals(Pill.BACK_TO_YOUR_PLACE, r.ui.pill)
        r.vm.viewMoved(ReaderViewport(readingLine = 7, placeOnScreen = false, screensAway = 2.0))
        runCurrent()
        assertTrue(r.ui.offerMoveHere)
        r.vm.moveMyPlaceHere()
        runCurrent()
        assertEquals(7, r.position!!.text!!.sentence)
        done(r)
    }

    // ------------------------------------------------------------------ P8, P9, P15: scrolling, contents, follow

    @Test fun aScrollByHandWhilePlayingTurnsFollowOffAndTheVoiceBringsItBack() = runTest(dispatcher) {
        val rules = TestPacks.rules(TestPacks.lantern, 2)
        val before = listened(TestPacks.lantern, rules, 0, 21_000)
        val r = rig(playing = true, position = before)
        r.vm.opened()
        runCurrent()
        assertTrue(r.ui.following)
        assertNull(r.ui.pill)
        r.vm.scrolledByHand()
        r.vm.viewMoved(ReaderViewport(readingLine = 7, placeOnScreen = false, screensAway = 3.0))
        runCurrent()
        assertFalse(r.ui.following)
        assertEquals(Pill.BACK_TO_THE_VOICE, r.ui.pill)
        assertFalse(r.ui.offerMoveHere) // only while paused
        assertEquals(before, r.position) // P8: no place moved
        after(6_000)
        r.vm.backToTheVoice()
        runCurrent()
        assertTrue(r.ui.following)
        assertNull(r.ui.pill)
        assertEquals(ScrollTarget(1, Anchor.TOP_THIRD), r.ui.scroll?.target)
        done(r)
    }

    @Test fun pausedAScrollLeavesFollowAloneAndThePillGoesBackToThePlace() = runTest(dispatcher) {
        val rules = TestPacks.rules(TestPacks.lantern, 2)
        val r = rig(ms = 33_000, position = listened(TestPacks.lantern, rules, 0, 33_000))
        r.vm.opened()
        runCurrent()
        val following = r.ui.following
        r.vm.scrolledByHand()
        runCurrent()
        assertEquals(following, r.ui.following)
        r.vm.viewMoved(ReaderViewport(readingLine = 7, placeOnScreen = false, screensAway = 1.5))
        runCurrent()
        assertEquals(Pill.BACK_TO_YOUR_PLACE, r.ui.pill)
        r.vm.backToYourPlace()
        runCurrent()
        assertEquals(ScrollTarget(2, Anchor.TOP_THIRD), r.ui.scroll?.target)
        done(r)
    }

    @Test fun withFollowTheVoiceOffThePageDoesNotMoveWithTheVoice() = runTest(dispatcher) {
        // The text sheet's "Follow the voice" (reader.html): off, follow never turns on; the pill can still bring the voice back into view.
        val follow = kotlinx.coroutines.flow.MutableStateFlow(false)
        val rules = TestPacks.rules(TestPacks.lantern, 2)
        val r = rig(playing = true, position = listened(TestPacks.lantern, rules, 0, 21_000), followVoice = follow)
        r.vm.opened()
        runCurrent()
        assertFalse(r.ui.following)
        assertEquals(Pill.BACK_TO_THE_VOICE, r.ui.pill)
        r.vm.backToTheVoice()
        runCurrent()
        assertFalse(r.ui.following)
        assertEquals(ScrollTarget(0, Anchor.TOP_THIRD), r.ui.scroll?.target) // the lit sentence, at 21 s
        // Turned on again: the page follows from now on.
        follow.value = true
        runCurrent()
        assertTrue(r.ui.following)
        done(r)
    }

    @Test fun pressingPlayInTheReaderTurnsFollowOn() = runTest(dispatcher) {
        val r = rig(playing = true)
        r.vm.opened()
        r.vm.scrolledByHand()
        r.vm.togglePlay() // pause: follow stays as it is (P15)
        runCurrent()
        assertFalse(r.ui.following)
        r.vm.togglePlay() // play
        runCurrent()
        assertTrue(r.ui.following)
        done(r)
    }

    @Test fun theContentsMoveOnlyTheView() = runTest(dispatcher) {
        val rules = TestPacks.rules(TestPacks.lantern, 2)
        val before = listened(TestPacks.lantern, rules, 0, 21_000)
        val r = rig(playing = true, position = before)
        r.vm.opened()
        r.vm.openContents()
        runCurrent()
        assertTrue(r.ui.contentsOpen)
        val entries = r.ui.text!!.contents
        assertEquals(listOf("THE LANTERN", "I", "II"), entries.map { it.chapter.title })
        r.vm.chooseChapter(2)
        runCurrent()
        assertFalse(r.ui.contentsOpen)
        assertEquals(ScrollTarget(6, Anchor.READING_LINE), r.ui.scroll?.target)
        assertFalse(r.ui.following) // P9 is P8: while playing, follow turns off
        assertEquals(before, r.position)
        assertTrue(r.player.commands.isEmpty())
        done(r)
    }

    @Test fun phraseSearchFindsTheSentenceAcrossCaseWhitespaceAndSentenceBoundaries() = runTest(dispatcher) {
        val r = rig()
        val text = r.ui.text!!
        val hit = text.findPassages("  DOOR.   nobody  ").single()
        assertEquals(2, hit.sentence)
        assertEquals("door. Nobody", hit.excerpt.substring(hit.match))
        assertEquals("I", hit.chapter)
        assertTrue(text.findPassages("  ").isEmpty())
        assertTrue(text.findPassages("xyz123").isEmpty())
        done(r)
    }

    @Test fun searchBrowseAndUndoNeverMoveTheAudio() = runTest(dispatcher) {
        val r = rig(playing = true)
        r.vm.opened()
        runCurrent()
        r.vm.scrollDone(r.ui.scroll!!.serial)
        r.vm.viewMoved(ReaderViewport(2, true, 0.0))
        r.vm.openSearch()
        runCurrent()
        assertTrue(r.ui.searchOpen)
        r.vm.browseSentence(7)
        runCurrent()
        assertFalse(r.ui.searchOpen)
        assertEquals(7, r.ui.scroll?.target?.sentence)
        assertFalse(r.ui.following)
        assertTrue(r.ui.chip!!.undo)
        r.vm.undo()
        runCurrent()
        assertEquals(2, r.ui.scroll?.target?.sentence)
        assertTrue(r.ui.following)
        assertTrue(r.player.commands.isEmpty())
        done(r)
    }

    @Test fun playFromChapterRequiresItsOwnLinkedAudioAndUndoRestoresThePage() = runTest(dispatcher) {
        val r = rig(linked = 1)
        r.vm.opened()
        r.vm.viewMoved(ReaderViewport(2, true, 0.0))
        assertNull(r.vm.chapterAudio(2))
        assertEquals(1, r.vm.chapterAudio(1))
        r.vm.playFrom(1)
        runCurrent()
        assertEquals(listOf("seek 0 26000", "play"), r.player.commands)
        r.vm.undo()
        runCurrent()
        assertEquals(2, r.ui.scroll?.target?.sentence)
        done(r)
    }

    @Test fun bookmarkBrowseBeforeReaderOpensSurvivesInitialPositioning() = runTest(dispatcher) {
        val r = rig(playing = true)
        r.vm.browseSentence(7)
        r.vm.opened()
        runCurrent()
        assertEquals(7, r.ui.scroll?.target?.sentence)
        assertFalse(r.ui.following)
        assertTrue(r.player.commands.isEmpty())
        done(r)
    }

    @Test fun chapterBarPrefersTheVisibleListeningPlaceOverTheBookHeading() = runTest(dispatcher) {
        val r = rig(ms = 44_500)
        r.vm.opened()
        runCurrent()
        val text = r.ui.text!!
        fun title(visible: IntRange, lit: Int? = r.lit.sentence, marked: Int? = null): String? {
            val block = text.chapterBarBlock(visible, r.ui.browsing, lit, marked, r.ui.following)
            return text.chapterOf(block)?.title
        }
        // On a tall phone this whole short book fits, with the enclosing book heading at the top.
        assertEquals("I", title(0..5))
        assertEquals("I", title(0..5, lit = null, marked = 4))
        assertEquals("II", title(4..5))
        r.vm.browseSentence(7)
        runCurrent()
        assertEquals("II", title(0..5))
        r.vm.backToTheVoice()
        runCurrent()
        assertEquals("I", title(0..5))
        done(r)
    }

    @Test fun pausedNavigationCanReturnToTheVoiceWithoutASavedTextPlace() = runTest(dispatcher) {
        val r = rig(ms = 33_000)
        r.vm.opened()
        r.vm.viewMoved(ReaderViewport(1, true, 0.0))
        r.vm.browseSentence(8)
        runCurrent()
        assertEquals(8, r.vm.visibleSentence())
        assertEquals(Pill.BACK_TO_THE_VOICE, r.ui.pill)
        r.vm.backToTheVoice()
        runCurrent()
        assertEquals(2, r.ui.scroll?.target?.sentence)
        assertNull(r.ui.browsing)
        assertTrue(r.player.commands.isEmpty())
        done(r)
    }

    @Test fun aScrollRequestIsDoneOnce() = runTest(dispatcher) {
        val r = rig(playing = true)
        r.vm.opened()
        runCurrent()
        val request = r.ui.scroll!!
        r.vm.scrollDone(request.serial)
        runCurrent()
        assertNull(r.ui.scroll)
        done(r)
    }

    // ------------------------------------------------------------------ P14: opening and leaving

    @Test fun openedWhilePlayingTheReaderOpensAtTheLitSentence() = runTest(dispatcher) {
        val r = rig(ms = 45_000, playing = true)
        r.vm.opened()
        runCurrent()
        assertEquals(ScrollTarget(4, Anchor.TOP_THIRD), r.ui.scroll?.target)
        assertTrue(r.ui.following)
        done(r)
    }

    @Test fun withNoPlaceTheReaderOpensAtTheFirstHeading() = runTest(dispatcher) {
        val r = rig(linked = 0)
        r.vm.opened()
        runCurrent()
        assertEquals(ScrollTarget(0, Anchor.READING_LINE), r.ui.scroll?.target)
        assertFalse(r.ui.following)
        done(r)
    }

    @Test fun leavingRecordsTheViewAndTheReaderReopensThereWithTheWayBack() = runTest(dispatcher) {
        val rules = TestPacks.rules(TestPacks.lantern, 2)
        val r = rig(ms = 33_000, position = listened(TestPacks.lantern, rules, 0, 33_000))
        r.vm.opened()
        r.vm.viewMoved(ReaderViewport(readingLine = 7, placeOnScreen = false, screensAway = 1.5))
        after(1_000)
        r.vm.left()
        runCurrent()
        val key = ViewKey.Edition(r.book.edition!!.version)
        assertEquals(ViewPlace(7, wall0 + 1_000), r.position!!.views[key])
        assertEquals(2, r.position!!.text!!.sentence) // the place did not move
        r.vm.opened()
        runCurrent()
        assertEquals(ScrollTarget(7, Anchor.READING_LINE), r.ui.scroll?.target)
        assertTrue(r.ui.offerMoveHere) // P14: while paused, with the way back
        done(r)
    }

    @Test fun aPlaceSetSinceTheReaderWasLeftWinsOverTheView() = runTest(dispatcher) {
        val r = rig(linked = 0)
        r.vm.viewMoved(ReaderViewport(readingLine = 7, placeOnScreen = true, screensAway = 0.0))
        r.vm.left()
        runCurrent()
        after(1_000)
        r.vm.markPlace(4)
        runCurrent()
        r.vm.opened()
        runCurrent()
        assertEquals(ScrollTarget(4, Anchor.TOP_THIRD), r.ui.scroll?.target)
        done(r)
    }

    // ------------------------------------------------------------------ the dock

    @Test fun theDockStepsSentenceBySentence() = runTest(dispatcher) {
        val r = rig(ms = 34_000)
        r.vm.nextSentence()
        runCurrent()
        assertEquals("seek 0 38000", r.player.commands.last())
        r.player.fake.seekTo(0, 39_000)
        runCurrent()
        r.vm.previousSentence() // a second into sentence 3: back to its start
        runCurrent()
        assertEquals("seek 0 38000", r.player.commands.last())
        r.vm.previousSentence() // at its start: to the sentence before
        runCurrent()
        assertEquals("seek 0 32000", r.player.commands.last())
        r.player.fake.seekTo(0, 56_000)
        runCurrent()
        r.vm.nextSentence() // after the last sentence of part 1: the first of part 2
        runCurrent()
        assertEquals("seek 1 15000", r.player.commands.last())
        done(r)
    }

    // ------------------------------------------------------------------ P14 when the book comes late

    /** [real]'s book and rules, held back until [gate] opens, as while the library switches recordings. */
    private class Late(private val real: BookRepository, gate: kotlinx.coroutines.flow.StateFlow<Boolean>, scope: kotlinx.coroutines.CoroutineScope) : BookRepository by real {
        override val book = kotlinx.coroutines.flow.combine(gate, real.book) { g, b -> if (g) b else io.github.andrepaim.libretto.data.BookState.Loading }
            .stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, io.github.andrepaim.libretto.data.BookState.Loading)
        override val rulesBook = kotlinx.coroutines.flow.combine(gate, real.rulesBook) { g, b -> if (g) b else null }
            .stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, null)
    }

    /**
     * Read on the work page opens the recording in the library's queue and shows the reader at
     * once. The reader calls [ReaderViewModel.opened] once, when it is composed; with the book not
     * there yet, P14's opening waits for it (#36), and the view is kept for the book it was of.
     */
    @Test fun aReaderOpenedBeforeItsBookIsThereGoesToTheSavedViewOnceItIs() = runTest(dispatcher) {
        val gate = kotlinx.coroutines.flow.MutableStateFlow(false)
        val key = ViewKey.Edition(TestPacks.lantern.edition!!.version)
        val rules = TestPacks.rules(TestPacks.lantern, 2)
        val saved = PositionRules.readerLeft(listened(TestPacks.lantern, rules, 0, 33_000), key, 7, wall0 - 60_000)
        val r = rig(ms = 33_000, position = saved, repository = {
            Late(BundledBookRepository(io.github.andrepaim.libretto.data.BookSource.once(folder("pack"), dispatcher), SimulatedDownloads(backgroundScope, onPhone = TestPacks.onPhone(it, 2)), backgroundScope), gate, backgroundScope)
        })
        // The reader is on the screen while the recording is still being opened.
        r.vm.opened()
        runCurrent()
        gate.value = true
        runCurrent()
        assertEquals("P14: the view the reader was left at", ScrollTarget(7, Anchor.READING_LINE), r.ui.scroll?.target)
        // The page went there; leaving keeps that view.
        r.vm.scrollDone(r.ui.scroll!!.serial)
        r.vm.viewMoved(ReaderViewport(readingLine = 7, placeOnScreen = false, screensAway = 1.5))
        r.vm.left()
        runCurrent()
        assertEquals(7, r.position!!.views[key]?.sentence)
        done(r)
    }

    /** Left before its book came, the reader stores no view, and the book arriving later does not move a reader no longer shown. */
    @Test fun aReaderLeftBeforeItsBookCameStoresNothing() = runTest(dispatcher) {
        val gate = kotlinx.coroutines.flow.MutableStateFlow(false)
        val key = ViewKey.Edition(TestPacks.lantern.edition!!.version)
        val rules = TestPacks.rules(TestPacks.lantern, 2)
        val saved = PositionRules.readerLeft(listened(TestPacks.lantern, rules, 0, 33_000), key, 7, wall0 - 60_000)
        val r = rig(ms = 33_000, position = saved, repository = {
            Late(BundledBookRepository(io.github.andrepaim.libretto.data.BookSource.once(folder("pack"), dispatcher), SimulatedDownloads(backgroundScope, onPhone = TestPacks.onPhone(it, 2)), backgroundScope), gate, backgroundScope)
        })
        r.vm.opened()
        r.vm.left()
        runCurrent()
        gate.value = true
        runCurrent()
        assertNull(r.ui.scroll)
        assertEquals(saved, r.position)
        done(r)
    }

    // --- Review round 2, area F: faults found, ignored until their issues are fixed ------------------

    /**
     * #162: the book's text is there but the recording's place is still being read from its file.
     * Leaving the reader then stores nothing: a view saved over no place would be kept by the file
     * store over what it read, and the audio and text places would be gone. Once the place is read,
     * leaving stores the view with them.
     */
    @Test fun aReaderLeftBeforeItsPlaceIsReadKeepsThePlace() = runTest(dispatcher) {
        val key = ViewKey.Edition(TestPacks.lantern.edition!!.version)
        val rules = TestPacks.rules(TestPacks.lantern, 2)
        val saved = PositionRules.readerLeft(listened(TestPacks.lantern, rules, 0, 33_000), key, 7, wall0 - 60_000)
        val dir = kotlin.io.path.createTempDirectory("reader-place").toFile()
        val file = File(dir, "90001.json").apply { writeText(libretto.core.PositionCodec.encode(saved)) }
        // The place file is read on a dispatcher of its own that runs nothing until told: a slow read.
        val held = ArrayDeque<Runnable>()
        val disk = object : kotlinx.coroutines.CoroutineDispatcher() {
            override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) { held += block }
        }
        val positions = io.github.andrepaim.libretto.data.FilePositionStore(file, disk, backgroundScope, report = {})
        val books = BundledBookRepository(io.github.andrepaim.libretto.data.BookSource.once(folder("pack"), dispatcher), SimulatedDownloads(backgroundScope, onPhone = TestPacks.onPhone(TestPacks.lantern, 2)), backgroundScope)
        val vm = ReaderViewModel(books, Recording(), positions, wallClock = { wall0 + testScheduler.currentTime }, ticks = { testScheduler.currentTime })
        runCurrent()
        assertNotNull("the text is laid out", (vm.state.value as ReaderUiState.Ready).text)
        assertFalse("the place is still being read", positions.loaded.value)
        vm.opened()
        vm.viewMoved(ReaderViewport(readingLine = 3, placeOnScreen = false, screensAway = 1.0))
        vm.left()
        runCurrent()
        fun disk() = repeat(5) { while (held.isNotEmpty()) held.removeFirst().run(); runCurrent() }
        disk()
        kotlinx.coroutines.withTimeout(5_000) { positions.loaded.first { it } }
        assertEquals("the audio place survives", saved.audio, positions.position.value?.audio)
        assertEquals("the text place survives", saved.text, positions.position.value?.text)
        // Shown again and left once the place is read: the view is stored, with the places.
        vm.opened()
        vm.viewMoved(ReaderViewport(readingLine = 3, placeOnScreen = false, screensAway = 1.0))
        vm.left()
        runCurrent()
        disk()
        val stored = kotlinx.coroutines.withTimeout(5_000) { positions.position.first { it?.views?.get(key)?.sentence == 3 } }
        assertEquals(saved.audio, stored?.audio)
        assertEquals(saved.text, stored?.text)
        vm.viewModelScope.cancel()
        runCurrent()
        dir.deleteRecursively()
    }

    private val unused: List<AudioFile> = emptyList()
}
