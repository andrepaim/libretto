package libretto.importer

/**
 * Sentence splitting for prose and verse, with explicit character rules only: no
 * `java.text.BreakIterator` and no regular expressions, whose results differ between a desktop
 * JVM and Android. The only Unicode lookups are the case and letter tests in [Chars], from the
 * importer's own tables.
 *
 * A sentence ends after a run of `.`, `!`, `?` or `…`, plus any closing quotes and brackets,
 * when white space follows and the next word starts with a capital letter or a digit (after
 * any opening quotes and brackets). The exceptions:
 * - a period after a title (`Mr.`, `St.`), a single capital other than `I` (an initial), or a
 *   Latin abbreviation (`e.g.`); after `No.` or a month (`Dec.`) when a number follows;
 * - an ellipsis that stands free between spaces (`her ... I`) is a pause;
 * - `!` or `?` closing a quotation followed by a name and a speech verb (`"Help!" Ivan cried.`).
 * A stretch with no word in it (by rule N1) joins the sentence before it.
 */
object Sentences {
    private val titles = setOf(
        "Mr", "Mrs", "Ms", "Messrs", "Mmes", "Mme", "Mlle", "Dr", "St", "Ste", "Prof", "Rev", "Revd",
        "Capt", "Col", "Gen", "Lieut", "Lt", "Sgt", "Gov", "Hon", "Sen", "Mt", "Fr", "Bros",
    )
    private val latin = setOf("e.g", "i.e", "viz", "cf", "vs", "c.f", "E.g", "I.e", "Viz", "Cf")
    private val beforeNumber = setOf(
        "No", "Nos", "Vol", "Ch", "Chap", "p", "pp", "Fig", "Art", "Sect",
        "Jan", "Feb", "Mar", "Apr", "Jun", "Jul", "Aug", "Sep", "Sept", "Oct", "Nov", "Dec",
    )
    private val speechVerbs = setOf(
        "said", "cried", "asked", "replied", "answered", "exclaimed", "shouted", "whispered", "muttered",
        "added", "observed", "continued", "called", "repeated", "returned", "remarked", "inquired",
        "enquired", "screamed", "roared", "thought", "says", "cries", "asks", "interrupted", "protested",
        "sighed", "groaned", "murmured", "declared", "rejoined", "retorted", "responded", "explained", "insisted",
        "urged", "pleaded", "laughed", "yelled", "shrieked", "faltered", "stammered", "ejaculated", "resumed",
        "gasped", "panted", "moaned", "wailed", "sobbed", "growled", "snapped",
    )

    private fun isTerminator(c: Char) = c == '.' || c == '!' || c == '?' || c == '…'
    private fun isCloser(c: Char) = c == '"' || c == '\'' || c == '”' || c == '’' || c == ')' || c == ']' || c == '»' || c == '}'
    private fun isOpener(c: Char) = c == '"' || c == '\'' || c == '“' || c == '‘' || c == '(' || c == '[' || c == '«'
    private fun isQuote(c: Char) = c == '"' || c == '\'' || c == '”' || c == '’' || c == '»'
    private fun isWhite(c: Char) = c == ' ' || c == '\n' || c == '\t'

    /** The sentences of `text[from, to)`, as offsets into [text], without surrounding white space. */
    fun split(text: String, from: Int, to: Int): List<Span> {
        val raw = ArrayList<Span>()
        var segStart = from
        var i = from
        while (i < to) {
            if (!isTerminator(text[i])) {
                i++
                continue
            }
            var j = i
            while (j < to && isTerminator(text[j])) j++
            var k = j
            while (k < to && isCloser(text[k])) k++
            if (k >= to || !isWhite(text[k])) {
                i = maxOf(j, i + 1)
                continue
            }
            var m = k
            while (m < to && isWhite(text[m])) m++
            if (m < to && breaksHere(text, from, i, j, k, m, to)) {
                raw.add(Span(segStart, k))
                segStart = m
            }
            i = m
        }
        raw.add(Span(segStart, to))
        return mergeWordless(text, raw.mapNotNull { trim(text, it) })
    }

    /** A heading: the whole block is one sentence (none if it has no words). */
    fun whole(text: String, from: Int, to: Int): List<Span> = mergeWordless(text, listOfNotNull(trim(text, Span(from, to))))

    /** Contents tables, illustration captions and the like: one sentence per line. */
    fun perLine(text: String, from: Int, to: Int): List<Span> {
        val lines = ArrayList<Span>()
        var a = from
        for (p in from..to) {
            if (p == to || text[p] == '\n') {
                trim(text, Span(a, p))?.let { lines.add(it) }
                a = p + 1
            }
        }
        return mergeWordless(text, lines)
    }

    private fun trim(text: String, s: Span): Span? {
        var a = s.start
        var b = s.end
        while (a < b && isWhite(text[a])) a++
        while (b > a && isWhite(text[b - 1])) b--
        return if (a < b) Span(a, b) else null
    }

    private fun mergeWordless(text: String, spans: List<Span>): List<Span> {
        val out = ArrayList<Span>()
        var pendingStart = -1
        for (s in spans) {
            val hasWords = Norm.wordSpans(text, s.start, s.end).any { Norm.normalizeWord(text.substring(it.start, it.end)).isNotEmpty() }
            if (hasWords) {
                out.add(if (pendingStart >= 0) Span(pendingStart, s.end) else s)
                pendingStart = -1
            } else if (out.isNotEmpty()) {
                out[out.size - 1] = Span(out[out.size - 1].start, s.end)
            } else if (pendingStart < 0) {
                pendingStart = s.start
            }
        }
        return out
    }

    /** The word of letters and inner periods that ends just before [end]: "Mr", "e.g", "J". */
    private fun wordBefore(text: String, from: Int, end: Int): String {
        var a = end
        while (a > from) {
            val c = text[a - 1]
            if (c == '.' || Chars.isLetter(c.code)) a-- else break
        }
        while (a < end && text[a] == '.') a++
        return text.substring(a, end)
    }

    private fun startsUpperOrDigit(text: String, m: Int, to: Int): Boolean {
        var p = m
        while (p < to && isOpener(text[p])) p++
        if (p >= to) return false
        val c = Chars.codeAt(text, p)
        return Chars.isUpper(c) || Chars.isDigit(c)
    }

    private fun nextIsDigit(text: String, m: Int, to: Int): Boolean {
        var p = m
        while (p < to && isOpener(text[p])) p++
        return p < to && Chars.isAsciiDigit(text[p])
    }

    /** The word starting at [p] (letters only), and where it ends. */
    private fun wordAt(text: String, p: Int, to: Int): Pair<String, Int> {
        var q = p
        while (q < to && Chars.isLetter(text[q].code)) q++
        return text.substring(p, q) to q
    }

    /** `"Help!" Ivan cried.`: a speech verb as the second or third word after the quotation. */
    private fun speechVerbFollows(text: String, m: Int, to: Int): Boolean {
        var p = m
        for (n in 0 until 3) {
            val (w, q) = wordAt(text, p, to)
            if (w.isEmpty()) return false
            if (n > 0 && w in speechVerbs) return true
            p = q
            if (p >= to || text[p] != ' ') return false
            p++
        }
        return false
    }

    private fun breaksHere(text: String, from: Int, i: Int, j: Int, k: Int, m: Int, to: Int): Boolean {
        if (!startsUpperOrDigit(text, m, to)) return false
        var hasBang = false
        var dots = 0
        for (p in i until j) {
            if (text[p] == '!' || text[p] == '?') hasBang = true
            if (text[p] == '.') dots++
            if (text[p] == '…') dots += 3
        }
        var quoted = false
        for (p in j until k) if (isQuote(text[p])) quoted = true
        if (hasBang) return !(quoted && speechVerbFollows(text, m, to))
        if (dots >= 2) {
            // An ellipsis standing free between spaces is a pause, not an end.
            return !(i > from && isWhite(text[i - 1]))
        }
        val word = wordBefore(text, from, i)
        if (word in titles || word in latin) return false
        if (word in beforeNumber && nextIsDigit(text, m, to)) return false
        if (word.length == 1 && word != "I" && Chars.isUpper(word[0].code)) return false
        return true
    }
}
