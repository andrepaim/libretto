package io.github.andrepaim.libretto.speech

import org.json.JSONArray
import java.io.File

/**
 * whisper.cpp on the phone's CPU, through the native bridge. [threads] <= 0 takes DistillPod's
 * rule, min(4, cores); the calling thread's priority is the one whisper.cpp's threads inherit.
 */
class WhisperEngine(private val threads: Int = 0) : SpeechEngine {
    /** The thread count each recognition uses. */
    val threadCount: Int get() = if (threads > 0) threads else NativeWhisper().defaultThreads()

    override fun transcribe(model: File, samples: FloatArray, language: String?, stop: SpeechStop, progress: (Int) -> Unit): List<SpeechPhrase> {
        val native = NativeWhisper()
        stop.onStop { native.cancel() }
        val bytes = try {
            native.transcribe(model.absolutePath, samples, language ?: "auto", threads, progress)
        } catch (e: IllegalStateException) {
            val message = e.message ?: ""
            throw when {
                "Model could not be loaded" in message -> SpeechFailure(SpeechFailure.Kind.MODEL, "whisper.cpp could not load the model ${model.name}", e)
                "Unknown language" in message -> SpeechFailure(SpeechFailure.Kind.LANGUAGE, "whisper.cpp does not know the language '$language'", e)
                else -> SpeechFailure(SpeechFailure.Kind.RECOGNITION, "whisper.cpp failed: $message", e)
            }
        }
        return parse(bytes)
    }

    companion object {
        /** The bridge's JSON array of `{startMs, endMs, text}`; text that is not valid UTF-8 is replaced, not refused. */
        fun parse(bytes: ByteArray): List<SpeechPhrase> {
            val array = JSONArray(String(bytes, Charsets.UTF_8))
            return List(array.length()) { i ->
                val o = array.getJSONObject(i)
                val start = o.getLong("startMs").coerceAtLeast(0)
                SpeechPhrase(start, o.getLong("endMs").coerceAtLeast(start), o.getString("text"))
            }
        }
    }
}

/** The recogniser on the phone: whisper.cpp over Android's decoders. */
object Recognisers {
    fun phone(windows: SpeechWindows = SpeechWindows(), threads: Int = 0): Recogniser =
        WindowedRecogniser(WhisperEngine(threads), MediaCodecAudio, windows)
}
