package io.github.andrepaim.libretto.ui.transcript

import io.github.andrepaim.libretto.data.DownloadState
import io.github.andrepaim.libretto.library.AudioOnPhone
import io.github.andrepaim.libretto.library.Offers
import io.github.andrepaim.libretto.library.ShelfEntry
import io.github.andrepaim.libretto.speech.SpeechModel
import io.github.andrepaim.libretto.speech.SpeechModelFailure
import io.github.andrepaim.libretto.transcripts.ModelDownload
import io.github.andrepaim.libretto.transcripts.PartState
import io.github.andrepaim.libretto.transcripts.TranscriptProgress
import io.github.andrepaim.libretto.transcripts.Wait
import io.github.andrepaim.libretto.transcripts.WholeState
import libretto.core.transcript.FailReason

/** What can be done with a recording's transcript, where its status is shown. */
enum class TranscriptAction {
    /** "Make transcript": the sheet the first time, the download first when no audio is on the phone. */
    MAKE,

    /** Made in part and stopped: go on from there. */
    GO_ON,

    /** Stop making it; what is made stays (asks first). */
    CANCEL,

    /** Failed parts, or no room: try again. */
    TRY_AGAIN,

    /** The speech model's download failed: try it again. */
    RETRY_MODEL,

    /** The model waits for Wi-Fi: download it on mobile data. */
    USE_MOBILE_DATA,

    /** No model is chosen (it was deleted): the sheet, to choose one. */
    CHOOSE_MODEL,

    /** Delete the transcript from the phone (asks first). */
    REMOVE,
}

/** The one line a recording's transcript shows, in the order the screens word it. */
sealed interface StatusLine {
    data object NotMade : StatusLine
    data object ModelNotChosen : StatusLine
    data class ModelDownloading(val bytes: Long, val total: Long) : StatusLine
    data class ModelWaits(val forWifi: Boolean) : StatusLine
    data class ModelFailed(val kind: SpeechModelFailure.Kind) : StatusLine
    data object WaitsForModel : StatusLine
    data object WaitsForAudio : StatusLine
    data object WaitsForRoom : StatusLine
    data object WaitsForTurn : StatusLine
    data class Making(val percent: Int) : StatusLine
    data class Stopped(val percent: Int) : StatusLine
    data object Made : StatusLine

    /** Part [part] (from 0) failed for [reason]; the first failed part is named. */
    data class Failed(val part: Int, val reason: FailReason) : StatusLine
}

/**
 * A recording's transcript as the book page, the player and My books show it: [line], what can be
 * done ([actions], in the order shown), whether any of its text is on the phone ([hasText]: the
 * label "Transcript", and the transcript page has something to show), and a progress to draw
 * ([progress], 0 to 1) while it is made or its model downloads.
 */
data class TranscriptStatus(
    val line: StatusLine,
    val actions: List<TranscriptAction>,
    val hasText: Boolean,
    val progress: Float? = null,
    /** It is asked for: being made or waiting. */
    val requested: Boolean = false,
) {
    /** The labels of a recording that offers [offers]: "Transcript" once some of its text is on the phone. */
    fun labels(offers: Offers) = (if (hasText && !offers.readAlong) offers.copy(transcript = true) else offers).labels

    companion object {
        /** Not made, and none asked for: what a recording not on the shelf shows. */
        val NOT_MADE = TranscriptStatus(StatusLine.NotMade, listOf(TranscriptAction.MAKE), hasText = false)

        /**
         * The status of [p], with the speech model's [download] and the model [chosen]. Null until
         * the queue knows the recording ([TranscriptProgress.known]).
         */
        fun of(p: TranscriptProgress, download: ModelDownload, chosen: SpeechModel?): TranscriptStatus? {
            if (!p.known) return null
            val text = p.parts.any { it == PartState.Done || percentOf(it) > 0 }
            fun s(line: StatusLine, vararg actions: TranscriptAction, progress: Float? = null) =
                TranscriptStatus(line, actions.toList(), text, progress, p.requested)
            return when (val w = p.whole) {
                WholeState.None -> s(StatusLine.NotMade, TranscriptAction.MAKE)
                is WholeState.Queued -> when (w.wait) {
                    Wait.MODEL -> when (download) {
                        is ModelDownload.Running -> s(
                            StatusLine.ModelDownloading(download.bytes, download.model.bytes), TranscriptAction.CANCEL,
                            progress = (download.bytes.toFloat() / download.model.bytes.coerceAtLeast(1)).coerceIn(0f, 1f),
                        )
                        is ModelDownload.Waiting ->
                            if (download.forWifi) s(StatusLine.ModelWaits(true), TranscriptAction.USE_MOBILE_DATA, TranscriptAction.CANCEL)
                            else s(StatusLine.ModelWaits(false), TranscriptAction.CANCEL)
                        is ModelDownload.Failed -> s(StatusLine.ModelFailed(download.kind), TranscriptAction.RETRY_MODEL, TranscriptAction.CANCEL)
                        ModelDownload.None ->
                            if (chosen == null) s(StatusLine.ModelNotChosen, TranscriptAction.CHOOSE_MODEL, TranscriptAction.CANCEL)
                            else s(StatusLine.WaitsForModel, TranscriptAction.CANCEL)
                    }
                    Wait.DOWNLOAD -> s(StatusLine.WaitsForAudio, TranscriptAction.CANCEL)
                    Wait.STORAGE -> s(StatusLine.WaitsForRoom, TranscriptAction.TRY_AGAIN, TranscriptAction.CANCEL)
                    Wait.TURN -> s(StatusLine.WaitsForTurn, TranscriptAction.CANCEL)
                }
                is WholeState.Running -> s(StatusLine.Making(w.percent), TranscriptAction.CANCEL, progress = w.percent / 100f)
                is WholeState.Partly -> s(StatusLine.Stopped(w.percent), TranscriptAction.GO_ON, TranscriptAction.REMOVE)
                WholeState.Done -> s(StatusLine.Made, TranscriptAction.REMOVE)
                is WholeState.Failed -> {
                    val first = w.parts.firstOrNull() ?: 0
                    val reason = (p.parts.getOrNull(first) as? PartState.Failed)?.failure?.reason ?: FailReason.RECOGNISER
                    if (text) s(StatusLine.Failed(first, reason), TranscriptAction.TRY_AGAIN, TranscriptAction.CANCEL, TranscriptAction.REMOVE)
                    else s(StatusLine.Failed(first, reason), TranscriptAction.TRY_AGAIN, TranscriptAction.CANCEL)
                }
            }
        }

        fun percentOf(s: PartState): Int = when (s) {
            is PartState.Queued -> s.percent
            is PartState.Running -> s.percent
            is PartState.Partly -> s.percent
            is PartState.Failed -> s.percent
            PartState.Done -> 100
            is PartState.None -> 0
        }

        /** Some of [entry]'s audio is on the phone or on its way: a transcript can be made from it. */
        fun audioReady(entry: ShelfEntry?): Boolean = when (val a = entry?.audio) {
            null, AudioOnPhone.Checking, AudioOnPhone.Streams -> false
            AudioOnPhone.Downloaded, is AudioOnPhone.Downloading, is AudioOnPhone.Waiting -> true
            is AudioOnPhone.AskMobileData -> a.partsDone > 0
            is AudioOnPhone.Paused -> a.partsDone > 0
            is AudioOnPhone.Failed -> a.partsDone > 0
        }

        /** The same for the open recording, from its download. */
        fun audioReady(download: DownloadState): Boolean = when (download) {
            DownloadState.Downloaded, is DownloadState.Downloading, is DownloadState.Waiting -> true
            is DownloadState.Partly -> download.filesDone > 0
            is DownloadState.AskMobileData -> download.filesDone > 0
            else -> false
        }
    }
}
