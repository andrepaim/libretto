package io.github.andrepaim.libretto.ui.book

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.andrepaim.libretto.data.BookRepository
import io.github.andrepaim.libretto.data.BookState
import io.github.andrepaim.libretto.data.DownloadState
import io.github.andrepaim.libretto.data.PartStatus
import io.github.andrepaim.libretto.data.Player
import io.github.andrepaim.libretto.data.PositionStore
import io.github.andrepaim.libretto.data.ReadAlong
import io.github.andrepaim.libretto.data.WaitReason
import io.github.andrepaim.libretto.ui.Format
import io.github.andrepaim.libretto.ui.Resume
import io.github.andrepaim.libretto.ui.home.BookCard
import io.github.andrepaim.libretto.ui.resume
import io.github.andrepaim.libretto.ui.snapshots
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/** The one filled button of the book page. */
enum class PrimaryAction { DOWNLOAD, PLAY, RESUME }

/** What the recording card offers for its download, besides the primary button. */
enum class DownloadAction {
    PAUSE,

    /** Continue a paused download. */
    CONTINUE,

    /** Start again after a problem that trying again can help. */
    TRY_AGAIN,

    /** Stop the download and delete what it brought (with a confirmation). */
    CANCEL,

    /** Delete the book's audio (with a confirmation). */
    DELETE,

    /** The mobile-data question's answers (confirm 13); also offered while waiting for Wi-Fi. */
    USE_MOBILE_DATA,
    WAIT_FOR_WIFI,
}

sealed interface BookUiState {
    data object Loading : BookUiState
    data object NoBook : BookUiState

    data class Ready(
        val book: BookCard,
        val readers: List<String>,
        val readBy: String?,
        val durationMs: Long,
        val partCount: Int,
        val sizeBytes: Long,
        val readAlong: ReadAlong,
        val download: DownloadState,
        val resume: Resume?,
        val primary: PrimaryAction,
        /** False while the files on the phone are being looked at, and when the download cannot be tried again. */
        val primaryEnabled: Boolean = true,
        val actions: List<DownloadAction> = emptyList(),
        /** P23: the parts, counted from 1, that are on the phone with other bytes than the pack's: they play as audio only. */
        val audioOnlyParts: List<Int> = emptyList(),
    ) : BookUiState
}

class BookViewModel(private val books: BookRepository, private val player: Player, positions: PositionStore) : ViewModel() {
    val state: StateFlow<BookUiState> = combine(snapshots(books, player, positions), books.parts) { s, parts ->
        when (val b = s.book) {
            BookState.Loading -> BookUiState.Loading
            BookState.NoBook, is BookState.Unreadable -> BookUiState.NoBook
            is BookState.Ready -> {
                val resume = resume(s.position, s.rulesBook ?: b.book.withoutTimings())
                // Resume plays from the audio place; with none, Play (P3).
                val play = if (resume?.listening != null) PrimaryAction.RESUME else PrimaryAction.PLAY
                val d = s.download
                val someChecked = parts.any { it.status == PartStatus.VERIFIED } || filesDone(d) > 0
                BookUiState.Ready(
                    book = BookCard(b.book.librivoxId, b.book.title, b.book.author, b.book.readAlong == ReadAlong.READY),
                    readers = b.book.readers,
                    readBy = Format.readBy(b.book.readers),
                    durationMs = b.book.durationMs,
                    partCount = b.book.files.size,
                    sizeBytes = b.book.sizeBytes,
                    readAlong = b.book.readAlong,
                    download = d,
                    resume = resume,
                    primary = when (d) {
                        DownloadState.NotDownloaded, is DownloadState.Failed -> PrimaryAction.DOWNLOAD
                        is DownloadState.AskMobileData, is DownloadState.Partly -> if (someChecked) play else PrimaryAction.DOWNLOAD
                        // Play is ready once a part has passed its check; before that it plays when part 1 has.
                        DownloadState.Checking, is DownloadState.Downloading, is DownloadState.Waiting, DownloadState.Downloaded -> play
                    },
                    primaryEnabled = when (d) {
                        DownloadState.Checking -> false
                        is DownloadState.Failed -> d.problem.retryable
                        else -> true
                    },
                    actions = actions(d, someChecked),
                    audioOnlyParts = parts.filter { it.status == PartStatus.CHANGED }.map { it.index + 1 },
                )
            }
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, BookUiState.Loading)

    private fun filesDone(d: DownloadState): Int = when (d) {
        is DownloadState.Downloading -> d.filesDone
        is DownloadState.Waiting -> d.filesDone
        is DownloadState.AskMobileData -> d.filesDone
        is DownloadState.Partly -> d.filesDone
        else -> 0
    }

    private fun actions(d: DownloadState, someChecked: Boolean): List<DownloadAction> = when (d) {
        is DownloadState.Downloading -> listOf(DownloadAction.PAUSE, DownloadAction.CANCEL)
        is DownloadState.Waiting ->
            if (d.reason == WaitReason.WIFI) listOf(DownloadAction.USE_MOBILE_DATA, DownloadAction.PAUSE, DownloadAction.CANCEL)
            else listOf(DownloadAction.PAUSE, DownloadAction.CANCEL)
        is DownloadState.AskMobileData -> listOf(DownloadAction.USE_MOBILE_DATA, DownloadAction.WAIT_FOR_WIFI)
        is DownloadState.Partly -> {
            val again = when {
                d.problem == null -> DownloadAction.CONTINUE
                d.problem.retryable -> DownloadAction.TRY_AGAIN
                else -> null
            }
            // With nothing checked the primary button is Download already.
            listOfNotNull(again.takeIf { someChecked }, DownloadAction.DELETE)
        }
        DownloadState.Downloaded -> listOf(DownloadAction.DELETE)
        else -> emptyList()
    }

    /** Download starts the download; Play and Resume play (through the rules), and the screen opens the player. */
    fun primary() {
        val ready = state.value as? BookUiState.Ready ?: return
        if (!ready.primaryEnabled) return
        when (ready.primary) {
            PrimaryAction.DOWNLOAD -> books.startDownload()
            PrimaryAction.PLAY, PrimaryAction.RESUME -> player.play()
        }
    }

    fun act(action: DownloadAction) = when (action) {
        DownloadAction.PAUSE -> books.pauseDownload()
        DownloadAction.CONTINUE, DownloadAction.TRY_AGAIN -> books.startDownload()
        DownloadAction.CANCEL -> books.cancelDownload()
        DownloadAction.DELETE -> books.deleteAudio()
        DownloadAction.USE_MOBILE_DATA -> books.answerMobileData(true)
        DownloadAction.WAIT_FOR_WIFI -> books.answerMobileData(false)
    }
}
