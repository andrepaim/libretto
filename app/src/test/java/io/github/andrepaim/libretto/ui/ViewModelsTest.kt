package io.github.andrepaim.libretto.ui

import io.github.andrepaim.libretto.data.AudioFile
import io.github.andrepaim.libretto.data.BookInfo
import io.github.andrepaim.libretto.data.BookRepository
import io.github.andrepaim.libretto.data.BookState
import io.github.andrepaim.libretto.data.ChapterTitle
import io.github.andrepaim.libretto.data.DownloadState
import io.github.andrepaim.libretto.data.ReadAlong
import io.github.andrepaim.libretto.data.RulesBook
import io.github.andrepaim.libretto.fake.FakePlayer
import io.github.andrepaim.libretto.fake.InMemoryPositionStore
import io.github.andrepaim.libretto.ui.home.CardButton
import io.github.andrepaim.libretto.ui.home.HomeUiState
import io.github.andrepaim.libretto.ui.home.HomeViewModel
import io.github.andrepaim.libretto.ui.player.PlayerUiState
import io.github.andrepaim.libretto.ui.player.PlayerViewModel
import io.github.andrepaim.libretto.ui.reader.ReaderUiState
import io.github.andrepaim.libretto.ui.reader.ReaderViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import libretto.core.AudioPlace
import libretto.core.EditionVersion
import libretto.core.LastSet
import libretto.core.Position
import libretto.core.Quote
import libretto.core.ResumeButton
import libretto.core.SetBy
import libretto.core.TextPlace
import libretto.core.Which

/** The screens' view models, fed by the fakes the next step replaces. */
@OptIn(ExperimentalCoroutinesApi::class)
class ViewModelsTest {
    private class Books(initial: BookState = BookState.Loading) : BookRepository {
        override val book = MutableStateFlow(initial)
        override val download = MutableStateFlow<DownloadState>(DownloadState.NotDownloaded)
        override val rulesBook = MutableStateFlow<RulesBook?>(null)
        var downloadsStarted = 0
        override fun startDownload() {
            downloadsStarted++
        }
        val mobileData = mutableListOf<Boolean>()
        override fun answerMobileData(allow: Boolean) {
            mobileData += allow
        }
        override val streaming = MutableStateFlow<Set<Int>>(emptySet())
    }

    private val book = BookInfo(
        librivoxId = "11117",
        title = "The Crocodile",
        author = "Fyodor Dostoevsky",
        readers = listOf("Reader A"),
        files = listOf(
            AudioFile("one.mp3", "Chapter One", 15_000_000, "a".repeat(40), 1_947_000),
            AudioFile("two.mp3", "Chapter Two", 11_000_000, "b".repeat(40), 1_468_000),
        ),
        readAlong = ReadAlong.READY,
        chapters = listOf(ChapterTitle("THE CROCODILE", 1), ChapterTitle("I", 2), ChapterTitle("II", 2)),
    )

    private val place = Position(
        recording = "11117",
        audio = AudioPlace("11117", file = 0, sha1 = "a".repeat(40), ms = 101_000),
        text = TextPlace(EditionVersion("c".repeat(64), "0.3.0"), 12, Quote("", "‘A capital idea!’ he said", ""), null),
        lastSet = LastSet(Which.AUDIO, SetBy.LISTENING, 0),
    )

    private lateinit var books: Books
    private lateinit var player: FakePlayer
    private lateinit var positions: InMemoryPositionStore

    @Before fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        books = Books()
        player = FakePlayer()
        positions = InMemoryPositionStore()
    }

    @After fun tearDown() = Dispatchers.resetMain()

    private fun ready(position: Position? = null) {
        positions = InMemoryPositionStore(position)
        books.book.value = BookState.Ready(book)
        player.load(book.files, position?.audio)
    }

    // ------------------------------------------------------------------ Home

    @Test fun homeWaitsThenSaysPlainlyThatNoBookIsInstalled() {
        val home = HomeViewModel(books, player, positions)
        assertEquals(HomeUiState.Loading, home.state.value)
        books.book.value = BookState.NoBook
        assertEquals(HomeUiState.NoBook, home.state.value)
    }

    @Test fun homeSaysWhyThePackCannotBeRead() {
        val home = HomeViewModel(books, player, positions)
        books.book.value = BookState.Unreadable("x.edition-pack.json: format 2 is not one this app reads")
        assertEquals(HomeUiState.Unreadable("x.edition-pack.json: format 2 is not one this app reads"), home.state.value)
    }

    @Test fun homeWithoutAPlaceShowsTheBookButNoContinueCard() {
        // position-rules.md P3: with neither place, the book is not on the Continue shelf.
        ready()
        val state = HomeViewModel(books, player, positions).state.value as HomeUiState.Ready
        assertEquals("The Crocodile", state.book.title)
        assertEquals("Fyodor Dostoevsky", state.book.author)
        assertTrue(state.book.readAlongReady)
        assertNull(state.resume)
        assertNull(state.mini)
    }

    @Test fun homeWithAPlaceShowsTheContinueCardAndTheMiniPlayer() {
        ready(place)
        val state = HomeViewModel(books, player, positions).state.value as HomeUiState.Ready
        // This made-up book has no timing map, so the two places cannot be one (P2): listening leads.
        assertEquals(
            Resume(
                listening = Listening(partNumber = 1, positionMs = 101_000), reading = Reading(null, "“‘A capital idea!’ he said…”"),
                onePlace = false, leader = Which.AUDIO, main = ResumeButton.CONTINUE_LISTENING, second = ResumeButton.CONTINUE_READING,
            ),
            state.resume,
        )
        assertEquals("Read by Reader A", state.readBy)
        assertEquals(MiniPlayer(partNumber = 1, isPlaying = false, progress = 101_000f / 1_947_000f), state.mini)
    }

    @Test fun aReaderLeftWithoutAPlaceDoesNotPutTheBookOnTheMiniPlayer() {
        // Leaving the reader stores its view place (P14), a view setting: still no place (P3), and nothing was played.
        val viewOnly = Position(views = mapOf(libretto.core.ViewKey.Edition(EditionVersion("c".repeat(64), "0.3.0")) to libretto.core.ViewPlace(7, 0)))
        ready(viewOnly)
        val state = HomeViewModel(books, player, positions).state.value as HomeUiState.Ready
        assertNull(state.resume)
        assertNull(state.mini)
    }

    // The Continue card follows PositionRules.resumeView (position-rules.md P1 to P3).

    /** The tiny pack of the tests, installed, with [onPhone] files downloaded and checked. */
    private fun installed(onPhone: Int): Pair<BookInfo, RulesBook> {
        val folder = java.io.File(requireNotNull(javaClass.classLoader!!.getResource("pack")).toURI())
        val files = object : io.github.andrepaim.libretto.data.PackFiles {
            override fun list() = folder.list()!!.toList()
            override fun read(name: String) = java.io.File(folder, name).takeIf { it.isFile }?.readText()
        }
        val ready = io.github.andrepaim.libretto.data.BundledPack.load(files) as BookState.Ready
        val book = ready.installed!!
        val local = book.files.take(onPhone).map { libretto.core.LocalFile(it.sha1, it.sizeBytes) }
        return ready.book to book.rules(local)
    }

    private fun homeWith(info: BookInfo, rules: RulesBook?, position: Position?): HomeUiState.Ready {
        positions = InMemoryPositionStore(position)
        books.book.value = BookState.Ready(info)
        books.rulesBook.value = rules
        player.load(info.files, position?.audio)
        return HomeViewModel(books, player, positions).state.value as HomeUiState.Ready
    }

    private fun lantern(ms: Long, sentence: Int, rules: RulesBook) = Position(
        recording = "90001",
        audio = AudioPlace("90001", 0, rules.sha1Of(0)!!, ms),
        text = rules.edition!!.place(sentence),
        lastSet = LastSet(Which.AUDIO, SetBy.LISTENING, 0),
    )

    @Test fun withTheFileLinkedTheContinueCardShowsOnePlace() {
        // P1: the audio place is in a linked file, the text place is text(a): one line, Resume and Read.
        val (info, rules) = installed(onPhone = 2)
        val resume = homeWith(info, rules, lantern(45_000, 4, rules)).resume!!
        assertTrue(resume.onePlace)
        assertEquals(Listening(1, 45_000), resume.listening)
        assertEquals(Reading("I", "“Each evening it burned a little brighter…”"), resume.reading)
        assertEquals(ResumeButton.RESUME, resume.main)
        assertNull(resume.second)
    }

    @Test fun beforeTheFileIsDownloadedTheTwoPlacesAreShownApart() {
        // P2: the same Position, but the file is not on the phone, so the places cannot be converted.
        val (info, rules) = installed(onPhone = 0)
        val resume = homeWith(info, rules, lantern(45_000, 4, rules)).resume!!
        assertFalse(resume.onePlace)
        assertEquals(Which.AUDIO, resume.leader)
        assertEquals(ResumeButton.CONTINUE_LISTENING to ResumeButton.CONTINUE_READING, resume.main to resume.second)
    }

    @Test fun theTextPlaceLeadsWhenItWasSetLast() {
        val (info, rules) = installed(onPhone = 0)
        val read = lantern(45_000, 4, rules).copy(lastSet = LastSet(Which.TEXT, SetBy.READING, 0))
        val resume = homeWith(info, rules, read).resume!!
        assertEquals(Which.TEXT, resume.leader)
        assertEquals(ResumeButton.CONTINUE_READING to ResumeButton.CONTINUE_LISTENING, resume.main to resume.second)
    }

    @Test fun onlyAnAudioPlaceOrOnlyATextPlaceGivesOneButton() {
        // P3.
        val (info, rules) = installed(onPhone = 0)
        val listened = homeWith(info, rules, lantern(45_000, 4, rules).copy(text = null)).resume!!
        assertEquals(Listening(1, 45_000), listened.listening)
        assertNull(listened.reading)
        assertEquals(ResumeButton.CONTINUE_LISTENING to null, listened.main to listened.second)
        val read = homeWith(info, rules, lantern(45_000, 4, rules).copy(audio = null)).resume!!
        assertNull(read.listening)
        assertEquals(ResumeButton.CONTINUE_READING to null, read.main to read.second)
    }

    @Test fun homeResumePlays() {
        ready(place)
        val home = HomeViewModel(books, player, positions)
        home.resume()
        assertTrue(player.state.value.isPlaying)
        assertEquals(true, (home.state.value as HomeUiState.Ready).mini?.isPlaying)
        home.togglePlay()
        assertFalse(player.state.value.isPlaying)
    }

    // The Continue card's buttons in each state: never started (no card, P3), paused (P1 to P3), playing.

    @Test fun neverStartedThereIsNoContinueCardAndSoNoButtons() {
        ready()
        val state = HomeViewModel(books, player, positions).state.value as HomeUiState.Ready
        assertEquals(emptyList<CardButton>(), state.buttons)
    }

    @Test fun pausedTheCardOffersResumeAndRead() {
        val (info, rules) = installed(onPhone = 2)
        val state = homeWith(info, rules, lantern(45_000, 4, rules))
        assertEquals(listOf(CardButton.RESUME, CardButton.READ), state.buttons)
    }

    @Test fun playingTheCardOffersPauseNotResume() {
        // Nothing waits to be resumed while the book plays: the listening button pauses it.
        val (info, rules) = installed(onPhone = 2)
        homeWith(info, rules, lantern(45_000, 4, rules))
        val home = HomeViewModel(books, player, positions)
        home.resume()
        assertEquals(listOf(CardButton.PAUSE, CardButton.READ), (home.state.value as HomeUiState.Ready).buttons)
        home.pause()
        assertFalse(player.state.value.isPlaying)
        assertEquals(listOf(CardButton.RESUME, CardButton.READ), (home.state.value as HomeUiState.Ready).buttons)
    }

    @Test fun playingWithTwoPlacesTheListeningButtonPausesAndTheReadingOneStays() {
        val (info, rules) = installed(onPhone = 0)
        homeWith(info, rules, lantern(45_000, 4, rules))
        val home = HomeViewModel(books, player, positions)
        assertEquals(listOf(CardButton.CONTINUE_LISTENING, CardButton.CONTINUE_READING), (home.state.value as HomeUiState.Ready).buttons)
        home.resume()
        assertEquals(listOf(CardButton.PAUSE, CardButton.CONTINUE_READING), (home.state.value as HomeUiState.Ready).buttons)
    }

    // ------------------------------------------------------------------ Book page

    // ------------------------------------------------------------------ Player

    @Test fun playerShowsThePartAndTheWholeBook() {
        ready(place)
        val vm = PlayerViewModel(books, player, positions)
        val state = vm.state.value as PlayerUiState.Ready
        assertEquals("Chapter One", state.partTitle)
        assertEquals(1, state.partNumber)
        assertEquals(2, state.partCount)
        assertEquals(101_000L, state.positionMs)
        assertEquals(1_947_000L, state.partDurationMs)
        assertEquals(101_000L, state.bookPositionMs)
        assertEquals(3_415_000L, state.bookDurationMs)
        assertEquals(3_314_000L, state.bookTimeLeftMs)
        assertFalse(state.isPlaying)
        player.setSpeed(2f)
        assertEquals(1_657_000L, (vm.state.value as PlayerUiState.Ready).bookTimeLeftMs)
    }

    @Test fun playerControlsGoToThePlayer() = runTest {
        ready(place)
        val vm = PlayerViewModel(books, player, positions)
        vm.togglePlay()
        assertTrue((vm.state.value as PlayerUiState.Ready).isPlaying)
        vm.back15()
        assertEquals(86_000L, (vm.state.value as PlayerUiState.Ready).positionMs)
        vm.forward30()
        assertEquals(116_000L, (vm.state.value as PlayerUiState.Ready).positionMs)
        vm.seekToFraction(0.5f)
        assertEquals(973_500L, (vm.state.value as PlayerUiState.Ready).positionMs)
    }

    @Test fun aPartWaitingForWifiOffersMobileDataForThisBookAndAStreamedPreparedPartSaysWhenReadAlongStarts() {
        ready(place)
        val parts = MutableStateFlow(player.state.value.copy(parts = listOf(io.github.andrepaim.libretto.playback.PartPlay.WAITS_FOR_WIFI, io.github.andrepaim.libretto.playback.PartPlay.STREAMED)))
        val withParts = object : io.github.andrepaim.libretto.data.Player by player {
            override val state = parts
        }
        val vm = PlayerViewModel(books, withParts, positions)
        val waiting = vm.state.value as PlayerUiState.Ready
        assertTrue(waiting.waitsForWifi)
        assertFalse(waiting.readAlongWaits)
        vm.useMobileData()
        assertEquals(listOf(true), books.mobileData)

        parts.value = parts.value.copy(fileIndex = 1)
        books.streaming.value = setOf(1)
        val streamed = vm.state.value as PlayerUiState.Ready
        assertFalse(streamed.waitsForWifi)
        assertTrue("a prepared recording's streamed part: read-along starts when it has downloaded", streamed.readAlongWaits)
        // An audio-only recording has no read-along to wait for.
        books.book.value = BookState.Ready(book.copy(readAlong = ReadAlong.AUDIO_ONLY))
        assertFalse((vm.state.value as PlayerUiState.Ready).readAlongWaits)
    }

    @Test fun theListOfPartsGoesToAPartPlayingOrPausedAsItWas() = runTest {
        ready(place)
        val vm = PlayerViewModel(books, player, positions)
        val parts = (vm.state.value as PlayerUiState.Ready).parts
        assertEquals(listOf("Chapter One", book.files[1].title), parts.map { it.title })
        assertEquals(book.files.map { it.durationMs }, parts.map { it.durationMs })
        assertTrue(parts.all { it.readAlong })
        // Paused: the other part is chosen, from its start, still paused.
        vm.actions.onChoosePart(1)
        var s = vm.state.value as PlayerUiState.Ready
        assertEquals(2, s.partNumber)
        assertEquals(0L, s.positionMs)
        assertFalse(s.isPlaying)
        // Playing: it goes on playing in the part chosen.
        vm.togglePlay()
        vm.actions.onChoosePart(0)
        s = vm.state.value as PlayerUiState.Ready
        assertEquals(1, s.partNumber)
        assertTrue(s.isPlaying)
        // The part playing, chosen again, is left where it is.
        vm.forward30()
        vm.actions.onChoosePart(0)
        assertEquals(30_000L, (vm.state.value as PlayerUiState.Ready).positionMs)
    }

    @Test fun aPartWithoutASectionTitleIsCalledByItsNumber() {
        books.book.value = BookState.Ready(book.copy(files = book.files.map { it.copy(title = null) }))
        player.load(book.files, null)
        assertEquals("Part 1", (PlayerViewModel(books, player, positions).state.value as PlayerUiState.Ready).partTitle)
    }

    @Test fun playerWithoutABookHasNothingToShow() {
        books.book.value = BookState.NoBook
        assertEquals(PlayerUiState.NoBook, PlayerViewModel(books, player, positions).state.value)
    }

    // ------------------------------------------------------------------ Reader

    @Test fun readerShowsTheDockAndSaysWhenThereIsNoText() {
        // A book made up without a pack has no text to show: the reader says so, with the dock.
        // The reader on a real pack is tested in ui/reader/ReaderViewModelTest.
        ready(place)
        val vm = ReaderViewModel(books, player, positions)
        val state = vm.state.value as ReaderUiState.Ready
        assertEquals("The Crocodile", state.bookTitle)
        assertNull(state.text)
        assertEquals(io.github.andrepaim.libretto.ui.reader.ReadAlongMode.NO_TEXT, state.readAlong)
        assertEquals(1, state.partNumber)
        assertEquals(2, state.partCount)
        assertEquals(101_000L, state.positionMs)
        assertEquals(3_314_000L, state.bookTimeLeftMs)
        vm.forward30()
        assertEquals(131_000L, (vm.state.value as ReaderUiState.Ready).positionMs)
        assertEquals(3_284_000L, (vm.state.value as ReaderUiState.Ready).bookTimeLeftMs)
    }

    /**
     * A shelf entry with `"parts": []` is accepted by the shelf's reader and opens as a book with
     * no files; the player's and the reader's `coerceIn(0, files.lastIndex)` is then `coerceIn(0, -1)`.
     */
    @Test fun aRecordingWithNoPartsBreaksNeitherThePlayerNorTheReader() = runTest {
        books.book.value = BookState.Ready(book.copy(files = emptyList()))
        val playerState = PlayerViewModel(books, player, positions).state.value
        val readerState = ReaderViewModel(books, player, positions).state.value
        assertTrue(playerState.toString(), playerState is PlayerUiState.NoBook || playerState is PlayerUiState.Ready)
        assertTrue(readerState.toString(), readerState is ReaderUiState.NoBook || readerState is ReaderUiState.Ready)
        val homeState = HomeViewModel(books, player, positions).state.value
        assertTrue(homeState.toString(), homeState !is HomeUiState.Loading)
    }

    /** P21: a streamed part of a prepared recording skips nothing, so the player does not say its notices are skipped. */
    @Test fun aStreamedPartOfAPreparedRecordingDoesNotSayItsNoticesAreSkipped() = runTest {
        ready(place)
        books.streaming.value = setOf(0)
        val s = PlayerViewModel(books, player, positions).state.value as PlayerUiState.Ready
        assertTrue(s.streaming)
        assertTrue("read-along waits for the download", s.readAlongWaits)
        assertFalse("P21: no skip is applied to a streamed part", s.noticesSkipped)
        // Downloaded, it is linked again: its notices are skipped.
        books.streaming.value = emptySet()
        assertTrue((PlayerViewModel(books, player, positions).state.value as PlayerUiState.Ready).noticesSkipped)
    }

    /**
     * #41: the list of parts says "Read along" for a part of a prepared recording whose audio is
     * not on the phone yet (it will, once downloaded), not for a part its timing map does not time;
     * nor are that part's notices said to be skipped.
     */
    @Test fun aPartWithoutTimingsIsNotSaidToReadAlong() = runTest {
        val lantern = io.github.andrepaim.libretto.reader.TestPacks.rules(io.github.andrepaim.libretto.reader.TestPacks.lantern, 1)
        // A third file the lantern's timing map has nothing for.
        val rules = libretto.core.Book(lantern.recording, lantern.files + libretto.core.AudioFileState("c".repeat(40), downloaded = true), lantern.timeline, lantern.edition)
        val three = book.copy(files = book.files + AudioFile("three.mp3", "Chapter Three", 9_000_000, "c".repeat(40), 1_000_000))
        positions = InMemoryPositionStore(place)
        books.book.value = BookState.Ready(three)
        books.rulesBook.value = rules
        player.load(three.files, place.audio)
        val vm = PlayerViewModel(books, player, positions)
        val parts = (vm.state.value as PlayerUiState.Ready).parts
        assertTrue("part 2 is not on the phone yet, and will read along", parts[1].readAlong)
        assertFalse("part 3 has no timings", parts[2].readAlong)
        vm.actions.onChoosePart(2)
        val s = vm.state.value as PlayerUiState.Ready
        assertEquals(3, s.partNumber)
        assertFalse(s.noticesSkipped)
    }

    /** #51: the reader shows P27's notices of an updated edition, and OK dismisses them; the player's other notices are not the reader's. */
    @Test fun theReaderShowsAnUpdatedEditionsNotice() = runTest {
        ready(place)
        val notices = MutableStateFlow<libretto.core.Notice?>(null)
        var dismissed = 0
        val withNotice = object : io.github.andrepaim.libretto.data.Player by player {
            override val notice = notices
            override fun dismissNotice() { dismissed++; notices.value = null }
        }
        val vm = ReaderViewModel(books, withNotice, positions)
        val toChapter = libretto.core.Notice.EditionUpdatedToChapter(libretto.core.ChapterRef("II", 2, 2))
        notices.value = toChapter
        assertEquals(toChapter, (vm.state.value as ReaderUiState.Ready).notice)
        vm.dismissNotice()
        assertEquals(1, dismissed)
        assertNull((vm.state.value as ReaderUiState.Ready).notice)
        notices.value = libretto.core.Notice.ReadAlongOn
        assertNull("the player's", (vm.state.value as ReaderUiState.Ready).notice)
    }

    // --- Review round 2, area F: faults found, ignored until their issues are fixed ------------------

    /**
     * #167: a part the catalog gives no length (0) takes the length the player learns
     * (PlaybackDirector.learnDuration, published in PlayerState.fileDurationsMs). The scrubber seeks
     * by that length, and the screen's part length, list of parts and whole-book totals use it
     * too: after a seek to the middle, the thumb is in the middle.
     */
    @Test fun aPartOfUnknownLengthIsShownWithTheLengthThePlayerLearned() = runTest {
        val unknown = book.copy(
            files = listOf(AudioFile("one.mp3", "Chapter One", 15_000_000, "a".repeat(40), 0), AudioFile("two.mp3", "Chapter Two", 11_000_000, "b".repeat(40), 1_468_000)),
            readAlong = ReadAlong.AUDIO_ONLY,
        )
        books.book.value = BookState.Ready(unknown)
        // The player has learned that the first part lasts 30 minutes.
        player.load(listOf(AudioFile("one.mp3", "Chapter One", 15_000_000, "a".repeat(40), 1_800_000), AudioFile("two.mp3", "Chapter Two", 11_000_000, "b".repeat(40), 1_468_000)), null)
        val vm = PlayerViewModel(books, player, positions)
        vm.seekToFraction(0.5f)
        val s = kotlinx.coroutines.withTimeout(5_000) { vm.state.first { (it as? PlayerUiState.Ready)?.positionMs == 900_000L } } as PlayerUiState.Ready
        assertEquals("the length the scrubber shows is the one its seek used", 1_800_000L, s.partDurationMs)
        assertEquals("the list of parts", listOf(1_800_000L, 1_468_000L), s.parts.map { it.durationMs })
        assertEquals("the whole book", 1_800_000L + 1_468_000L, s.bookDurationMs)
        assertEquals(900_000L, s.bookPositionMs)
    }

    /** #167: while the length of a part is not known (0 from the catalog, not learned yet), no remaining time is said. */
    @Test fun noRemainingTimeIsSaidForAPartOfUnknownLength() {
        assertNull(io.github.andrepaim.libretto.ui.player.remainingOf(positionMs = 60_000, partDurationMs = 0))
        assertEquals("−9:00", io.github.andrepaim.libretto.ui.player.remainingOf(positionMs = 60_000, partDurationMs = 600_000))
    }
}
