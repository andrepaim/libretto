package io.github.andrepaim.libretto.speech

/**
 * The lengths of the windows a file is heard in. The first window of each recognition is short
 * ([firstMs]), so the first text comes early, also after a resume; the next are long ([nextMs]),
 * as DistillPod's two-minute windows, which waste less on the phrase heard twice at each edge.
 * Neither may exceed whisper.cpp's ten minutes.
 */
data class SpeechWindows(
    val firstMs: Long = 30_000,
    val nextMs: Long = 120_000,
    /** A window's last phrase is heard again in the next only if it starts at least this far into the window. */
    val minAdvanceMs: Long = 5_000,
    /** A window with no phrase at all is followed by one that starts this much before its end. */
    val silentOverlapMs: Long = 2_000,
) {
    init {
        require(firstMs in 1_000..600_000 && nextMs in 1_000..600_000) { "windows of $firstMs and $nextMs ms" }
        require(minAdvanceMs in 1 until minOf(firstMs, nextMs)) { "a least advance of $minAdvanceMs ms" }
        require(silentOverlapMs in 0 until minOf(firstMs, nextMs) / 2) { "a silent overlap of $silentOverlapMs ms" }
    }
}

/**
 * The rule at a window's edge. whisper.cpp cuts a phrase that runs past the end of its audio, so
 * the last phrase of a window that did not reach the end of the file is not given: the next
 * window starts where it starts and hears it whole. Each phrase therefore belongs to exactly one
 * window (the one it starts in), nothing is heard twice into the result, and times only go forward.
 */
object PhraseCut {
    /** A window's phrases, and where the next window starts. */
    data class Cut(val phrases: List<SpeechPhrase>, val nextMs: Long)

    /**
     * [raw] is what the engine heard in the window's audio, [lengthMs] long, from [startMs] in the
     * file, with times from the window's start. [ended]: the file ended inside this window.
     */
    fun cut(raw: List<SpeechPhrase>, startMs: Long, lengthMs: Long, ended: Boolean, rules: SpeechWindows): Cut {
        val end = startMs + lengthMs
        val phrases = ArrayList<SpeechPhrase>(raw.size)
        var previousEnd = startMs
        for (p in raw) {
            val text = p.text.trim()
            if (text.isEmpty()) continue
            val s = (startMs + p.startMs).coerceIn(previousEnd, end)
            val e = (startMs + p.endMs).coerceIn(s, end)
            phrases += SpeechPhrase(s, e, text)
            previousEnd = e
        }
        if (ended) return Cut(phrases, end)
        val last = phrases.lastOrNull()
            ?: return Cut(phrases, if (lengthMs > 2 * rules.silentOverlapMs) end - rules.silentOverlapMs else end)
        if (last.startMs - startMs < rules.minAdvanceMs) return Cut(phrases, end)
        val next = last.startMs
        phrases.removeAt(phrases.lastIndex)
        return Cut(phrases.map { if (it.endMs > next) it.copy(endMs = next) else it }, next)
    }
}
