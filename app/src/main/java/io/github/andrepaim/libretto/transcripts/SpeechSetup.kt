package io.github.andrepaim.libretto.transcripts

import io.github.andrepaim.libretto.speech.SpeechModel
import io.github.andrepaim.libretto.speech.SpeechModelFailure
import io.github.andrepaim.libretto.speech.SpeechModelState
import kotlinx.coroutines.flow.StateFlow

/** A speech model and what the phone has of it, for the screens. */
data class ModelOnPhone(val model: SpeechModel, val state: SpeechModelState)

/** The speech model's download, as the screens and the notification show it. */
sealed interface ModelDownload {
    /** None is wanted: the chosen model is on the phone, none is chosen, or nothing waits for one. */
    data object None : ModelDownload

    /** Wanted, and waiting for Wi-Fi (mobile data is not allowed for it) or, [forWifi] false, for any network. */
    data class Waiting(val model: SpeechModel, val forWifi: Boolean) : ModelDownload

    /** Under way: [bytes] of [SpeechModel.bytes] on the phone. */
    data class Running(val model: SpeechModel, val bytes: Long) : ModelDownload

    /** Stopped by [kind]; tried again when the person asks ([SpeechSetup.retryDownload]). */
    data class Failed(val model: SpeechModel, val kind: SpeechModelFailure.Kind) : ModelDownload
}

/**
 * The speech model as the screens need it: which one the person chose, what the phone has of
 * each, the download of the chosen one, deleting one, and what the transcripts take. The model is
 * downloaded once, when a transcript is asked for and the chosen model is not on the phone; on
 * mobile data only when the person allowed it (the audio download's rule, position-rules.md
 * confirm 13). In the app it is [TranscriptWork]; in the screens' tests, fake/'s stand-in.
 */
interface SpeechSetup {
    /** Each model the phone can have, and what it has of it. */
    val models: StateFlow<List<ModelOnPhone>>

    /** The model the person chose (the setting), or null. */
    val chosen: StateFlow<SpeechModel?>

    /** The person allowed the model's download on mobile data. */
    val mobileData: StateFlow<Boolean>

    val download: StateFlow<ModelDownload>

    /** The bytes the transcripts on the phone take, once counted ([refresh]); null before. */
    val transcriptBytes: StateFlow<Long?>

    /** The sheet's "Make transcript": [model] is the one to use, downloaded on mobile data only with [mobileData]. */
    fun choose(model: SpeechModel, mobileData: Boolean)

    /** "Use mobile data" while the download waits for Wi-Fi. */
    fun useMobileData()

    /** "Try again" after a failed download. */
    fun retryDownload()

    /** Deletes [model] from the phone. When it was the one chosen, none is chosen any more: the next transcript asks again. */
    fun delete(model: SpeechModel)

    /** Looks again at the models on the phone and counts the transcripts' bytes. */
    fun refresh()
}
