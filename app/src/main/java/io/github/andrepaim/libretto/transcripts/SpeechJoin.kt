package io.github.andrepaim.libretto.transcripts

import io.github.andrepaim.libretto.speech.Recogniser
import io.github.andrepaim.libretto.speech.SpeechFailure
import io.github.andrepaim.libretto.speech.SpeechModel
import io.github.andrepaim.libretto.speech.SpeechModels
import io.github.andrepaim.libretto.speech.SpeechRequest
import libretto.core.transcript.Phrase
import libretto.core.transcript.RecogniserTags

// The speech code (speech/) joined to the transcript queue's seams. Thin: no state of their own.

/**
 * The queue's [PartRecogniser] over the phone's [Recogniser]: one request, its windows passed on
 * as they come with their ends as checkpoints, the recogniser's tags left out (core's
 * [RecogniserTags]), and its failures as the queue's kinds.
 *
 * The length a window gives is the file header's while the header is ahead of what has been
 * heard, and the end as decoded on the last window: a header that says less than the audio holds
 * would otherwise cut the last phrases.
 */
class SpeechPartRecogniser(private val speech: Recogniser) : PartRecogniser {
    override suspend fun recognise(request: RecognitionRequest, onWindow: suspend (RecognisedWindow) -> Unit, onProgress: (Long) -> Unit): Long? {
        val done = try {
            speech.recognise(
                SpeechRequest(request.audio, request.model.file, request.language, request.startMs),
                onProgress = { p -> onProgress(p.doneMs) },
            ) { w ->
                val phrases = w.phrases.mapNotNull { p -> RecogniserTags.clean(p.text)?.let { Phrase(p.startMs, p.endMs, it) } }
                val length = if (w.last) w.endMs else w.durationMs?.takeIf { it >= w.endMs }
                onWindow(RecognisedWindow(phrases, w.endMs, length))
            }
        } catch (e: SpeechFailure) {
            throw failure(e)
        }
        return done.endMs
    }

    companion object {
        fun failure(e: SpeechFailure): RecognitionFailure = RecognitionFailure(
            when (e.kind) {
                SpeechFailure.Kind.AUDIO -> RecognitionFailure.Kind.DAMAGED_AUDIO
                SpeechFailure.Kind.MODEL -> RecognitionFailure.Kind.NO_MODEL
                SpeechFailure.Kind.LANGUAGE, SpeechFailure.Kind.RECOGNITION -> RecognitionFailure.Kind.RECOGNISER
            },
            e.message ?: e.kind.name,
            e,
        )
    }
}

/**
 * "Is a model ready": the model the person chose ([chosen], an id of [SpeechModel]) when it is on
 * the phone and checked; another model does not stand in for it. With none chosen (a model taken
 * in from a file, on the emulator), any model on the phone, in [SpeechModels.models]' order.
 */
class ChosenModelGate(private val models: SpeechModels, private val chosen: () -> String?) : ModelGate {
    override suspend fun ready(): ReadyModel? {
        val wanted = chosen()?.let(SpeechModel::byId)
        for (m in if (wanted != null) listOf(wanted) else models.models) {
            val file = models.ready(m) ?: continue
            return ReadyModel(kept(m), file)
        }
        return null
    }

    companion object {
        /** The model as a transcript file names it (docs/formats.md section 17). */
        fun kept(m: SpeechModel) = libretto.core.transcript.SpeechModel(m.id, m.sha256)
    }
}
