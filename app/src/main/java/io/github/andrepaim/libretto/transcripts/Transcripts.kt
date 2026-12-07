package io.github.andrepaim.libretto.transcripts

import io.github.andrepaim.libretto.recordings.RecordingInfo
import kotlinx.coroutines.flow.StateFlow
import libretto.core.transcript.Coverage
import libretto.core.transcript.PartFailure
import libretto.core.transcript.RecordingTranscript

/**
 * Transcripts made on the phone, as the screens see them (docs/formats.md section 17): ask for
 * one, watch it being made, read it. The person asks per recording; the parts on the phone are
 * recognised one at a time, the part being listened to first ([TranscriptQueue]).
 */
interface Transcripts {
    /** How far recording [id]'s transcript is made, per part and as a whole; updated as each window is recognised. */
    fun status(id: String): StateFlow<TranscriptProgress>

    /** Recording [id]'s transcript as far as it is made, for display and lookups; null until read. Grows window by window. */
    fun transcript(id: String): StateFlow<RecordingTranscript?>

    /**
     * "Make transcript": queues [id]'s parts. Recognition starts at [focus] (counted from 0), by
     * default the part being listened to, or else the part of the stored place, or the first.
     * Parts not on the phone wait and join when they arrive. Asking again keeps the recording's
     * place in the queue and tries its failed parts again.
     */
    fun make(id: String, focus: Int? = null)

    /** Stops making [id]'s transcript and takes it out of the queue. What is made stays, and a later [make] goes on from it. */
    fun cancel(id: String)

    /** Tries [id]'s failed parts again, and anything waiting for a model or for room. */
    fun retry(id: String)

    /** Removes [id]'s transcript from the phone, stopping it first if it is being made. */
    fun remove(id: String)

    /**
     * The player is at part [part] of recording [id] (null: no recording open). When [id] is
     * queued, recognition follows: that part first, then the ones after it, then the earlier ones.
     */
    fun listening(id: String?, part: Int)

    /** A speech model became ready (or the person freed room): the queue waiting for it goes on. */
    fun wake()
}

/** Why a queued part is not being recognised yet. */
enum class Wait {
    /** Another part comes first; one part is recognised at a time. */
    TURN,

    /** Its audio is not on the phone yet. It joins when its download is checked. */
    DOWNLOAD,

    /** No speech model is ready. */
    MODEL,

    /** The phone had no room for the transcript. */
    STORAGE,

    /** Its transcript is on the phone but could not be read; it is not made again over it. "Try again" reads it again. */
    UNREADABLE,
}

/** One part's transcript, as the screens show it. [percent] is how much of the part is recognised, 0 to 100. */
sealed interface PartState {
    /** No transcript and none asked for. [otherAudio]: one was made, from audio the part no longer has. */
    data class None(val otherAudio: Boolean = false) : PartState

    data class Queued(val wait: Wait, val percent: Int) : PartState

    data class Running(val percent: Int) : PartState

    /** Made in part, and no longer asked for (cancelled); a later "Make transcript" goes on from it. */
    data class Partly(val percent: Int) : PartState

    data object Done : PartState

    /** Recognition of this part failed; it is not tried again until the person asks ("Try again"). */
    data class Failed(val failure: PartFailure, val percent: Int) : PartState
}

/** A recording's transcript as a whole. */
sealed interface WholeState {
    data object None : WholeState

    /** Asked for and waiting: [wait] is the reason of the part that would come first. */
    data class Queued(val wait: Wait) : WholeState

    /** Part [part] is being recognised; [percent] is the whole recording's, by length. */
    data class Running(val part: Int, val percent: Int) : WholeState

    /** Made in part and not asked for. */
    data class Partly(val percent: Int) : WholeState

    data object Done : WholeState

    /** Asked for, and every part not done failed: [parts] can be tried again. */
    data class Failed(val parts: List<Int>) : WholeState
}

/**
 * Recording [recording]'s transcript as the screens show it: per part ([parts], in listening
 * order), whether it is asked for ([requested]), the whole recording's [percent] by length, and
 * [whole]. [known] is false until the recording and its transcripts have been read.
 */
data class TranscriptProgress(
    val recording: String,
    val parts: List<PartState> = emptyList(),
    val requested: Boolean = false,
    val percent: Int = 0,
    val whole: WholeState = WholeState.None,
    val known: Boolean = false,
    /** Each part's title as LibriVox gives it ("Mistress Mary Quite Contrary"), or null; empty when not known. */
    val titles: List<String?> = emptyList(),
    /** The part the player is at, when this recording is the one open in it (counted from 0). */
    val listening: Int? = null,
    /** The work left on the part being recognised, at the pace measured in this run; null until there is a measurement. */
    val estimateMs: Long? = null,
    /** Per part, whether some of its text is on the phone (its windows kept), so it can be read now; empty when not known. */
    val readable: List<Boolean> = emptyList(),
    /**
     * Some part has a finished file on the phone that the player plays, checked or changed since
     * (issue #93): a transcript can be made from it without a download.
     */
    val audioOnPhone: Boolean = false,
) {
    /** Some of part [part]'s text is on the phone: from [readable], or, when that is not known, from how far it is made. */
    fun canRead(part: Int): Boolean = readable.getOrNull(part) ?: when (val s = parts.getOrNull(part)) {
        null, is PartState.None -> false
        PartState.Done -> true
        is PartState.Queued -> s.percent > 0
        is PartState.Running -> s.percent > 0
        is PartState.Partly -> s.percent > 0
        is PartState.Failed -> s.percent > 0
    }

    /** Its parts wholly transcribed. */
    val ready: Int get() = parts.count { it == PartState.Done }

    /** Its parts whose recognition failed. */
    val failed: Int get() = parts.count { it is PartState.Failed }

    val partCount: Int get() = parts.size

    companion object {
        /**
         * The progress of [recording] ([info]: its parts, null when not on the shelf) from its
         * usable transcripts ([transcript]), which parts are on the phone ([onPhone]), its place in
         * the queue ([queued], null when not asked for), the part being recognised and how far it
         * has got ([running]: part and milliseconds), what the queue waits for ([blocked]), the
         * part listened to ([listening], when this recording is open in the player), the
         * recogniser's [pace] in this run, and the parts whose transcript could not be read ([unreadable]).
         */
        fun of(
            recording: String,
            info: RecordingInfo?,
            transcript: RecordingTranscript?,
            onPhone: List<AudioOnPhone?>,
            queued: libretto.core.transcript.QueuedRecording?,
            running: Pair<Int, Long>?,
            blocked: Wait?,
            listening: Int? = null,
            pace: Pace = Pace.NONE,
            unreadable: (Int) -> Boolean = { false },
        ): TranscriptProgress {
            val parts = info?.parts.orEmpty()
            var totalMs = 0L
            var doneMs = 0L
            var leftMs: Long? = null
            val states = parts.mapIndexed { i, p ->
                val t = transcript?.part(i)
                val length = (t?.durationMs ?: p.durationMs).coerceAtLeast(0)
                totalMs += length
                val live = if (running?.first == i) maxOf(running.second, t?.throughMs ?: 0) else t?.throughMs ?: 0
                val covered = if (t?.complete == true) length else live.coerceIn(0, length)
                doneMs += covered
                if (running?.first == i && t?.complete != true) leftMs = (length - covered).coerceAtLeast(0)
                val percent = when {
                    t?.complete == true -> 100
                    length <= 0 -> 0
                    else -> (covered * 100 / length).coerceIn(0, 99).toInt()
                }
                val failure = queued?.failed?.get(i)
                when {
                    t?.complete == true -> PartState.Done
                    running?.first == i -> PartState.Running(percent)
                    queued != null && failure != null -> PartState.Failed(failure, percent)
                    // Passed over by the queue, not waiting for a turn (issue #92).
                    queued != null && unreadable(i) -> PartState.Queued(Wait.UNREADABLE, percent)
                    queued != null && onPhone.getOrNull(i)?.recognisable != true -> PartState.Queued(Wait.DOWNLOAD, percent)
                    queued != null -> PartState.Queued(blocked ?: Wait.TURN, percent)
                    t != null && (t.throughMs > 0 || t.phrases.isNotEmpty()) -> PartState.Partly(percent)
                    else -> PartState.None(otherAudio = transcript?.coverage(i) == Coverage.OtherAudio)
                }
            }
            val allDone = states.isNotEmpty() && states.all { it == PartState.Done }
            val percent = when {
                allDone -> 100
                totalMs <= 0 -> 0
                else -> (doneMs * 100 / totalMs).coerceIn(0, 99).toInt()
            }
            val waits = states.filterIsInstance<PartState.Queued>().map { it.wait }
            val whole = when {
                allDone -> WholeState.Done
                running != null && running.first in states.indices -> WholeState.Running(running.first, percent)
                queued != null && waits.isEmpty() && states.any { it is PartState.Failed } ->
                    WholeState.Failed(states.indices.filter { states[it] is PartState.Failed })
                queued != null -> WholeState.Queued(WAIT_ORDER.firstOrNull { it in waits } ?: blocked ?: Wait.TURN)
                states.any { it is PartState.Partly || it == PartState.Done } -> WholeState.Partly(percent)
                else -> WholeState.None
            }
            return TranscriptProgress(
                recording, states, queued != null, percent, whole, known = true,
                titles = parts.map { it.title },
                listening = listening?.takeIf { it in parts.indices },
                estimateMs = leftMs?.let(pace::workFor),
                readable = parts.indices.map { i -> transcript?.part(i)?.let { it.complete || it.phrases.isNotEmpty() } == true },
                audioOnPhone = onPhone.any { it != null },
            )
        }

        /** The wait a recording shows, from the parts': the first of these any part has. */
        private val WAIT_ORDER = listOf(Wait.TURN, Wait.MODEL, Wait.STORAGE, Wait.UNREADABLE, Wait.DOWNLOAD)
    }
}
