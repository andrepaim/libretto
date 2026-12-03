// Adapted from DistillPod (GPL-3.0-only), app/src/main/java/dev/distillpod/android/features/TranscriptParagraphs.kt
// at commit 8b204f715d3d175b49089420c0f31e17b79effee: the grouping rule of `transcriptParagraphs`
// (a pause or a length starts a paragraph; one long phrase is never split), over Libretto's phrases,
// without speakers. Libretto's change: the length waits for a sentence's end, up to twice the length.
package libretto.core.transcript

/** A pause longer than this between two phrases starts a new paragraph (DistillPod's value). */
const val PARAGRAPH_GAP_MS = 1_200L

/** A paragraph stops growing at about this many characters (DistillPod's value). */
const val PARAGRAPH_MAX_CHARS = 320

/**
 * Phrases [first] to [last] (indexes in part [part]'s phrases) read as one paragraph, from [startMs]
 * to [endMs]; [text] is their texts joined by spaces. Each phrase keeps its own times.
 */
data class Paragraph(val part: Int, val first: Int, val last: Int, val startMs: Long, val endMs: Long, val text: String)

internal object TranscriptParagraphs {
    /**
     * The paragraphs of one part's [phrases]. A new paragraph starts when the pause before a phrase
     * is longer than [gapMs], or when the phrase would take the paragraph past [maxChars] and the
     * phrase before it ends a sentence; a sentence that has not ended by twice [maxChars] is cut
     * there. (The recogniser's phrases usually follow one another with no pause, and a phrase often
     * ends inside a sentence, so the length alone started more than half of a real recording's
     * paragraphs mid-sentence.) The rule looks only backwards, so the paragraphs of the phrases up
     * to any point are the same, but for the last one, as those of the whole part: a transcript that
     * grows keeps its paragraphs.
     */
    fun of(part: Int, phrases: List<Phrase>, gapMs: Long = PARAGRAPH_GAP_MS, maxChars: Int = PARAGRAPH_MAX_CHARS): List<Paragraph> {
        val out = ArrayList<Paragraph>()
        var start = 0
        var length = 0
        fun close(end: Int) {
            val run = phrases.subList(start, end)
            out += Paragraph(part, start, end - 1, run.first().startMs, run.maxOf { it.endMs }, run.joinToString(" ") { it.text })
        }
        for ((i, p) in phrases.withIndex()) {
            val n = p.text.length
            if (i > start) {
                val pause = p.startMs - phrases[i - 1].endMs > gapMs
                val past = length + 1 + n
                val full = past > 2 * maxChars || (past > maxChars && endsSentence(phrases[i - 1].text))
                if (pause || full) {
                    close(i)
                    start = i
                    length = 0
                }
            }
            length += if (i == start) n else 1 + n
        }
        if (start < phrases.size) close(phrases.size)
        return out
    }

    /** A sentence ends here: `.`, `!`, `?` or `…`, then any closing quotes and brackets. */
    private val SENTENCE_END = Regex("[.!?…][\"'”’)\\]]*$")

    private fun endsSentence(text: String) = SENTENCE_END.containsMatchIn(text)

    /** The paragraph being heard at [ms]: the last one started, or -1 before the first. */
    fun at(paragraphs: List<Paragraph>, ms: Long): Int {
        var lo = 0
        var hi = paragraphs.size - 1
        var found = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (paragraphs[mid].startMs <= ms) {
                found = mid; lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return found
    }
}
