package io.github.andrepaim.libretto.ui

import io.github.andrepaim.libretto.data.AudioFile
import io.github.andrepaim.libretto.data.AudioPlace
import io.github.andrepaim.libretto.data.Book
import io.github.andrepaim.libretto.data.BookRepository
import io.github.andrepaim.libretto.data.BookState
import io.github.andrepaim.libretto.data.ChapterTitle
import io.github.andrepaim.libretto.data.DownloadState
import io.github.andrepaim.libretto.data.PlaceKind
import io.github.andrepaim.libretto.data.Position
import io.github.andrepaim.libretto.data.ReadAlong
import io.github.andrepaim.libretto.data.SetBy
import io.github.andrepaim.libretto.data.TextPlace
import io.github.andrepaim.libretto.fake.FakePlayer
import io.github.andrepaim.libretto.fake.InMemoryPositionStore
import io.github.andrepaim.libretto.ui.book.BookUiState
import io.github.andrepaim.libretto.ui.book.BookViewModel
import io.github.andrepaim.libretto.ui.book.PrimaryAction
import io.github.andrepaim.libretto.ui.home.HomeUiState
import io.github.andrepaim.libretto.ui.home.HomeViewModel
import io.github.andrepaim.libretto.ui.player.PlayerUiState
import io.github.andrepaim.libretto.ui.player.PlayerViewModel
import io.github.andrepaim.libretto.ui.reader.ReaderUiState
import io.github.andrepaim.libretto.ui.reader.ReaderViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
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

/** The screens' view models, fed by the fakes the next step replaces. */
@OptIn(ExperimentalCoroutinesApi::class)
class ViewModelsTest {
    private class Books(initial: BookState = BookState.Loading) : BookRepository {
        override val book = MutableStateFlow(initial)
        override val download = MutableStateFlow<DownloadState>(DownloadState.NotDownloaded)
        var downloadsStarted = 0
        override fun startDownload() {
            downloadsStarted++
        }
    }

    private val book = Book(
        librivoxId = 11117,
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
        audio = AudioPlace(fileIndex = 0, fileSha1 = "a".repeat(40), positionMs = 101_000),
        text = TextPlace("c".repeat(64), "0.3.0", 12, "“A capital idea!” he said…"),
        lastSet = PlaceKind.AUDIO,
        setBy = SetBy.LISTENING,
        setAtMillis = 0,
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
        assertEquals(Resume(partNumber = 1, positionMs = 101_000, quote = "“A capital idea!” he said…"), state.resume)
        assertEquals("Read by Reader A", state.readBy)
        assertEquals(MiniPlayer(partNumber = 1, isPlaying = false, progress = 101_000f / 1_947_000f), state.mini)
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

    // ------------------------------------------------------------------ Book page

    @Test fun bookPageOffersTheDownloadFirst() {
        ready()
        val vm = BookViewModel(books, player, positions)
        val state = vm.state.value as BookUiState.Ready
        assertEquals(PrimaryAction.DOWNLOAD, state.primary)
        assertEquals(DownloadState.NotDownloaded, state.download)
        assertEquals(2, state.partCount)
        assertEquals(3_415_000L, state.durationMs)
        assertEquals(26_000_000L, state.sizeBytes)
        vm.primary()
        assertEquals(1, books.downloadsStarted)
        assertFalse(player.state.value.isPlaying)
    }

    @Test fun bookPageFollowsTheDownload() {
        ready()
        val vm = BookViewModel(books, player, positions)
        books.download.value = DownloadState.Downloading(1, 2, 15_000_000, 26_000_000)
        assertEquals(DownloadState.Downloading(1, 2, 15_000_000, 26_000_000), (vm.state.value as BookUiState.Ready).download)
        books.download.value = DownloadState.Downloaded
        val state = vm.state.value as BookUiState.Ready
        assertEquals(PrimaryAction.PLAY, state.primary)
        vm.primary()
        assertTrue(player.state.value.isPlaying)
    }

    @Test fun bookPageWithAPlaceOffersResume() {
        ready(place)
        books.download.value = DownloadState.Downloaded
        val state = BookViewModel(books, player, positions).state.value as BookUiState.Ready
        assertEquals(PrimaryAction.RESUME, state.primary)
        assertEquals(1, state.resume?.partNumber)
    }

    @Test fun aFailedDownloadOffersTheDownloadAgain() {
        ready()
        books.download.value = DownloadState.Failed("No connection")
        assertEquals(PrimaryAction.DOWNLOAD, (BookViewModel(books, player, positions).state.value as BookUiState.Ready).primary)
    }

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
        assertFalse(state.isPlaying)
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

    @Test fun readerShowsTheChapterAndTheDock() {
        ready(place)
        val vm = ReaderViewModel(books, player, positions)
        val state = vm.state.value as ReaderUiState.Ready
        assertEquals("The Crocodile", state.bookTitle)
        assertEquals("I", state.chapterTitle)
        assertEquals("THE CROCODILE", state.partOf)
        assertEquals(1, state.partNumber)
        assertEquals(101_000L, state.positionMs)
        vm.nextPart()
        assertEquals(2, (vm.state.value as ReaderUiState.Ready).partNumber)
        vm.previousPart()
        assertEquals(1, (vm.state.value as ReaderUiState.Ready).partNumber)
        vm.previousPart()
        assertEquals(1, (vm.state.value as ReaderUiState.Ready).partNumber)
    }
}
