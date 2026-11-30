package libretto.importer

/**
 * Sentence splitting for prose and verse, with explicit character rules only: no
 * `java.text.BreakIterator` and no regular expressions, whose results differ between a desktop
 * JVM and Android. The only Unicode lookups are the case and letter tests in [Chars].
 *
 * A sentence ends after a run of `.`, `!`, `?` or `…`, plus any closing quotes and brackets,
 * when white space or a dash (`—`, `--`) follows and the next word starts with a capital letter
 * or a digit (after any opening quotes, brackets and dashes). A dash that follows at once belongs
 * to the next sentence (`ladder?—Why, I`). The exceptions:
 * - a quotation followed by a reporting clause: a speaker of up to four capitalised words
 *   (titles and initials with their periods), then a reporting verb, possibly after one word in
 *   `-ly` (`"Oh!" Mrs. Bennet cried.`, `“In dancing.” Alice said;`, `"Hush!" I put in`); a
 *   speaker never opens with a conjunction such as `But`, `And` or `As` (`“...thing.” But Louise
 *   laughed` is two sentences);
 * - a period after a title (`Mr.`, `MR.`, `St.`), a single capital other than `I` (an initial), a
 *   Latin abbreviation (`e.g.`) or `P.S.`; after `No.` or a month (`Dec.`) when a number follows;
 * - the period of an item's number that opens a block (`4. Scots, Scotch-Irish, and Welsh.`,
 *   `IV. Theatres`): one to three digits or a roman numeral;
 * - an ellipsis that stands free between spaces (`her ... I`) is a pause, unless a closing
 *   quotation mark follows it (`plantations ..." I made`).
 * A period after `p.m.` or another abbreviation not listed here ends the sentence when a capital
 * follows: that is the usual case, and a missed boundary joins two sentences into one highlight.
 * A stretch with no word in it (by rule N1) joins the sentence before it.
 */
object Sentences {
    /** Titles before a name, compared in ASCII capitals so that `MR.` counts too. */
    private val titles = setOf(
        "MR", "MRS", "MS", "MESSRS", "MMES", "MME", "MLLE", "DR", "ST", "STE", "PROF", "REV", "REVD",
        "CAPT", "COL", "GEN", "LIEUT", "LT", "SGT", "GOV", "HON", "SEN", "MT", "FR", "BROS",
    )
    private val abbreviations = setOf("e.g", "i.e", "viz", "cf", "vs", "c.f", "E.g", "I.e", "Viz", "Cf", "P.S", "P.P.S", "N.B")
    private val beforeNumber = setOf(
        "No", "Nos", "Vol", "Ch", "Chap", "p", "pp", "Fig", "Art", "Sect",
        "Jan", "Feb", "Mar", "Apr", "Jun", "Jul", "Aug", "Sep", "Sept", "Oct", "Nov", "Dec",
    )

    /** Verbs that report speech or thought, in the forms that follow a speaker. */
    private val reportingVerbs = setOf(
        "said", "says", "cried", "cries", "asked", "asks", "replied", "replies", "answered", "answers",
        "exclaimed", "exclaims", "shouted", "shouts", "whispered", "whispers", "muttered", "mutters", "added", "adds",
        "observed", "observes", "continued", "continues", "called", "repeated", "repeats", "returned", "remarked",
        "inquired", "enquired", "screamed", "roared", "thought", "interrupted", "protested", "sighed", "groaned",
        "murmured", "declared", "rejoined", "retorted", "responded", "explained", "insisted", "urged", "pleaded",
        "laughed", "yelled", "shrieked", "faltered", "stammered", "stuttered", "ejaculated", "resumed", "gasped",
        "panted", "moaned", "wailed", "sobbed", "growled", "snapped", "began", "begins", "wondered", "echoed",
        "reflected", "exhorted", "squealed", "announced", "decided", "hastened", "concluded", "mused",
        "pronounced", "besought", "thundered", "ventured", "articulated", "uttered", "admitted", "agreed",
        "assented", "demanded", "objected", "persisted", "pursued", "suggested", "corrected", "warned",
        "implored", "entreated", "begged", "bawled", "bellowed", "croaked", "drawled", "grumbled", "hissed",
        "howled", "lisped", "mumbled", "piped", "sneered", "squeaked", "twittered", "screeched", "commanded",
        "prompted", "queried", "quoth", "reasoned", "sang", "babbled", "blurted", "boomed", "grunted", "jeered",
        "whimpered", "vociferated", "rapped", "ordered", "proceeded", "recollected", "reminded", "remonstrated",
        "expostulated",
    )

    /** Reporting verbs of two words: the first word and the words that can follow it. */
    private val reportingPhrases = mapOf(
        "put" to setOf("in"), "went" to setOf("on"), "goes" to setOf("on"), "broke" to setOf("in", "out", "off"),
        "struck" to setOf("in"), "chimed" to setOf("in"), "cut" to setOf("in"), "brought" to setOf("out"),
        "burst" to setOf("out"), "made" to setOf("haste"),
    )

    private fun isTerminator(c: Char) = c == '.' || c == '!' || c == '?' || c == '…'
    private fun isCloser(c: Char) = c == '"' || c == '\'' || c == '”' || c == '’' || c == ')' || c == ']' || c == '»' || c == '}'
    private fun isOpener(c: Char) = c == '"' || c == '\'' || c == '“' || c == '‘' || c == '(' || c == '[' || c == '«'
    private fun isQuote(c: Char) = c == '"' || c == '\'' || c == '”' || c == '’' || c == '»'
    private fun isWhite(c: Char) = c == ' ' || c == '\n' || c == '\t'

    /** The end of a dash at [p] (`—` or two or more `-`), or [p] when there is none. */
    private fun dashEnd(text: String, p: Int, to: Int): Int {
        if (p < to && text[p] == '—') {
            var q = p
            while (q < to && text[q] == '—') q++
            return q
        }
        var q = p
        while (q < to && text[q] == '-') q++
        return if (q - p >= 2) q else p
    }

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
            val d = dashEnd(text, k, to)
            if (d > k) {
                // A dash straight after the end: it opens the next sentence.
                if (breaksHere(text, from, i, j, k, d, to)) {
                    raw.add(Span(segStart, k))
                    segStart = k
                }
                i = d
                continue
            }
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

    private fun isTitle(word: String) = Chars.asciiUpper(word) in titles

    /** One to three ASCII digits, or a roman numeral in capitals of up to six letters. */
    private fun isItemNumber(s: String): Boolean =
        (s.length in 1..3 && s.all { Chars.isAsciiDigit(it) }) || (s.length in 1..6 && s.all { it in "IVXLC" })

    private fun isInitial(word: String) = word.length == 1 && word != "I" && Chars.isUpper(word[0].code)

    /** The first character of the next word, after any opening quotes, brackets and dashes. */
    private fun wordStart(text: String, m: Int, to: Int): Int {
        var p = m
        while (p < to) {
            val d = dashEnd(text, p, to)
            p = when {
                d > p -> d
                isOpener(text[p]) -> p + 1
                else -> return p
            }
        }
        return p
    }

    private fun startsUpperOrDigit(text: String, m: Int, to: Int): Boolean {
        val p = wordStart(text, m, to)
        if (p >= to) return false
        val c = Chars.codeAt(text, p)
        return Chars.isUpper(c) || Chars.isDigit(c)
    }

    private fun nextIsDigit(text: String, m: Int, to: Int): Boolean {
        val p = wordStart(text, m, to)
        return p < to && Chars.isAsciiDigit(text[p])
    }

    /** The word starting at [p] (letters, with inner hyphens and apostrophes), and where it ends. */
    private fun wordAt(text: String, p: Int, to: Int): Pair<String, Int> {
        var q = p
        while (q < to) {
            val c = text[q]
            if (Chars.isLetter(c.code)) {
                q++
            } else if ((c == '-' || c == '\'' || c == '’') && q > p && q + 1 < to && Chars.isLetter(text[q + 1].code)) {
                q++
            } else {
                break
            }
        }
        return text.substring(p, q) to q
    }

    /** The end of the reporting verb at [p], one word or two (`put in`), or -1 when there is none. */
    private fun reportingVerbEnd(text: String, p: Int, to: Int): Int {
        val (w, q) = wordAt(text, p, to)
        if (w in reportingVerbs) return q
        val second = reportingPhrases[w] ?: return -1
        if (q >= to || text[q] != ' ') return -1
        val (w2, q2) = wordAt(text, q + 1, to)
        return if (w2 in second) q2 else -1
    }

    /** He, She...: as the whole speaker, a capitalised pronoun starts a sentence of its own. */
    private val pronouns = setOf("He", "She", "It", "They", "We", "You")

    /** A word that opens a new sentence rather than a speaker: `“...thing.” But Louise laughed` (Gutenberg 35859). */
    private val conjunctions = setOf("But", "And", "Then", "So", "Yet", "Or", "Now", "When", "While", "As", "Still", "Meanwhile")

    /**
     * `"Oh!" Mrs. Bennet cried`: after the quotation, a speaker of one to four capitalised words
     * (a title or an initial keeps its period), then a reporting verb, possibly after one `-ly` word.
     * Not when the speaker is only `He`, `She`... (`“Very much.” He said it with a shudder.`), when
     * the verb is followed by `that` (indirect speech), or when a quotation that ended with a plain
     * period is followed by a clause that opens a quotation of its own with a capital
     * (`“Certainly.” Madame retorted, “I tell you`): that clause belongs to the next quotation.
     */
    private fun reportingClauseFollows(text: String, m: Int, to: Int, afterPeriod: Boolean): Boolean {
        var p = m
        var speaker = 0
        var first = ""
        while (speaker < 4) {
            val (w, q) = wordAt(text, p, to)
            if (w.isEmpty() || !Chars.isUpper(Chars.codeAt(w, 0))) break
            var e = q
            if (e < to && text[e] == '.') {
                if (!(isTitle(w) || isInitial(w))) return false
                e++
            }
            if (e >= to || text[e] != ' ') return false
            if (speaker == 0) first = w
            speaker++
            p = e + 1
        }
        if (speaker == 0 || (speaker == 1 && first in pronouns) || first in conjunctions) return false
        var end = reportingVerbEnd(text, p, to)
        if (end < 0) {
            val (w, q) = wordAt(text, p, to)
            if (w.length > 2 && w.endsWith("ly") && q < to && text[q] == ' ') end = reportingVerbEnd(text, q + 1, to)
        }
        if (end < 0) return false
        if (end < to && text[end] == ' ' && wordAt(text, end + 1, to).first == "that") return false
        if (afterPeriod && end + 2 < to && text[end] == ',' && text[end + 1] == ' ' && isOpener(text[end + 2])) {
            var o = end + 2
            while (o < to && isOpener(text[o])) o++
            if (o < to && Chars.isUpper(Chars.codeAt(text, o))) return false
        }
        return true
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
        if (quoted && reportingClauseFollows(text, m, to, afterPeriod = !hasBang && dots == 1)) return false
        if (hasBang) return true
        if (dots >= 2) {
            // An ellipsis standing free between spaces is a pause, not an end, unless it closes a quotation.
            return quoted || !(i > from && isWhite(text[i - 1]))
        }
        // The number of an item at the start of a block: `4. Scots, Scotch-Irish, and Welsh.`
        if (dots == 1 && j == k && isItemNumber(text.substring(from, i))) return false
        val word = wordBefore(text, from, i)
        if (isTitle(word) || word in abbreviations) return false
        if (word in beforeNumber && nextIsDigit(text, m, to)) return false
        if (isInitial(word)) return false
        return true
    }
}
