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
import io.github.andrepaim.libretto.ui.book.BookUiState
import io.github.andrepaim.libretto.ui.book.BookViewModel
import io.github.andrepaim.libretto.ui.book.DownloadAction
import io.github.andrepaim.libretto.ui.book.PrimaryAction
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
import libretto.core.Notice
import libretto.core.Position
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
        val calls = mutableListOf<String>()
        override fun startDownload() { calls += "start" }
        override fun pauseDownload() { calls += "pause" }
        override fun answerMobileData(allow: Boolean) { calls += "mobile $allow" }
        override fun deleteAudio() { calls += "delete" }
        override fun cancelDownload() { calls += "cancel" }
    }

    @Test fun cancelKeepsWhatIsCheckedAndDeleteDeletesTheAudio() {
        val vm = run { books.download.value = DownloadState.Downloading(1, 2, 1_200_000, 2_000_000); BookViewModel(books, player, store) }
        vm.act(DownloadAction.CANCEL)
        vm.act(DownloadAction.DELETE)
        assertEquals(listOf("cancel", "delete"), books.calls)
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

    private fun page(d: DownloadState, parts: List<PartDownload> = emptyList()): BookUiState.Ready {
        books.download.value = d
        books.parts.value = parts
        return BookViewModel(books, player, store).state.value as BookUiState.Ready
    }

    @Test fun checkingNeverOffersDownloadAndCannotBeTapped() {
        val s = page(DownloadState.Checking)
        assertEquals(PrimaryAction.PLAY, s.primary)
        assertFalse(s.primaryEnabled)
        assertEquals(emptyList<DownloadAction>(), s.actions)
    }

    @Test fun downloadingOffersPlayPauseAndCancel() {
        val s = page(DownloadState.Downloading(1, 2, 1_200_000, 2_000_000))
        assertEquals(PrimaryAction.PLAY, s.primary)
        assertEquals(listOf(DownloadAction.PAUSE, DownloadAction.CANCEL), s.actions)
    }

    @Test fun waitingForWifiOffersMobileData() {
        val s = page(DownloadState.Waiting(WaitReason.WIFI, 0, 2, 0, 2_000_000))
        assertEquals(DownloadState.Waiting(WaitReason.WIFI, 0, 2, 0, 2_000_000), s.download)
        assertEquals(listOf(DownloadAction.USE_MOBILE_DATA, DownloadAction.PAUSE, DownloadAction.CANCEL), s.actions)
        assertEquals(listOf(DownloadAction.PAUSE, DownloadAction.CANCEL), page(DownloadState.Waiting(WaitReason.NETWORK, 0, 2, 0, 2_000_000)).actions)
    }

    @Test fun theMobileDataQuestionIsAnsweredFromTheBookPage() {
        val vm = run { books.download.value = DownloadState.AskMobileData(2_000_000, 0, 2); BookViewModel(books, player, store) }
        val s = vm.state.value as BookUiState.Ready
        assertEquals(PrimaryAction.DOWNLOAD, s.primary)
        assertEquals(listOf(DownloadAction.USE_MOBILE_DATA, DownloadAction.WAIT_FOR_WIFI), s.actions)
        vm.act(DownloadAction.USE_MOBILE_DATA)
        vm.act(DownloadAction.WAIT_FOR_WIFI)
        assertEquals(listOf("mobile true", "mobile false"), books.calls)
    }

    @Test fun partlyWithAPartCheckedPlaysAndOffersToContinueOrToDelete() {
        val parts = listOf(PartDownload(0, 1_200_000, 1_200_000, PartStatus.VERIFIED), PartDownload(1, 800_000, 300_000, PartStatus.PARTLY))
        val paused = page(DownloadState.Partly(1, 2, 1_500_000, 2_000_000, null), parts)
        assertEquals(PrimaryAction.PLAY, paused.primary)
        assertEquals(listOf(DownloadAction.CONTINUE, DownloadAction.DELETE), paused.actions)
        val stopped = page(DownloadState.Partly(1, 2, 1_500_000, 2_000_000, DownloadProblem.Connection(listOf(1))), parts)
        assertEquals(listOf(DownloadAction.TRY_AGAIN, DownloadAction.DELETE), stopped.actions)
        // A part that is not the audio: trying again cannot help.
        val gone = page(DownloadState.Partly(1, 2, 1_200_000, 2_000_000, DownloadProblem.NotTheAudio(listOf(1), DownloadProblem.Mismatch.CHECKSUM)), parts)
        assertEquals(listOf(DownloadAction.DELETE), gone.actions)
    }

    @Test fun partlyWithNothingCheckedOffersTheDownloadAgain() {
        val s = page(DownloadState.Partly(0, 2, 300_000, 2_000_000, DownloadProblem.Connection(listOf(0))))
        assertEquals(PrimaryAction.DOWNLOAD, s.primary)
        assertEquals(listOf(DownloadAction.DELETE), s.actions)
    }

    @Test fun aPartChangedOnThePhoneIsShownAsAudioOnly() {
        // P23: "Read-along ready" with "Part 2: audio only".
        val parts = listOf(PartDownload(0, 1_200_000, 1_200_000, PartStatus.VERIFIED), PartDownload(1, 800_000, 800_000, PartStatus.CHANGED))
        assertEquals(listOf(2), page(DownloadState.Partly(1, 2, 2_000_000, 2_000_000, DownloadProblem.ChangedOnPhone(listOf(1))), parts).audioOnlyParts)
    }

    @Test fun aRefusedPackCannotBeTriedAgain() {
        val refused = page(DownloadState.Failed(DownloadProblem.NotForThisRecording(emptyList(), "1", "2", 2, 2)))
        assertEquals(PrimaryAction.DOWNLOAD, refused.primary)
        assertFalse(refused.primaryEnabled)
        assertTrue(page(DownloadState.Failed(DownloadProblem.NoSpace(listOf(0), 5_000_000))).primaryEnabled)
    }

    @Test fun downloadedOffersToDeleteTheAudio() {
        books.download.value = DownloadState.Downloaded
        val vm = BookViewModel(books, player, store)
        assertEquals(listOf(DownloadAction.DELETE), (vm.state.value as BookUiState.Ready).actions)
        vm.act(DownloadAction.DELETE)
        vm.act(DownloadAction.PAUSE)
        vm.act(DownloadAction.TRY_AGAIN)
        assertEquals(listOf("delete", "pause", "start"), books.calls)
    }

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
}
