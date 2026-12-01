package io.github.andrepaim.libretto.ui

import io.github.andrepaim.libretto.data.BookRepository
import io.github.andrepaim.libretto.data.BookState
import io.github.andrepaim.libretto.data.DownloadState
import io.github.andrepaim.libretto.data.Player
import io.github.andrepaim.libretto.data.PlayerState
import io.github.andrepaim.libretto.data.Position
import io.github.andrepaim.libretto.data.PositionStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine

/** Everything a screen of this build is drawn from, at one moment. */
internal data class Snapshot(
    val book: BookState,
    val download: DownloadState,
    val player: PlayerState,
    val position: Position?,
)

internal fun snapshots(books: BookRepository, player: Player, positions: PositionStore): Flow<Snapshot> =
    combine(books.book, books.download, player.state, positions.position, ::Snapshot)

/**
 * The place to resume, as the Continue card and the book page write it: the part (a LibriVox
 * file, counted from 1), the time in it, and the opening words of the sentence when there is a
 * text place (position-rules.md P1).
 */
data class Resume(val partNumber: Int, val positionMs: Long, val quote: String?)

internal fun Position.resume(): Resume? = audio?.let { Resume(it.fileIndex + 1, it.positionMs, text?.quote) }

/** The mini player on Home: shown when there is a place to resume or something is playing. */
data class MiniPlayer(val partNumber: Int, val isPlaying: Boolean, val progress: Float)

internal fun miniPlayer(player: PlayerState, position: Position?): MiniPlayer? {
    if (!player.loaded || (position == null && !player.isPlaying)) return null
    val progress = if (player.fileDurationMs > 0) player.positionMs.toFloat() / player.fileDurationMs else 0f
    return MiniPlayer(player.fileIndex + 1, player.isPlaying, progress)
}
