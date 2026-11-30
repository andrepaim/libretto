package libretto.importer

/** A half-open range `[start, end)` of UTF-16 code units. */
data class Span(val start: Int, val end: Int)

/**
 * Word normalisation, rule N1 of docs/formats.md. The Python twin is `libretto_tools.norm`; both
 * are tested against testdata/normalization.tsv and testdata/n1-unicode.txt.
 *
 * Every Unicode lookup comes from [UnicodeTables] (one pinned Unicode version), never from the
 * platform, so a desktop JVM and every Android release give the same words.
 */
object Norm {
    private fun isApostrophe(c: Int): Boolean =
        c == '\''.code || c == 0x2019 || c == 0x2018 || c == 0x02BC

    /** The normalised form of each word character that is not its own form. */
    private val forms: HashMap<Int, String> = HashMap()

    init {
        for (chunk in UnicodeTables.FORMS) {
            var p = 0
            while (p < chunk.length) {
                val colon = chunk.indexOf(':', p)
                val end = chunk.indexOf(';', colon + 1)
                val code = Chars.hex(chunk, p, colon)
                val form = StringBuilder(4)
                var a = colon + 1
                while (a < end) {
                    var b = a
                    while (b < end && chunk[b] != ' ') b++
                    Chars.appendCode(form, Chars.hex(chunk, a, b))
                    a = b + 1
                }
                forms[code] = form.toString()
                p = end + 1
            }
        }
    }

    /**
     * The words of `text[from, to)`, as offsets into [text]. The text is walked by code point, so
     * a letter outside the Basic Multilingual Plane counts as one character, two code units long.
     */
    fun wordSpans(text: String, from: Int = 0, to: Int = text.length): List<Span> {
        val spans = ArrayList<Span>()
        var start = -1
        var i = from
        while (i < to) {
            val c = Chars.codeAt(text, i)
            val next = i + Chars.charCount(c)
            val inside = Chars.isWordChar(c) || (
                isApostrophe(c) && start >= 0 && next < to && Chars.isWordChar(Chars.codeAt(text, next))
                )
            if (inside) {
                if (start < 0) start = i
            } else if (start >= 0) {
                spans.add(Span(start, i))
                start = -1
            }
            i = next
        }
        if (start >= 0) spans.add(Span(start, to))
        return spans
    }

    /**
     * The comparable form of one word: each character's compatibility decomposition (NFKD) with
     * everything but word characters (and the apostrophe U+02BC) dropped, in lower case by each
     * character's own mapping. Characters that are not word characters contribute nothing.
     */
    fun normalizeWord(word: String): String {
        val out = StringBuilder(word.length)
        var i = 0
        while (i < word.length) {
            val c = Chars.codeAt(word, i)
            i += Chars.charCount(c)
            if (!Chars.isWordChar(c)) continue
            val form = forms[c]
            when {
                form != null -> out.append(form)
                c in HANGUL_FIRST..HANGUL_LAST -> hangul(out, c)
                else -> Chars.appendCode(out, c)
            }
        }
        return out.toString()
    }

    private const val HANGUL_FIRST = 0xAC00
    private const val HANGUL_LAST = 0xD7A3

    /** The algorithmic decomposition of a Hangul syllable into its jamo (Unicode standard, 3.12). */
    private fun hangul(out: StringBuilder, c: Int) {
        val s = c - HANGUL_FIRST
        out.append((0x1100 + s / (21 * 28)).toChar())
        out.append((0x1161 + (s % (21 * 28)) / 28).toChar())
        if (s % 28 != 0) out.append((0x11A7 + s % 28).toChar())
    }

    /** The normalised words of [text], in order. Words that normalise to nothing are dropped. */
    fun words(text: String): List<String> =
        wordSpans(text).map { normalizeWord(text.substring(it.start, it.end)) }.filter { it.isNotEmpty() }
}
