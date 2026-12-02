package io.github.andrepaim.libretto.ui

import io.github.andrepaim.libretto.data.BookRepository
import io.github.andrepaim.libretto.data.BookState
import io.github.andrepaim.libretto.data.DownloadState
import io.github.andrepaim.libretto.data.Player
import io.github.andrepaim.libretto.data.PlayerState
import io.github.andrepaim.libretto.data.PositionStore
import io.github.andrepaim.libretto.data.RulesBook
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import libretto.core.AudioPlace
import libretto.core.Position
import libretto.core.PositionRules
import libretto.core.ResumeButton
import libretto.core.ResumeView
import libretto.core.TextPlace
import libretto.core.Which

/** Everything a screen of this build is drawn from, at one moment. */
internal data class Snapshot(
    val book: BookState,
    val download: DownloadState,
    val player: PlayerState,
    val position: Position?,
    /** The book as the position rules see it; null when the repository has none (a book made up in a test). */
    val rulesBook: RulesBook?,
)

internal fun snapshots(books: BookRepository, player: Player, positions: PositionStore): Flow<Snapshot> =
    combine(books.book, books.download, player.state, positions.position, books.rulesBook, ::Snapshot)

/** The audio place as the screens write it: the part (a LibriVox file, counted from 1) and the time in it. */
data class Listening(val partNumber: Int, val positionMs: Long)

/** The text place as the screens write it: its chapter and the sentence's opening words, when known. */
data class Reading(val chapter: String?, val quote: String?)

/**
 * The place to resume, as the Continue card and the book page show it: what core's
 * [PositionRules.resumeView] gives (position-rules.md P1 to P3), in the screens' terms.
 */
data class Resume(
    val listening: Listening?,
    val reading: Reading?,
    /** P1: the audio place and the text place are one place, shown as one line. */
    val onePlace: Boolean,
    /** P2: which of the two leads (is shown first); the one that exists, with only one. */
    val leader: Which,
    /** The main button: Resume (P1), or the leading place's Continue listening or Continue reading. */
    val main: ResumeButton,
    /** P2: the button for the other place. */
    val second: ResumeButton?,
)

/** P1 to P3 for [position] in [book]; null when there is no place (P3: not on the Continue shelf). */
internal fun resume(position: Position?, book: RulesBook): Resume? {
    val p = position ?: return null
    return when (val v = PositionRules.resumeView(p, book)) {
        is ResumeView.One -> Resume(listening(v.audio), reading(v.text), true, Which.AUDIO, v.main, v.second)
        is ResumeView.Two -> Resume(listening(v.audio), reading(v.text), false, v.leader, v.main, v.second)
        is ResumeView.OnlyAudio -> Resume(listening(v.audio), null, false, Which.AUDIO, v.main, null)
        is ResumeView.OnlyText -> Resume(null, reading(v.text), false, Which.TEXT, v.main, null)
        ResumeView.Nothing -> null
    }
}

private fun listening(a: AudioPlace) = Listening(a.file + 1, a.ms)

private fun reading(t: TextPlace) = Reading(t.chapter?.title, t.quote.opening.takeIf { it.isNotBlank() }?.let { "“$it…”" })

/** The mini player on Home: shown when there is a place to resume or something is playing. */
data class MiniPlayer(val partNumber: Int, val isPlaying: Boolean, val progress: Float)

internal fun miniPlayer(player: PlayerState, position: Position?): MiniPlayer? {
    // A Position holding only the reader's view place (P14) is no place to resume.
    val place = position?.audio != null || position?.text != null
    if (!player.loaded || (!place && !player.isPlaying)) return null
    val progress = if (player.fileDurationMs > 0) player.positionMs.toFloat() / player.fileDurationMs else 0f
    return MiniPlayer(player.fileIndex + 1, player.isPlaying, progress)
}
