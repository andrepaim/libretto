package libretto.core

/** Where a timed sentence is: the audio file (its index in the recording) and its span in it. */
data class SentenceTime(val file: Int, val startMs: Long, val endMs: Long)

/** audio(s) of docs/position-rules.md. */
sealed class AudioOf {
    /** The audio place: [file] at [ms], the start of timed sentence [sentence] (s itself, or u after it). */
    data class At(val file: Int, val ms: Long, val sentence: Int) : AudioOf()

    /**
     * The timing map places the sentence in [file], but that file is not linked, so by the rules
     * there is no audio place: the times are not trusted for that audio. Given for the screens
     * that wait for a download (P21) and for switching recording (P31).
     */
    data class NotLinked(val file: Int, val ms: Long, val sentence: Int) : AudioOf()

    /** No timed sentence at or after the sentence: nothing is read aloud from here on. */
    object None : AudioOf() {
        override fun toString() = "None"
    }
}

/** What plays between timed sentences of a linked file, for the marker of P19. */
enum class Gap { NOTICE, CLOSING, NOT_IN_TEXT }

/**
 * The timing lookups of one prepared edition, built once from a validated [Pack].
 *
 * Cost: building sorts the timed sentences once, O(n log n) for n timed sentences, and keeps
 * three ints and two longs per timed sentence. Every lookup is a binary search: [litAt],
 * [textAt] and [gapAt] are O(log k) in the k sentences of the file, [timeOf], [audioOf],
 * [firstTimedAfter] and [lastTimedBefore] are O(log n). [skipAt] scans the file's checked
 * skips, of which a file has one or two. Nothing scans the book, so the player may ask many
 * times a second. The object is immutable and safe to share between threads.
 */
class Timeline(val pack: Pack) {
    val edition: EditionVersion = pack.text.edition
    val recording: String = pack.recording.librivoxId
    val fileCount: Int = pack.recording.files.size

    // Timing entries by the index of their file in the recording; null where the timing has none.
    private val byFile: Array<FileTiming?> = arrayOfNulls(fileCount)
    private val skipsByFile: Array<List<Skip>> = Array(fileCount) { emptyList() }

    // Timed sentences sorted by identifier.
    private val timedIds: IntArray
    private val timedFile: IntArray
    private val timedRow: IntArray

    // For each file, the next file at or after it that has a timed sentence, or -1.
    private val nextTimedFile: IntArray
    private val lastFile: Int

    init {
        val index = pack.recording.files.associate { it.name to it.index }
        for (f in pack.timing.files) {
            val i = index[f.name] ?: continue // the validator refuses this; a defensive skip
            byFile[i] = f
            skipsByFile[i] = f.skips.sortedBy { it.startMs }
        }
        val n = byFile.sumOf { it?.sentences?.size ?: 0 }
        val order = LongArray(n)
        val ids = IntArray(n)
        val files = IntArray(n)
        val rows = IntArray(n)
        var k = 0
        for ((file, f) in byFile.withIndex()) {
            val s = f?.sentences ?: continue
            for (row in 0 until s.size) {
                ids[k] = s.id(row); files[k] = file; rows[k] = row
                order[k] = (s.id(row).toLong() shl 32) or k.toLong()
                k++
            }
        }
        order.sort()
        timedIds = IntArray(n) { ids[(order[it] and 0xffffffffL).toInt()] }
        timedFile = IntArray(n) { files[(order[it] and 0xffffffffL).toInt()] }
        timedRow = IntArray(n) { rows[(order[it] and 0xffffffffL).toInt()] }
        nextTimedFile = IntArray(fileCount)
        var next = -1
        for (f in fileCount - 1 downTo 0) {
            if ((byFile[f]?.sentences?.size ?: 0) > 0) next = f
            nextTimedFile[f] = next
        }
        lastFile = (fileCount - 1 downTo 0).firstOrNull { (byFile[it]?.sentences?.size ?: 0) > 0 } ?: -1
    }

    fun sha1Of(file: Int): String = pack.recording.files[file].sha1
    fun durationOf(file: Int): Long = pack.recording.files[file].durationMs
    fun hasTiming(file: Int): Boolean = file in 0 until fileCount && byFile[file] != null

    private fun sentencesOf(file: Int): TimedSentences? = if (file in 0 until fileCount) byFile[file]?.sentences else null

    /** The last row of [s] whose start is at or before [ms], or -1. */
    private fun lastStartingBy(s: TimedSentences, ms: Long): Int {
        var lo = 0
        var hi = s.size - 1
        var found = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (s.start(mid) <= ms) { found = mid; lo = mid + 1 } else hi = mid - 1
        }
        return found
    }

    /**
     * The sentence lit at [ms] in [file]: the timed sentence whose span `[start, end)` holds it;
     * null in audio without text (P19). Whether the file is linked is the caller's to check.
     */
    fun litAt(file: Int, ms: Long): Int? {
        val s = sentencesOf(file) ?: return null
        val row = lastStartingBy(s, ms)
        return if (row >= 0 && ms < s.end(row)) s.id(row) else null
    }

    /**
     * text(a) for audio place [file] at [ms]: the timed sentence whose span holds it; if none,
     * the first timed sentence that starts at or after it in that file; if none, the first timed
     * sentence of the next file that has one; if none, the last timed sentence of the recording.
     * Null only when the map places no sentence at all.
     */
    fun textAt(file: Int, ms: Long): Int? {
        val s = sentencesOf(file)
        if (s != null && s.size > 0) {
            val row = lastStartingBy(s, ms)
            if (row >= 0 && ms < s.end(row)) return s.id(row)
            if (row + 1 < s.size) return s.id(row + 1)
        }
        val next = if (file + 1 < fileCount && file + 1 >= 0) nextTimedFile[file + 1] else -1
        if (next >= 0) return byFile[next]!!.sentences.id(0)
        return lastTimedSentence()
    }

    /** The last timed sentence of the recording in listening order, or null. */
    fun lastTimedSentence(): Int? {
        if (lastFile < 0) return null
        val s = byFile[lastFile]!!.sentences
        return s.id(s.size - 1)
    }

    private fun timedIndex(sentence: Int): Int = java.util.Arrays.binarySearch(timedIds, sentence)

    fun isTimed(sentence: Int): Boolean = timedIndex(sentence) >= 0

    fun timeOf(sentence: Int): SentenceTime? {
        val i = timedIndex(sentence)
        if (i < 0) return null
        val s = byFile[timedFile[i]]!!.sentences
        return SentenceTime(timedFile[i], s.start(timedRow[i]), s.end(timedRow[i]))
    }

    /** The first timed sentence after [sentence] in text order, or null. */
    fun firstTimedAfter(sentence: Int): Int? {
        val i = timedIndex(sentence)
        val next = if (i >= 0) i + 1 else -(i + 1)
        return if (next < timedIds.size) timedIds[next] else null
    }

    /** The last timed sentence before [sentence] in text order, or null. */
    fun lastTimedBefore(sentence: Int): Int? {
        val i = timedIndex(sentence)
        val before = if (i >= 0) i - 1 else -(i + 1) - 1
        return if (before >= 0) timedIds[before] else null
    }

    /**
     * audio(s): a timed sentence in a linked file gives that file at its start; a sentence never
     * read aloud gives audio(u) for the first timed sentence u after it in text order; with no
     * such u, [AudioOf.None]. [linked] says which files of the recording are linked.
     */
    fun audioOf(sentence: Int, linked: (Int) -> Boolean): AudioOf {
        val u = if (isTimed(sentence)) sentence else firstTimedAfter(sentence) ?: return AudioOf.None
        val time = timeOf(u)!!
        return if (linked(time.file)) AudioOf.At(time.file, time.startMs, u) else AudioOf.NotLinked(time.file, time.startMs, u)
    }

    /** The first timed sentence of [file] in time order: where its stretch of text begins (P21). */
    fun firstSentenceOf(file: Int): Int? = sentencesOf(file)?.takeIf { it.size > 0 }?.id(0)

    /** The checked skip holding [ms] in [file], `[start, end)`, or null. */
    fun skipAt(file: Int, ms: Long): Skip? {
        if (file !in 0 until fileCount) return null
        var best: Skip? = null
        for (skip in skipsByFile[file]) {
            if (skip.startMs > ms) break
            if (ms < skip.endMs && (best == null || skip.endMs > best.endMs)) best = skip
        }
        return best
    }

    fun skipsOf(file: Int): List<Skip> = if (file in 0 until fileCount) skipsByFile[file] else emptyList()

    /** What plays at [ms] in [file] when no sentence is lit, or null when one is. */
    fun gapAt(file: Int, ms: Long): Gap? {
        if (litAt(file, ms) != null) return null
        return when (skipAt(file, ms)?.kind) {
            null -> Gap.NOT_IN_TEXT
            "closing" -> Gap.CLOSING
            else -> Gap.NOTICE
        }
    }
}
