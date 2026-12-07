package libretto.core.companion

/**
 * The model, as the app's gateway offers it: sends [instructions] and [input], passes each piece
 * of the answer to [onDelta] as it arrives, and returns the whole answer. It may throw (no
 * network, an exhausted allowance); the driver lets that through and stores nothing for the
 * request that failed.
 */
fun interface Completer {
    suspend fun complete(instructions: String, input: String, onDelta: (String) -> Unit): String
}

/** The model gave an answer with no text (a refusal reaches the driver as one): nothing of the request is stored. */
class EmptyAnswer : Exception("The model's answer was empty")

/** What a feature gives back. */
sealed class Reply {
    /**
     * The model's answer, built from the book up to [label]'s place. [name]: for "Who is this?",
     * the name as it was sent (only its words the book so far has); null for the other features.
     */
    data class Answered(val text: String, val label: LimitLabel, val name: String? = null) : Reply()

    /**
     * "Explain this passage" on a passage reaching past the place: nothing was sent. [from] is the
     * first sentence of it after the place, for the screen's "Move my place here".
     */
    data class PastYourPlace(val from: Int) : Reply()

    /** "Who is this?" on a name the book has not mentioned up to the place: nothing was sent. */
    data class NotInBookYet(val name: String) : Reply()
}

/** Recaps being built before the answer: [done] of [total] requests (the total can grow while folding). */
data class Progress(val done: Int, val total: Int)

/**
 * The companion's four features, run end to end: from the book cut at the place, the missing
 * recaps are built and stored, then the final request is sent and its answer streamed to
 * `onDelta`. Only the final request is streamed; recaps being built are reported to
 * `onProgress`.
 *
 * Everything sent is built from a [BookSoFar]: book text only through it, stored recaps and
 * earlier turns only where [BookSoFar.mayUse] admits them (of this edition version, or of this
 * very transcript, stopping at or before the place). Search runs over the book so far and nothing
 * else. What the person types (a question, a name) is sent as typed. A book cut from a transcript
 * goes through the same four features; [whoIsInPhrase] and [explainPhrase] take its places.
 */
class CompanionDriver(
    private val completer: Completer,
    private val recaps: RecapStore,
    private val conversation: ConversationStore,
    val budget: Budget = Budget(),
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** The story so far: a recap from the beginning up to the place. */
    suspend fun storySoFar(book: BookSoFar, onDelta: (String) -> Unit = {}, onProgress: (Progress) -> Unit = {}): Reply {
        val (c, pieces) = context(book, onProgress)
        return send(Requests.storySoFar(c, pieces), book, onDelta)
    }

    /**
     * Ask about the book. The question is answered from the book so far, excerpts of it found by
     * searching it for the question's words, and the earlier turns made at or before this place.
     * The turn is stored with this limit once the answer is complete.
     */
    suspend fun ask(book: BookSoFar, question: String, onDelta: (String) -> Unit = {}, onProgress: (Progress) -> Unit = {}): Reply {
        require(question.isNotBlank()) { "an empty question" }
        val (c, pieces) = context(book, onProgress)
        val turns = newestThatFit(book.storedTurns(conversation).filter { book.mayUse(it) }, budget.extraChars / 2)
        val room = budget.extraChars - turns.sumOf { it.question.length + it.answer.length + 22 }
        val excerpts = book.search(question, room, exclude = c.current.from..c.current.to)
        val reply = send(Requests.ask(c, pieces, excerpts, turns, question), book, onDelta)
        if (reply is Reply.Answered) conversation.add(book.newTurn(question, reply.text, clock()))
        return reply
    }

    /**
     * Who is this? [name] is what the person long-pressed; [pressedAt] the sentence it was
     * pressed in. Only the words of the name that the book so far has are sent (a name read from
     * the page can run on past the place); the sentence it was pressed in is sent only if it is at
     * or before the place, and the context is only the book so far. A name the book so far never
     * mentions sends nothing.
     */
    suspend fun whoIs(book: BookSoFar, name: String, pressedAt: Int? = null, onDelta: (String) -> Unit = {}, onProgress: (Progress) -> Unit = {}): Reply {
        require(name.isNotBlank()) { "an empty name" }
        val known = book.knownPartOf(name) ?: return Reply.NotInBookYet(name)
        return whoIsKnown(book, known, pressedAt, onDelta, onProgress)
    }

    private suspend fun whoIsKnown(book: BookSoFar, name: String, pressedAt: Int?, onDelta: (String) -> Unit, onProgress: (Progress) -> Unit): Reply {
        val mentions = book.mentions(name)
        if (mentions.isEmpty()) return Reply.NotInBookYet(name)
        val (c, pieces) = context(book, onProgress)
        val pressed = pressedAt?.let { book.passage(it) }
        val current = c.current.from..c.current.to
        // The first mention, where the person is introduced, then the latest ones.
        val rows = mentions.filter { it !in current && it != pressedAt }.map { book.rowOf(it) }
        val order = if (rows.isEmpty()) rows else listOf(rows.first()) + rows.drop(1).reversed()
        val excerpts = book.gather(order, budget.extraChars - (pressed?.text?.length ?: 0), current, neighbours = 0)
        return send(Requests.whoIs(c, pieces, name, excerpts, pressed), book, onDelta).copy(name = name)
    }

    /**
     * Explain sentences [from] to [to], in [language] (English by default). A passage reaching
     * past the place sends nothing and gives [Reply.PastYourPlace]. The text around it is taken
     * from the book so far: before it, and after it only up to the place.
     */
    suspend fun explain(book: BookSoFar, from: Int, to: Int = from, language: String? = null, onDelta: (String) -> Unit = {}): Reply {
        require(from <= to) { "a passage from $from to $to" }
        val passage = book.passage(from, to)
        if (passage == null) {
            val past = if (from > book.limit) from else maxOf(from, book.limit + 1)
            return Reply.PastYourPlace(past)
        }
        val before = book.before(from, budget.extraChars)
        val after = book.after(to, budget.extraChars / 2)
        return send(Requests.explain(book, passage, before, after, language?.takeIf { it.isNotBlank() } ?: "English"), book, onDelta)
    }

    /**
     * Who is this? for a book cut from a transcript: [name] was pressed in phrase [phrase] (from 0)
     * of part [part] (from 0). A phrase not yet heard sends nothing and gives
     * [Reply.PastYourPlace]; a phrase of a part the transcript does not have, [Reply.NotInBookYet].
     * Otherwise as [whoIs], the phrase sent as the sentence the name was pressed in (unless it was
     * left out as an artefact).
     */
    suspend fun whoIsInPhrase(book: BookSoFar, name: String, part: Int, phrase: Int, onDelta: (String) -> Unit = {}, onProgress: (Progress) -> Unit = {}): Reply {
        require(book.isTranscript) { "a phrase is a place in a transcript" }
        return when (book.phraseAt(part, phrase)) {
            PhraseAt.LATER -> Reply.PastYourPlace(laterId(book, part, phrase))
            PhraseAt.NONE -> Reply.NotInBookYet(name)
            PhraseAt.HEARD -> whoIs(book, name, PhraseIds.of(part, phrase).takeIf { book.contains(it) }, onDelta, onProgress)
        }
    }

    /**
     * Explain this passage, for a book cut from a transcript: phrase [phrase] of part [part], both
     * from 0. A phrase not yet heard sends nothing and gives [Reply.PastYourPlace]; one of a part
     * the transcript does not have, [Reply.NotInBookYet]. A phrase left out as an artefact (a
     * notice, a tag) is explained by the nearest phrase kept in its part.
     */
    suspend fun explainPhrase(book: BookSoFar, part: Int, phrase: Int, language: String? = null, onDelta: (String) -> Unit = {}): Reply {
        require(book.isTranscript) { "a phrase is a place in a transcript" }
        val what = "phrase ${phrase + 1} of part ${part + 1}"
        return when (book.phraseAt(part, phrase)) {
            PhraseAt.LATER -> Reply.PastYourPlace(laterId(book, part, phrase))
            PhraseAt.NONE -> Reply.NotInBookYet(what)
            PhraseAt.HEARD -> {
                val row = book.keptNear(part, phrase) ?: return Reply.NotInBookYet(what)
                explain(book, row, row, language, onDelta)
            }
        }
    }

    private fun laterId(book: BookSoFar, part: Int, phrase: Int): Int =
        if (PhraseIds.fits(part, phrase)) PhraseIds.of(part, phrase) else book.limit + 1

    private suspend fun send(r: Request, book: BookSoFar, onDelta: (String) -> Unit): Reply.Answered =
        Reply.Answered(complete(r, onDelta), book.label)

    /** The model's answer to [r]; an empty one is never kept as a recap, a turn or an answer ([EmptyAnswer]). */
    private suspend fun complete(r: Request, onDelta: (String) -> Unit): String =
        completer.complete(r.instructions, r.input, onDelta).also { if (it.isBlank()) throw EmptyAnswer() }

    private fun newestThatFit(turns: List<Turn>, chars: Int): List<Turn> {
        val out = ArrayList<Turn>()
        var used = 0
        for (t in turns.asReversed()) {
            val cost = t.question.length + t.answer.length + 22
            if (used + cost > chars) break
            out += t; used += cost
        }
        return out.asReversed()
    }

    /**
     * The recaps standing for the book before the current piece, building and storing what is
     * missing: a stored recap of the story up to the latest piece one exists for, then a recap
     * of each piece after it; when these grow past [Budget.recapChars], the oldest are folded
     * into one recap of the story so far, which is stored too.
     */
    private suspend fun context(book: BookSoFar, onProgress: (Progress) -> Unit): Pair<Context, Pieces> {
        val pieces = book.pieces(budget.pieceChars)
        val complete = pieces.complete
        // The rule: of this edition version (or this very transcript), stopping at or before the place. Nothing else is read.
        val usable = book.storedRecaps(recaps).filter { book.mayUse(it) }
        var storyAt = -1
        var story: Pair<Piece, Recap>? = null
        for (r in usable) {
            if (r.kind != Recap.Kind.STORY || r.from != book.firstSentence) continue
            val i = complete.indexOfFirst { it.to == r.to }
            if (i > storyAt) { storyAt = i; story = complete[i] to r }
        }
        val after = complete.drop(storyAt + 1)
        fun stored(p: Piece) = usable.firstOrNull { it.kind == Recap.Kind.PART && it.from == p.from && it.to == p.to }
        var total = after.count { stored(it) == null }
        var done = 0
        val parts = ArrayList<Pair<Piece, Recap>>()
        for (p in after) {
            val r = stored(p) ?: run {
                val req = Requests.recapPart(book, p, pieces)
                val text = complete(req) {}
                book.newRecap(Recap.Kind.PART, p.from, p.to, text).also { recaps.put(it); onProgress(Progress(++done, total)) }
            }
            parts += p to r
        }
        while (parts.isNotEmpty() && (story?.second?.text?.length ?: 0) + parts.sumOf { it.second.text.length } > budget.recapChars) {
            // Fold the story so far with as many of the oldest parts as fit one request (at least one).
            var size = story?.second?.text?.length ?: 0
            var n = 0
            while (n < parts.size && (n == 0 || size + parts[n].second.text.length <= budget.chars)) { size += parts[n].second.text.length; n++ }
            val taken = parts.subList(0, n).toList()
            total++
            val req = Requests.fold(book, story, taken, pieces)
            val text = complete(req) {}
            val last = taken.last().first
            val r = book.newRecap(Recap.Kind.STORY, book.firstSentence, last.to, text)
            recaps.put(r)
            onProgress(Progress(++done, total))
            story = last to r
            repeat(n) { parts.removeAt(0) }
        }
        return Context.of(book, story, parts, pieces.current) to pieces
    }
}
