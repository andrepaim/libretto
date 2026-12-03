// Copied from DistillPod's app/src/main/java/dev/distillpod/android/NativeWhisper.kt at commit
// 8b204f715d3d175b49089420c0f31e17b79effee (GPL-3.0-only). Changes: the package and library name,
// the result as UTF-8 bytes, the thread count passed in, defaultThreads().
package io.github.andrepaim.libretto.speech

import java.util.concurrent.CancellationException

/** One cancellable operation of the native bridge (app/src/main/cpp). A cancelled instance cannot be restarted. */
internal class NativeWhisper {
    companion object {
        init {
            System.loadLibrary("libretto_whisper")
        }
    }

    private var operation = 0L
    private var cancelled = false
    private var progress: ((Int) -> Unit)? = null

    @Suppress("unused") // Invoked by JNI on the inference thread.
    private fun reportProgress(percent: Int) {
        progress?.invoke(percent.coerceIn(0, 100))
    }

    @Synchronized fun cancel() {
        cancelled = true
        if (operation != 0L) cancelOperation(operation)
    }

    @Synchronized fun checkActive() {
        if (cancelled) throw CancellationException("Transcription cancelled")
    }

    /** The JSON array of phrases, as UTF-8 bytes. [threads] <= 0: min(4, cores). */
    fun transcribe(modelPath: String, samples: FloatArray, language: String, threads: Int, onProgress: ((Int) -> Unit)? = null): ByteArray {
        val handle = synchronized(this) {
            checkActive()
            check(operation == 0L) { "Transcription is already running" }
            progress = onProgress
            createOperation().also { operation = it }
        }
        try {
            val result = transcribeOperation(handle, modelPath, samples, language, threads)
            checkActive()
            return result
        } finally {
            synchronized(this) {
                releaseOperation(handle)
                operation = 0L
                progress = null
            }
        }
    }

    /** The thread count whisper.cpp uses when none is given: min(4, cores). */
    external fun defaultThreads(): Int

    private external fun createOperation(): Long
    private external fun cancelOperation(handle: Long)
    private external fun releaseOperation(handle: Long)
    private external fun transcribeOperation(handle: Long, modelPath: String, samples: FloatArray, language: String, threads: Int): ByteArray
}
