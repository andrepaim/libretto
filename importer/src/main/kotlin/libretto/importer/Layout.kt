package libretto.importer

/** One block as displayed: its kind, its text (markers removed), emphasis inside it, its chapter. */
internal class LBlock(val kind: String, val text: String, val emphasis: List<Span>, val chapter: Int?)

internal class LChapter(val title: String, val level: Int, val firstBlock: Int, val lastBlock: Int)

internal class Layout(val blocks: List<LBlock>, val chapters: List<LChapter>)

/**
 * Blocks and chapters of a Project Gutenberg plain text.
 *
 * The source is a sequence of hard-wrapped blocks separated by blank lines. The number of blank
 * lines before a block (its gap) carries structure: Project Gutenberg's own guidance is four blank
 * lines before a chapter heading and two after it, and most files follow that loosely.
 *
 * Chapter detection, in order:
 * 1. Every block is classed: separator, bracketed note (illustrations), production credit, "THE
 *    END", table of contents, or ordinary text. Ordinary text that is short and looks like a
 *    heading gets a heading pattern and a rank (see [Rank]).
 * 2. A heading candidate is a block with a heading pattern and enough blank lines before it,
 *    outside any table of contents. It takes the blocks right after it that read as its subtitles.
 * 3. Candidates before the end of a table of contents that precedes the first numbered heading
 *    are front matter. A candidate is kept only if real prose follows it before the next
 *    candidate, or the next candidate is of a lower rank and is kept (a book whose first chapter
 *    starts at once).
 * 4. Levels: the highest rank that contains lower-ranked headings is level 1 and the headings
 *    below it level 2; without such a rank every heading is level 1. A numbered division (BOOK,
 *    "I. A SCANDAL IN BOHEMIA") needs to contain others once, an unnumbered title twice. Only two
 *    levels exist: a third, deeper kind of heading also becomes level 2. In a collection whose
 *    works have parts, the titles rank above the parts ([worksAboveParts]).
 *
 * Bracketed notes (illustrations, footnotes), credits, a transcriber's note and the publisher's
 * matter after a final printer's imprint are `other`; the `/* ... */` transcription markup of
 * some files is removed from its line ([unmark]).
 *
 * Every test here is on explicit characters; letter case comes from [Chars].
 */
internal object Structure {
    /** Lower is higher in the hierarchy. */
    object Rank {
        /** A titled work of a collection whose own divisions are parts (see [worksAboveParts]). */
        const val WORK = -10
        const val NONE = Int.MIN_VALUE
        const val VOLUME = 0
        const val BOOK = 10
        const val PART = 20
        const val TITLE = 30 // an unnumbered title in capitals, or PREFACE, EPILOGUE...
        const val NUMBERED_TITLE = 35 // "I. A SCANDAL IN BOHEMIA", "II. The Mail"
        const val CHAPTER = 40 // CHAPTER, STAVE, LETTER
        const val NUMERAL = 50 // a bare "I", "II.", "3"
    }

    private enum class Pattern { KEYWORD, NUMBERED_TITLE, NUMERAL, NAMED, CAPITALS }

    private class Head(val pattern: Pattern, val rank: Int, val title: String)

    private enum class Cls { TEXT, SEPARATOR, BRACKET, CREDIT, END, CONTENTS }

    private class Raw(val lines: List<String>, val gap: Int) {
        /** Each line without surrounding space. */
        val trimmed: List<String> = lines.map { Chars.trim(it) }

        /** Trimmed, emphasis markers removed, spaces collapsed: what the patterns look at. */
        val clean: List<String> = trimmed.map { Gutenberg.collapse(removeMarkers(it)) }
        val allIndented: Boolean = lines.all { it.isNotEmpty() && Chars.isSpace(it[0]) }
        val maxLength: Int = trimmed.maxOf { it.length }
        var cls = Cls.TEXT
        var head: Head? = null
        var inContents = false
    }

    private val keywords = mapOf(
        "VOLUME" to Rank.VOLUME, "VOL" to Rank.VOLUME, "BOOK" to Rank.BOOK, "PART" to Rank.PART,
        "ADVENTURE" to Rank.NUMBERED_TITLE, "CHAPTER" to Rank.CHAPTER, "CHAP" to Rank.CHAPTER,
        "STAVE" to Rank.CHAPTER, "LETTER" to Rank.CHAPTER, "CANTO" to Rank.CHAPTER,
    )
    private val named = setOf(
        "PREFACE", "INTRODUCTION", "PROLOGUE", "EPILOGUE", "CONCLUSION", "APPENDIX", "AFTERWORD",
        "FOREWORD", "POSTSCRIPT", "PRELUDE", "AUTHOR'S PREFACE", "AUTHOR’S PREFACE", "INTRODUCTORY",
        "L'ENVOI", "ETYMOLOGY", "EXTRACTS",
    )
    private val endWords = setOf("THE END", "END", "FINIS", "THE END.")
    private val contentsWords = setOf("CONTENTS", "TABLE OF CONTENTS", "LIST OF ILLUSTRATIONS", "ILLUSTRATIONS", "LIST OF CHAPTERS")
    private val creditPrefixes = listOf(
        "PRODUCED BY", "E-TEXT PREPARED BY", "ETEXT PREPARED BY", "THIS EBOOK WAS PRODUCED BY", "THIS ETEXT WAS PRODUCED BY",
        "TRANSCRIBED FROM", "TRANSCRIBER'S NOTE", "TRANSCRIBER’S NOTE", "[TRANSCRIBER'S NOTE", "[TRANSCRIBER’S NOTE",
        "PRINTED IN ", "PRINTED BY ",
    )
    private val transcriberTitles = setOf("TRANSCRIBER'S NOTE", "TRANSCRIBER'S NOTES", "TRANSCRIBER’S NOTE", "TRANSCRIBER’S NOTES")

    /** Bracketed notes that are not the book's text: illustrations, footnotes, transcribers' notes. */
    private val notePrefixes = listOf(
        "[ILLUSTRATION", "[FOOTNOTE", "[TRANSCRIBER", "[NOTE", "[SIDENOTE", "[EDITOR", "[DECORATION", "[FRONTISPIECE",
        "[IMAGE", "[PICTURE", "[PLATE", "[MUSIC", "[TABLE", "[BLANK PAGE", "[COPYRIGHT",
    )

    /** The directives of the `/* ... */` transcription markup (Gutenberg 1342). */
    private val markupDirectives = setOf("NIND", "IND", "RIGHT", "LEFT", "CENTER", "CENTRE")
    private val ordinals = setOf(
        "FIRST", "SECOND", "THIRD", "FOURTH", "FIFTH", "SIXTH", "SEVENTH", "EIGHTH", "NINTH", "TENTH",
        "ELEVENTH", "TWELFTH", "THIRTEENTH", "FOURTEENTH", "FIFTEENTH", "SIXTEENTH", "SEVENTEENTH",
        "EIGHTEENTH", "NINETEENTH", "TWENTIETH",
    )
    private val numberWords = listOf(
        "ONE", "TWO", "THREE", "FOUR", "FIVE", "SIX", "SEVEN", "EIGHT", "NINE", "TEN", "ELEVEN", "TWELVE",
        "THIRTEEN", "FOURTEEN", "FIFTEEN", "SIXTEEN", "SEVENTEEN", "EIGHTEEN", "NINETEEN", "TWENTY",
        "THIRTY", "FORTY", "FIFTY", "SIXTY", "SEVENTY", "EIGHTY", "NINETY",
        "FIRST", "SECOND", "THIRD", "FOURTH", "FIFTH", "SIXTH", "SEVENTH", "EIGHTH", "NINTH", "TENTH",
        "ELEVENTH", "TWELFTH", "THIRTEENTH", "FOURTEENTH", "FIFTEENTH", "SIXTEENTH", "SEVENTEENTH",
        "EIGHTEENTH", "NINETEENTH", "TWENTIETH", "LAST", "FINAL",
    ).toSet()

    // ---- Text helpers ------------------------------------------------------------------------

    /** A single `_` is an emphasis marker; a run of two or more is a printed blank and stays. */
    private fun isMarker(s: String, i: Int): Boolean =
        s[i] == '_' && (i == 0 || s[i - 1] != '_') && (i + 1 == s.length || s[i + 1] != '_')

    private fun removeMarkers(s: String): String {
        if (s.indexOf('_') < 0) return s
        val b = StringBuilder(s.length)
        for (i in s.indices) if (!isMarker(s, i)) b.append(s[i])
        return b.toString()
    }

    /**
     * Removes emphasis markers from a block's text and records what they enclosed. Markers toggle
     * within one block; one left open is closed at the end of the block. Spaces left doubled by a
     * removed marker are collapsed, and the result is trimmed.
     */
    private fun stripEmphasis(s: String): Pair<String, List<Span>> {
        val out = StringBuilder(s.length)
        val spans = ArrayList<Span>()
        var open = -1
        for (i in s.indices) {
            val c = s[i]
            if (isMarker(s, i)) {
                if (open < 0) {
                    open = out.length
                } else {
                    if (out.length > open) spans.add(Span(open, out.length))
                    open = -1
                }
                continue
            }
            if (c == ' ' && (out.isEmpty() || out[out.length - 1] == ' ' || out[out.length - 1] == '\n')) continue
            if (c == '\n' && out.isNotEmpty() && out[out.length - 1] == ' ') out.setLength(out.length - 1)
            out.append(c)
        }
        while (out.isNotEmpty() && (out[out.length - 1] == ' ' || out[out.length - 1] == '\n')) out.setLength(out.length - 1)
        if (open >= 0 && out.length > open) spans.add(Span(open, out.length))
        val n = out.length
        val clamped = spans.map { Span(minOf(it.start, n), minOf(it.end, n)) }.filter { it.start < it.end }
        return out.toString() to clamped
    }

    /** Roman numeral value in 1..400 when [s] is one in canonical form, otherwise -1. */
    fun roman(s: String): Int {
        if (s.isEmpty() || s.length > 9) return -1
        var total = 0
        var i = 0
        while (i < s.length) {
            val v = romanDigit(s[i])
            if (v < 0) return -1
            val next = if (i + 1 < s.length) romanDigit(s[i + 1]) else -1
            if (next > v) {
                total += next - v
                i += 2
            } else {
                total += v
                i++
            }
        }
        if (total < 1 || total > 400) return -1
        return if (toRoman(total) == s) total else -1
    }

    private fun romanDigit(c: Char): Int = when (c) {
        'I' -> 1; 'V' -> 5; 'X' -> 10; 'L' -> 50; 'C' -> 100; 'D' -> 500; 'M' -> 1000
        else -> -1
    }

    private fun toRoman(n: Int): String {
        val values = intArrayOf(1000, 900, 500, 400, 100, 90, 50, 40, 10, 9, 5, 4, 1)
        val symbols = arrayOf("M", "CM", "D", "CD", "C", "XC", "L", "XL", "X", "IX", "V", "IV", "I")
        var rest = n
        val b = StringBuilder()
        for (k in values.indices) while (rest >= values[k]) {
            b.append(symbols[k])
            rest -= values[k]
        }
        return b.toString()
    }

    private fun isArabic(s: String): Boolean = s.isNotEmpty() && s.length <= 3 && s.all { Chars.isAsciiDigit(it) } && s[0] != '0'

    private fun isNumberWord(s: String): Boolean {
        if (s in numberWords) return true
        val dash = s.indexOf('-')
        return dash > 0 && s.substring(0, dash) in numberWords && s.substring(dash + 1) in numberWords
    }

    /** Ends a number in a heading: end of line, space or punctuation. */
    private fun endsNumber(s: String, i: Int): Boolean =
        i >= s.length || s[i] == ' ' || s[i] == '.' || s[i] == ':' || s[i] == '-' || s[i] == ',' || s[i] == ')' || s[i] == '—'

    private fun asciiRun(u: String, from: Int, allowDash: Boolean): Int {
        var i = from
        while (i < u.length && (Chars.isAsciiUpper(u[i]) || Chars.isAsciiDigit(u[i]) ||
                (allowDash && u[i] == '-' && i + 1 < u.length && Chars.isAsciiUpper(u[i + 1])))
        ) i++
        return i
    }

    /** `CHAPTER I.`, `Book the First--Recalled to Life`, `Letter 1`, `STAVE ONE`. */
    private fun keywordRank(line: String): Int {
        val u = Chars.asciiUpper(line)
        var i = 0
        while (i < u.length && Chars.isAsciiUpper(u[i])) i++
        val rank = keywords[u.substring(0, i)] ?: return -1
        if (i < u.length && u[i] == '.') i++
        if (i >= u.length || u[i] != ' ') return -1
        while (i < u.length && u[i] == ' ') i++
        var end = asciiRun(u, i, allowDash = false)
        var token = u.substring(i, end)
        if (token == "THE") {
            i = end
            while (i < u.length && u[i] == ' ') i++
            end = asciiRun(u, i, allowDash = false)
            token = u.substring(i, end)
            if (token !in numberWords) return -1
        } else if (!(isArabic(token) || roman(token) > 0)) {
            end = asciiRun(u, i, allowDash = true)
            token = u.substring(i, end)
            if (!isNumberWord(token)) return -1
        }
        return if (endsNumber(u, end)) rank else -1
    }

    private fun isNumeral(s: String): Boolean = isArabic(s) || roman(s) > 0

    /** Letters of [s] by case: (upper, lower). */
    private fun caseCounts(s: String): IntArray {
        val counts = IntArray(2)
        var i = 0
        while (i < s.length) {
            val c = Chars.codeAt(s, i)
            if (Chars.isUpper(c)) counts[0]++ else if (Chars.isLower(c)) counts[1]++
            i += Chars.charCount(c)
        }
        return counts
    }

    private fun isCapitals(s: String): Boolean {
        val c = caseCounts(s)
        return c[0] >= 2 && c[1] == 0
    }

    /** Most longer words start with a capital: "Down the Rabbit-Hole", "Mr. Bennet Visits". */
    private fun isTitleCase(s: String): Boolean {
        var long = 0
        var capital = 0
        var words = 0
        for (w in s.split(' ')) {
            if (w.isEmpty()) continue
            words++
            var letters = 0
            var first = -1
            var i = 0
            while (i < w.length) {
                val c = Chars.codeAt(w, i)
                if (Chars.isLetter(c)) {
                    if (first < 0) first = c
                    letters++
                }
                i += Chars.charCount(c)
            }
            if (letters >= 4) {
                long++
                if (first >= 0 && Chars.isUpper(first)) capital++
            }
        }
        return words in 1..12 && long > 0 && capital * 2 >= long + 1
    }

    private fun lastChar(s: String): Char = if (s.isEmpty()) ' ' else s[s.length - 1]

    private fun headingShaped(r: Raw, maxLines: Int): Boolean =
        r.clean.size <= maxLines && r.clean.all { it.length in 1..60 } && lastChar(r.clean.last()) != ',' && lastChar(r.clean.last()) != ';'

    private fun headOf(r: Raw): Head? {
        if (r.cls != Cls.TEXT || r.trimmed[0].startsWith("[")) return null
        if (!headingShaped(r, 3)) return null
        val first = r.clean[0]
        val title = r.clean.joinToString(" ")
        if (keywordRank(first) >= 0) return Head(Pattern.KEYWORD, keywordRank(first), title)
        // "I", "II.", "12", or "I. A SCANDAL IN BOHEMIA".
        var i = 0
        while (i < first.length && (Chars.isAsciiUpper(first[i]) || Chars.isAsciiDigit(first[i]))) i++
        val number = first.substring(0, i)
        if (isNumeral(number)) {
            val rest = first.substring(i)
            if (r.clean.size == 1 && (rest.isEmpty() || rest == ".")) return Head(Pattern.NUMERAL, Rank.NUMERAL, title)
            if (rest.startsWith(". ") && rest.length > 2) {
                val c = Chars.codeAt(rest, 2)
                if (Chars.isUpper(c) || rest[2] == '"' || rest[2] == '“') return Head(Pattern.NUMBERED_TITLE, Rank.NUMBERED_TITLE, title)
            }
        }
        val u = Chars.asciiUpper(first)
        val bare = if (u.endsWith(".")) u.substring(0, u.length - 1) else u
        if (r.clean.size == 1 && bare in named) return Head(Pattern.NAMED, Rank.TITLE, title)
        // "FIRST NIGHT", "SECOND NIGHT": an ordinal and one word, in capitals, numbers a division.
        val space = first.indexOf(' ')
        if (r.clean.size == 1 && space > 0 && first.indexOf(' ', space + 1) < 0 && isCapitals(first) && first.substring(0, space) in ordinals) {
            return Head(Pattern.NUMERAL, Rank.CHAPTER, title)
        }
        if (r.clean.all { isCapitals(it) }) return Head(Pattern.CAPITALS, Rank.TITLE, title)
        return null
    }

    /** An illustration whose caption carries the chapter heading: `[Illustration: ...` / `Chapter I.]`. */
    private fun headInBracket(r: Raw): Head? {
        if (r.cls != Cls.BRACKET || !Chars.asciiUpper(r.clean[0]).startsWith("[ILLUSTRATION")) return null
        for (line in r.clean) {
            var s = line
            while (s.endsWith("]")) s = s.substring(0, s.length - 1)
            if (Chars.asciiUpper(s).startsWith("[ILLUSTRATION:")) s = Chars.trim(s.substring("[ILLUSTRATION:".length))
            if (s.isNotEmpty() && s.length <= 60 && keywordRank(s) >= 0) return Head(Pattern.KEYWORD, keywordRank(s), s)
        }
        return null
    }

    private fun isSeparator(line: String): Boolean {
        var marks = 0
        for (c in line) {
            when (c) {
                '*', '-', '=', '~', '.', '#', '+', '·', '•', '_' -> marks++
                ' ' -> {}
                else -> return false
            }
        }
        return marks >= 3
    }

    /** A contents line: an entry, two or more spaces, then a page number; or a lone `PAGE`. */
    private fun isTableLine(trimmed: String): Boolean {
        val u = Chars.asciiUpper(trimmed)
        if (u == "PAGE" || u == "PAGES") return true
        val end = trimmed.length
        var start = end
        while (start > 0 && (Chars.isAsciiDigit(trimmed[start - 1]) || trimmed[start - 1] in "ivxlcdmIVXLCDM")) start--
        if (start == end || start < 3 || trimmed[start - 1] != ' ' || trimmed[start - 2] != ' ') return false
        val page = trimmed.substring(start, end)
        return (page.length <= 4 && page.all { Chars.isAsciiDigit(it) }) || roman(Chars.asciiUpper(page)) > 0
    }

    private fun isContentsTitle(r: Raw): Boolean {
        var u = Chars.asciiUpper(r.clean[0])
        if (u.endsWith(".") || u.endsWith(":")) u = u.substring(0, u.length - 1)
        return u in contentsWords
    }

    private fun bracketDepth(r: Raw): Int {
        var depth = 0
        for (line in r.trimmed) for (c in line) {
            if (c == '[') depth++ else if (c == ']') depth--
        }
        return depth
    }

    // ---- Raw blocks ----------------------------------------------------------------------------

    /**
     * A line of the `/* ... */` transcription markup without its markers and directive
     * (`/* NIND “My dear friend, */` is `“My dear friend,`), keeping its indentation; a line of
     * markers alone becomes blank.
     */
    private fun unmark(line: String): String {
        val t = Chars.trim(line)
        if (t == "/*" || t == "*/") return ""
        if (t.length < 4 || !t.startsWith("/*") || !t.endsWith("*/")) return line
        var inner = Chars.trim(t.substring(2, t.length - 2))
        val space = inner.indexOf(' ')
        if (space > 0 && inner.substring(0, space) in markupDirectives) inner = Chars.trim(inner.substring(space + 1))
        return if (inner.isEmpty()) "" else line.substring(0, Chars.leadingSpaces(line)) + inner
    }

    private fun rawBlocks(source: List<String>): List<Raw> {
        val lines = source.map { unmark(it) }
        val blocks = ArrayList<Raw>()
        var gap = 0
        var current = ArrayList<String>()
        for (line in lines) {
            if (Chars.trim(line).isEmpty()) {
                if (current.isNotEmpty()) {
                    blocks.add(Raw(current, gap))
                    current = ArrayList()
                    gap = 0
                }
                gap++
            } else {
                current.add(line)
            }
        }
        if (current.isNotEmpty()) blocks.add(Raw(current, gap))
        return mergeBrackets(blocks)
    }

    /** A bracketed note that runs over blank lines (`[Illustration:` ... `]`) becomes one block. */
    private fun mergeBrackets(blocks: List<Raw>): List<Raw> {
        val out = ArrayList<Raw>()
        var i = 0
        while (i < blocks.size) {
            val b = blocks[i]
            if (b.trimmed[0].startsWith("[")) {
                var depth = bracketDepth(b)
                var j = i + 1
                while (depth > 0 && j < blocks.size && j - i <= 12) {
                    depth += bracketDepth(blocks[j])
                    j++
                }
                if (depth == 0 && j > i + 1) {
                    val lines = ArrayList<String>()
                    for (k in i until j) lines.addAll(blocks[k].lines)
                    out.add(Raw(lines, b.gap))
                    i = j
                    continue
                }
            }
            out.add(b)
            i++
        }
        return out
    }

    /** A bracketed note (`[Illustration: ...]`, `[Footnote 1: ...]`, `[1] ...`), not text of the book. */
    private fun isNote(r: Raw): Boolean {
        val u = Chars.asciiUpper(r.clean[0])
        if (notePrefixes.any { u.startsWith(it) }) return true
        // A footnote's body under its mark: "[1] The author...", "[A] ...".
        val close = u.indexOf(']')
        return close in 2..4 && (1 until close).all { Chars.isAsciiDigit(u[it]) || Chars.isAsciiUpper(u[it]) }
    }

    private fun isTranscriberTitle(r: Raw): Boolean {
        if (r.clean.size != 1) return false
        var u = Chars.asciiUpper(r.clean[0])
        if (u.endsWith(":") || u.endsWith(".")) u = u.substring(0, u.length - 1)
        return u in transcriberTitles
    }

    private fun classify(blocks: List<Raw>) {
        for (r in blocks) {
            val u = Chars.asciiUpper(r.clean[0])
            r.cls = when {
                r.trimmed.all { isSeparator(it) } -> Cls.SEPARATOR
                r.trimmed[0].startsWith("[") && isNote(r) -> Cls.BRACKET
                creditPrefixes.any { u.startsWith(it) } -> Cls.CREDIT
                r.clean.size == 1 && u in endWords -> Cls.END
                isContentsTitle(r) -> Cls.CONTENTS
                r.trimmed.all { isTableLine(it) } -> Cls.CONTENTS
                else -> Cls.TEXT
            }
        }
        // A contents title takes the blocks after it while they follow closely (two blank lines
        // at most) and are not prose.
        var i = 0
        while (i < blocks.size) {
            if (blocks[i].cls == Cls.CONTENTS && isContentsTitle(blocks[i])) {
                blocks[i].inContents = true
                var j = i + 1
                while (j < blocks.size && blocks[j].gap <= 2 && blocks[j].cls != Cls.SEPARATOR && !isProse(blocks[j])) {
                    blocks[j].inContents = true
                    blocks[j].cls = Cls.CONTENTS
                    j++
                }
                i = j
            } else {
                if (blocks[i].cls == Cls.CONTENTS) blocks[i].inContents = true
                i++
            }
        }
        // A transcriber's note under its own title takes the blocks that follow it closely.
        i = 0
        while (i < blocks.size) {
            if (blocks[i].cls == Cls.CREDIT && isTranscriberTitle(blocks[i])) {
                var j = i + 1
                while (j < blocks.size && blocks[j].gap <= 2) blocks[j++].cls = Cls.CREDIT
                i = j
            } else {
                i++
            }
        }
        // A printer's imprint followed by no prose ends the book: what follows it (a publisher's
        // list of other titles) is not the book's text either.
        val imprint = blocks.indexOfLast { it.cls == Cls.CREDIT && Chars.asciiUpper(it.clean[0]).startsWith("PRINTED ") }
        if (imprint >= 0 && (imprint + 1 until blocks.size).none { blocks[it].cls == Cls.TEXT && isProse(blocks[it]) }) {
            for (k in imprint + 1 until blocks.size) if (blocks[k].cls == Cls.TEXT) blocks[k].cls = Cls.CREDIT
        }
        for (r in blocks) r.head = if (r.inContents) null else headOf(r) ?: headInBracket(r)
    }

    /**
     * Wrapped prose: two or more lines, each long, and each line break where the next word would
     * not have fitted. A contents line or a heading never looks like this.
     */
    private fun isWrapped(r: Raw): Boolean {
        if (r.trimmed.size < 2 || r.maxLength < 50) return false
        for (k in 0 until r.trimmed.size - 1) {
            val next = r.trimmed[k + 1]
            var w = 0
            while (w < next.length && next[w] != ' ') w++
            if (r.trimmed[k].length + 1 + w <= r.maxLength) return false
        }
        return true
    }

    private fun isProse(r: Raw): Boolean = isWrapped(r) || (r.trimmed.size == 1 && r.maxLength > 60 && !isTableLine(r.trimmed[0]))

    private fun isVerse(r: Raw): Boolean {
        if (r.trimmed.size < 2 || isWrapped(r)) return false
        if (r.allIndented) return true
        return r.trimmed.size >= 3 && r.maxLength <= 55
    }

    /** Real text: enough of it to be the start of a chapter rather than a title page. */
    private fun isSubstantial(r: Raw): Boolean =
        r.cls == Cls.TEXT && r.head == null && (r.trimmed.size >= 2 || r.maxLength >= 60)

    private fun minGap(h: Head): Int = when (h.pattern) {
        Pattern.KEYWORD -> 1
        Pattern.NUMBERED_TITLE, Pattern.NUMERAL -> 2
        Pattern.NAMED, Pattern.CAPITALS -> 3
    }

    /** Whether [r] can be a subtitle of a heading with [head]. */
    private fun isSubtitle(head: Head, r: Raw): Boolean {
        if (r.cls != Cls.TEXT || r.gap > 2) return false
        val h = r.head
        if (h != null && h.pattern != Pattern.CAPITALS && h.pattern != Pattern.NAMED) return false
        if (!headingShaped(r, 3)) return false
        // Capitals, but not a letter's salutation ("DEAR SIR, PYOTR IVANITCH!").
        if (r.clean.all { isCapitals(it) }) {
            val last = lastChar(r.clean.last())
            return r.clean.none { it.contains(", ") } && last != '!' && last != '?'
        }
        // A mixed-case name for a numbered chapter: "CHAPTER I." then "Down the Rabbit-Hole". Not a
        // quotation, a date line or an address ("St. Petersburgh, Dec. 11th", "To Mrs. Saville, England").
        val line = r.clean[0]
        return (head.pattern == Pattern.KEYWORD || head.pattern == Pattern.NAMED) && r.clean.size == 1 &&
            !line.startsWith("\"") && !line.startsWith("“") && !line.contains("...") &&
            line.indexOf(',') < 0 && line.none { Chars.isAsciiDigit(it) } && isTitleCase(line)
    }

    private class Candidate(val first: Int, val end: Int, var head: Head, val title: String)

    /** A title without the footnote marks in it: `NOTES FROM UNDERGROUND[1]`. */
    private fun withoutNoteMarks(title: String): String {
        if (title.indexOf('[') < 0) return title
        val b = StringBuilder(title.length)
        var i = 0
        while (i < title.length) {
            if (title[i] == '[') {
                var j = i + 1
                while (j < title.length && j - i <= 4 && (Chars.isAsciiDigit(title[j]) || title[j] == '*')) j++
                if (j > i + 1 && j < title.length && title[j] == ']') {
                    i = j + 1
                    continue
                }
            }
            b.append(title[i++])
        }
        return Gutenberg.collapse(b.toString())
    }

    /**
     * In a collection, a work can be divided into parts (Gutenberg 36034: NOTES FROM UNDERGROUND,
     * then PART I and PART II, then the next story), although a part normally ranks above an
     * unnumbered title. When a title in capitals is followed at once by a PART (or a BOOK or a
     * VOLUME), and at least two such divisions follow before the next title, the titles of the
     * book are works above its parts. A novel whose parts hold titled chapters has a title
     * between its first two parts, so it is not taken for a collection.
     */
    private fun worksAboveParts(candidates: List<Candidate>) {
        var found = false
        for (c in 0 until candidates.size - 1) {
            val a = candidates[c]
            if (a.head.pattern != Pattern.CAPITALS || candidates[c + 1].head.rank > Rank.PART || a.end != candidates[c + 1].first) continue
            var parts = 0
            var n = c + 1
            while (n < candidates.size && candidates[n].head.rank != Rank.TITLE) {
                if (candidates[n].head.rank <= Rank.PART) parts++
                n++
            }
            if (parts >= 2) found = true
        }
        if (!found) return
        for (cand in candidates) if (cand.head.rank == Rank.TITLE) cand.head = Head(cand.head.pattern, Rank.WORK, cand.head.title)
    }

    private fun joinTitle(a: String, b: String): String {
        val last = lastChar(a)
        return if (last == '.' || last == ':' || last == ';' || last == '!' || last == '?' || last == '-' || last == '—') "$a $b" else "$a. $b"
    }

    fun build(lines: List<String>): Layout {
        val raws = rawBlocks(lines)
        classify(raws)

        // Front matter: up to the last contents table before the first numbered heading.
        var firstNumbered = raws.size
        for ((k, r) in raws.withIndex()) {
            val h = r.head ?: continue
            if (h.pattern != Pattern.CAPITALS && h.pattern != Pattern.NAMED && r.gap >= minGap(h)) {
                firstNumbered = k
                break
            }
        }
        var frontEnd = -1
        for (k in 0 until firstNumbered) if (raws[k].inContents) frontEnd = k

        // Candidates and their subtitles.
        val candidates = ArrayList<Candidate>()
        var k = frontEnd + 1
        while (k < raws.size) {
            val h = raws[k].head
            if (h == null || raws[k].gap < minGap(h)) {
                k++
                continue
            }
            var end = k + 1
            var title = h.title
            while (end < raws.size && end - k <= 3 && isSubtitle(h, raws[end])) {
                if (h.pattern == Pattern.KEYWORD || h.pattern == Pattern.NAMED) title = joinTitle(title, raws[end].clean.joinToString(" "))
                end++
            }
            candidates.add(Candidate(k, end, h, withoutNoteMarks(title)))
            k = end
        }
        worksAboveParts(candidates)

        // Keep a candidate when prose follows it, or when a kept lower-ranked heading follows at once.
        val kept = BooleanArray(candidates.size)
        for (c in candidates.indices.reversed()) {
            val cand = candidates[c]
            val nextFirst = if (c + 1 < candidates.size) candidates[c + 1].first else raws.size
            var prose = false
            for (b in cand.end until nextFirst) if (isSubstantial(raws[b])) {
                prose = true
                break
            }
            kept[c] = prose || (c + 1 < candidates.size && kept[c + 1] && candidates[c + 1].head.rank > cand.head.rank && cand.end == nextFirst)
        }
        val heads = candidates.filterIndexed { c, _ -> kept[c] }

        // Levels.
        val ranks = heads.map { it.head.rank }.distinct().sorted()
        var parentRank = Rank.NONE
        for (rank in ranks) {
            var containers = 0
            for ((h, cand) in heads.withIndex()) {
                if (cand.head.rank != rank) continue
                var n = h + 1
                while (n < heads.size && heads[n].head.rank > rank) n++
                if (n > h + 1) containers++
            }
            // Numbered divisions (BOOK, PART, "I. A SCANDAL IN BOHEMIA") are made to hold others,
            // so one that does is enough. An unnumbered title (EXTRACTS before Moby-Dick's first
            // chapter, a PREFACE) must do so at least twice.
            val numbered = rank == Rank.WORK ||
                heads.all { it.head.rank != rank || it.head.pattern == Pattern.KEYWORD || it.head.pattern == Pattern.NUMBERED_TITLE }
            if (containers >= 2 || (containers >= 1 && numbered)) {
                parentRank = rank
                break
            }
        }
        val levels = IntArray(heads.size)
        var seenParent = false
        for ((h, cand) in heads.withIndex()) {
            if (parentRank == Rank.NONE || cand.head.rank <= parentRank) {
                levels[h] = 1
                seenParent = seenParent || cand.head.rank <= parentRank
            } else {
                levels[h] = if (seenParent) 2 else 1
            }
        }

        // Chapter ranges in blocks.
        val chapters = ArrayList<LChapter>()
        for ((h, cand) in heads.withIndex()) {
            var n = h + 1
            while (n < heads.size && !(levels[n] <= levels[h])) n++
            val last = if (n < heads.size) heads[n].first - 1 else raws.size - 1
            chapters.add(LChapter(cand.title, levels[h], cand.first, last))
        }
        val chapterOf = arrayOfNulls<Int>(raws.size)
        for ((c, ch) in chapters.withIndex()) for (b in ch.firstBlock..ch.lastBlock) chapterOf[b] = c

        // Kinds and display text.
        val headingBlocks = BooleanArray(raws.size)
        for (cand in heads) for (b in cand.first until cand.end) headingBlocks[b] = raws[b].cls == Cls.TEXT
        val firstChapterBlock = heads.firstOrNull()?.first ?: raws.size
        val out = ArrayList<LBlock>(raws.size)
        for ((b, r) in raws.withIndex()) {
            val kind = when {
                headingBlocks[b] -> "heading"
                r.cls != Cls.TEXT -> "other"
                b < firstChapterBlock && r.head != null -> "heading"
                isVerse(r) -> "verse"
                else -> "paragraph"
            }
            val joined = if (kind == "paragraph") {
                Gutenberg.collapse(r.trimmed.joinToString(" "))
            } else {
                r.trimmed.joinToString("\n") { Gutenberg.collapse(it) }
            }
            val stripped = stripEmphasis(joined)
            // A block made of nothing but markers keeps them rather than vanishing.
            val (text, emphasis) = if (stripped.first.isEmpty()) joined to emptyList() else stripped
            out.add(LBlock(kind, text, emphasis, chapterOf[b]))
        }
        return Layout(out, chapters)
    }
}
