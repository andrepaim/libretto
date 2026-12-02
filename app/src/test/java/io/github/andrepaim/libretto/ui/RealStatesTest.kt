package io.github.andrepaim.libretto.ui

import io.github.andrepaim.libretto.data.AudioFile
import io.github.andrepaim.libretto.data.BookInfo
import io.github.andrepaim.libretto.data.BookRepository
import io.github.andrepaim.libretto.data.BookState
import io.github.andrepaim.libretto.data.DownloadProblem
import io.github.andrepaim.libretto.data.DownloadState
import io.github.andrepaim.libretto.data.PartDownload
import io.github.andrepaim.libretto.data.PartStatus
import io.github.andrepaim.libretto.data.PlaceTrouble
import io.github.andrepaim.libretto.data.PositionStore
import io.github.andrepaim.libretto.data.ReadAlong
import io.github.andrepaim.libretto.data.RulesBook
import io.github.andrepaim.libretto.data.WaitReason
import io.github.andrepaim.libretto.fake.FakePlayer
import io.github.andrepaim.libretto.playback.PlaybackIssue
import io.github.andrepaim.libretto.playback.SkippedNotice
import io.github.andrepaim.libretto.playback.SleepStatus
import io.github.andrepaim.libretto.ui.home.CardButton
import io.github.andrepaim.libretto.ui.home.HomeUiState
import io.github.andrepaim.libretto.ui.home.HomeViewModel
import io.github.andrepaim.libretto.ui.player.PlayerUiState
import io.github.andrepaim.libretto.ui.player.PlayerViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import libretto.core.AudioPlace
import libretto.core.LastSet
import libretto.core.Notice
import libretto.core.Position
import libretto.core.SetBy
import libretto.core.Which
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Every state the real download and the real player can be in, as the view models hand it to the screens. */
@OptIn(ExperimentalCoroutinesApi::class)
class RealStatesTest {
    private class Books : BookRepository {
        override val book = MutableStateFlow<BookState>(BookState.Loading)
        override val download = MutableStateFlow<DownloadState>(DownloadState.Checking)
        override val rulesBook = MutableStateFlow<RulesBook?>(null)
        override val parts = MutableStateFlow<List<PartDownload>>(emptyList())
        override val streaming = MutableStateFlow<Set<Int>>(emptySet())
        val calls = mutableListOf<String>()
        override fun startDownload() { calls += "start" }
        override fun pauseDownload() { calls += "pause" }
        override fun answerMobileData(allow: Boolean) { calls += "mobile $allow" }
        override fun deleteAudio() { calls += "delete" }
        override fun cancelDownload() { calls += "cancel" }
    }

    private class Store(trouble: PlaceTrouble?) : PositionStore {
        override val position = MutableStateFlow<Position?>(null)
        override val loaded: StateFlow<Boolean> = MutableStateFlow(true)
        override suspend fun save(position: Position) { this.position.value = position }
        override val trouble = MutableStateFlow(trouble)
        override fun dismissTrouble() { trouble.value = null }
    }

    private val info = BookInfo(
        "90001", "The Lantern", "Ada Example", listOf("Reader A"),
        listOf(AudioFile("a.mp3", "Chapter One", 1_200_000, "a".repeat(40), 150_000), AudioFile("b.mp3", null, 800_000, "b".repeat(40), 95_000)),
        ReadAlong.READY, emptyList(),
    )

    private lateinit var books: Books
    private lateinit var player: FakePlayer
    private lateinit var store: Store

    @Before fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        books = Books()
        player = FakePlayer()
        store = Store(null)
        books.book.value = BookState.Ready(info)
        player.load(info.files, null)
    }

    @After fun tearDown() = Dispatchers.resetMain()

    // ------------------------------------------------------------------ the player

    private fun playerState(): PlayerUiState.Ready = PlayerViewModel(books, player, store).state.value as PlayerUiState.Ready

    @Test fun thePlayerShowsWhyNothingPlays() {
        val fake = FakePlayer(requireFiles = true)
        player = fake
        fake.load(io.github.andrepaim.libretto.playback.Recording.of("90001", "The Lantern", null, info.files, null, locate = { _, _ -> null }), null)
        books.download.value = DownloadState.NotDownloaded
        val vm = PlayerViewModel(books, fake, store)
        fake.play()
        val s = vm.state.value as PlayerUiState.Ready
        assertEquals(PlaybackIssue.FileMissing(0, playsWhenDownloaded = true), s.issue)
        assertFalse(s.downloading)
        vm.download()
        assertEquals(listOf("start"), books.calls)
        books.download.value = DownloadState.Downloading(0, 2, 0, 2_000_000)
        assertTrue((vm.state.value as PlayerUiState.Ready).downloading)
    }

    @Test fun thePlayerShowsTheSkippedNoticeTheSettingTheSleepTimerAndTheRulesNotice() {
        val vm = PlayerViewModel(books, player, store)
        player.play()
        player.skipNotice(0, 18_000)
        var s = vm.state.value as PlayerUiState.Ready
        assertEquals(SkippedNotice(0, 0, 18_000, "notice"), s.skipped)
        assertTrue(s.skipNotices)
        vm.setSkipNotices(false)
        vm.sleepAfter(15)
        s = vm.state.value as PlayerUiState.Ready
        assertFalse(s.skipNotices)
        assertEquals(15 * 60_000L, (s.sleep as SleepStatus.Countdown).remainingMs)
        vm.extendSleep()
        assertEquals(20 * 60_000L, ((vm.state.value as PlayerUiState.Ready).sleep as SleepStatus.Countdown).remainingMs)
        vm.sleepAtEndOfChapter()
        assertTrue((vm.state.value as PlayerUiState.Ready).sleep is SleepStatus.EndOfChapter)
        vm.cancelSleep()
        assertNull((vm.state.value as PlayerUiState.Ready).sleep)
        vm.setSpeed(1.5f)
        assertEquals(1.5f, (vm.state.value as PlayerUiState.Ready).speed)
        vm.playSkipped()
        assertEquals(0L, (vm.state.value as PlayerUiState.Ready).positionMs)
    }

    @Test fun theEndOfTheBookIsAnIssueToo() {
        player.skipToFile(1)
        player.play()
        player.advance(95_000)
        assertEquals(PlaybackIssue.RecordingEnded, playerState().issue)
        assertFalse(playerState().isPlaying)
    }

    @Test fun thePlayersPartOnThePhoneIsKnown() {
        books.parts.value = listOf(PartDownload(0, 1_200_000, 1_200_000, PartStatus.CHANGED), PartDownload(1, 800_000, 0, PartStatus.NOT_DOWNLOADED))
        assertTrue(playerState().audioOnly)
    }

    @Test fun aRulesNoticeReachesThePlayerScreen() {
        val notices = MutableStateFlow<Notice?>(Notice.FileChanged(fromText = false))
        val withNotice = object : io.github.andrepaim.libretto.data.Player by player {
            override val notice: StateFlow<Notice?> = notices
            override fun dismissNotice() { notices.value = null }
        }
        val vm = PlayerViewModel(books, withNotice, store)
        assertEquals(Notice.FileChanged(fromText = false), (vm.state.value as PlayerUiState.Ready).notice)
        vm.dismissNotice()
        assertNull((vm.state.value as PlayerUiState.Ready).notice)
    }

    // ------------------------------------------------------------------ Home

    @Test fun homeSaysOnceThatTheStoredPlaceCouldNotBeRead() {
        store = Store(PlaceTrouble.REFUSED)
        val home = HomeViewModel(books, player, store)
        assertEquals(PlaceTrouble.REFUSED, (home.state.value as HomeUiState.Ready).trouble)
        home.dismissTrouble()
        assertNull((home.state.value as HomeUiState.Ready).trouble)
    }

    // ------------------------------------------------------------------ an audio-only recording

    private val audioOnly = info.copy(librivoxId = "70001", title = "Short Pieces", readAlong = ReadAlong.AUDIO_ONLY)

    @Test fun anAudioOnlyRecordingHasNoReadAlongInThePlayerAndOneProgressLineForTheWholeBook() {
        books.book.value = BookState.Ready(audioOnly)
        player.load(audioOnly.files, AudioPlace("70001", 1, "", 30_000))
        val s = playerState()
        assertFalse(s.readsAlong)
        assertEquals(listOf(io.github.andrepaim.libretto.library.Label.AUDIO_ONLY), s.offers!!.labels)
        assertEquals(150_000L + 30_000, s.bookPositionMs)
        assertEquals(245_000L, s.bookDurationMs)
        assertFalse(s.streaming)
        assertTrue("the build's read-along book reads along", PlayerUiState.Ready::readsAlong.get(run { books.book.value = BookState.Ready(info); playerState() }))
    }

    @Test fun thePlayerSaysStreamingWhileTheCurrentPartIsPlayedFromItsAddress() {
        books.book.value = BookState.Ready(audioOnly)
        player.load(audioOnly.files, AudioPlace("70001", 1, "", 0))
        books.streaming.value = setOf(1)
        assertTrue(playerState().streaming)
        books.streaming.value = setOf(0)
        assertFalse(playerState().streaming)
    }

    @Test fun theContinueCardOfAnAudioOnlyRecordingHasNoReadAndSaysWhy() {
        books.book.value = BookState.Ready(audioOnly)
        store.position.value = Position(recording = "70001", audio = AudioPlace("70001", 0, "", 12_000), lastSet = LastSet(Which.AUDIO, SetBy.LISTENING, 0))
        val home = HomeViewModel(books, player, store).state.value as HomeUiState.Ready
        assertEquals(listOf(io.github.andrepaim.libretto.library.Label.AUDIO_ONLY), home.offers!!.labels)
        assertEquals(listOf(CardButton.RESUME), home.buttons)
        books.book.value = BookState.Ready(info)
        val read = HomeViewModel(books, player, store).state.value as HomeUiState.Ready
        assertNull(read.offers)
    }
}
