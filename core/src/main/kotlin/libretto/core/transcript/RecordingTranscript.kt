package libretto.core.transcript

import libretto.importer.Norm

/** Phrase [index] of part [part]'s transcript. */
data class PhraseRef(val part: Int, val index: Int)

/** A place in the recording: [ms] from the start of part [part]. */
data class TranscriptPlace(val part: Int, val ms: Long)

/**
 * What the transcript has at a place: [phrase], the last phrase of that part that started at or
 * before it (null when none has); [speaking], the place is inside that phrase (not in the pause
 * after it); [covered], recognition has heard the audio at the place. A place that is not
 * [covered] is in a gap: no transcript of that part, or not that far yet.
 */
data class At(val phrase: PhraseRef?, val speaking: Boolean, val covered: Boolean)

/** How much of a part has a transcript that can be used. */
sealed interface Coverage {
    /** No transcript of this part. */
    data object None : Coverage

    /** A transcript was made from audio that is not the part's audio now; it is not used. */
    data object OtherAudio : Coverage

    /** Recognition has heard the part up to [throughMs] of [durationMs] (null: its length is not measured). */
    data class Partly(val throughMs: Long, val durationMs: Long?) : Coverage

    data object Complete : Coverage
}

/** Part [part] is not wholly transcribed: [coverage] says how far it is. The screens name it ("Part 3 has no transcript yet"). */
data class Gap(val part: Int, val coverage: Coverage)

/** A search result: the phrase where the words found begin, and its paragraph in its part. */
data class SearchHit(val phrase: PhraseRef, val paragraph: Int)

/**
 * The transcript of a whole recording, as far as it is made: per part, the part's transcript or
 * nothing. Parts without one are [gaps] the caller can see and name. Made by [of], which uses
 * only the transcripts of this recording, of a part it has, and of the audio the part has now.
 *
 * Lookups go by part and time, as the player's place does (a part and a millisecond in it).
 * Immutable; the paragraphs and the search index of a part are made on first use.
 */
class RecordingTranscript private constructor(
    val recording: String,
    val partCount: Int,
    private val parts: Array<PartTranscript?>,
    private val otherAudio: Set<Int>,
) {
    companion object {
        /**
         * The transcript of [recording], a recording of [partCount] parts, from [found]: the
         * transcripts kept for it. A transcript of another recording, or of a part outside
         * `0 until partCount`, is left out; one whose audio is [AudioMatch.DIFFERENT] from
         * [audioNow] of its part (the part's file on the phone, or what the catalog knows; null
         * when nothing is known) is left out and its part is [Coverage.OtherAudio]. When two are
         * given for one part, the later one in [found] is used.
         */
        fun of(recording: String, partCount: Int, found: Collection<PartTranscript>, audioNow: (Int) -> AudioIdentity?): RecordingTranscript {
            val parts = arrayOfNulls<PartTranscript>(maxOf(0, partCount))
            val other = HashSet<Int>()
            for (t in found) {
                if (t.recording != recording || t.part !in parts.indices) continue
                if (t.audio.compare(audioNow(t.part)) == AudioMatch.DIFFERENT) {
                    other += t.part
                    continue
                }
                parts[t.part] = t
                other -= t.part
            }
            return RecordingTranscript(recording, parts.size, parts, other)
        }
    }

    /** Part [part]'s transcript, when it has one that can be used. */
    fun part(part: Int): PartTranscript? = parts.getOrNull(part)

    fun coverage(part: Int): Coverage {
        val t = parts.getOrNull(part) ?: return if (part in otherAudio) Coverage.OtherAudio else Coverage.None
        return if (t.complete) Coverage.Complete else Coverage.Partly(t.throughMs, t.durationMs)
    }

    /** Every part not wholly transcribed, in order. */
    val gaps: List<Gap> by lazy { (0 until partCount).mapNotNull { i -> coverage(i).takeIf { it != Coverage.Complete }?.let { Gap(i, it) } } }

    /** Every part has a complete transcript. */
    val complete: Boolean get() = gaps.isEmpty()

    val phraseCount: Int get() = parts.sumOf { it?.phrases?.size ?: 0 }

    fun phrase(ref: PhraseRef): Phrase = parts[ref.part]!!.phrases[ref.index]

    /** Where phrase [ref] starts. */
    fun place(ref: PhraseRef): TranscriptPlace = TranscriptPlace(ref.part, phrase(ref).startMs)

    fun at(part: Int, ms: Long): At {
        val t = parts.getOrNull(part) ?: return At(null, speaking = false, covered = false)
        val i = lastStarted(t.phrases, ms)
        val ref = if (i >= 0) PhraseRef(part, i) else null
        val speaking = i >= 0 && ms < t.phrases[i].endMs
        return At(ref, speaking, t.covers(ms))
    }

    private fun lastStarted(phrases: List<Phrase>, ms: Long): Int {
        var lo = 0
        var hi = phrases.size - 1
        var found = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (phrases[mid].startMs <= ms) {
                found = mid; lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return found
    }

    fun first(): PhraseRef? = firstFrom(0)

    fun last(): PhraseRef? = lastUpTo(partCount - 1)

    private fun firstFrom(part: Int): PhraseRef? {
        for (p in part until partCount) if (parts[p]?.phrases?.isNotEmpty() == true) return PhraseRef(p, 0)
        return null
    }

    private fun lastUpTo(part: Int): PhraseRef? {
        for (p in minOf(part, partCount - 1) downTo 0) {
            val n = parts[p]?.phrases?.size ?: 0
            if (n > 0) return PhraseRef(p, n - 1)
        }
        return null
    }

    /** The phrase after [ref]: in its part, or the first of the next part that has any (a part with none is passed over). */
    fun next(ref: PhraseRef): PhraseRef? {
        val n = parts.getOrNull(ref.part)?.phrases?.size ?: 0
        return if (ref.index + 1 < n) PhraseRef(ref.part, ref.index + 1) else firstFrom(ref.part + 1)
    }

    /** The phrase before [ref], across parts as [next]. */
    fun previous(ref: PhraseRef): PhraseRef? =
        if (ref.index > 0 && parts.getOrNull(ref.part) != null) PhraseRef(ref.part, ref.index - 1) else lastUpTo(ref.part - 1)

    private val paragraphCache = arrayOfNulls<List<Paragraph>>(parts.size)

    /** Part [part]'s phrases grouped into paragraphs for display; empty when it has no transcript. Paragraphs never cross parts. */
    fun paragraphs(part: Int): List<Paragraph> {
        if (part !in parts.indices) return emptyList()
        paragraphCache[part]?.let { return it }
        val made = parts[part]?.let { TranscriptParagraphs.of(part, it.phrases) } ?: emptyList()
        paragraphCache[part] = made
        return made
    }

    /** The paragraph of part [part] being heard at [ms]: the last one started, or -1 before the first. */
    fun paragraphAt(part: Int, ms: Long): Int = TranscriptParagraphs.at(paragraphs(part), ms)

    /** The paragraph of phrase [ref], in its part. */
    fun paragraphOf(ref: PhraseRef): Int = paragraphs(ref.part).indexOfFirst { ref.index in it.first..it.last }

    /** Per part: every word of its phrases in rule N1's form, and the phrase each word is in. */
    private class Words(val words: Array<String>, val phrase: IntArray)

    private val wordCache = arrayOfNulls<Words>(parts.size)

    private fun words(part: Int): Words? {
        wordCache[part]?.let { return it }
        val t = parts[part] ?: return null
        val w = ArrayList<String>()
        val at = ArrayList<Int>()
        for ((i, p) in t.phrases.withIndex()) for (word in Norm.words(p.text)) {
            w += word; at += i
        }
        return Words(w.toTypedArray(), at.toIntArray()).also { wordCache[part] = it }
    }

    /**
     * The places where [query]'s words are heard one after the other, in order, at most [limit]:
     * words in rule N1's form (case, accents and punctuation do not count), across phrase and
     * paragraph boundaries within a part; the last word of the query may be the beginning of a word.
     */
    fun search(query: String, limit: Int = 200): List<SearchHit> {
        val q = Norm.words(query)
        if (q.isEmpty()) return emptyList()
        val out = ArrayList<SearchHit>()
        for (part in parts.indices) {
            val w = words(part) ?: continue
            var i = 0
            while (i + q.size <= w.words.size) {
                var k = 0
                while (k < q.size && (if (k == q.size - 1) w.words[i + k].startsWith(q[k]) else w.words[i + k] == q[k])) k++
                if (k == q.size) {
                    val ref = PhraseRef(part, w.phrase[i])
                    if (out.lastOrNull()?.phrase != ref) out += SearchHit(ref, paragraphOf(ref))
                    if (out.size >= limit) return out
                }
                i++
            }
        }
        return out
    }
}
