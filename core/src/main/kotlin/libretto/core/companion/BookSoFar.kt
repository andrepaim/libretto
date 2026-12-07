package libretto.core.companion

import libretto.core.Checksums
import libretto.core.EditionText
import libretto.core.EditionVersion
import libretto.core.TextPlace
import libretto.core.transcript.Coverage
import libretto.core.transcript.PARAGRAPH_GAP_MS
import libretto.core.transcript.PartTranscript
import libretto.core.transcript.RecordingTranscript
import libretto.core.transcript.TranscriptPlace
import libretto.core.transcript.TranscriptSoFar
import libretto.importer.Norm
import java.util.concurrent.ConcurrentHashMap

/**
 * The book cut at the companion's limit: the installed text from its first sentence up to and
 * including the sentence at the place, and nothing after it; or, for a recording followed from its
 * transcript, the transcript from its start up to the last phrase that ended at the place heard.
 *
 * This is the one way book text reaches a request. It can only be made by cutting: [cut] of an
 * edition copies the text up to the end of the limit sentence and the sentence table up to that
 * row; [cut] of a transcript takes core's [TranscriptSoFar] cut and keeps its phrases, less the
 * recogniser's artefacts ([TranscriptCleaning]). The text after the place is not in this object at
 * all, so no search, neighbouring passage or recap made from it can reach past the place. Recaps
 * and earlier conversation are admitted to a request only through [mayUse], which checks that
 * they stop at or before the limit and were made from the same text.
 *
 * Sentence identifiers are the edition's; for a transcript each phrase is a sentence, numbered by
 * [PhraseIds] (its part, then its index in the part), and each part is a section, as a chapter is.
 * Immutable; cheap to make (one copy of the text up to the place); the word index for searching is
 * made on first use.
 */
class BookSoFar private constructor(
    /** The edition the book was cut from, or null when it was cut from a transcript. */
    val edition: EditionVersion?,
    /** The place the book is cut at; null when it was cut from a transcript ([heard]). */
    val place: TextPlace?,
    private val text: String,
    private val ids: IntArray,
    private val starts: IntArray,
    private val ends: IntArray,
    private val sectionIndex: IntArray,
    private val sectionList: List<Section>,
    val label: LimitLabel,
    private val heardFrom: FromTranscript? = null,
) {
    /** What a book cut from a transcript keeps of it, besides its text. */
    private class FromTranscript(
        val recording: String,
        val place: TranscriptPlace,
        /** The transcript of every part that has phrases in the book: what a recap of them depends on. */
        val parts: Map<Int, PartTranscript>,
        /** Per part with a transcript up to the place: how many of its phrases were heard, before any was left out. */
        val heardCount: Map<Int, Int>,
        /** When each row's phrase ends, in its part. */
        val rowEndMs: LongArray,
        val missing: List<MissingPart>,
        /** What the requests call each part in [missing]: its title only once heard. */
        val sentNames: Map<Int, String>,
    )

    companion object {
        /** Words of the opening shown in the limit's label. */
        const val LABEL_WORDS = 6

        /** A part's name in the requests: "Part 2 (Chapter Two)", or "Part 2" when it has no title (or none heard yet). */
        fun partName(part: Int, title: String?): String =
            if (title.isNullOrBlank()) "Part ${part + 1}" else "Part ${part + 1} (${title.trim()})"

        /** Whether the words of [title] are in [heard], one after another, in order. */
        internal fun heardInOrder(title: String, heard: String): Boolean {
            val t = Norm.words(title)
            if (t.isEmpty()) return false
            val h = Norm.words(heard)
            return (0..h.size - t.size).any { i -> t.indices.all { h[i + it] == t[it] } }
        }

        /**
         * The recording's [transcript] cut at [place], the place heard (a part and a time in it):
         * every phrase that ended at or before it, less the recogniser's artefacts. [partTitle]
         * gives a part's title (LibriVox's section title), or null. Null when [place] is not in the
         * recording, or when no phrase is heard up to it (no part up to the place has a transcript,
         * or nothing in them has been recognised and kept).
         */
        fun cut(transcript: RecordingTranscript, place: TranscriptPlace, partTitle: (Int) -> String?): BookSoFar? {
            if (place.part >= PhraseIds.MAX_PARTS) return null
            val soFar = TranscriptSoFar.cut(transcript, place) ?: return null
            class Row(val id: Int, val text: String, val startMs: Long, val endMs: Long)
            val rows = ArrayList<Row>()
            for (sp in soFar.parts) for ((i, t) in TranscriptCleaning.rows(sp.phrases)) {
                if (i >= PhraseIds.MAX_PHRASES) break
                rows += Row(PhraseIds.of(sp.part, i), t, sp.phrases[i].startMs, sp.phrases[i].endMs)
            }
            if (rows.isEmpty()) return null
            // A part's title (the catalog's, not heard) is sent only once it is heard: for a part
            // before the place's, which is heard through; for the place's own part, once its
            // words, in order, are in the phrases heard there.
            val sentTitles = HashMap<Int, String?>()
            fun sentTitle(p: Int): String? = sentTitles.getOrPut(p) {
                val title = partTitle(p)?.takeIf { it.isNotBlank() }
                when {
                    title == null || p > place.part -> null
                    p < place.part -> title
                    else -> title.takeIf { heardInOrder(it, rows.filter { r -> PhraseIds.part(r.id) == p }.joinToString(" ") { r -> r.text }) }
                }
            }
            val n = rows.size
            val ids = IntArray(n)
            val starts = IntArray(n)
            val ends = IntArray(n)
            val rowEnd = LongArray(n)
            val sectionIndex = IntArray(n)
            val sections = ArrayList<Section>()
            val sb = StringBuilder()
            var from = 0
            for ((k, r) in rows.withIndex()) {
                val part = PhraseIds.part(r.id)
                if (k > 0) {
                    val prev = rows[k - 1]
                    val prevPart = PhraseIds.part(prev.id)
                    if (part != prevPart) {
                        sections += Section(sections.size, partName(prevPart, sentTitle(prevPart)), ids[from], ids[k - 1])
                        from = k
                    }
                    sb.append(if (part != prevPart) "\n\n" else if (r.startMs - prev.endMs > PARAGRAPH_GAP_MS) "\n" else " ")
                }
                ids[k] = r.id
                starts[k] = sb.length
                sb.append(r.text)
                ends[k] = sb.length
                rowEnd[k] = r.endMs
                sectionIndex[k] = sections.size
            }
            val lastPart = PhraseIds.part(ids[n - 1])
            sections += Section(sections.size, partName(lastPart, sentTitle(lastPart)), ids[from], ids[n - 1])
            val text = sb.toString()
            val parts = soFar.parts.map { it.part }.toSet().associateWith { transcript.part(it)!! }
            val from0 = FromTranscript(
                recording = transcript.recording,
                place = place,
                parts = parts,
                heardCount = soFar.parts.associate { it.part to it.phrases.size },
                rowEndMs = rowEnd,
                missing = soFar.missing.map { MissingPart(it.part, partTitle(it.part), it.coverage) },
                sentNames = soFar.missing.associate { it.part to partName(it.part, sentTitle(it.part)) },
            )
            val label = LimitLabel(partTitle(lastPart)?.takeIf { it.isNotBlank() }?.trim() ?: "Part ${lastPart + 1}", opening(text, starts[n - 1], ends[n - 1]))
            return BookSoFar(null, null, text, ids, starts, ends, sectionIndex, sections, label, from0)
        }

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
            sections += Section(sections.size, titleInCut(inc, text, title, from, last, starts, ends), ids[from], ids[last])
            // The label is shown, never sent: it keeps the chapter's whole title.
            val label = LimitLabel(inc.chapterOfSentence(place.sentence)?.title, opening(text, starts[last], ends[last]))
            return BookSoFar(edition.version, place, text, ids, starts, ends, sectionIndex, sections, label)
        }

        /**
         * The label of [cut] of [edition] at [place], without cutting: null where that cut is null.
         * For the sheets, which show it at every saved place.
         */
        fun textLabel(edition: EditionText, place: TextPlace): LimitLabel? {
            if (place.edition != edition.version) return null
            val inc = edition.included
            val i = inc.sentences.indexOf(place.sentence)
            if (i < 0) return null
            return LimitLabel(inc.chapterOfSentence(place.sentence)?.title, opening(inc.text, inc.sentences.start(i), inc.sentences.end(i)))
        }

        /**
         * The label and the missing parts of [cut] of [transcript] at [place], without cutting:
         * only the last part with a phrase kept up to the place is cleaned, and no text is joined.
         * Null where that cut is null.
         */
        fun heardLabel(transcript: RecordingTranscript, place: TranscriptPlace, partTitle: (Int) -> String?): Pair<LimitLabel, List<MissingPart>>? {
            if (place.part >= PhraseIds.MAX_PARTS || place.part !in 0 until transcript.partCount) return null
            var label: LimitLabel? = null
            for (p in place.part downTo 0) {
                val t = transcript.part(p) ?: continue
                val heard = if (p < place.part) t.phrases else t.phrases.takeWhile { it.endMs <= place.ms }
                val last = TranscriptCleaning.rows(heard).lastOrNull { (i, _) -> i < PhraseIds.MAX_PHRASES } ?: continue
                label = LimitLabel(partTitle(p)?.takeIf { it.isNotBlank() }?.trim() ?: "Part ${p + 1}", opening(last.second, 0, last.second.length))
                break
            }
            label ?: return null
            // As TranscriptSoFar.cut names them: earlier parts not wholly transcribed, and the
            // place's own part when recognition has not reached the place.
            val missing = (0..place.part).mapNotNull { p ->
                val c = transcript.coverage(p)
                val t = transcript.part(p)
                val lacks = if (p < place.part) c != Coverage.Complete else t == null || !t.covers(place.ms)
                if (lacks) MissingPart(p, partTitle(p), c) else null
            }
            return label to missing
        }

        /** What the requests call a chapter whose title is not yet in the book so far, and whose heading has no sentence in it either. */
        const val CURRENT_CHAPTER = "the current chapter"

        /**
         * The title of the section holding the place, rows [from] to [last] of [text], as the
         * requests may name it: [title] when every word of it is in the section so far. A title
         * made of heading blocks that run past the place ("CHAPTER I." then "A Single Man", the
         * place on the first) is not: the section is then named by its heading sentences in the
         * book so far, or [CURRENT_CHAPTER].
         */
        private fun titleInCut(inc: libretto.core.IncludedText, text: String, title: String?, from: Int, last: Int, starts: IntArray, ends: IntArray): String? {
            if (title == null) return null
            val have = Norm.words(text.substring(starts[from], ends[last])).toSet()
            if (Norm.words(title).all { it in have }) return title
            val s = inc.sentences
            val heading = (from..last).takeWhile { k ->
                val b = inc.blocks.indexOf(s.block(k))
                b >= 0 && inc.blocks.kind(b) == libretto.core.BlockKind.HEADING
            }.joinToString(" ") { k -> text.substring(starts[k], ends[k]).trim() }.replace(Regex("\\s+"), " ").trim()
            return heading.ifEmpty { CURRENT_CHAPTER }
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

    /** The sentence at the place, the last one in this book (for a transcript, the last phrase heard that is sent). */
    val limit: Int get() = place?.sentence ?: ids[ids.size - 1]

    /** The book was cut from a transcript. */
    val isTranscript: Boolean get() = heardFrom != null

    /** For a book cut from a transcript, the place heard it was cut at; otherwise null. */
    val heard: TranscriptPlace? get() = heardFrom?.place

    /**
     * For a book cut from a transcript, what it lacks before the place, in part order: every
     * earlier part not wholly transcribed, and the place's own part when recognition has not
     * reached the place. Empty for an edition, and for a transcript that lacks nothing.
     */
    val missing: List<MissingPart> get() = heardFrom?.missing.orEmpty()

    /** What the requests call missing part [part]: "Part 3", with its title only once that is heard (P36). */
    internal fun sentName(part: Int): String = heardFrom?.sentNames?.get(part) ?: partName(part, null)

    /** For a transcript: where what is sent ends, the end of the last phrase in, in that part's audio. */
    private val stop: TranscriptStop? by lazy {
        val t = heardFrom ?: return@lazy null
        val part = PhraseIds.part(limit)
        TranscriptStop(t.recording, part, t.rowEndMs[ids.size - 1], t.parts.getValue(part).audio.sha1)
    }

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

    /**
     * Whether a stored recap may be used here: of this edition, and stopping at or before the place.
     * For a transcript: of this recording, stopping at or before the place, and made from exactly
     * the phrases this book has there, with the same audio and model ([TranscriptKey]): a recap of
     * one piece from that piece, a story from everything from the start up to where it stops.
     */
    fun mayUse(r: Recap): Boolean {
        val t = heardFrom ?: return r.edition == edition && r.to <= limit && r.from <= r.to && contains(r.from) && contains(r.to)
        val k = r.transcript ?: return false
        if (k.recording != t.recording || r.from > r.to || r.to > limit || !contains(r.from) || !contains(r.to)) return false
        when (r.kind) {
            Recap.Kind.PART -> if (PhraseIds.part(r.from) != PhraseIds.part(r.to)) return false
            Recap.Kind.STORY -> if (r.from != firstSentence) return false
        }
        return k.sha256 == fingerprint(r.from, r.to)
    }

    /**
     * Whether an earlier turn may be used here: made in this edition at a limit at or before this
     * one. For a transcript: made from this recording's transcript, and what was sent with it
     * ended no later than what this book sends ([TranscriptStop]): in an earlier part, or in the
     * same part's same audio at or before the end of the last phrase here.
     */
    fun mayUse(t: Turn): Boolean {
        // A turn made before the rules of what is sent left out a chapter's subtitle after the place may repeat it: not used.
        heardFrom ?: return t.edition == edition && t.limit <= limit && t.rules >= 2
        val s = t.transcript ?: return false
        val here = stop!!
        if (s.recording != here.recording) return false
        if (!(s.part < here.part || (s.part == here.part && s.ms <= here.ms && s.audioSha1 == here.audioSha1))) return false
        // And what was sent with it is still here, phrase for phrase: a part recognised again can
        // put the same words later. A turn kept without this record is not sent again.
        val sent = s.sent ?: return false
        if (sent.from > t.limit || !contains(sent.from) || !contains(t.limit)) return false
        return fingerprint(sent.from, t.limit) == sent.sha256
    }

    /** The recaps [store] keeps for what this book was cut from; each must still pass [mayUse]. */
    fun storedRecaps(store: RecapStore): List<Recap> = heardFrom?.let { store.transcriptRecaps(it.recording) } ?: store.recaps(edition!!)

    /** The turns [store] keeps for what this book was cut from; each must still pass [mayUse]. */
    fun storedTurns(store: ConversationStore): List<Turn> = heardFrom?.let { store.transcriptTurns(it.recording) } ?: store.turns(edition!!)

    /** A recap of sentences [from] to [to] of this book, with what it was made from. */
    internal fun newRecap(kind: Recap.Kind, from: Int, to: Int, text: String): Recap {
        val t = heardFrom ?: return Recap(edition, kind, from, to, text)
        return Recap(null, kind, from, to, text, TranscriptKey(t.recording, fingerprint(from, to)))
    }

    /** A turn of the conversation made at this book's limit. */
    internal fun newTurn(question: String, answer: String, at: Long): Turn =
        if (heardFrom == null) Turn(edition, limit, question, answer, at)
        else Turn(null, limit, question, answer, at, stop!!.copy(sent = SentKey(firstSentence, fingerprint(firstSentence, limit))))

    private val fingerprints = ConcurrentHashMap<Long, String>()

    /**
     * The checksum of what a recap of rows [from] to [to] of a transcript is made from
     * (formats.md section 14): for each part, the part, its audio and its model, then each phrase
     * sent, with its index.
     */
    private fun fingerprint(from: Int, to: Int): String = fingerprints.getOrPut((from.toLong() shl 32) or (to.toLong() and 0xffffffffL)) {
        val t = heardFrom!!
        val sb = StringBuilder("libretto transcript recap 2\nrecording ").append(escape(t.recording)).append('\n')
        var part = -1
        for (k in row(from)..row(to)) {
            val p = PhraseIds.part(ids[k])
            if (p != part) {
                part = p
                val pt = t.parts.getValue(p)
                sb.append("part ").append(p)
                    .append(" audio ").append(pt.audio.sha1 ?: "-").append(' ').append(pt.audio.sizeBytes?.toString() ?: "-")
                    .append(" model ").append(escape(pt.model.name)).append(' ').append(pt.model.sha256 ?: "-").append('\n')
            }
            sb.append(PhraseIds.phrase(ids[k])).append('\t').append(escape(rowText(k))).append('\n')
        }
        Checksums.sha256Hex(Checksums.utf8(sb.toString()))
    }

    private fun escape(s: String) = s.replace("\\", "\\\\").replace("\n", "\\n").replace("\t", "\\t")

    /** Where phrase [phrase] of part [part] stands against this transcript cut. */
    internal fun phraseAt(part: Int, phrase: Int): PhraseAt {
        val t = heardFrom ?: return PhraseAt.NONE
        if (part > t.place.part) return PhraseAt.LATER
        if (!PhraseIds.fits(part, phrase)) return PhraseAt.NONE
        val heard = t.heardCount[part] ?: 0
        return when {
            phrase < heard -> PhraseAt.HEARD
            part == t.place.part -> PhraseAt.LATER
            else -> PhraseAt.NONE
        }
    }

    /** The kept phrase nearest to phrase [phrase] of part [part] in that part: it, or the one before it, or the one after; null when the part has none. */
    internal fun keptNear(part: Int, phrase: Int): Int? {
        val id = PhraseIds.of(part, phrase)
        val i = java.util.Arrays.binarySearch(ids, id)
        if (i >= 0) return id
        val at = -i - 1
        if (at > 0 && PhraseIds.part(ids[at - 1]) == part) return ids[at - 1]
        if (at < ids.size && PhraseIds.part(ids[at]) == part) return ids[at]
        return null
    }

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

    /** Every word of the book so far, in order. */
    private val allWords: List<String> by lazy { norms.flatMap { it } }

    /** Where each word stands in [allWords]. */
    private val wordAt: Map<String, IntArray> by lazy {
        val at = HashMap<String, MutableList<Int>>()
        for ((i, w) in allWords.withIndex()) at.getOrPut(w) { ArrayList() } += i
        at.mapValues { it.value.toIntArray() }
    }

    /** Whether [run] (normalised words) is in the book so far, one word after another. */
    private fun inBook(run: List<String>): Boolean =
        wordAt[run[0]]?.any { p -> p + run.size <= allWords.size && run.indices.all { allWords[p + it] == run[it] } } ?: false

    /**
     * The longest run of [name]'s words, one after another, that the book so far has in that order
     * (the first such run when two are as long), each word as it was given; null when it has none
     * of them. A name read from the page can run on past the place (the end of the last phrase
     * heard, and the start of the next): the words not yet heard or read in that order are left
     * out, short and small ones too, so nothing after the place goes with the name, even a word
     * heard elsewhere on its own.
     */
    fun knownPartOf(name: String): String? {
        val words = Norm.wordSpans(name).map { name.substring(it.start, it.end) }
        val norm = words.map { Norm.normalizeWord(it) }
        var best: IntRange? = null
        for (i in words.indices) {
            for (j in i until words.size) {
                val run = norm.subList(i, j + 1)
                if (run.any { it.isEmpty() } || !inBook(run)) break
                if (best == null || j - i > best.last - best.first) best = i..j
            }
        }
        return best?.let { words.slice(it).joinToString(" ") }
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

/**
 * A part (from 0) before the place heard, or the place's own part, that the companion does not
 * have all of: [coverage] says how much there is ([Coverage.None], [Coverage.OtherAudio], or
 * [Coverage.Partly] up to its `throughMs`). [title] is the part's title, when known.
 */
data class MissingPart(val part: Int, val title: String?, val coverage: Coverage)

/** Where a phrase stands against a transcript cut: heard and in it, after the place, or not in the transcript at all. */
internal enum class PhraseAt { HEARD, LATER, NONE }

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
