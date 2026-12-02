package libretto.core.companion

import libretto.core.EditionText
import libretto.core.EditionVersion
import libretto.core.TextPlace
import libretto.importer.Norm

/**
 * The book cut at the companion's limit: the installed text from its first sentence up to and
 * including the sentence at the place, and nothing after it.
 *
 * This is the one way book text reaches a request. It can only be made by [cut], which copies
 * the text up to the end of the limit sentence and the sentence table up to that row; the text
 * after the place is not in this object at all, so no search, neighbouring passage or recap made
 * from it can reach past the place. Recaps and earlier conversation are admitted to a request
 * only through [mayUse], which checks that they stop at or before the limit.
 *
 * Sentence identifiers are the edition's. Immutable; cheap to make (one copy of the text up to
 * the place); the word index for searching is made on first use.
 */
class BookSoFar private constructor(
    val edition: EditionVersion,
    /** The place the book is cut at. */
    val place: TextPlace,
    private val text: String,
    private val ids: IntArray,
    private val starts: IntArray,
    private val ends: IntArray,
    private val sectionIndex: IntArray,
    private val sectionList: List<Section>,
    val label: LimitLabel,
) {
    companion object {
        /** Words of the opening shown in the limit's label. */
        const val LABEL_WORDS = 6

        /**
         * The book [edition] cut at [place], or null when [place] is not a place in this text
         * (another edition, or a sentence it does not include).
         */
        fun cut(edition: EditionText, place: TextPlace): BookSoFar? {
            if (place.edition != edition.version) return null
            val inc = edition.included
            val s = inc.sentences
            val last = s.indexOf(place.sentence)
            if (last < 0) return null
            val n = last + 1
            val text = inc.text.substring(0, s.end(last))
            val ids = IntArray(n) { s.id(it) }
            val starts = IntArray(n) { s.start(it) }
            val ends = IntArray(n) { s.end(it) }
            // Sections: runs of sentences in the same innermost chapter (or in none).
            val sectionIndex = IntArray(n)
            val sections = ArrayList<Section>()
            var key = Int.MIN_VALUE
            var title: String? = null
            var from = 0
            for (k in 0 until n) {
                val chapter = inc.chapterOfSentence(ids[k])
                val c = chapter?.id ?: -1
                if (k == 0 || c != key) {
                    if (k > 0) sections += Section(sections.size, title, ids[from], ids[k - 1])
                    key = c; title = chapter?.title; from = k
                }
                sectionIndex[k] = sections.size
            }
            sections += Section(sections.size, title, ids[from], ids[last])
            val label = LimitLabel(inc.chapterOfSentence(place.sentence)?.title, opening(text, starts[last], ends[last]))
            return BookSoFar(edition.version, place, text, ids, starts, ends, sectionIndex, sections, label)
        }

        private const val QUOTES = "\"'“”‘’«»„‚‹›([ "

        private fun opening(text: String, start: Int, end: Int): String {
            val words = Norm.wordSpans(text, start, end)
            var from = start
            while (from < end && text[from] in QUOTES) from++
            if (words.size <= LABEL_WORDS) {
                var to = end
                while (to > from && text[to - 1] in QUOTES) to--
                return text.substring(from, to).trim()
            }
            return text.substring(from, words[LABEL_WORDS - 1].end) + "…"
        }

        private val STOP = setOf(
            "the", "and", "but", "for", "nor", "not", "was", "were", "are", "has", "had", "have", "his", "her", "hers",
            "its", "who", "whom", "what", "when", "where", "why", "how", "which", "that", "this", "these", "those",
            "with", "from", "into", "onto", "about", "does", "did", "she", "him", "they", "them", "their", "there",
            "then", "than", "you", "your", "all", "any", "can", "could", "would", "should", "will", "been", "being",
            "out", "off", "too", "very", "far", "say", "said", "tell", "told", "book", "happen", "happened", "far",
        )

        private fun terms(s: String): Set<String> = Norm.words(s).filter { it.length >= 3 && it !in STOP }.toSet()

        /** A book word [w] matches a query word [q], allowing a short ending ("rabbit", "rabbits"). */
        private fun matches(w: String, q: String): Boolean =
            w == q || (w.startsWith(q) && w.length - q.length <= 2) || (w.length >= 4 && q.startsWith(w) && q.length - w.length <= 2)
    }

    /** The sentence at the place, the last one in this book. */
    val limit: Int get() = place.sentence

    /** The first sentence of the installed text. */
    val firstSentence: Int get() = ids[0]

    val sentenceCount: Int get() = ids.size

    private fun row(sentence: Int): Int = java.util.Arrays.binarySearch(ids, sentence).let { if (it < 0) -1 else it }

    /** Whether [sentence] is in the book so far: in the installed text and at or before the place. */
    fun contains(sentence: Int): Boolean = row(sentence) >= 0

    /** The text from the start of sentence [from] to the end of sentence [to], both in the book so far. */
    fun text(from: Int, to: Int): String {
        val a = row(from)
        val b = row(to)
        require(a >= 0 && b >= 0 && a <= b) { "sentences $from to $to are not a stretch of the book up to sentence $limit" }
        return text.substring(starts[a], ends[b])
    }

    private fun rowText(k: Int): String = text.substring(starts[k], ends[k])

    /** Sentences [from] to [to] as a passage, or null when any of them is not in the book so far. */
    fun passage(from: Int, to: Int = from): Passage? {
        val a = row(from)
        val b = row(to)
        if (a < 0 || b < 0 || a > b) return null
        return Passage(from, to, text.substring(starts[a], ends[b]))
    }

    /** The book so far in sections: runs of sentences of one chapter, in order. The last one holds the place. */
    fun sections(): List<Section> = sectionList

    fun sectionOf(sentence: Int): Section = sectionList[sectionIndex[row(sentence).also { require(it >= 0) { "sentence $sentence is not in the book so far" } }]]

    /**
     * The book so far in pieces of at most [maxChars] characters: each section from its start,
     * whole sentences packed while they fit (a sentence longer than [maxChars] is a piece of its
     * own). The boundaries do not depend on the limit, so a piece that ends before the place is
     * the same piece at every later place, and its stored recap can be reused. The last piece,
     * the one holding the place, ends at the place: it is [Pieces.current].
     */
    fun pieces(maxChars: Int): Pieces {
        require(maxChars > 0)
        val all = ArrayList<Piece>()
        for (sec in sectionList) {
            var k = row(sec.from)
            val end = row(sec.to)
            var part = 1
            while (k <= end) {
                var j = k
                while (j + 1 <= end && ends[j + 1] - starts[k] <= maxChars) j++
                all += Piece(sec, part++, ids[k], ids[j])
                k = j + 1
            }
        }
        return Pieces(all.dropLast(1), all.last())
    }

    /** Whether a stored recap may be used here: of this edition, and stopping at or before the place. */
    fun mayUse(r: Recap): Boolean = r.edition == edition && r.to <= limit && r.from <= r.to && contains(r.from) && contains(r.to)

    /** Whether an earlier turn may be used here: made in this edition at a limit at or before this one. */
    fun mayUse(t: Turn): Boolean = t.edition == edition && t.limit <= limit

    // --- searching: over the book so far, and nothing else -----------------------------------

    private val norms: Array<List<String>> by lazy { Array(ids.size) { Norm.words(rowText(it)) } }

    private fun inRange(k: Int, exclude: IntRange?) = exclude != null && ids[k] in exclude

    /**
     * Passages of the book so far that share words with [query], best first by the number of
     * its words they hold, each sentence with [neighbours] sentences on either side, up to
     * [maxChars] characters in all; returned in book order. Sentences in [exclude] (the current
     * piece, already in the request) are left out.
     */
    fun search(query: String, maxChars: Int, exclude: IntRange? = null, neighbours: Int = 1): List<Passage> {
        val q = terms(query)
        if (q.isEmpty()) return emptyList()
        val scored = ArrayList<Pair<Int, Int>>()
        for (k in ids.indices) {
            if (inRange(k, exclude)) continue
            val score = q.count { term -> norms[k].any { matches(it, term) } }
            if (score > 0) scored += k to score
        }
        scored.sortWith(compareBy({ -it.second }, { it.first }))
        return gather(scored.map { it.first }, maxChars, exclude, neighbours)
    }

    /** The sentences of the book so far that name [name]: each of its words (less small words) in one sentence. */
    fun mentions(name: String): List<Int> {
        val q = terms(name).ifEmpty { Norm.words(name).toSet() }
        if (q.isEmpty()) return emptyList()
        return ids.indices.filter { k -> q.all { term -> norms[k].any { matches(it, term) } } }.map { ids[it] }
    }

    /**
     * Passages around the rows [wantedRows] (in order of preference), each with [neighbours]
     * on either side, while they fit in [maxChars]; in book order, adjacent ones joined.
     */
    internal fun gather(wantedRows: List<Int>, maxChars: Int, exclude: IntRange?, neighbours: Int): List<Passage> {
        val chosen = java.util.TreeSet<Int>()
        var used = 0
        for (k in wantedRows) {
            val add = (maxOf(0, k - neighbours)..minOf(ids.size - 1, k + neighbours)).filter { it !in chosen && !inRange(it, exclude) }
            val cost = add.sumOf { ends[it] - starts[it] + 1 }
            if (used + cost > maxChars) {
                // The sentence alone may still fit.
                if (k !in chosen && !inRange(k, exclude) && used + ends[k] - starts[k] + 1 <= maxChars) {
                    chosen += k; used += ends[k] - starts[k] + 1
                }
                continue
            }
            chosen += add; used += cost
        }
        val out = ArrayList<Passage>()
        var runStart = -1
        var prev = -2
        for (k in chosen) {
            if (k != prev + 1 || sectionIndex[k] != sectionIndex.getOrElse(prev) { -1 }) {
                if (runStart >= 0) out += Passage(ids[runStart], ids[prev], text.substring(starts[runStart], ends[prev]))
                runStart = k
            }
            prev = k
        }
        if (runStart >= 0) out += Passage(ids[runStart], ids[prev], text.substring(starts[runStart], ends[prev]))
        return out
    }

    /** Sentences around a passage: up to [maxChars] of text just before [from], in book order. */
    internal fun before(from: Int, maxChars: Int): Passage? {
        val a = row(from)
        if (a <= 0) return null
        var k = a - 1
        while (k - 1 >= 0 && ends[a - 1] - starts[k - 1] <= maxChars) k--
        if (ends[a - 1] - starts[k] > maxChars) return null
        return Passage(ids[k], ids[a - 1], text.substring(starts[k], ends[a - 1]))
    }

    /** Up to [maxChars] of text just after [to], never past the place. */
    internal fun after(to: Int, maxChars: Int): Passage? {
        val b = row(to)
        if (b < 0 || b + 1 >= ids.size) return null
        var k = b + 1
        if (ends[k] - starts[b + 1] > maxChars) return null
        while (k + 1 < ids.size && ends[k + 1] - starts[b + 1] <= maxChars) k++
        return Passage(ids[b + 1], ids[k], text.substring(starts[b + 1], ends[k]))
    }

    internal fun rowOf(sentence: Int): Int = row(sentence)
}

/** A run of sentences of the book so far in one chapter ([title] null outside every chapter). */
data class Section(val index: Int, val title: String?, val from: Int, val to: Int)

/** Part [part] (from 1) of [section]: sentences [from] to [to]. */
data class Piece(val section: Section, val part: Int, val from: Int, val to: Int)

/** The pieces of the book so far: those that end before the place, and the one that holds it. */
data class Pieces(val complete: List<Piece>, val current: Piece)

/** Sentences [from] to [to] of the book so far, with their text. Made only by [BookSoFar]. */
class Passage internal constructor(val from: Int, val to: Int, val text: String) {
    override fun equals(other: Any?) = other is Passage && other.from == from && other.to == to && other.text == text
    override fun hashCode() = (from * 31 + to) * 31 + text.hashCode()
    override fun toString() = "Passage($from..$to)"
}
