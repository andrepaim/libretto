package libretto.importer

/** One block as displayed: its kind, its text (markers removed), emphasis inside it, its chapter. */
internal class LBlock(val kind: String, val text: String, val emphasis: List<Span>, val chapter: Int?)

internal class LChapter(val title: String, val level: Int, val firstBlock: Int, val lastBlock: Int)

/**
 * The layout of a book. [contentsBlocks] are the blocks of its tables of contents and
 * [contentsEntries] how many entries they list, [matchedEntries] how many of those were found
 * again as headings in the body; [backMatter] the first block of the publisher's matter at the
 * end, or -1. These are for [Checks].
 */
internal class Layout(
    val blocks: List<LBlock>,
    val chapters: List<LChapter>,
    val contentsBlocks: Int = 0,
    val contentsEntries: Int = 0,
    val matchedEntries: Int = 0,
    val backMatter: Int = -1,
)

/**
 * Blocks and chapters of a Project Gutenberg plain text.
 *
 * The source is a sequence of hard-wrapped blocks separated by blank lines. The number of blank
 * lines before a block (its gap) carries structure: Project Gutenberg's own guidance is four blank
 * lines before a chapter heading and two after it, and most files follow that loosely. A
 * separator (`* * *`) just before a heading counts towards its gap.
 *
 * Chapter detection, in order:
 * 1. Every block is classed: separator, bracketed note (illustrations), production credit, "THE
 *    END", table of contents, publisher's matter, or ordinary text. Ordinary text that is short
 *    and looks like a heading gets a heading pattern and a rank (see [Rank]).
 * 2. A table of contents is its title and the blocks after it that read as entries: lines with a
 *    page number, lists of numbered titles, a synopsis ending in a page number, an indented
 *    description under an entry, and a heading followed by such entries.
 * 3. A heading candidate is a block with a heading pattern and enough blank lines before it,
 *    outside any table of contents. A title in mixed case ("Tip Manufactures a Pumpkinhead")
 *    needs four blank lines, and when the book has a table of contents, it must be one of its
 *    entries (or, with two blank lines, it is a heading only when it is). A bare chapter number
 *    with one blank line is a heading when it continues the sequence of numbers around it. A
 *    candidate takes the blocks right after it that read as its subtitles.
 * 4. Candidates before the end of the tables of contents that precede the first numbered
 *    heading are front matter, and so is the book's own title (from the header's `Title:`)
 *    when no text of its own follows it. A candidate is kept only if real text follows it before
 *    the next candidate, or a kept heading lower in the hierarchy follows with nothing between
 *    (a book whose first chapter starts at once). A numbered heading followed at once by a
 *    heading numbered one ranks above it. A heading kept only because one follows it, that in
 *    the end contains none, is not a chapter.
 * 5. Levels: the highest rank that contains lower-ranked headings is level 1 and the headings
 *    below it level 2; without such a rank every heading is level 1. A numbered division (BOOK,
 *    "I. A SCANDAL IN BOHEMIA") needs to contain others once, an unnumbered title twice, or once
 *    when what it contains is numbered from one and another title of its rank follows. Only two
 *    levels exist: a third, deeper kind of heading also becomes level 2. In a collection whose
 *    works have parts, the titles rank above the parts ([worksAboveParts]).
 *
 * Bracketed notes (illustrations, footnotes), credits, a transcriber's note, the publisher's
 * matter at either end (a series notice, "BY THE SAME AUTHOR", everything after the last "THE
 * END" or after a final printer's imprint) and a volume's title page repeated in the body are
 * `other`. The `/* ... */` transcription markup of some files is removed from its line
 * ([unmark]), and so are the frame of a box drawn in ASCII, asterisks around a whole line
 * (`*THE CENCI*`) and bold markers (`=bold=`, recorded as emphasis).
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
        const val TITLE = 30 // an unnumbered title, in capitals or in mixed case

        /** PREFACE, PROLOGUE, EPILOGUE...: beside the chapters, or inside a work of a collection (*THE BORGIAS* / PROLOGUE). */
        const val NAMED = 32
        const val NUMBERED_TITLE = 35 // "I. A SCANDAL IN BOHEMIA", "II. The Mail"
        const val CHAPTER = 40 // CHAPTER, STAVE, LETTER
        const val NUMERAL = 50 // a bare "I", "II.", "3"
    }

    private enum class Pattern { KEYWORD, NUMBERED_TITLE, NUMERAL, NAMED, CAPITALS, TITLED }

    /**
     * A heading pattern. [number] is the heading's number when it has one (`CHAPTER IV` is 4,
     * `SKETCH FIRST` 1), otherwise -1; [style] tells numbers written alike from others (roman or
     * arabic, with or without a full stop) for the sequence of bare numerals.
     */
    private class Head(val pattern: Pattern, val rank: Int, val title: String, val number: Int = -1, val style: String = "") {
        fun withRank(r: Int) = Head(pattern, r, title, number, style)
        val numbered: Boolean get() = pattern == Pattern.KEYWORD || pattern == Pattern.NUMBERED_TITLE || pattern == Pattern.NUMERAL
    }

    private enum class Cls { TEXT, SEPARATOR, BRACKET, CREDIT, END, CONTENTS, BACK }

    private class Raw(val lines: List<String>, val gap: Int) {
        /** Each line without surrounding space. */
        val trimmed: List<String> = lines.map { Chars.trim(it) }

        /** Trimmed, emphasis and bold markers removed, spaces collapsed: what the patterns look at. */
        val clean: List<String> = trimmed.map { Gutenberg.collapse(removeMarkers(it)) }
        val allIndented: Boolean = lines.all { it.isNotEmpty() && Chars.isSpace(it[0]) }
        val maxLength: Int = trimmed.maxOf { it.length }
        val words: Int = clean.sumOf { wordCount(it) }
        var cls = Cls.TEXT
        var head: Head? = null
        var inContents = false

        /** The blank lines before it, with those of a separator just before it when it is set apart from it too. */
        var spacing = gap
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

    /** Headings that open a publisher's list of books, wherever they stand. */
    private val publisherTitles = listOf(
        "BY THE SAME AUTHOR", "BY THE SAME WRITER", "BOOKS BY ", "WORKS BY ", "NOVELS BY ", "ALSO BY ", "OTHER BOOKS BY",
        "ADVERTISEMENTS", "CATALOGUE OF ", "NEW BOOKS", "NEW NOVELS", "PUBLISHER'S ANNOUNCEMENT", "PUBLISHERS' ANNOUNCEMENT",
    )

    /** Back matter that is not read as the book: a list of errors, an e-text editor's bookmarks (Gutenberg 3555). */
    private val backTitles = setOf("ERRATA", "CORRIGENDA", "ETEXT EDITOR'S BOOKMARKS", "ETEXT EDITOR’S BOOKMARKS")

    /**
     * Words that make a heading in capitals publisher's matter when a price or a book format
     * follows it: THE AUTONYM LIBRARY. (An ADVERTISEMENT alone is also the old name of a preface.)
     */
    private val seriesWords = setOf("LIBRARY", "SERIES", "BOOKS", "ADVERTISEMENT")

    /** Bracketed notes that are not the book's text: illustrations, footnotes, transcribers' notes. */
    private val notePrefixes = listOf(
        "[ILLUSTRATION", "[FOOTNOTE", "[TRANSCRIBER", "[NOTE", "[SIDENOTE", "[EDITOR", "[DECORATION", "[FRONTISPIECE",
        "[IMAGE", "[PICTURE", "[PLATE", "[MUSIC", "[TABLE", "[BLANK PAGE", "[COPYRIGHT",
    )

    /** The directives of the `/* ... */` transcription markup (Gutenberg 1342). */
    private val markupDirectives = setOf("NIND", "IND", "RIGHT", "LEFT", "CENTER", "CENTRE")
    private val ordinalValues = listOf(
        "FIRST", "SECOND", "THIRD", "FOURTH", "FIFTH", "SIXTH", "SEVENTH", "EIGHTH", "NINTH", "TENTH",
        "ELEVENTH", "TWELFTH", "THIRTEENTH", "FOURTEENTH", "FIFTEENTH", "SIXTEENTH", "SEVENTEENTH",
        "EIGHTEENTH", "NINETEENTH", "TWENTIETH",
    )
    private val ordinals = ordinalValues.toSet()
    private val cardinalValues = listOf(
        "ONE", "TWO", "THREE", "FOUR", "FIVE", "SIX", "SEVEN", "EIGHT", "NINE", "TEN", "ELEVEN", "TWELVE",
        "THIRTEEN", "FOURTEEN", "FIFTEEN", "SIXTEEN", "SEVENTEEN", "EIGHTEEN", "NINETEEN", "TWENTY",
    )
    private val numberWords = (
        cardinalValues + listOf("THIRTY", "FORTY", "FIFTY", "SIXTY", "SEVENTY", "EIGHTY", "NINETY") + ordinalValues + listOf("LAST", "FINAL")
        ).toSet()

    // ---- Text helpers ------------------------------------------------------------------------

    /** A single `_` is an emphasis marker; a run of two or more is a printed blank and stays. */
    private fun isMarker(s: String, i: Int): Boolean =
        s[i] == '_' && (i == 0 || s[i - 1] != '_') && (i + 1 == s.length || s[i + 1] != '_')

    private fun isWordCharAt(s: String, i: Int): Boolean = i in s.indices && Chars.isWordChar(Chars.codeAt(s, i))

    private fun isBlankAt(s: String, i: Int): Boolean = i !in s.indices || s[i] == ' ' || s[i] == '\n'

    /**
     * The positions of the bold markers in [s]: a `=` with no letter or digit before it and
     * something other than space after it opens, a `=` with something other than space before it
     * and no letter or digit after it closes the stretch it opened (`=4. Scots.=`). A `=` that
     * pairs with none, or stands in a run (`==`) or between letters (`vid=Oz3E2`), is text.
     */
    private fun boldMarkers(s: String): BooleanArray {
        val marks = BooleanArray(s.length)
        var open = -1
        for (i in s.indices) {
            if (s[i] != '=' || (i > 0 && s[i - 1] == '=') || (i + 1 < s.length && s[i + 1] == '=')) continue
            val canOpen = !isWordCharAt(s, i - 1) && !isBlankAt(s, i + 1)
            val canClose = !isBlankAt(s, i - 1) && !isWordCharAt(s, i + 1) && i > 0
            if (open >= 0 && canClose) {
                marks[open] = true
                marks[i] = true
                open = -1
            } else if (canOpen) {
                open = i
            }
        }
        return marks
    }

    private fun removeMarkers(s: String): String {
        if (s.indexOf('_') < 0 && s.indexOf('=') < 0) return s
        val bold = boldMarkers(s)
        val b = StringBuilder(s.length)
        for (i in s.indices) if (!isMarker(s, i) && !bold[i]) b.append(s[i])
        return b.toString()
    }

    /** Words of a line, counted as runs of letters and digits. */
    private fun wordCount(s: String): Int {
        var n = 0
        var inWord = false
        var i = 0
        while (i < s.length) {
            val c = Chars.codeAt(s, i)
            val w = Chars.isWordChar(c)
            if (w && !inWord) n++
            inWord = w
            i += Chars.charCount(c)
        }
        return n
    }

    /**
     * Removes emphasis and bold markers from a block's text and records what they enclosed.
     * Emphasis markers toggle within one block; one left open is closed at the end of the
     * block. Spaces left doubled by a removed marker are collapsed, and the result is trimmed.
     */
    private fun stripEmphasis(s: String): Pair<String, List<Span>> {
        val bold = boldMarkers(s)
        val out = StringBuilder(s.length)
        val spans = ArrayList<Span>()
        var open = -1
        var openBold = -1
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
            if (bold[i]) {
                if (openBold < 0) {
                    openBold = out.length
                } else {
                    if (out.length > openBold) spans.add(Span(openBold, out.length))
                    openBold = -1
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
            .sortedWith(compareBy<Span>({ it.start }, { it.end })).distinct()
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

    private fun arabic(s: String): Int {
        var v = 0
        for (c in s) v = v * 10 + (c - '0')
        return v
    }

    /** The value of a numeral or a number word (`IV`, `12`, `FIRST`, `TWENTY-ONE`), or -1. */
    private fun numberValue(s: String): Int {
        if (isArabic(s)) return arabic(s)
        val r = roman(s)
        if (r > 0) return r
        val o = ordinalValues.indexOf(s)
        if (o >= 0) return o + 1
        val c = cardinalValues.indexOf(s)
        if (c >= 0) return c + 1
        val dash = s.indexOf('-')
        if (dash > 0 && isNumberWord(s)) return 20 + maxOf(0, numberValue(s.substring(dash + 1)))
        return if (s in numberWords) 0 else -1
    }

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

    /** `CHAPTER I.`, `Book the First--Recalled to Life`, `Letter 1`, `STAVE ONE`: its rank and number, or null. */
    private fun keyword(line: String): Pair<Int, Int>? {
        val u = Chars.asciiUpper(line)
        var i = 0
        while (i < u.length && Chars.isAsciiUpper(u[i])) i++
        val rank = keywords[u.substring(0, i)] ?: return null
        if (i < u.length && u[i] == '.') i++
        if (i >= u.length || u[i] != ' ') return null
        while (i < u.length && u[i] == ' ') i++
        var end = asciiRun(u, i, allowDash = false)
        var token = u.substring(i, end)
        if (token == "THE") {
            i = end
            while (i < u.length && u[i] == ' ') i++
            end = asciiRun(u, i, allowDash = false)
            token = u.substring(i, end)
            if (token !in numberWords) return null
        } else if (!(isArabic(token) || roman(token) > 0)) {
            end = asciiRun(u, i, allowDash = true)
            token = u.substring(i, end)
            if (!isNumberWord(token)) return null
        }
        return if (endsNumber(u, end)) rank to numberValue(token) else null
    }

    private fun keywordRank(line: String): Int = keyword(line)?.first ?: -1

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

    /** The first letter of [s], skipping opening quotation marks, is a capital. */
    private fun startsWithCapital(s: String): Boolean {
        var i = 0
        while (i < s.length && (s[i] == '"' || s[i] == '“' || s[i] == '‘' || s[i] == '\'')) i++
        return i < s.length && Chars.isUpper(Chars.codeAt(s, i))
    }

    /**
     * A number and a title on one line: `I. A SCANDAL IN BOHEMIA`, `IV: The Girl`, `I—TOULON`,
     * `I.--The Broken Window.`, and with arabic numbers also `1 Paths of Intrigue`. Returns the
     * number's value, or -1.
     */
    private fun numberedTitle(first: String): Int {
        var i = 0
        while (i < first.length && (Chars.isAsciiUpper(first[i]) || Chars.isAsciiDigit(first[i]))) i++
        val number = first.substring(0, i)
        if (!isNumeral(number)) return -1
        val rest = first.substring(i)
        val separators = listOf(". ", ".—", ".--", ".-- ", ".— ", ": ", "—", "--", "— ", "-- ")
        var after = -1
        for (sep in separators.sortedByDescending { it.length }) if (rest.startsWith(sep)) {
            after = sep.length
            break
        }
        if (after < 0 && isArabic(number) && rest.startsWith(" ")) after = 1
        if (after < 0 || after >= rest.length) return -1
        val title = rest.substring(after)
        if (!startsWithCapital(title)) return -1
        // With a bare space the rest must read as a title, not as a sentence starting with a number.
        if (after == 1 && !(isTitleCase(title) || isCapitals(title))) return -1
        return numberValue(number)
    }

    /** A bare number: `I`, `II.`, `12`, and the book-and-chapter form `1.2.` (Gutenberg 4327). */
    private fun bareNumber(line: String): Head? {
        val s = if (line.endsWith(".")) line.substring(0, line.length - 1) else line
        val dot = line.endsWith(".")
        if (isNumeral(s)) return Head(Pattern.NUMERAL, Rank.NUMERAL, line, numberValue(s), (if (isArabic(s)) "arabic" else "roman") + if (dot) "." else "")
        val mid = s.indexOf('.')
        if (mid > 0 && isArabic(s.substring(0, mid)) && isArabic(s.substring(mid + 1))) {
            return Head(Pattern.NUMERAL, Rank.NUMERAL, line, arabic(s.substring(mid + 1)), "dotted" + s.substring(0, mid))
        }
        return null
    }

    private fun headOf(r: Raw): Head? {
        if (r.cls != Cls.TEXT || r.trimmed[0].startsWith("[")) return null
        if (!headingShaped(r, 3)) return null
        val first = r.clean[0]
        val title = r.clean.joinToString(" ")
        keyword(first)?.let { (rank, number) -> return Head(Pattern.KEYWORD, rank, title, number) }
        if (r.clean.size == 1) bareNumber(first)?.let { return it }
        // A number on a line of its own and a title under it: "I" / "THE CALL OF THE WOODSMAN",
        // the same as the number with its title in a block of its own.
        val alone = bareNumber(first)
        if (alone != null && !alone.style.startsWith("dotted") && r.clean.size >= 2 &&
            r.clean.drop(1).all { isCapitals(it) || (isTitleCase(it) && startsWithCapital(it)) }
        ) {
            return Head(Pattern.NUMERAL, Rank.NUMERAL, joinTitle(first, r.clean.drop(1).joinToString(" ")), alone.number, alone.style)
        }
        val n = numberedTitle(first)
        if (n >= 0) return Head(Pattern.NUMBERED_TITLE, Rank.NUMBERED_TITLE, title, n)
        val u = Chars.asciiUpper(first)
        val bare = if (u.endsWith(".")) u.substring(0, u.length - 1) else u
        if (r.clean.size == 1 && bare in named) return Head(Pattern.NAMED, Rank.NAMED, title)
        // "FIRST NIGHT", "SKETCH FIRST.": an ordinal and one word, in capitals, numbers a division.
        val space = bare.indexOf(' ')
        if (space > 0 && bare.indexOf(' ', space + 1) < 0 && isCapitals(first)) {
            val a = bare.substring(0, space)
            val b = bare.substring(space + 1)
            if (r.clean.size == 1 && a in ordinals) return Head(Pattern.NUMERAL, Rank.CHAPTER, title, numberValue(a), "ordinal")
            if (b in ordinals && (r.clean.size == 1 || r.clean.drop(1).all { isCapitals(it) })) {
                return Head(Pattern.NUMERAL, Rank.CHAPTER, title, numberValue(b), "ordinal")
            }
        }
        if (r.clean.all { isCapitals(it) }) return Head(Pattern.CAPITALS, Rank.TITLE, title)
        // A title in mixed case on one line: "Tip Manufactures a Pumpkinhead", "The Law.".
        if (r.clean.size == 1 && startsWithCapital(first) && isTitleCase(first) && lastChar(first) != ':' &&
            !u.startsWith("BY ") && first.length <= 60
        ) {
            return Head(Pattern.TITLED, Rank.TITLE, title)
        }
        return null
    }

    /** An illustration whose caption carries the chapter heading: `[Illustration: ...` / `Chapter I.]`. */
    private fun headInBracket(r: Raw): Head? {
        if (r.cls != Cls.BRACKET || !Chars.asciiUpper(r.clean[0]).startsWith("[ILLUSTRATION")) return null
        for (line in r.clean) {
            var s = line
            while (s.endsWith("]")) s = s.substring(0, s.length - 1)
            if (Chars.asciiUpper(s).startsWith("[ILLUSTRATION:")) s = Chars.trim(s.substring("[ILLUSTRATION:".length))
            val k = if (s.isNotEmpty() && s.length <= 60) keyword(s) else null
            if (k != null) return Head(Pattern.KEYWORD, k.first, s, k.second)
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

    /** A line of a list of numbered titles: `   XV. THE OUTLAW`, `I.--THE HESITATING STEP`. */
    private fun isNumberedEntry(clean: String): Boolean = numberedTitle(clean) >= 0 || keyword(clean) != null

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

    /** `*URBAIN GRANDIER—1634*`: asterisks around a whole line (a bold title) are removed. */
    private fun undecorate(line: String): String {
        val t = Chars.trim(line)
        if (t.length < 3 || t[0] != '*' || t[t.length - 1] != '*') return line
        val inner = t.substring(1, t.length - 1)
        if (inner.indexOf('*') >= 0 || Chars.trim(inner) != inner || wordCount(inner) == 0) return line
        return line.substring(0, Chars.leadingSpaces(line)) + inner
    }

    /** The frame line of a box drawn in ASCII: `+-----+`. */
    private fun isFrame(t: String): Boolean =
        t.length >= 5 && t[0] == '+' && t[t.length - 1] == '+' && (1 until t.length - 1).all { t[it] == '-' }

    /**
     * A box drawn in ASCII (Gutenberg 22467) loses its frame: the `+---+` lines become blank and
     * the `|` at either end of the lines inside are removed.
     */
    private fun unbox(lines: List<String>): List<String> {
        val out = ArrayList<String>(lines.size)
        var i = 0
        while (i < lines.size) {
            val t = Chars.trim(lines[i])
            if (isFrame(t)) {
                var j = i + 1
                while (j < lines.size) {
                    val u = Chars.trim(lines[j])
                    if (u.length < 2 || u[0] != '|' || u[u.length - 1] != '|') break
                    j++
                }
                if (j > i + 1 && j < lines.size && isFrame(Chars.trim(lines[j]))) {
                    out.add("")
                    for (k in i + 1 until j) {
                        val u = Chars.trim(lines[k])
                        out.add("    " + Chars.trim(u.substring(1, u.length - 1)))
                    }
                    out.add("")
                    i = j + 1
                    continue
                }
            }
            out.add(lines[i])
            i++
        }
        return out
    }

    private fun rawBlocks(source: List<String>): List<Raw> {
        val lines = unbox(source.map { undecorate(unmark(it)) })
        val blocks = ArrayList<Raw>()
        var gap = 0
        var current = ArrayList<String>()
        for (line in lines) {
            if (Chars.trim(line).isEmpty()) {
                if (current.isNotEmpty()) {
                    blocks.addAll(splitHeading(Raw(current, gap)))
                    current = ArrayList()
                    gap = 0
                }
                gap++
            } else {
                current.add(line)
            }
        }
        if (current.isNotEmpty()) blocks.addAll(splitHeading(Raw(current, gap)))
        val merged = mergeBrackets(blocks)
        for (k in 1 until merged.size) {
            val before = merged[k - 1]
            if (merged[k].gap >= 2 && before.trimmed.all { isSeparator(it) }) merged[k].spacing = merged[k].gap + before.gap + 1
        }
        return merged
    }

    /**
     * A short block that ends with a chapter number under a part's heading ("PART I." /
     * "THE MELODY." / "I.", Gutenberg 12833) is two headings.
     */
    private fun splitHeading(r: Raw): List<Raw> {
        if (r.lines.size < 2 || r.lines.size > 3 || r.trimmed.any { it.length > 60 } || bareNumber(r.clean[0]) != null) return listOf(r)
        for (k in 1 until r.lines.size) {
            if (bareNumber(r.clean[k]) != null) {
                return listOf(Raw(r.lines.subList(0, k), r.gap), Raw(r.lines.subList(k, r.lines.size), 1))
            }
        }
        return listOf(r)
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

    /** A line of the book trade: a format (`32mo`, `8vo`), a price (`$1.00`, `50 cents`), `postpaid`. */
    private fun isTradeLine(line: String): Boolean {
        val u = Chars.asciiUpper(line)
        if (listOf("12MO", "16MO", "18MO", "24MO", "32MO", "8VO", "4TO", "POSTPAID", "POST-PAID", "POST FREE").any { u.contains(it) }) return true
        for (i in 0 until u.length - 1) if (u[i] == '$' && Chars.isAsciiDigit(u[i + 1])) return true
        // "Price 50c.", "Price, $1.00", "PRICE: 2s. 6d."
        var p = u.indexOf("PRICE")
        while (p >= 0) {
            var q = p + 5
            while (q < u.length && (u[q] == ' ' || u[q] == ',' || u[q] == ':')) q++
            if (q < u.length && (Chars.isAsciiDigit(u[q]) || u[q] == '$')) return true
            p = u.indexOf("PRICE", p + 1)
        }
        return u.contains(" CENTS") && Chars.isAsciiDigit(u[maxOf(0, u.indexOf(" CENTS") - 1)])
    }

    /** A heading that opens publisher's matter: "BY THE SAME AUTHOR", "WORKS BY ...", or a series notice with prices. */
    private fun isPublisherHeading(blocks: List<Raw>, k: Int): Boolean {
        val r = blocks[k]
        if (r.cls != Cls.TEXT || !headingShaped(r, 2)) return false
        val u = Chars.asciiUpper(r.clean.joinToString(" "))
        if (publisherTitles.any { u.startsWith(it) }) return true
        if (r.clean.size == 1 && u.trimEnd('.', ':') in backTitles) return true
        if (!isCapitals(r.clean[0]) || u.split(' ').none { w -> w.trimEnd('.', ',', '\'', '’') in seriesWords }) return false
        var j = k + 1
        while (j < blocks.size && j <= k + 4) {
            if (blocks[j].trimmed.any { isTradeLine(it) }) return true
            j++
        }
        return false
    }

    /** Whether [r] continues a table of contents, given the blocks after it. */
    private fun continuesContents(blocks: List<Raw>, j: Int, previousIsEntry: Boolean): Boolean {
        val r = blocks[j]
        if (r.cls == Cls.SEPARATOR || r.cls == Cls.BRACKET || r.gap > 4) return false
        if (isContentsTitle(r)) return false
        val tableLines = r.trimmed.count { isTableLine(it) }
        if (tableLines * 2 >= r.trimmed.size) return true
        if (isTableLine(r.trimmed.last())) return true // a synopsis ending in its page number
        if (r.clean.size >= 2 && r.clean.all { isNumberedEntry(it) }) return true
        if (r.gap <= 2 && !isProse(r) && r.maxLength <= 60) return true
        // A description indented under its entry (Gutenberg 35470).
        if (r.gap <= 1 && r.allIndented && previousIsEntry) return true
        // A part's heading followed by its entries (Gutenberg 39786).
        if (headingShaped(r, 2) && j + 1 < blocks.size && blocks[j + 1].gap <= 2) {
            val next = blocks[j + 1]
            return next.trimmed.count { isTableLine(it) } * 2 >= next.trimmed.size || (next.clean.size >= 2 && next.clean.all { isNumberedEntry(it) }) ||
                (next.clean.size == 1 && Chars.asciiUpper(next.clean[0]).trimEnd('.') in setOf("CHAP", "CHAPTER", "CHAPTERS"))
        }
        return false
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
        // A contents title takes the blocks after it that read as entries.
        var i = 0
        while (i < blocks.size) {
            if (blocks[i].cls == Cls.CONTENTS && isContentsTitle(blocks[i])) {
                blocks[i].inContents = true
                var j = i + 1
                var previousIsEntry = false
                while (j < blocks.size && continuesContents(blocks, j, previousIsEntry)) {
                    previousIsEntry = headingShaped(blocks[j], 2)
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
        // A transcriber's note under its own title takes the blocks that follow it directly, up
        // to a heading in capitals.
        i = 0
        while (i < blocks.size) {
            if (blocks[i].cls == Cls.CREDIT && isTranscriberTitle(blocks[i])) {
                var j = i + 1
                while (j < blocks.size && blocks[j].gap <= 1 && !(headingShaped(blocks[j], 2) && blocks[j].clean.all { isCapitals(it) })) {
                    blocks[j++].cls = Cls.CREDIT
                }
                i = j
            } else {
                i++
            }
        }
        for (r in blocks) r.head = if (r.inContents) null else headOf(r) ?: headInBracket(r)
        backMatter(blocks)
        for (r in blocks) if (r.cls != Cls.TEXT && r.cls != Cls.BRACKET) r.head = null
    }

    /**
     * Publisher's matter is `other`: a printer's imprint followed by no prose ends the book; so
     * does the last "THE END" when what follows it is short (less than a quarter of the words)
     * and holds no numbered chapter; and a heading that opens a list of books ([isPublisherHeading])
     * takes the blocks after it up to the next heading or illustration set apart by three blank
     * lines, or a table of contents.
     */
    private fun backMatter(blocks: List<Raw>) {
        val imprint = blocks.indexOfLast { it.cls == Cls.CREDIT && Chars.asciiUpper(it.clean[0]).startsWith("PRINTED ") }
        if (imprint >= 0 && (imprint + 1 until blocks.size).none { blocks[it].cls == Cls.TEXT && isProse(blocks[it]) }) {
            for (k in imprint + 1 until blocks.size) if (blocks[k].cls == Cls.TEXT) blocks[k].cls = Cls.BACK
        }
        val end = blocks.indexOfLast { it.cls == Cls.END }
        if (end >= 0) {
            val total = blocks.sumOf { it.words }
            val after = (end + 1 until blocks.size).sumOf { blocks[it].words }
            val chapters = (end + 1 until blocks.size).any { blocks[it].head?.pattern == Pattern.KEYWORD }
            if (after * 4 < total && !chapters) for (k in end + 1 until blocks.size) if (blocks[k].cls == Cls.TEXT) blocks[k].cls = Cls.BACK
        }
        var k = 0
        while (k < blocks.size) {
            if (!isPublisherHeading(blocks, k)) {
                k++
                continue
            }
            blocks[k].cls = Cls.BACK
            var j = k + 1
            while (j < blocks.size) {
                val r = blocks[j]
                val h = r.head
                if (isContentsTitle(r)) break
                // An illustration set apart (a frontispiece) or a heading set apart that is not
                // publisher's matter begins the book again (Gutenberg 32439, 39162).
                if (r.cls == Cls.BRACKET && r.spacing >= 3) break
                if (h != null && r.spacing >= 3 && r.cls == Cls.TEXT && !isPublisherHeading(blocks, j)) break
                if (r.cls == Cls.TEXT) r.cls = Cls.BACK
                j++
            }
            k = j
        }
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

    /**
     * Real text: enough of it to be the start of a chapter rather than a title page. A dozen
     * words, or eight on two or more lines (a short poem); a title page's lines ("London" /
     * "Chatto & Windus, Piccadilly" / "1883") are fewer.
     */
    private fun isSubstantial(r: Raw): Boolean =
        r.cls == Cls.TEXT && r.head == null && (r.words >= 12 || (r.trimmed.size >= 2 && r.words >= 8) || r.maxLength >= 60)

    private fun minGap(h: Head): Int = when (h.pattern) {
        Pattern.KEYWORD -> 1
        Pattern.NUMBERED_TITLE, Pattern.NUMERAL -> 2
        Pattern.NAMED, Pattern.CAPITALS -> 3
        Pattern.TITLED -> 4
    }

    /** Whether [r] can be a subtitle of a heading with [head]. */
    private fun isSubtitle(head: Head, r: Raw): Boolean {
        if (r.cls != Cls.TEXT || r.gap > 2) return false
        val h = r.head
        if (h != null && h.pattern != Pattern.CAPITALS && h.pattern != Pattern.NAMED && h.pattern != Pattern.TITLED) return false
        if (!headingShaped(r, 3)) return false
        // Capitals, but not a letter's salutation ("DEAR SIR, PYOTR IVANITCH!").
        if (r.clean.all { isCapitals(it) }) {
            val last = lastChar(r.clean.last())
            val u = Chars.asciiUpper(r.clean[0])
            return !u.startsWith("DEAR ") && !u.startsWith("MY DEAR ") && !(r.clean.any { it.contains(", ") } && (last == '!' || last == '?'))
        }
        // A mixed-case name for a numbered chapter: "CHAPTER I." then "Down the Rabbit-Hole". Not a
        // quotation, a date line or an address ("St. Petersburgh, Dec. 11th", "To Mrs. Saville, England").
        val line = r.clean[0]
        return (head.pattern == Pattern.KEYWORD || head.pattern == Pattern.NAMED) && r.clean.size == 1 &&
            !line.startsWith("\"") && !line.startsWith("“") && !line.contains("...") &&
            line.indexOf(',') < 0 && line.none { Chars.isAsciiDigit(it) } && isTitleCase(line) && !isSentence(line)
    }

    /** A line that reads as a sentence of prose: it ends like one and two of its words are in lower case ("Ashton-Kirk turned to Fuller."). */
    private fun isSentence(line: String): Boolean {
        if (lastChar(line) != '.' && lastChar(line) != '!' && lastChar(line) != '?') return false
        val words = line.split(' ').filter { it.isNotEmpty() }
        return words.size >= 3 && words.count { w -> Chars.isLower(Chars.codeAt(w, 0)) } >= 2
    }

    private class Candidate(val first: Int, var end: Int, var head: Head, var title: String) {
        var byText = false
        var restarts = false
    }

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
        for (cand in candidates) if (cand.head.rank == Rank.TITLE) cand.head = cand.head.withRank(Rank.WORK)
    }

    private fun joinTitle(a: String, b: String): String {
        val last = lastChar(a)
        return if (last == '.' || last == ':' || last == ';' || last == '!' || last == '?' || last == '-' || last == '—') "$a $b" else "$a. $b"
    }

    // ---- Tables of contents --------------------------------------------------------------------

    /** The entries of the tables of contents, as rule N1 words, without page numbers. */
    private fun contentsEntries(raws: List<Raw>): List<List<String>> {
        val entries = ArrayList<List<String>>()
        for (r in raws) {
            if (!r.inContents) continue
            for ((k, line) in r.clean.withIndex()) {
                if (k == 0 && isContentsTitle(r)) continue
                var s = line
                if (isTableLine(r.trimmed[k])) {
                    var end = s.length
                    while (end > 0 && s[end - 1] != ' ') end--
                    s = Chars.trim(s.substring(0, end))
                }
                val words = Norm.words(s)
                if (words.isEmpty() || words == listOf("page") || words == listOf("chap") || words == listOf("chapter")) continue
                entries.add(words)
            }
        }
        return entries
    }

    /** The same title, or one word more or less in a title of three words or more ("Tip Manufactures Pumpkinhead"). */
    private fun sameTitle(a: List<String>, b: List<String>): Boolean {
        if (a == b) return true
        val (short, long) = if (a.size < b.size) a to b else b to a
        if (long.size != short.size + 1 || short.size < 2) return false
        for (k in long.indices) if (long.subList(0, k) + long.subList(k + 1, long.size) == short) return true
        return false
    }

    // ---- Building ------------------------------------------------------------------------------

    fun build(lines: List<String>, bookTitle: String? = null): Layout {
        val raws = rawBlocks(lines)
        classify(raws)

        // Front matter: up to the end of the tables of contents before the first numbered
        // heading, a run of tables with no real text between them.
        var firstNumbered = raws.size
        for ((k, r) in raws.withIndex()) {
            val h = r.head ?: continue
            if (h.pattern != Pattern.CAPITALS && h.pattern != Pattern.NAMED && h.pattern != Pattern.TITLED && r.spacing >= minGap(h)) {
                firstNumbered = k
                break
            }
        }
        var frontEnd = -1
        val firstContents = (0 until firstNumbered).firstOrNull { raws[it].inContents }
        if (firstContents != null) {
            frontEnd = firstContents
            for (k in firstContents + 1 until firstNumbered) {
                if (raws[k].inContents) frontEnd = k else if (isSubstantial(raws[k])) break
            }
        }

        // Mixed-case titles: when the book lists its contents, only the entries; with two
        // blank lines, only the entries.
        val entries = contentsEntries(raws)
        var matched = 0
        val listed = BooleanArray(raws.size)
        var nextEntry = 0
        for (k in frontEnd + 1 until raws.size) {
            val r = raws[k]
            if (r.cls != Cls.TEXT || r.inContents || !headingShaped(r, 2)) continue
            val words = Norm.words(r.clean.joinToString(" "))
            if (words.isEmpty()) continue
            for (e in nextEntry until entries.size) {
                if (sameTitle(words, entries[e])) {
                    listed[k] = true
                    matched++
                    nextEntry = e + 1
                    break
                }
            }
        }
        for ((k, r) in raws.withIndex()) {
            val h = r.head
            if (listed[k] && h == null && r.cls == Cls.TEXT && headingShaped(r, 2) && startsWithCapital(r.clean[0])) {
                r.head = Head(Pattern.TITLED, Rank.TITLE, r.clean.joinToString(" "))
            }
        }
        // Without a table of contents, mixed-case titles with four blank lines are headings when
        // there are at least three of them: a series, not a stray line set apart.
        val looseTitles = (frontEnd + 1 until raws.size).count { raws[it].head?.pattern == Pattern.TITLED && raws[it].spacing >= 4 }
        fun admits(k: Int, h: Head): Boolean {
            val r = raws[k]
            if (h.pattern == Pattern.TITLED) {
                if (listed[k]) return r.spacing >= 2
                return entries.size < 3 && r.spacing >= 4 && looseTitles >= 3
            }
            return r.spacing >= minGap(h)
        }

        // A bare number with one blank line is a heading when it continues the numbers around it.
        val admitted = BooleanArray(raws.size)
        for (k in frontEnd + 1 until raws.size) raws[k].head?.let { admitted[k] = admits(k, it) }
        for (k in frontEnd + 1 until raws.size) {
            val h = raws[k].head ?: continue
            if (admitted[k] || h.pattern != Pattern.NUMERAL || h.style == "ordinal" || raws[k].spacing < 1) continue
            val before = (k - 1 downTo frontEnd + 1).firstOrNull { admitted[it] && raws[it].head?.style == h.style }
            val after = (k + 1 until raws.size).firstOrNull { admitted[it] && raws[it].head?.style == h.style }
            // Or it is number one right under a part's heading.
            val under = k > 0 && admitted[k - 1] && raws[k - 1].head?.pattern.let { it == Pattern.KEYWORD || it == Pattern.CAPITALS || it == Pattern.TITLED }
            if ((before != null && raws[before].head!!.number == h.number - 1) ||
                (h.number == 1 && ((after != null && raws[after].head!!.number == 2) || under))
            ) admitted[k] = true
        }

        // Candidates and their subtitles.
        val candidates = ArrayList<Candidate>()
        var k = frontEnd + 1
        while (k < raws.size) {
            val h = raws[k].head
            if (h == null || !admitted[k]) {
                k++
                continue
            }
            var end = k + 1
            var title = h.title
            while (end < raws.size && end - k <= 3) {
                val r = raws[end]
                // The number repeated under its titled heading (Gutenberg 16134: "II" / "THE TRAIL ..." / "II").
                val repeated = h.pattern == Pattern.NUMERAL && r.head?.pattern == Pattern.NUMERAL && r.gap <= 2 && h.number >= 0 && r.head!!.number == h.number &&
                    r.head!!.style != "ordinal" && (end > k + 1 || raws[k].clean.size > 1)
                if (!repeated && !isSubtitle(h, r)) break
                // A title in capitals keeps its own name, unless the contents lists the subtitle
                // and not the title (a running title over the chapter's: "HISTORY AND RECORDS." /
                // "HOW THEY MET.", Gutenberg 32274).
                val named = h.pattern == Pattern.CAPITALS && !listed[k] && listed[end]
                if (!repeated && (named || h.pattern == Pattern.KEYWORD || h.pattern == Pattern.NAMED || (h.pattern == Pattern.NUMERAL && h.style != "ordinal"))) {
                    title = joinTitle(title, r.clean.joinToString(" "))
                }
                end++
            }
            candidates.add(Candidate(k, end, h, withoutNoteMarks(title)))
            k = end
        }
        worksAboveParts(candidates)

        // The book's own title, with nothing of its own under it, is not a chapter.
        val titleWords = bookTitleVariants(bookTitle)
        val volumeTitle = BooleanArray(raws.size)
        val isTitle = BooleanArray(candidates.size)
        for ((c, cand) in candidates.withIndex()) {
            if (cand.head.numbered || titleWords.isEmpty()) continue
            val words = Norm.words(cand.title)
            if (titleWords.none { it == words }) continue
            val nextFirst = if (c + 1 < candidates.size) candidates[c + 1].first else raws.size
            // A byline, a magazine's citation or a publisher's address is not text of its own.
            if ((cand.end until nextFirst).sumOf { if (raws[it].cls == Cls.TEXT) raws[it].words else 0 } >= 50) continue
            // A collection's first story may bear the book's name: then other titles follow.
            val sibling = (c + 1 until candidates.size).any { val o = candidates[it]; o.head.rank == cand.head.rank && Norm.words(o.title) !in titleWords }
            if (sibling) continue
            isTitle[c] = true
        }
        val working = candidates.filterIndexed { c, _ -> !isTitle[c] }
        val firstWorking = working.firstOrNull()?.first ?: raws.size
        for ((c, cand) in candidates.withIndex()) {
            if (!isTitle[c] || cand.first < firstWorking) continue
            // A volume's title page in the body: the title and what stands under it are `other`.
            val nextFirst = if (c + 1 < candidates.size) candidates[c + 1].first else raws.size
            for (b in cand.first until nextFirst) if (raws[b].cls == Cls.TEXT) volumeTitle[b] = true
        }

        // A numbered heading followed at once by a heading numbered one ranks above it.
        for (c in 0 until working.size - 1) {
            val a = working[c]
            val n = working[c + 1]
            if (!n.head.numbered) continue
            val text = (a.end until n.first).any { isSubstantial(raws[it]) }
            if (!text && n.head.number == 1) {
                a.restarts = true
                if (a.head.numbered && a.head.rank >= n.head.rank) a.head = a.head.withRank(n.head.rank - 5)
            }
            // A title whose own text is the unheaded first section of a series that goes on at
            // two ("SOME INFORMAL PRELIMINARY REMARKS", then II., III., Gutenberg 21040).
            if (text && n.head.number == 2 && !a.head.numbered && n.head.rank > a.head.rank) a.restarts = true
        }

        var heads = keep(working, raws)
        var levels = levelsOf(heads)
        // A heading kept only because one follows it, that in the end contains none, is not a chapter.
        while (true) {
            // (Inside a top-level chapter a numbered division can be left with nothing below it
            // because only two levels exist: PART I in a story of a collection.)
            val drop = heads.indices.filter { h ->
                !heads[h].byText && (levels[h] == 1 || !heads[h].head.numbered) && (h + 1 >= heads.size || levels[h + 1] <= levels[h])
            }
            if (drop.isEmpty()) break
            heads = heads.filterIndexed { h, _ -> h !in drop }
            levels = levelsOf(heads)
        }
        // A publisher's advertisements at the end with no marker before them: trailing top-level
        // chapters in which one block in ten or more names a price or a book format.
        while (heads.isNotEmpty()) {
            val t = levels.indices.last { levels[it] == 1 }
            val text = (heads[t].first until raws.size).filter { raws[it].cls == Cls.TEXT }
            val trade = text.count { b -> raws[b].trimmed.any { isTradeLine(it) } }
            if (trade == 0 || trade * 10 < text.size) break
            for (b in text) raws[b].cls = Cls.BACK
            heads = heads.subList(0, t)
            levels = levelsOf(heads)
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
                volumeTitle[b] -> "other"
                headingBlocks[b] -> "heading"
                r.cls != Cls.TEXT -> "other"
                b < firstChapterBlock && r.head != null && r.spacing >= 2 -> "heading"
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
        val back = raws.indices.firstOrNull { b -> raws[b].cls == Cls.BACK && (b + 1 until raws.size).none { raws[it].cls == Cls.TEXT } } ?: -1
        return Layout(out, chapters, raws.count { it.inContents }, entries.size, matched, back)
    }

    /** The header's title as rule N1 words: whole, and before its first `;` or `:` ("Astoria; Or, ..."). */
    private fun bookTitleVariants(title: String?): List<List<String>> {
        if (title == null) return emptyList()
        val out = ArrayList<List<String>>()
        out.add(Norm.words(title))
        for (sep in listOf(';', ':')) {
            val i = title.indexOf(sep)
            if (i > 0) out.add(Norm.words(title.substring(0, i)))
        }
        return out.filter { it.isNotEmpty() }.distinct()
    }

    /**
     * Keep a candidate when real text follows it before the next candidate, or when a kept
     * heading lower in the hierarchy follows with no real text between (candidates not kept in
     * between are passed over).
     */
    private fun keep(candidates: List<Candidate>, raws: List<Raw>): List<Candidate> {
        val kept = BooleanArray(candidates.size)
        for (c in candidates.indices.reversed()) {
            val cand = candidates[c]
            val nextFirst = if (c + 1 < candidates.size) candidates[c + 1].first else raws.size
            if ((cand.end until nextFirst).any { isSubstantial(raws[it]) }) {
                kept[c] = true
                cand.byText = true
                continue
            }
            var n = c + 1
            while (n < candidates.size && !kept[n]) {
                val after = if (n + 1 < candidates.size) candidates[n + 1].first else raws.size
                if ((candidates[n].first until after).any { isSubstantial(raws[it]) }) break
                n++
            }
            kept[c] = n < candidates.size && kept[n] && candidates[n].head.rank > cand.head.rank
        }
        return candidates.filterIndexed { c, _ -> kept[c] }
    }

    /** Levels: see the class comment. */
    private fun levelsOf(heads: List<Candidate>): IntArray {
        val ranks = heads.map { it.head.rank }.distinct().sorted()
        var parentRank = Rank.NONE
        for (rank in ranks) {
            var containers = 0
            var series = false
            for ((h, cand) in heads.withIndex()) {
                if (cand.head.rank != rank) continue
                var n = h + 1
                while (n < heads.size && heads[n].head.rank > rank) n++
                if (n > h + 1) {
                    containers++
                    // What it holds is numbered from one, and another title of its rank follows.
                    if (cand.restarts && n < heads.size && heads[n].head.rank == rank) series = true
                }
            }
            // Numbered divisions (BOOK, PART, "I. A SCANDAL IN BOHEMIA") are made to hold others,
            // so one that does is enough. An unnumbered title (EXTRACTS before Moby-Dick's first
            // chapter, a PREFACE) must do so at least twice, or hold a numbered series and be
            // followed by another title.
            val numbered = rank == Rank.WORK || series || heads.all { it.head.rank != rank || it.head.pattern == Pattern.KEYWORD || it.head.pattern == Pattern.NUMBERED_TITLE }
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
            // A PREFACE or an INTRODUCTION after a top-level section with text of its own (a
            // publisher's NOTE) is beside it, not inside it.
            if (levels[h] == 2 && cand.head.pattern == Pattern.NAMED && h > 0 && levels[h - 1] == 1 && heads[h - 1].byText) levels[h] = 1
        }
        return levels
    }
}
