package io.github.andrepaim.libretto.fake

import io.github.andrepaim.libretto.speech.SpeechModel
import io.github.andrepaim.libretto.speech.SpeechModelState
import io.github.andrepaim.libretto.transcripts.ModelDownload
import io.github.andrepaim.libretto.transcripts.ModelOnPhone
import io.github.andrepaim.libretto.transcripts.SpeechSetup
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.util.Collections

/**
 * The speech model as a screens' test sets it: what the phone has of each model ([set]), the one
 * chosen, the download's state. The calls change it as the real one would at first, and are
 * recorded in [asked]. Nothing is downloaded.
 */
class FakeSpeechSetup(chosen: SpeechModel? = null, onPhone: Set<String> = emptySet()) : SpeechSetup {
    val asked: MutableList<String> = Collections.synchronizedList(ArrayList())

    private val _models = MutableStateFlow(SpeechModel.ALL.map { m -> ModelOnPhone(m, if (m.id in onPhone) present(m) else SpeechModelState.Absent) })
    override val models: StateFlow<List<ModelOnPhone>> = _models.asStateFlow()
    private val _chosen = MutableStateFlow(chosen)
    override val chosen: StateFlow<SpeechModel?> = _chosen.asStateFlow()
    private val _mobile = MutableStateFlow(false)
    override val mobileData: StateFlow<Boolean> = _mobile.asStateFlow()
    val downloadState = MutableStateFlow<ModelDownload>(ModelDownload.None)
    override val download: StateFlow<ModelDownload> = downloadState.asStateFlow()
    val bytes = MutableStateFlow<Long?>(null)
    override val transcriptBytes: StateFlow<Long?> = bytes.asStateFlow()

    /** What the phone has of [model]. */
    fun set(model: SpeechModel, state: SpeechModelState) = _models.update { list -> list.map { if (it.model == model) it.copy(state = state) else it } }

    override fun choose(model: SpeechModel, mobileData: Boolean) {
        asked += "choose ${model.id}${if (mobileData) " on mobile data" else ""}"
        _chosen.value = model
        _mobile.value = mobileData
    }

    override fun useMobileData() {
        asked += "use mobile data"
        _mobile.value = true
    }

    override fun retryDownload() {
        asked += "retry download"
        if (downloadState.value is ModelDownload.Failed) downloadState.value = ModelDownload.None
    }

    override fun delete(model: SpeechModel) {
        asked += "delete ${model.id}"
        set(model, SpeechModelState.Absent)
        if (_chosen.value == model) _chosen.value = null
    }

    override fun refresh() {
        asked += "refresh"
    }

    companion object {
        fun present(m: SpeechModel) = SpeechModelState.Present(File("/fake/speech/models/${m.fileName}"))
    }
}
