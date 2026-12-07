package io.github.andrepaim.libretto.ui.transcript

import androidx.lifecycle.ViewModel
import io.github.andrepaim.libretto.speech.SpeechModel
import io.github.andrepaim.libretto.speech.SpeechModelState
import io.github.andrepaim.libretto.transcripts.ModelOnPhone
import io.github.andrepaim.libretto.transcripts.SpeechSetup
import io.github.andrepaim.libretto.transcripts.Transcripts
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update

/** What "Make transcript" asks the person first, if anything. */
sealed interface MakeAsk {
    /** No audio of [recordingId] is on the phone: it must be downloaded first ("Download audio"). */
    data class NeedsAudio(val recordingId: String) : MakeAsk

    /**
     * The first time (no model chosen): the sheet that says what will happen, with the models to
     * choose from ([model] chosen now) and whether the model may download on mobile data.
     */
    data class Sheet(val recordingId: String, val focus: Int?, val model: SpeechModel, val mobileData: Boolean) : MakeAsk
}

/**
 * "Make transcript" and the other actions on a recording's transcript, wherever its status is
 * shown (the book page, the player, My books): the sheet the first time, the download first when
 * no audio is on the phone, and the queue's and the model's calls. [download] starts a
 * recording's audio download (the library's).
 */
class MakeTranscriptViewModel(
    private val transcripts: Transcripts,
    private val speech: SpeechSetup,
    private val download: (String) -> Unit,
) : ViewModel() {
    private val _ask = MutableStateFlow<MakeAsk?>(null)
    val ask: StateFlow<MakeAsk?> = _ask.asStateFlow()

    /** The models and what the phone has of each, for the sheet. */
    val models: StateFlow<List<ModelOnPhone>> get() = speech.models

    /** Recording [id]'s transcript status, as the screens show it. */
    fun status(id: String): Flow<TranscriptStatus?> =
        combine(transcripts.status(id), speech.download, speech.chosen) { p, d, m -> TranscriptStatus.of(p, d, m) }.distinctUntilChanged()

    /**
     * "Make transcript" on recording [id]: [audioReady] when some of its audio is on the phone or
     * downloading ([TranscriptStatus.audioReady]); [focus], the part to start with (null: the
     * queue's choice: the part listened to, or of the place). A file on the phone that changed
     * since it was checked is audio too, as the transcript's status knows (issue #93), though the
     * download's state does not count it.
     */
    fun make(id: String, audioReady: Boolean, focus: Int? = null) {
        when {
            !audioReady && !transcripts.status(id).value.audioOnPhone -> _ask.value = MakeAsk.NeedsAudio(id)
            speech.chosen.value == null -> sheet(id, focus)
            else -> transcripts.make(id, focus)
        }
    }

    private fun sheet(id: String, focus: Int?) {
        speech.refresh()
        // A model already on the phone is the one offered; otherwise the smaller, faster one.
        val onPhone = speech.models.value.firstOrNull { it.state is SpeechModelState.Present }?.model
        _ask.value = MakeAsk.Sheet(id, focus, speech.chosen.value ?: onPhone ?: SpeechModel.TINY, speech.mobileData.value)
    }

    /** The sheet's choice of model. */
    fun pick(model: SpeechModel) = _ask.update { (it as? MakeAsk.Sheet)?.copy(model = model) ?: it }

    /** The sheet's "Use mobile data". */
    fun setMobileData(on: Boolean) = _ask.update { (it as? MakeAsk.Sheet)?.copy(mobileData = on) ?: it }

    /** The sheet's "Make transcript": the model chosen, and the transcript asked for. */
    fun goAhead() {
        val s = _ask.value as? MakeAsk.Sheet ?: return
        _ask.value = null
        speech.choose(s.model, s.mobileData)
        transcripts.make(s.recordingId, s.focus)
    }

    /** "Download audio" where the audio must come first. */
    fun downloadAudio() {
        val s = _ask.value as? MakeAsk.NeedsAudio ?: return
        _ask.value = null
        download(s.recordingId)
    }

    fun dismiss() {
        _ask.value = null
    }

    /** [action] on recording [id]'s transcript; Cancel and Remove have been confirmed by the screen. */
    fun act(id: String, action: TranscriptAction, audioReady: Boolean) {
        when (action) {
            TranscriptAction.MAKE, TranscriptAction.GO_ON -> make(id, audioReady)
            TranscriptAction.CANCEL -> transcripts.cancel(id)
            TranscriptAction.TRY_AGAIN -> transcripts.retry(id)
            TranscriptAction.RETRY_MODEL -> speech.retryDownload()
            TranscriptAction.USE_MOBILE_DATA -> speech.useMobileData()
            TranscriptAction.CHOOSE_MODEL -> sheet(id, null)
            TranscriptAction.REMOVE -> transcripts.remove(id)
        }
    }
}
