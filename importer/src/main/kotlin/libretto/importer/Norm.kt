package libretto.importer

import java.text.Normalizer

/** A half-open range `[start, end)` of UTF-16 code units. */
data class Span(val start: Int, val end: Int)

/**
 * Word normalisation, rule N1 of docs/formats.md. The Python twin is `libretto_tools.norm`; both
 * are tested against testdata/normalization.tsv.
 *
 * Platform dependence: [Chars.isWordChar] reads the platform's Unicode tables, and
 * [normalizeWord] uses `java.text.Normalizer` (NFKD) and `String.lowercase()` (root locale).
 */
object Norm {
    private fun isApostrophe(c: Int): Boolean =
        c == '\''.code || c == 0x2019 || c == 0x2018 || c == 0x02BC

    /**
     * The words of `text[from, to)`, as offsets into [text]. The text is walked by code point, so
     * a letter outside the Basic Multilingual Plane counts as one character, two code units long.
     */
    fun wordSpans(text: String, from: Int = 0, to: Int = text.length): List<Span> {
        val spans = ArrayList<Span>()
        var start = -1
        var i = from
        while (i < to) {
            val c = text.codePointAt(i)
            val next = i + Character.charCount(c)
            val inside = Chars.isWordChar(c) || (
                isApostrophe(c) && start >= 0 && next < to && Chars.isWordChar(text.codePointAt(next))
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

    /** The comparable form of one word: NFKD, everything but word characters dropped, lower case. */
    fun normalizeWord(word: String): String {
        val decomposed = Normalizer.normalize(word, Normalizer.Form.NFKD)
        val kept = StringBuilder(decomposed.length)
        var i = 0
        while (i < decomposed.length) {
            val c = decomposed.codePointAt(i)
            if (Chars.isWordChar(c)) kept.appendCodePoint(c)
            i += Character.charCount(c)
        }
        return kept.toString().lowercase()
    }

    /** The normalised words of [text], in order. Words that normalise to nothing are dropped. */
    fun words(text: String): List<String> =
        wordSpans(text).map { normalizeWord(text.substring(it.start, it.end)) }.filter { it.isNotEmpty() }
}
