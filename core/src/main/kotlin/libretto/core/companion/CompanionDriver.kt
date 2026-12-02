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

/** What a feature gives back. */
sealed class Reply {
    /** The model's answer, built from the book up to [label]'s place. */
    data class Answered(val text: String, val label: LimitLabel) : Reply()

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
 * earlier turns only where [BookSoFar.mayUse] admits them (of this edition version, stopping at or
 * before the place). Search runs over the book so far and nothing else. What the person types
 * (a question, a name) is sent as typed.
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
        val turns = newestThatFit(conversation.turns(book.edition).filter { book.mayUse(it) }, budget.extraChars / 2)
        val room = budget.extraChars - turns.sumOf { it.question.length + it.answer.length + 22 }
        val excerpts = book.search(question, room, exclude = c.current.from..c.current.to)
        val reply = send(Requests.ask(c, pieces, excerpts, turns, question), book, onDelta)
        if (reply is Reply.Answered) conversation.add(Turn(book.edition, book.limit, question, reply.text, clock()))
        return reply
    }

    /**
     * Who is this? [name] is what the person long-pressed; [pressedAt] the sentence it was
     * pressed in. The name is sent even when it was pressed after the place, since the person
     * chose it; the sentence it was pressed in is sent only if it is at or before the place, and
     * the context is only the book so far. A name the book so far never mentions sends nothing.
     */
    suspend fun whoIs(book: BookSoFar, name: String, pressedAt: Int? = null, onDelta: (String) -> Unit = {}, onProgress: (Progress) -> Unit = {}): Reply {
        require(name.isNotBlank()) { "an empty name" }
        val mentions = book.mentions(name)
        if (mentions.isEmpty()) return Reply.NotInBookYet(name)
        val (c, pieces) = context(book, onProgress)
        val pressed = pressedAt?.let { book.passage(it) }
        val current = c.current.from..c.current.to
        // The first mention, where the person is introduced, then the latest ones.
        val rows = mentions.filter { it !in current && it != pressedAt }.map { book.rowOf(it) }
        val order = if (rows.isEmpty()) rows else listOf(rows.first()) + rows.drop(1).reversed()
        val excerpts = book.gather(order, budget.extraChars - (pressed?.text?.length ?: 0), current, neighbours = 0)
        return send(Requests.whoIs(c, pieces, name, excerpts, pressed), book, onDelta)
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

    private suspend fun send(r: Request, book: BookSoFar, onDelta: (String) -> Unit): Reply =
        Reply.Answered(completer.complete(r.instructions, r.input, onDelta), book.label)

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
        // The rule: of this edition version, stopping at or before the place. Nothing else is read.
        val usable = recaps.recaps(book.edition).filter { book.mayUse(it) }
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
                val text = completer.complete(req.instructions, req.input) {}
                Recap(book.edition, Recap.Kind.PART, p.from, p.to, text).also { recaps.put(it); onProgress(Progress(++done, total)) }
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
            val text = completer.complete(req.instructions, req.input) {}
            val last = taken.last().first
            val r = Recap(book.edition, Recap.Kind.STORY, book.firstSentence, last.to, text)
            recaps.put(r)
            onProgress(Progress(++done, total))
            story = last to r
            repeat(n) { parts.removeAt(0) }
        }
        return Context.of(book, story, parts, pieces.current) to pieces
    }
}
