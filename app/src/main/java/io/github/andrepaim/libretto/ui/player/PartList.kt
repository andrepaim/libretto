package io.github.andrepaim.libretto.ui.player

import io.github.andrepaim.libretto.R
import io.github.andrepaim.libretto.playback.PartPlay
import io.github.andrepaim.libretto.transcripts.PartState
import io.github.andrepaim.libretto.ui.Format
import io.github.andrepaim.libretto.ui.transcript.Words

/**
 * A part of the open recording as the player knows it: LibriVox's [title] (null when it gives
 * none), its length, how it plays now ([play], null before the player has the recording), and
 * whether its text follows the voice ([readAlong]: a prepared recording's part whose audio is the
 * one the text was matched to).
 */
data class PlayerPart(val title: String?, val durationMs: Long, val play: PartPlay?, val readAlong: Boolean)

/** A part's audio, as the list says it. */
enum class PartAudio { ON_PHONE, STREAMED, WAITS_FOR_DOWNLOAD, WAITS_FOR_NETWORK, WAITS_FOR_WIFI }

/** A part's text, as the list says it. [None] says nothing. */
sealed interface PartText {
    data object ReadAlong : PartText
    data object TranscriptReady : PartText
    data class Making(val percent: Int) : PartText
    data object Waiting : PartText
    data class Stopped(val percent: Int) : PartText
    data object Failed : PartText
    data object None : PartText
}

/** One row of the list: part [number] (from 1), its [title] (null: "Part n"), length, whether it is the part playing, its audio and its text. */
data class PartRow(val index: Int, val title: String?, val durationMs: Long, val current: Boolean, val audio: PartAudio?, val text: PartText) {
    val number: Int get() = index + 1
}

/** The player's list of parts (its Contents button): the rows, and their words. */
object PartList {
    /** The rows of [parts], [current] being the part playing, with each part's [transcript] (null: none asked for, or a read-along recording). */
    fun rows(parts: List<PlayerPart>, current: Int, transcript: List<PartState>?): List<PartRow> = parts.mapIndexed { i, p ->
        val words = p.title?.trim()?.takeIf { it.isNotEmpty() && !it.equals("Part ${i + 1}", ignoreCase = true) }
        PartRow(i, words, p.durationMs, i == current, audio(p.play), text(p.readAlong, transcript?.getOrNull(i)))
    }

    private fun audio(play: PartPlay?): PartAudio? = when (play) {
        null -> null
        PartPlay.ON_PHONE -> PartAudio.ON_PHONE
        PartPlay.STREAMED -> PartAudio.STREAMED
        PartPlay.WAITS_FOR_DOWNLOAD -> PartAudio.WAITS_FOR_DOWNLOAD
        PartPlay.WAITS_FOR_NETWORK -> PartAudio.WAITS_FOR_NETWORK
        PartPlay.WAITS_FOR_WIFI -> PartAudio.WAITS_FOR_WIFI
    }

    private fun text(readAlong: Boolean, t: PartState?): PartText = when {
        readAlong -> PartText.ReadAlong
        t == null -> PartText.None
        else -> when (t) {
            PartState.Done -> PartText.TranscriptReady
            is PartState.Running -> PartText.Making(t.percent)
            is PartState.Queued -> PartText.Waiting
            is PartState.Partly -> PartText.Stopped(t.percent)
            is PartState.Failed -> PartText.Failed
            is PartState.None -> PartText.None
        }
    }

    /** The row's title: LibriVox's, or "Part 3". */
    fun title(row: PartRow, w: Words): String = row.title ?: w.get(R.string.part_n, row.number)

    /**
     * The row's line under its title: its length (for the part playing, "Now playing" or "Your
     * place" and where in it), then its audio and its text, quietly.
     */
    fun sub(row: PartRow, positionMs: Long, playing: Boolean, w: Words): String {
        val items = ArrayList<String>()
        if (row.current) {
            items += w.get(if (playing) R.string.now_playing else R.string.your_place_short)
            items += w.get(R.string.parts_position, Format.clock(positionMs), Format.clock(row.durationMs))
        } else {
            items += Format.clock(row.durationMs)
        }
        when (row.audio) {
            null -> Unit
            PartAudio.ON_PHONE -> items += w.get(R.string.on_this_phone)
            PartAudio.STREAMED -> items += w.get(R.string.parts_streams)
            PartAudio.WAITS_FOR_DOWNLOAD -> items += w.get(R.string.parts_waits_download)
            PartAudio.WAITS_FOR_NETWORK -> items += w.get(R.string.parts_waits_network)
            PartAudio.WAITS_FOR_WIFI -> items += w.get(R.string.parts_waits_wifi)
        }
        when (val t = row.text) {
            PartText.None -> Unit
            PartText.ReadAlong -> items += w.get(R.string.read_along)
            PartText.TranscriptReady -> items += w.get(R.string.parts_transcript_ready)
            is PartText.Making -> items += w.get(R.string.parts_transcript_making, t.percent)
            PartText.Waiting -> items += w.get(R.string.parts_transcript_waiting)
            is PartText.Stopped -> items += w.get(R.string.parts_transcript_stopped, t.percent)
            PartText.Failed -> items += w.get(R.string.parts_transcript_failed)
        }
        return items.joinToString(" · ")
    }
}
