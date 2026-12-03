package libretto.core.transcript

/** One part of the transcript so far: its phrases up to the cut, as paragraphs; [whole], every phrase of the part is in. */
data class SoFarPart(val part: Int, val phrases: List<Phrase>, val paragraphs: List<String>, val whole: Boolean)

/**
 * The transcript cut at the place heard, for the AI companion: from the start of the recording
 * up to and including the last phrase that **ended** at or before the place, and nothing after
 * it. A phrase still being spoken at the place is not in. This is the transcript's counterpart of
 * the book's `BookSoFar`: the text after the place is not in this object at all, so nothing made
 * from it can reach past the place.
 *
 * [missing] names what the companion does not have before the place: every earlier part that is
 * not wholly transcribed (none, half, or made from other audio), and the place's own part when
 * recognition has not reached the place.
 */
class TranscriptSoFar private constructor(
    val recording: String,
    val place: TranscriptPlace,
    val parts: List<SoFarPart>,
    val missing: List<Gap>,
    /** The last phrase in, or null when none is. */
    val last: PhraseRef?,
) {
    companion object {
        /** [transcript] cut at [place], or null when [place] is not in the recording. */
        fun cut(transcript: RecordingTranscript, place: TranscriptPlace): TranscriptSoFar? {
            if (place.part !in 0 until transcript.partCount) return null
            val parts = ArrayList<SoFarPart>()
            val missing = ArrayList<Gap>()
            var last: PhraseRef? = null
            for (p in 0..place.part) {
                val coverage = transcript.coverage(p)
                val t = transcript.part(p)
                if (p < place.part) {
                    if (coverage != Coverage.Complete) missing += Gap(p, coverage)
                } else if (t == null || !t.covers(place.ms)) {
                    missing += Gap(p, coverage)
                }
                if (t == null) continue
                val phrases = if (p < place.part) t.phrases else t.phrases.takeWhile { it.endMs <= place.ms }
                if (phrases.isEmpty()) continue
                val paragraphs = TranscriptParagraphs.of(p, phrases).map { it.text }
                parts += SoFarPart(p, phrases, paragraphs, whole = phrases.size == t.phrases.size)
                last = PhraseRef(p, phrases.size - 1)
            }
            return TranscriptSoFar(transcript.recording, place, parts, missing, last)
        }
    }

    val isEmpty: Boolean get() = parts.isEmpty()

    /** The text so far: paragraphs in order, separated by an empty line, parts too. */
    fun text(): String = parts.flatMap { it.paragraphs }.joinToString("\n\n")
}
