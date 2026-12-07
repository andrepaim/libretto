// The two speech models and where they come from follow DistillPod's ModelSpec in
// app/src/main/java/dev/distillpod/android/data/MediaRepository.kt at commit
// 8b204f715d3d175b49089420c0f31e17b79effee (GPL-3.0-only): the same ids, sizes, SHA-256 and address.
package io.github.andrepaim.libretto.speech

import java.io.File

/**
 * One whisper.cpp model the phone can download: its [id], its exact size in [bytes] and its
 * [sha256], against which every copy on the phone is checked before it is used.
 */
data class SpeechModel(val id: String, val title: String, val bytes: Long, val sha256: String) {
    /** The name of the file on the server and on the phone. */
    val fileName: String get() = "ggml-$id.bin"

    companion object {
        /** whisper.cpp's multilingual tiny model, 78 MB: the faster one. */
        val TINY = SpeechModel("tiny", "Tiny", 77_691_713, "be07e048e1e599ad46341c8d2a135645097a538221678b7acdd1b1919c6e1b21")

        /** whisper.cpp's multilingual base model, 148 MB: slower, fewer mistakes. */
        val BASE = SpeechModel("base", "Base", 147_951_465, "60ed5bc3dd14eea856493d334349b405782ddcaf0028d4b5df4088345fba2efe")

        val ALL: List<SpeechModel> = listOf(TINY, BASE)

        fun byId(id: String): SpeechModel? = ALL.firstOrNull { it.id == id }

        /** Where DistillPod downloads the models from: whisper.cpp's own repository on Hugging Face. */
        const val DEFAULT_ADDRESS = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/"
    }
}

/** What the phone has of one model. */
sealed interface SpeechModelState {
    /** Nothing. */
    data object Absent : SpeechModelState

    /** An unfinished download of [bytes] of [SpeechModel.bytes], kept to resume. */
    data class Partial(val bytes: Long) : SpeechModelState

    /** The whole file, with the model's size and SHA-256: ready for [Recogniser]. */
    data class Present(val file: File) : SpeechModelState

    /**
     * A file with the model's name that is not the model (another size or checksum). It is never
     * used; [SpeechModels.delete] or a new download replaces it.
     */
    data class Damaged(val reason: String) : SpeechModelState
}

/** Why a model could not be downloaded or taken in. [retryable]: whether the same request later can succeed. */
class SpeechModelFailure(val kind: Kind, message: String, cause: Throwable? = null) : Exception(message, cause) {
    enum class Kind(val retryable: Boolean) {
        /** The connection failed or broke after the few spaced retries; the partial file is kept. */
        NETWORK(true),

        /** The server answered 429 or 5xx after the allowed waits. */
        BUSY(true),

        /** The server refused the file (404, 403 and the like). */
        UNAVAILABLE(false),

        /** The phone has no room for the model. */
        NO_SPACE(true),

        /** The model's folder could not be written. */
        STORAGE(false),

        /** The bytes are not the model: another size or SHA-256. They were deleted. */
        NOT_THE_MODEL(false),
    }

    val retryable: Boolean get() = kind.retryable
}

/**
 * The speech models on the phone: whether each is there and intact, its download (resumable, and
 * checked against the model's size and SHA-256), taking one in from a file, and deleting it.
 * Nothing here knows about recordings or books.
 */
interface SpeechModels {
    val models: List<SpeechModel> get() = SpeechModel.ALL

    /** Where [model] lives on the phone once it is there. */
    fun file(model: SpeechModel): File

    /**
     * What the phone has of [model]. A file that has not been checked since it last changed is read
     * whole for its SHA-256 (about a second on a phone); a checked one is vouched for by a record of
     * its size and modification time. Throws [SpeechModelFailure] ([SpeechModelFailure.Kind.STORAGE])
     * when the file is there but cannot be read for its check.
     */
    suspend fun state(model: SpeechModel): SpeechModelState

    /** The model's file when it is [SpeechModelState.Present], else null. */
    suspend fun ready(model: SpeechModel): File? = (state(model) as? SpeechModelState.Present)?.file

    /**
     * Downloads [model], continuing a partial download left by an earlier attempt (even after the
     * app was killed). [progress] gets the bytes on the phone. Returns the checked file; throws
     * [SpeechModelFailure]; cancelling stops the transfer and keeps the partial file. A model that
     * is already present is not fetched again. Before a broken connection is tried again, [mayGoOn]
     * is asked whether the network the phone has now may be used; if not, it throws
     * [SpeechModelFailure] ([SpeechModelFailure.Kind.NETWORK]) and keeps the partial file (issue #90).
     */
    suspend fun download(model: SpeechModel, mayGoOn: () -> Boolean = { true }, progress: (Long) -> Unit = {}): File

    /**
     * Copies [source] in as [model], checked like a download (how the emulator and the device tests
     * get a model; nothing is fetched). Throws [SpeechModelFailure] with [SpeechModelFailure.Kind.NOT_THE_MODEL]
     * when the bytes are not the model, leaving what the phone had unchanged.
     */
    suspend fun takeIn(model: SpeechModel, source: File, progress: (Long) -> Unit = {}): File

    /** Deletes [model]'s file, a partial download and what was recorded of them. */
    suspend fun delete(model: SpeechModel)
}
