package libretto.core

import libretto.importer.Norm

/**
 * The text of one edition version as the position rules need it: sentence boundaries, chapters,
 * and the quote kept with a text place. Built from a pack's included text (or, later, from an
 * edition the phone imported). Sentence identifiers are the edition's.
 */
class EditionText(val version: EditionVersion, val included: IncludedText) {
    companion object {
        const val QUOTE_WORDS = 12

        /** The edition a pack carries, or null when the pack does not include its text. */
        fun of(pack: Pack): EditionText? = pack.text.included?.let { EditionText(pack.text.edition, it) }
    }

    private val text = included.text
    private val sentences = included.sentences

    // Word spans of the whole included text and their rule-N1 forms, made on first use (a quote
    // is made when the text place changes, not on every tick of playback).
    private val words: List<libretto.importer.Span> by lazy { Norm.wordSpans(text) }
    private val norms: List<String> by lazy { words.map { Norm.normalizeWord(text.substring(it.start, it.end)) } }

    fun contains(sentence: Int) = sentences.indexOf(sentence) >= 0

    /** The included sentence holding offset [at] of the included text, or null. */
    private fun sentenceAtOffset(at: Int): Int? {
        var lo = 0
        var hi = sentences.size - 1
        var found = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (sentences.start(mid) <= at) { found = mid; lo = mid + 1 } else hi = mid - 1
        }
        return if (found >= 0 && at < sentences.end(found)) sentences.id(found) else null
    }

    /** The first word whose start is at or after [at]. */
    private fun wordFrom(at: Int): Int {
        var lo = 0
        var hi = words.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (words[mid].start < at) lo = mid + 1 else hi = mid
        }
        return lo
    }

    fun chapterOf(sentence: Int): ChapterRef? = included.chapterOfSentence(sentence)?.let { c -> ChapterRef(c.title, c.level, c.id) }

    /**
     * The quote of sentence [sentence]: its first twelve words, with the twelve words before them
     * and the twelve after them, as they stand in the text (punctuation kept, for the screen).
     */
    fun quoteOf(sentence: Int): Quote {
        val i = sentences.indexOf(sentence)
        if (i < 0) return Quote("", "", "")
        val first = wordFrom(sentences.start(i))
        var openEnd = first
        while (openEnd < words.size && openEnd - first < QUOTE_WORDS && words[openEnd].end <= sentences.end(i)) openEnd++
        val beforeFrom = maxOf(0, first - QUOTE_WORDS)
        val afterTo = minOf(words.size, openEnd + QUOTE_WORDS)
        fun slice(from: Int, to: Int) = if (from >= to) "" else text.substring(words[from].start, words[to - 1].end)
        return Quote(slice(beforeFrom, first), slice(first, openEnd), slice(openEnd, afterTo))
    }

    fun place(sentence: Int): TextPlace = TextPlace(version, sentence, quoteOf(sentence), chapterOf(sentence))

    /**
     * Where [quote] stands in this text, if it stands in exactly one place: the sentence holding
     * its first opening word. Words are compared in their rule-N1 form, so a change of case,
     * accent or punctuation does not lose the place.
     */
    fun find(quote: Quote): Int? {
        val before = Norm.words(quote.before)
        val opening = Norm.words(quote.opening)
        if (opening.isEmpty()) return null
        val wanted = before + opening + Norm.words(quote.after)
        var found = -1
        var at = 0
        while (at + wanted.size <= norms.size) {
            var k = 0
            while (k < wanted.size && norms[at + k] == wanted[k]) k++
            if (k == wanted.size) {
                if (found >= 0) return null // a second place
                found = at
            }
            at++
        }
        if (found < 0) return null
        return sentenceAtOffset(words[found + before.size].start)
    }

    /**
     * The first sentence of [chapter] (P9, P27 step 4): the chapter of its number, when that one has
     * its title; else the one chapter of its title, if exactly one chapter has it; else, of the
     * chapters of its title, the one of its heading level, if exactly one has it. The level is
     * never required: an importer may give a chapter another level.
     */
    fun chapterStart(chapter: ChapterRef): Int? {
        val titled = included.chapters.filter { it.title == chapter.title }
        val c = chapter.number?.let { included.chapter(it) }?.takeIf { it.title == chapter.title }
            ?: titled.singleOrNull()
            ?: chapter.level?.let { level -> titled.singleOrNull { it.level == level } }
            ?: return null
        return (0 until sentences.size).firstOrNull { sentences.start(it) >= c.start && sentences.start(it) < c.end }?.let { sentences.id(it) }
    }

    /** The first sentence of the first heading, else the first sentence: where Read opens with no place (P3). */
    fun firstHeading(): Int? {
        val b = included.blocks
        for (i in 0 until b.size) {
            if (b.kind(i) == BlockKind.HEADING) {
                val id = b.id(i)
                for (s in 0 until sentences.size) if (sentences.block(s) == id) return sentences.id(s)
            }
        }
        return if (sentences.size > 0) sentences.id(0) else null
    }
}
