package io.github.andrepaim.libretto.reader

import androidx.compose.runtime.Immutable
import libretto.core.BlockKind
import libretto.core.Chapter
import libretto.core.EditionText
import libretto.core.EditionVersion
import libretto.core.SentenceTime
import libretto.core.Timeline

/**
 * The included text of an edition as the reader lays it out: one item per block (heading,
 * paragraph, verse or other), each with its sentences and their offsets inside it, so that the
 * reader can draw a sentence's band and find the sentence under a finger. [map] is the timing map
 * of the current recording for this edition ([libretto.core.Book.map]), or null when there is none;
 * it only says which sentences were never read aloud, for their muted style (P17).
 *
 * Cost: built once per book, in O(b + s) for b blocks and s sentences, keeping two ints per block
 * and one per sentence besides what the pack already holds; a block's text is cut from the
 * included text only when that block is drawn. Every lookup is O(1) or a binary search in one
 * block's sentences. Immutable.
 */
@Immutable
class ReaderText(val edition: EditionText, private val map: Timeline?) {
    private val included = edition.included
    private val blocks = included.blocks
    private val sentences = included.sentences
    private val all = included.text

    val version: EditionVersion get() = edition.version
    val blockCount: Int = blocks.size

    // Sentence rows grouped by block: rows of block b are byBlock[first[b] until first[b + 1]],
    // in text order. Rows are sorted by identifier, which is text order, so this is one pass.
    private val first = IntArray(blockCount + 1)
    private val byBlock = IntArray(sentences.size)
    private val blockOfRow = IntArray(sentences.size)

    init {
        val count = IntArray(blockCount)
        for (row in 0 until sentences.size) {
            val b = blocks.indexOf(sentences.block(row))
            blockOfRow[row] = b
            if (b >= 0) count[b]++
        }
        for (b in 0 until blockCount) first[b + 1] = first[b] + count[b]
        val fill = first.copyOf()
        for (row in 0 until sentences.size) {
            val b = blockOfRow[row]
            if (b >= 0) byBlock[fill[b]++] = row
        }
    }

    fun blockId(b: Int): Int = blocks.id(b)
    fun kind(b: Int): BlockKind = blocks.kind(b)

    /** The block's text, as the edition has it. */
    fun text(b: Int): String = all.substring(blocks.start(b), blocks.end(b))

    private fun rows(b: Int): IntRange = if (b in 0 until blockCount) first[b] until first[b + 1] else IntRange.EMPTY

    /** The identifiers of the block's sentences, in text order. */
    fun sentenceIds(b: Int): IntArray = rows(b).map { sentences.id(byBlock[it]) }.toIntArray()

    /** The block (its index) holding [sentence], or −1 when the sentence is not in the included text. */
    fun blockOf(sentence: Int): Int {
        val row = sentences.indexOf(sentence)
        return if (row < 0) -1 else blockOfRow[row]
    }

    /** Where [sentence] lies in its block's text, or null when it is not included. */
    fun sentenceRange(sentence: Int): IntRange? {
        val row = sentences.indexOf(sentence)
        if (row < 0 || blockOfRow[row] < 0) return null
        val base = blocks.start(blockOfRow[row])
        return (sentences.start(row) - base) until (sentences.end(row) - base)
    }

    /**
     * The sentence under [offset] of block [b]'s text: the last sentence that starts at or before
     * it, so that the space after a sentence belongs to it; before the first, the first. Null for
     * a block without sentences.
     */
    fun sentenceAt(b: Int, offset: Int): Int? {
        val r = rows(b)
        if (r.isEmpty()) return null
        val at = blocks.start(b) + offset
        var lo = r.first
        var hi = r.last
        var found = r.first
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (sentences.start(byBlock[mid]) <= at) { found = mid; lo = mid + 1 } else hi = mid - 1
        }
        return sentences.id(byBlock[found])
    }

    /** When [sentence] is spoken, for following a sentence taller than the screen at the pace it is read. */
    fun timeOf(sentence: Int): SentenceTime? = map?.timeOf(sentence)

    /** A sentence of the text with no time in the recording's timing map (P17); never with no map. */
    fun neverReadAloud(sentence: Int): Boolean = map != null && !map.isTimed(sentence)

    /** Every sentence of block [b] was never read aloud. */
    fun allNeverReadAloud(b: Int): Boolean = map != null && !rows(b).isEmpty() && rows(b).all { !map.isTimed(sentences.id(byBlock[it])) }

    /** Block [b] starts a run of blocks never read aloud: its "Not read aloud" label is shown here, once. */
    fun startsUnreadRun(b: Int): Boolean = allNeverReadAloud(b) && (b == 0 || !allNeverReadAloud(b - 1))

    /** A paragraph's first line is indented, except straight after a heading (design/README.md, "Reader"). */
    fun indentFirstLine(b: Int): Boolean = kind(b) == BlockKind.PARAGRAPH && b > 0 && kind(b - 1) != BlockKind.HEADING

    /** The innermost chapter holding block [b], or null (front matter). */
    fun chapterOf(b: Int): Chapter? = if (b in 0 until blockCount) included.chapter(blocks.chapter(b)) else null

    /** The contents (P9): every chapter, in order, with the first block it holds. */
    val contents: List<ContentsEntry> by lazy {
        included.chapters.mapNotNull { c ->
            var lo = 0
            var hi = blockCount - 1
            var found = -1
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                if (blocks.start(mid) >= c.start) { found = mid; hi = mid - 1 } else lo = mid + 1
            }
            if (found < 0 || blocks.start(found) >= c.end) null else ContentsEntry(c, found)
        }
    }

    /** What the reader draws for block [b]: its text, with a heading's number and title on two lines. */
    fun display(b: Int): BlockDisplay {
        val t = text(b)
        if (kind(b) != BlockKind.HEADING) return BlockDisplay(t)
        val m = NUMBERED.matchEntire(t) ?: return BlockDisplay(t)
        val number = m.groups[1]!!.range
        val title = m.groups[3]!!.range
        return BlockDisplay(t.substring(number) + "\n" + t.substring(title.first), numberLength = number.last + 1, cut = number.last + 1 until title.first)
    }

    private companion object {
        /** "CHAPTER I. Down the Rabbit-Hole", "Letter 2 To Mrs. Saville": a label and number, then a title. */
        val NUMBERED = Regex("""((?:CHAPTER|Chapter|BOOK|Book|PART|Part|LETTER|Letter|SECTION|Section|CANTO|Canto|STAVE|Stave)\s+(?:[IVXLCDM]+|\d+))(\.?\s+)(\S[\s\S]*)""")
    }
}

data class ContentsEntry(val chapter: Chapter, val firstBlock: Int)

/**
 * A block's text as drawn. For a heading "CHAPTER I. The Tower" it is "CHAPTER I", a line break,
 * "The Tower": the separator [cut] of the source is drawn as the line break, so offsets are mapped
 * between the source (the sentences' offsets) and what is drawn (the text layout's).
 */
@Immutable
data class BlockDisplay(val text: String, val numberLength: Int = 0, val cut: IntRange = IntRange.EMPTY) {
    fun toDisplay(source: Int): Int = when {
        cut.isEmpty() || source <= cut.first -> source
        source <= cut.last -> cut.first
        else -> source - cut.count() + 1
    }

    fun toDisplay(source: IntRange): IntRange = toDisplay(source.first) until toDisplay(source.last + 1)

    fun toSource(display: Int): Int = when {
        cut.isEmpty() || display <= cut.first -> display
        else -> display + cut.count() - 1
    }
}
