package libretto.core.transcript

/** One phrase as recognised: [startMs] to [endMs] from the start of its part, and what was heard. */
data class Phrase(val startMs: Long, val endMs: Long, val text: String)

/**
 * What a file's bytes are, as far as they are known: its size and the SHA-1 of its bytes (40
 * lower-case hex digits). A file downloaded to the phone always has both (the download store
 * records them); a part that is only streamed has what the catalog knows, often neither.
 */
data class AudioIdentity(val sizeBytes: Long?, val sha1: String?) {
    /**
     * Whether audio [now] is the audio this identity describes: [AudioMatch.SAME] when both
     * checksums are known and equal (and the sizes, where both are known); [AudioMatch.DIFFERENT]
     * when a checksum or a size known on both sides differs; otherwise [AudioMatch.UNKNOWN]. A
     * size alone never makes two files the same.
     */
    fun compare(now: AudioIdentity?): AudioMatch {
        if (now == null) return AudioMatch.UNKNOWN
        if (sizeBytes != null && now.sizeBytes != null && sizeBytes != now.sizeBytes) return AudioMatch.DIFFERENT
        if (sha1 != null && now.sha1 != null) return if (sha1 == now.sha1) AudioMatch.SAME else AudioMatch.DIFFERENT
        return AudioMatch.UNKNOWN
    }

    companion object {
        val UNKNOWN = AudioIdentity(null, null)
    }
}

enum class AudioMatch {
    SAME,
    DIFFERENT,

    /** Not enough is known on one side to tell. A transcript is used against such audio (formats.md 17). */
    UNKNOWN,
}

/** The speech model a transcript was made with: its name (`tiny`, `base`) and the SHA-256 of its file, when known. */
data class SpeechModel(val name: String, val sha256: String?)

/**
 * The transcript of one part (one audio file) of a recording, as kept on the phone
 * (docs/formats.md section 17). Recognition runs from the start of the part to its end and may
 * stop anywhere: [throughMs] is how far it has got, and the audio before it has been heard;
 * [complete] says it reached the end. Every phrase lies in `[0, throughMs]`, in order, none
 * overlapping the one before ([Phrase.startMs] at or after the previous [Phrase.endMs]).
 *
 * A value that breaks a rule cannot be made: the constructor refuses it, as [TranscriptJson]
 * refuses such a file. What the recogniser delivers is made to fit by [withWindow].
 */
data class PartTranscript(
    /** LibriVox's id of the recording. */
    val recording: String,
    /** The part, counted from 0 in listening order. */
    val part: Int,
    /** The audio file's name (as `PartInfo.name`), to recognise the part again; not checked. */
    val partName: String,
    /** The audio it was made from. */
    val audio: AudioIdentity,
    /** The length of that audio as the recogniser decoded it, or null when it did not say. */
    val durationMs: Long?,
    val model: SpeechModel,
    /** The language the recogniser was asked for (a code as [TranscriptLanguage] gives), or null: detect it. */
    val language: String?,
    /** The language the recogniser said it heard, when it was asked to detect it and said so. */
    val detected: String?,
    val throughMs: Long,
    val complete: Boolean,
    val phrases: List<Phrase>,
) {
    init {
        problem()?.let { throw IllegalArgumentException(it) }
    }

    /** The first rule this transcript breaks, in words, or null. */
    private fun problem(): String? {
        if (recording.isBlank()) return "the recording is empty"
        if (part < 0) return "the part is $part, below 0"
        audio.sizeBytes?.let { if (it < 0) return "the audio's size is $it, below 0" }
        audio.sha1?.let { if (!SHA1.matches(it)) return "the audio's sha1 is not 40 lower-case hex digits" }
        durationMs?.let { if (it < 0) return "the length is $it, below 0" }
        if (model.name.isBlank()) return "the model has no name"
        model.sha256?.let { if (!SHA256.matches(it)) return "the model's sha256 is not 64 lower-case hex digits" }
        language?.let { if (!LANG.matches(it)) return "the language '$it' is not a code" }
        detected?.let { if (!LANG.matches(it)) return "the detected language '$it' is not a code" }
        if (throughMs < 0) return "through_ms is $throughMs, below 0"
        if (durationMs != null && throughMs > durationMs) return "through_ms ($throughMs) is past the end of the audio ($durationMs)"
        if (complete && durationMs != null && throughMs != durationMs) return "it is complete but through_ms ($throughMs) is not the end of the audio ($durationMs)"
        var lastEnd = 0L
        for ((i, p) in phrases.withIndex()) {
            if (p.startMs < 0) return "phrase $i starts at ${p.startMs}, below 0"
            if (p.endMs < p.startMs) return "phrase $i ends (${p.endMs}) before it starts (${p.startMs})"
            if (p.startMs < lastEnd) return "phrase $i starts (${p.startMs}) before the one before it ends ($lastEnd): an overlap"
            if (p.endMs > throughMs) return "phrase $i ends (${p.endMs}) past through_ms ($throughMs)"
            if (p.text.isEmpty() || p.text != p.text.trim()) return "phrase $i's text is empty or has spaces at an end"
            lastEnd = p.endMs
        }
        return null
    }

    /** The audio before [ms] has been through recognition. */
    fun covers(ms: Long): Boolean = complete || ms < throughMs

    /**
     * How much of the part is done, 0 to 100: [throughMs] of the measured length, or of
     * [fallbackDurationMs] (the part's stated length) when none was measured; 0 when neither is known.
     */
    fun percent(fallbackDurationMs: Long? = null): Int {
        if (complete) return 100
        val total = durationMs ?: fallbackDurationMs ?: return 0
        if (total <= 0) return 0
        return (throughMs * 100 / total).coerceIn(0, 99).toInt()
    }

    /**
     * This transcript with one more window of recognition: [window]'s phrases, and the audio up to
     * [throughMs] heard. The recogniser may be loose; the result is not:
     *
     * - text is trimmed, and a phrase with none is dropped;
     * - a phrase that lies wholly in audio already covered by an earlier phrase (a window that
     *   started early and heard it again) is dropped; one that only begins there starts where the
     *   earlier one ends;
     * - a phrase that ends before it starts is given no length;
     * - nothing passes [throughMs] or the end of the audio: a phrase that starts at or after it is
     *   dropped (the next window hears it), one that runs past it is cut there;
     * - recognition never goes back: a [throughMs] before the one reached is ignored;
     * - a length given before that this window's [throughMs] passes was wrong (a file header's
     *   guess): it is forgotten, and cuts nothing.
     *
     * [durationMs], when given, is the audio's measured length; [detected] the language heard.
     */
    fun withWindow(window: List<Phrase>, throughMs: Long, durationMs: Long? = null, detected: String? = null): PartTranscript {
        val length = durationMs ?: this.durationMs?.takeIf { it >= throughMs }
        val through = maxOf(this.throughMs, minOf(throughMs, length ?: Long.MAX_VALUE))
        val out = ArrayList<Phrase>(phrases.size + window.size)
        out += phrases
        var lastEnd = phrases.lastOrNull()?.endMs ?: 0L
        for (raw in window.sortedBy { it.startMs }) {
            val text = raw.text.trim()
            if (text.isEmpty()) continue
            val end0 = maxOf(raw.endMs, raw.startMs)
            if (raw.startMs < lastEnd && end0 <= lastEnd) continue
            val start = maxOf(raw.startMs, lastEnd, 0)
            if (start >= through) continue
            val end = minOf(maxOf(end0, start), through)
            out += Phrase(start, end, text)
            lastEnd = end
        }
        return copy(
            durationMs = length,
            detected = detected ?: this.detected,
            throughMs = through,
            phrases = out,
        )
    }

    /**
     * This transcript with recognition at the end of the audio: [throughMs] becomes its length
     * ([durationMs], else the one measured before; else it stays where recognition got to), and a
     * phrase past that length is cut or dropped as in [withWindow].
     */
    fun finished(durationMs: Long?): PartTranscript {
        val length = durationMs ?: this.durationMs ?: throughMs
        val kept = phrases.filter { it.startMs < length || it.endMs <= length }
            .map { if (it.endMs > length) it.copy(endMs = length) else it }
        return copy(durationMs = length, throughMs = length, complete = true, phrases = kept)
    }

    companion object {
        private val SHA1 = Regex("[0-9a-f]{40}")
        private val SHA256 = Regex("[0-9a-f]{64}")
        private val LANG = Regex("[a-z]{2,3}")

        /** A transcript of part [part] before recognition has heard anything. */
        fun begin(recording: String, part: Int, partName: String, audio: AudioIdentity, model: SpeechModel, language: String?) =
            PartTranscript(recording, part, partName, audio, null, model, language, null, 0, false, emptyList())
    }
}
