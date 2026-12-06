package libretto.importer

/**
 * Signs that a person should look at an edition (docs/formats.md section 1, `checks`).
 *
 * None of them changes the edition: they are written beside it, and printed by the command line.
 * They read only the edition, the book's lines between the Project Gutenberg markers (for the
 * blank lines before each block) and the title the header gives, so they can be run on an
 * edition made by another importer version too.
 *
 * The signs, each with the chapter or block it points at:
 * - `source_not_utf8`: the source was read as Windows-1252 ([Gutenberg.decode]).
 * - `no_chapters`: no chapter in a text of 15,000 words or more that lists contents or has
 *   lines set apart like headings, or in any text of 40,000 words or more.
 * - `headings_not_chapters`: three or more lines set apart by four blank lines (Project
 *   Gutenberg's own mark of a chapter heading), short, starting with a capital, past the first
 *   twentieth of the text, that are neither a chapter's heading nor `other`, nor a half-title
 *   just above a chapter's heading or repeating a chapter's title.
 * - `title_chapter`: a chapter named like the book that holds fewer than 50 words of its own,
 *   or that holds chapters and four fifths of the book's words.
 * - `empty_chapter`: a chapter with no chapter inside it and fewer than 5 words of its own
 *   besides its heading (a part or a book at level 2, left empty by the two-level limit, aside).
 * - `contents_as_chapters`: three or more short chapters in a row whose titles recur in order as
 *   later, longer chapters: the entries of a table of contents made chapters
 *   ([contentsAsChapters]).
 * - `repeated_title`: two numbered chapters of the same title under the same parent, not next
 *   to each other and with no part or book between them: a division above them was missed.
 * - `publisher_matter`: a chapter whose title opens a list of books, or in whose own text at
 *   least three blocks, and one in five, name a price or a book format.
 * - `levels_mixed`: a top-level chapter right after one that holds chapters, whose title starts
 *   with the same word as theirs (SKETCH THIRD after SKETCH FIRST and SECOND inside a work).
 * - `contents_unmatched`: a table of contents of three entries or more in the first quarter of
 *   the text (not a list of illustrations) of which fewer than half name a chapter.
 * - `markup_left`: bracketed notes, markup or decoration left in text that is read: `[Illustration`
 *   in a paragraph, `=bold=` or `*bold*` markers, the frame of an ASCII box, HTML tags.
 * - `lost_text`: the edition has fewer words than the book's lines by more than 500 and a
 *   fiftieth.
 */
object Checks {
    private val contentsTitles = setOf("CONTENTS", "TABLE OF CONTENTS", "LIST OF CHAPTERS")
    private val illustrationTitles = setOf("LIST OF ILLUSTRATIONS", "ILLUSTRATIONS", "LIST OF PLATES")
    private val publisherTitles = listOf(
        "BY THE SAME AUTHOR", "BOOKS BY ", "WORKS BY ", "NOVELS BY ", "ALSO BY ", "ADVERTISEMENT", "CATALOGUE",
        "NEW BOOKS", "NEW NOVELS",
    )
    private val divisions = setOf("part", "book", "volume", "vol")

    fun of(e: Edition, charset: String, body: List<String> = emptyList(), bookTitle: String? = null): List<Check> {
        val out = ArrayList<Check>()
        if (charset != "UTF-8") {
            out.add(Check("source_not_utf8", null, null, "the source is not valid UTF-8; read as $charset, as its header's character set allows"))
        }
        val blockWords = IntArray(e.blocks.size)
        for (w in e.words) blockWords[e.sentences[w.sentence].block]++
        val totalWords = e.words.size
        val headingBlock = BooleanArray(e.blocks.size)
        val chapterFirst = IntArray(e.chapters.size)
        for ((c, ch) in e.chapters.withIndex()) {
            val b = e.blocks.indexOfFirst { it.start == ch.start }
            chapterFirst[c] = b
            if (b >= 0) headingBlock[b] = true
        }
        val gaps = gapsOf(e, body)
        val loose = looseHeadings(e, gaps, headingBlock, blockWords, totalWords)
        val contents = contentsTables(e)

        // Chapters.
        if (e.chapters.isEmpty()) {
            val evidence = contents.any { it.second.size >= 3 } || loose.size >= 3
            if ((totalWords >= 15000 && evidence) || totalWords >= 40000) {
                out.add(Check("no_chapters", null, null, "no chapter in $totalWords words" + if (evidence) ", though the text has headings or contents" else ""))
            }
        }
        if (loose.size >= 3) {
            val first = loose.first()
            out.add(Check("headings_not_chapters", e.blocks[first].chapter, first, "${loose.size} lines set apart like headings are not chapters, the first \"${blockText(e, first)}\""))
        }
        val own = IntArray(e.chapters.size)
        for ((b, block) in e.blocks.withIndex()) {
            val c = block.chapter ?: continue
            if (block.kind != "other" && !headingBlock[b]) own[c] += blockWords[b]
        }
        val titleWords = titleVariants(bookTitle)
        val span = IntArray(e.chapters.size)
        for (w in e.words) for (c in e.chapters.indices) if (e.chapters[c].start <= w.start && w.end <= e.chapters[c].end) span[c]++
        for ((c, ch) in e.chapters.withIndex()) {
            val words = Norm.words(ch.title)
            val children = c + 1 < e.chapters.size && e.chapters[c + 1].level > ch.level
            // Named like the book: a title page made a chapter, or a container of nearly the whole book.
            if (titleWords.any { it == words } && ((!children && own[c] < 50) || (children && span[c] * 5 >= totalWords * 4))) {
                out.add(Check("title_chapter", c, chapterFirst[c], "chapter \"${ch.title}\" is named like the book and holds ${own[c]} words of its own"))
            } else if (!children && own[c] < 5 && !(ch.level == 2 && words.isNotEmpty() && words[0] in divisions)) {
                out.add(Check("empty_chapter", c, chapterFirst[c], "chapter \"${ch.title}\" holds ${own[c]} words besides its heading"))
            }
        }
        contentsAsChapters(e, own, span, chapterFirst, out)
        repeatedTitles(e, chapterFirst, out)
        for ((c, ch) in e.chapters.withIndex()) {
            val u = Chars.asciiUpper(ch.title)
            val blocks = e.blocks.indices.filter { e.blocks[it].chapter == c && e.blocks[it].kind != "other" && !headingBlock[it] }
            val trade = blocks.count { b -> blockText(e, b).split('\n').any { isTradeLine(it) } }
            if (publisherTitles.any { u.startsWith(it) } || (trade >= 3 && trade * 5 >= blocks.size)) {
                out.add(Check("publisher_matter", c, chapterFirst[c], "chapter \"${ch.title}\" reads as publisher's matter ($trade of ${blocks.size} blocks name a price or a format)"))
            }
        }
        for (c in 1 until e.chapters.size) {
            val ch = e.chapters[c]
            if (ch.level != 1) continue
            val parent = (c - 1 downTo 0).firstOrNull { e.chapters[it].level == 1 } ?: continue
            if (parent == c - 1) continue
            val first = firstWord(ch.title)
            val inner = (parent + 1 until c).map { firstWord(e.chapters[it].title) }
            if (first.isNotEmpty() && !isNumber(first) && inner.all { it == first }) {
                out.add(Check("levels_mixed", c, chapterFirst[c], "top-level chapter \"${ch.title}\" is named like the chapters inside \"${e.chapters[parent].title}\""))
            }
        }

        // Contents, in the first quarter of the text (a list of other books in the publisher's
        // matter at the end has its own contents).
        val wordsBefore = IntArray(e.blocks.size)
        for (b in 1 until e.blocks.size) wordsBefore[b] = wordsBefore[b - 1] + blockWords[b - 1]
        for ((block, entries) in contents) {
            if (entries.size < 3 || wordsBefore[block] * 4 > totalWords) continue
            val titles = e.chapters.map { Norm.words(it.title) }
            val named = entries.count { en -> titles.any { t -> names(en, t) } }
            if (named * 2 < entries.size) {
                out.add(Check("contents_unmatched", e.blocks[block].chapter, block, "$named of the ${entries.size} entries of the contents name a chapter"))
            }
        }

        // Text.
        val marks = ArrayList<Int>()
        for ((b, block) in e.blocks.withIndex()) if (block.kind != "other" && hasMarkup(blockText(e, b))) marks.add(b)
        if (marks.isNotEmpty()) {
            out.add(Check("markup_left", e.blocks[marks[0]].chapter, marks[0], "${marks.size} blocks hold markup or decoration, the first \"${excerpt(blockText(e, marks[0]), 60)}\""))
        }
        if (body.isNotEmpty()) {
            var sourceWords = 0
            for (line in body) sourceWords += Norm.words(line).size
            if (sourceWords - totalWords > 500 + sourceWords / 50) {
                out.add(Check("lost_text", null, null, "the book's lines have $sourceWords words, the edition $totalWords"))
            }
        }
        return out
    }

    private fun blockText(e: Edition, b: Int): String = e.text.substring(e.blocks[b].start, e.blocks[b].end)

    /** The first [units] UTF-16 units of [s], one fewer when the last would be half of a pair. */
    private fun excerpt(s: String, units: Int): String {
        if (s.length <= units) return s
        return s.substring(0, if (s[units - 1] in '\uD800'..'\uDBFF') units - 1 else units)
    }

    /**
     * The blank lines before each block of [e], from the book's lines: the blocks of the lines
     * (split at blank lines) are matched in order to the edition's blocks by their rule N1 words.
     * A block that matches none gets 0.
     */
    private fun gapsOf(e: Edition, body: List<String>): IntArray {
        val gaps = IntArray(e.blocks.size)
        if (body.isEmpty()) return gaps
        val raw = ArrayList<Pair<Int, List<String>>>()
        var gap = 0
        val current = StringBuilder()
        for (line in body + listOf("")) {
            if (Chars.trim(line).isEmpty()) {
                if (current.isNotEmpty()) {
                    raw.add(gap to Norm.words(current.toString()))
                    current.setLength(0)
                    gap = 0
                }
                gap++
            } else {
                current.append(line).append('\n')
            }
        }
        val edition = e.blocks.indices.map { Norm.words(blockText(e, it)) }
        var r = 0
        for (b in e.blocks.indices) {
            val words = edition[b]
            if (words.isEmpty()) continue
            var k = r
            while (k < raw.size && k < r + 40 && raw[k].second != words) k++
            if (k < raw.size && raw[k].second == words) {
                gaps[b] = raw[k].first
                r = k + 1
            }
        }
        return gaps
    }

    /** Lines set apart like headings ([of], `headings_not_chapters`). */
    private fun looseHeadings(e: Edition, gaps: IntArray, heading: BooleanArray, blockWords: IntArray, total: Int): List<Int> {
        val out = ArrayList<Int>()
        val titles = e.chapters.map { Norm.words(it.title) }.toSet()
        var before = 0
        for ((b, block) in e.blocks.withIndex()) {
            val t = blockText(e, b)
            val last = if (t.isEmpty()) ' ' else t[t.length - 1]
            // Not a half-title just above a chapter's heading or repeating a chapter's title, nor a
            // line that runs on (`AN ACT to enable ...,`).
            val next = (b + 1 until e.blocks.size).firstOrNull { e.blocks[it].kind != "other" }
            if (before * 20 >= total && gaps[b] >= 4 && block.kind != "other" && !heading[b] && t.indexOf('\n') < 0 && t.length <= 60 &&
                blockWords[b] in 1..12 && startsWithCapital(t) && !t.startsWith("[") && last != ',' && last != ';' && last != ':' &&
                Norm.words(t) !in titles && !(next != null && heading[next])
            ) out.add(b)
            before += blockWords[b]
        }
        return out
    }

    private fun startsWithCapital(s: String): Boolean {
        var i = 0
        while (i < s.length && (s[i] == '"' || s[i] == '“' || s[i] == '‘' || s[i] == '\'' || s[i] == '_' || s[i] == '*')) i++
        return i < s.length && (Chars.isUpper(Chars.codeAt(s, i)) || Chars.isAsciiDigit(s[i]))
    }

    /** Each table of contents: its title block, and its entries as rule N1 words without page numbers. */
    private fun contentsTables(e: Edition): List<Pair<Int, List<List<String>>>> {
        val out = ArrayList<Pair<Int, List<List<String>>>>()
        var b = 0
        while (b < e.blocks.size) {
            val t = blockText(e, b)
            val first = Chars.asciiUpper(Chars.trim(t.substringBefore('\n'))).trimEnd('.', ':')
            if (e.blocks[b].kind != "other" || (first !in contentsTitles && first !in illustrationTitles)) {
                b++
                continue
            }
            val entries = ArrayList<List<String>>()
            var k = b
            while (k < e.blocks.size && e.blocks[k].kind == "other") {
                // An entry is a line with a page number or a number of its own; in a block of
                // short lines, every line ("Tip Manufactures Pumpkinhead"). A synopsis or a
                // description under an entry is none.
                val lines = blockText(e, k).split('\n').let { if (k == b) it.drop(1) else it }
                val short = lines.all { it.length <= 60 }
                for (line in lines) {
                    val paged = pageNumbered(line)
                    val text = paged ?: line
                    val words = Norm.words(text)
                    if (words.isEmpty() || (words.size == 1 && words[0] in setOf("page", "pages", "chap", "chapter"))) continue
                    if (words[0] == "by" && paged == null) continue // an entry's author: "BY COELHO NETTO"
                    if (paged != null || short || isNumber(words[0]) || words[0] in setOf("chapter", "chap", "part", "book", "letter")) entries.add(words)
                }
                k++
                if (k < e.blocks.size && e.blocks[k].kind == "other") {
                    val next = Chars.asciiUpper(Chars.trim(blockText(e, k).substringBefore('\n'))).trimEnd('.', ':')
                    if (next in contentsTitles || next in illustrationTitles) break
                }
            }
            if (first !in illustrationTitles) out.add(b to entries)
            b = k
        }
        return out
    }

    /**
     * A contents line without its page number (`THE CROCODILE    163`, `Preface . . . . 7`), or
     * null when it has none. The number must follow two spaces or a dot leader: `Letter 1` keeps
     * its number.
     */
    private fun pageNumbered(line: String): String? {
        val t = Chars.trim(line)
        var end = t.length
        while (end > 0 && (Chars.isAsciiDigit(t[end - 1]) || t[end - 1] in "ivxlcIVXLC")) end--
        if (end == t.length || end < 2) return null
        val before = t.substring(0, end)
        if (!(before.endsWith("  ") || before.endsWith(". ") || before.endsWith(".."))) return null
        var e = before.length
        while (e > 0 && (before[e - 1] == ' ' || before[e - 1] == '.')) e--
        return before.substring(0, e)
    }

    /**
     * Whether a contents entry names a chapter: the same words, or one holds the other's words
     * without a chapter's keyword and number ("I. A GREAT CHANGE," names "CHAPTER I. A GREAT CHANGE.").
     */
    private fun names(entry: List<String>, title: List<String>): Boolean {
        if (entry == title) return true
        val a = strip(entry)
        val b = strip(title)
        if (a.isEmpty() || b.isEmpty()) return entry.isNotEmpty() && title.isNotEmpty() && (entry == title.takeLast(entry.size) || title == entry.takeLast(title.size))
        return a == b || (a.size >= 2 && contains(b, a)) || (b.size >= 2 && contains(a, b))
    }

    private fun strip(words: List<String>): List<String> {
        var w = words
        if (w.isNotEmpty() && w[0] in setOf("chapter", "chap", "part", "book", "letter", "stave")) w = w.drop(1)
        if (w.isNotEmpty() && isNumber(w[0])) w = w.drop(1)
        return w
    }

    private fun contains(a: List<String>, b: List<String>): Boolean {
        if (b.size > a.size) return false
        for (i in 0..a.size - b.size) if (a.subList(i, i + b.size) == b) return true
        return false
    }

    /** A number as rule N1 writes it: `iv`, `12`, `first`. */
    private fun isNumber(w: String): Boolean =
        w.all { Chars.isAsciiDigit(it) } || (w.isNotEmpty() && w.all { it in "ivxlc" }) ||
            w in setOf("one", "two", "three", "four", "five", "first", "second", "third", "fourth", "fifth")

    private fun firstWord(title: String): String = Norm.words(title).firstOrNull() ?: ""

    /**
     * A run of three or more chapters next to each other, each holding fewer than 150 words of
     * its own, whose titles recur in the same order as later chapters of 300 words or more: the
     * entries of a table of contents (Gutenberg 35470 and 39465 under importer 0.2.0). Poems
     * numbered again in each section are short in both places and so are not taken for it.
     */
    private fun contentsAsChapters(e: Edition, own: IntArray, span: IntArray, chapterFirst: IntArray, out: MutableList<Check>) {
        val titles = e.chapters.map { Norm.words(it.title) }
        var c = 0
        while (c < e.chapters.size) {
            var end = c
            var later = c + 1
            while (end < e.chapters.size && own[end] < 150 && (end + 1 >= e.chapters.size || e.chapters[end + 1].level <= e.chapters[end].level)) {
                var k = maxOf(later, end + 1)
                while (k < e.chapters.size && !(titles[k] == titles[end] && span[k] >= 300)) k++
                if (k >= e.chapters.size) break
                later = k + 1
                end++
            }
            if (end - c >= 3) {
                out.add(Check("contents_as_chapters", c, chapterFirst[c], "${end - c} short chapters from \"${e.chapters[c].title}\" have the titles of later chapters, in order"))
                c = end
            } else {
                c++
            }
        }
    }

    private fun repeatedTitles(e: Edition, chapterFirst: IntArray, out: MutableList<Check>) {
        val parent = IntArray(e.chapters.size) { -1 }
        var top = -1
        for ((c, ch) in e.chapters.withIndex()) {
            if (ch.level == 1) top = c else parent[c] = top
        }
        val seen = HashMap<Pair<Int, List<String>>, Int>()
        for ((c, ch) in e.chapters.withIndex()) {
            val words = Norm.words(ch.title)
            // Only numbered titles: a missed division shows as its numbering starting again.
            if (strip(words).size == words.size) continue
            val key = parent[c] to words
            val before = seen[key]
            seen[key] = c
            if (before == null || before == c - 1) continue
            // A part or a book between them starts the numbering again.
            if ((before + 1 until c).any { val w = Norm.words(e.chapters[it].title); w.isNotEmpty() && w[0] in divisions && parent[it] == parent[c] }) continue
            out.add(Check("repeated_title", c, chapterFirst[c], "chapter \"${ch.title}\" has the title of chapter $before under the same parent"))
            break
        }
    }

    private fun titleVariants(title: String?): List<List<String>> {
        if (title == null) return emptyList()
        val out = arrayListOf(Norm.words(title))
        for (sep in listOf(';', ':')) {
            val i = title.indexOf(sep)
            if (i > 0) out.add(Norm.words(title.substring(0, i)))
        }
        return out.filter { it.isNotEmpty() }
    }

    /** A price or a book format: `$1.00`, `50 cents`, `16mo`, `Price 50c.`, `postpaid`. */
    internal fun isTradeLine(line: String): Boolean {
        val u = Chars.asciiUpper(line)
        if (listOf("12MO", "16MO", "18MO", "24MO", "32MO", "8VO", "4TO", "POSTPAID", "POST-PAID", "POST FREE").any { u.contains(it) }) return true
        for (i in 0 until u.length - 1) if (u[i] == '$' && Chars.isAsciiDigit(u[i + 1])) return true
        var p = u.indexOf("PRICE")
        while (p >= 0) {
            var q = p + 5
            while (q < u.length && (u[q] == ' ' || u[q] == ',' || u[q] == ':')) q++
            if (q < u.length && (Chars.isAsciiDigit(u[q]) || u[q] == '$')) return true
            p = u.indexOf("PRICE", p + 1)
        }
        val cents = u.indexOf(" CENTS")
        return cents > 0 && Chars.isAsciiDigit(u[cents - 1])
    }

    /**
     * Markup or decoration in text that is read: a bracketed note (`[Illustration`, `[Footnote`,
     * `[Transcriber`), a marker of emphasis or bold left at a word's edge (`_word`, `=word=`,
     * `*word*`), the frame of an ASCII box (`+---`, a line opening or closing with `|`), an HTML tag.
     */
    private fun hasMarkup(t: String): Boolean {
        val u = Chars.asciiUpper(t)
        if (u.contains("[ILLUSTRATION") || u.contains("[FOOTNOTE") || u.contains("[TRANSCRIBER")) return true
        if (t.contains("+--") || t.contains("<I>") || t.contains("</") || t.contains("<p>") || t.contains("<i>") || t.contains("<b>")) return true
        for (line in t.split('\n')) {
            val l = Chars.trim(line)
            if (l.length >= 2 && (l[0] == '|' || l[l.length - 1] == '|')) return true
        }
        // A marker that opens (`*bold`) and one that closes (`bold*`), of the same character; a
        // footnote's star after a word alone is not markup.
        for (m in "=*_") {
            var opens = 0
            var closes = 0
            for (i in t.indices) {
                if (t[i] != m) continue
                val before = i > 0 && Chars.isWordChar(t[i - 1].code)
                val after = i + 1 < t.length && Chars.isWordChar(t[i + 1].code)
                if (after && !before) opens++
                if (before && !after) closes++
            }
            if (opens >= 1 && closes >= 1) return true
        }
        return false
    }
}
