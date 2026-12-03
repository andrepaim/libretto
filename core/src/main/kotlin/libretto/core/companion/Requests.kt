package libretto.core.companion

import libretto.core.transcript.Coverage

/**
 * One request to the model: the instructions and the input, as plain strings. Made only here,
 * from a [BookSoFar] and what it admits ([BookSoFar.mayUse]); the app sends it as it is.
 */
class Request internal constructor(val instructions: String, val input: String) {
    override fun toString() = "Request(${instructions.length} + ${input.length} characters)"
}

/**
 * What stands for the book before the current piece in a request: a recap of the story up to
 * some piece, then recaps of the pieces after it, then the current piece's text up to the place.
 * Made only by [of], which refuses anything [book] may not use, so a later recap cannot get in
 * by mistake even if a caller passes one.
 */
internal class Context private constructor(
    val book: BookSoFar,
    val story: Pair<Piece, Recap>?,
    val parts: List<Pair<Piece, Recap>>,
    val current: Piece,
) {
    companion object {
        fun of(book: BookSoFar, story: Pair<Piece, Recap>?, parts: List<Pair<Piece, Recap>>, current: Piece): Context {
            for ((piece, r) in listOfNotNull(story) + parts) {
                require(book.mayUse(r)) { "a recap stopping at sentence ${r.to} is not for the book up to sentence ${book.limit}" }
                require(piece.to == r.to && piece.to < current.from) { "a recap does not belong before the current piece" }
            }
            require(current.to == book.limit) { "the current piece does not end at the place" }
            return Context(book, story, parts, current)
        }
    }

    /** The current piece's text, from its start up to and including the sentence at the place. */
    val fresh: String get() = book.text(current.from, current.to)

    val recapChars: Int get() = (listOfNotNull(story) + parts).sumOf { it.second.text.length }
}

/**
 * The instructions and inputs of every request the companion makes. For a book cut from an
 * edition they are as they were in Phase 3, byte for byte; a book cut from a transcript adds
 * [TRANSCRIPT] to the rules, names its pieces "piece" rather than "part" (its sections are the
 * recording's parts), and says in the input which parts it lacks.
 */
internal object Requests {
    /** The rules every request carries, before the feature's own. */
    private val RULES = """
        You are the reading companion in Libretto, an app for reading books and listening to them. The reader is partway through a book. You are given only the part of the book before the reader's place, or recaps made from that part.
        Use only the text supplied in the input. Do not use anything else you may know about this book, its author, its later chapters, its ending, its adaptations or what has been written about it, even if you recognise the book. Do not hint at what happens later, and do not say that something will matter later.
        When the supplied text does not answer, say plainly that up to the reader's place the book has not told yet. Do not guess.
        Write plain text, without headings or markdown.
    """.trimIndent()

    /** What a request made from a transcript adds to [RULES]. */
    private val TRANSCRIPT = """
        The text is not the printed book: it is a transcript made by speech recognition from an audiobook recording, up to the point the listener has heard, in sections that follow the recording's parts. Speech recognition mishears words and misspells names, so read past such slips and do not remark on them; when you name someone, write the name as the transcript most often writes it.
        If the input names parts that have no transcript yet, you know nothing of what happens in them: do not guess, and where it matters say plainly that what you write leaves them out.
    """.trimIndent()

    private fun instructions(feature: String, book: BookSoFar) =
        (if (book.isTranscript) RULES + "\n" + TRANSCRIPT else RULES) + "\n\n" + feature.trimIndent()

    private fun name(title: String?) = title ?: "the opening pages"

    private fun pieceName(p: Piece, pieces: Pieces, book: BookSoFar): String {
        val parts = (pieces.complete + pieces.current).count { it.section == p.section }
        val word = if (book.isTranscript) "piece" else "part"
        return if (parts > 1) "${name(p.section.title)}, $word ${p.part}" else name(p.section.title)
    }

    /** "12:30", or "1:02:03" past the hour. */
    private fun clock(ms: Long): String {
        val s = ms / 1000
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    }

    /** For a transcript that lacks parts before the place: which, and how much of each it has. */
    private fun missing(book: BookSoFar): String {
        if (book.missing.isEmpty()) return ""
        val out = StringBuilder("== Parts of the recording up to the listener's place that the transcript does not have ==\n")
        for (m in book.missing) {
            out.append(BookSoFar.partName(m.part, m.title)).append(": ")
            out.append(
                when (val c = m.coverage) {
                    is Coverage.Partly -> "transcribed only up to ${clock(c.throughMs)}."
                    Coverage.OtherAudio -> "no transcript yet of the audio it has now."
                    else -> "no transcript yet."
                },
            ).append('\n')
        }
        return out.append('\n').toString()
    }

    // --- recaps, built and stored ------------------------------------------------------------

    fun recapPart(book: BookSoFar, piece: Piece, pieces: Pieces): Request {
        require(piece in pieces.complete) { "a stored recap is made only of a piece that ends before the place" }
        return Request(
            instructions(
                """
                Write a recap of the part of the book given in the input: what happens in it, in order, and who appears, with what the text says about each of them. Keep names exactly as the text writes them. Use at most 200 words, in the language of the book's text. The recap is stored and later given to you in place of this text, so keep every event and every name a reader might ask about.
                """,
                book,
            ),
            "== ${pieceName(piece, pieces, book)} ==\n${book.text(piece.from, piece.to)}",
        )
    }

    fun fold(book: BookSoFar, story: Pair<Piece, Recap>?, parts: List<Pair<Piece, Recap>>, pieces: Pieces): Request {
        for ((_, r) in listOfNotNull(story) + parts) require(book.mayUse(r))
        val input = StringBuilder()
        story?.let { (p, r) -> input.append("== Recap of the story from the beginning to the end of ${pieceName(p, pieces, book)} ==\n").append(r.text).append("\n\n") }
        for ((p, r) in parts) input.append("== Recap of ${pieceName(p, pieces, book)} ==\n").append(r.text).append("\n\n")
        return Request(
            instructions(
                """
                The input holds recaps of consecutive parts of a book, in order, from its beginning. Combine them into one recap of the story from the beginning to the end of the last part: what happens, in order, and who the people are. Keep names exactly as written, and add nothing the recaps do not say. Use at most 400 words, in the language of the recaps.
                """,
                book,
            ),
            input.toString().trimEnd(),
        )
    }

    private fun context(c: Context, pieces: Pieces): String {
        val book = c.book
        val out = StringBuilder(missing(book))
        c.story?.let { (p, r) -> out.append("== Recap of the story from the beginning to the end of ${pieceName(p, pieces, book)} ==\n").append(r.text).append("\n\n") }
        for ((p, r) in c.parts) out.append("== Recap of ${pieceName(p, pieces, book)} ==\n").append(r.text).append("\n\n")
        out.append("== The text of ${pieceName(c.current, pieces, book)}, from its start up to the reader's place (the place is its last sentence) ==\n")
        out.append(c.fresh)
        return out.toString()
    }

    // --- the four features -------------------------------------------------------------------

    fun storySoFar(c: Context, pieces: Pieces): Request = Request(
        instructions(
            """
            Write "The story so far": a recap of the book from its beginning up to the reader's place, for a reader coming back to it. The input gives recaps of the earlier parts and then the text of the current part, which ends at the reader's place. Tell it in order and end with where the story stands at the reader's place. Use at most 250 words, in the language of the book's text.
            """,
            c.book,
        ),
        context(c, pieces),
    )

    fun ask(c: Context, pieces: Pieces, excerpts: List<Passage>, turns: List<Turn>, question: String): Request {
        for (t in turns) require(c.book.mayUse(t)) { "a turn made at sentence ${t.limit} is not for the book up to sentence ${c.book.limit}" }
        val out = StringBuilder(context(c, pieces))
        if (excerpts.isNotEmpty()) {
            out.append("\n\n== Excerpts from earlier in the book that may bear on the question ==")
            for (p in excerpts) out.append("\n[").append(name(c.book.sectionOf(p.from).title)).append("] ").append(p.text)
        }
        if (turns.isNotEmpty()) {
            out.append("\n\n== Earlier questions and answers in this conversation ==")
            for (t in turns) out.append("\nReader: ").append(t.question).append("\nCompanion: ").append(t.answer)
        }
        out.append("\n\n== The reader's question ==\n").append(question)
        return Request(
            instructions(
                """
                Answer the reader's question about the book from the input alone: the recaps, the text of the current part, the excerpts and the earlier conversation, all of which come from the book before the reader's place. If the answer is not there, say that up to the reader's place the book has not told, and give what it has told that bears on the question, if anything. Be brief: a few sentences, in the language of the question.
                """,
                c.book,
            ),
            out.toString(),
        )
    }

    fun whoIs(c: Context, pieces: Pieces, name: String, excerpts: List<Passage>, pressed: Passage?): Request {
        val out = StringBuilder(context(c, pieces))
        if (excerpts.isNotEmpty()) {
            out.append("\n\n== Passages from earlier in the book that mention the name ==")
            for (p in excerpts) out.append("\n[").append(name(c.book.sectionOf(p.from).title)).append("] ").append(p.text)
        }
        if (pressed != null) out.append("\n\n== The sentence where the reader chose the name ==\n").append(pressed.text)
        out.append("\n\n== The name ==\n").append(name)
        return Request(
            instructions(
                """
                Tell the reader who or what the name in the input is, so far: what the book has said about them up to the reader's place, and how they stand to the other people in it. If the book says little, say so, and do not fill in from anywhere else. A few sentences, in the language of the book's text.
                """,
                c.book,
            ),
            out.toString(),
        )
    }

    fun explain(book: BookSoFar, passage: Passage, before: Passage?, after: Passage?, language: String): Request {
        require(book.contains(passage.to) && (after == null || book.contains(after.to)))
        val out = StringBuilder()
        if (before != null) out.append("== The text just before the passage ==\n").append(before.text).append("\n\n")
        out.append("== The passage to explain ==\n").append(passage.text)
        if (after != null) out.append("\n\n== The text after the passage, up to the reader's place ==\n").append(after.text)
        return Request(
            instructions(
                """
                Explain the passage in the input to a reader of the book: old or unusual words, references, turns of phrase, and the sense of long sentences. Use the text around it only to understand it, and do not tell what happens after it. Keep it short: a few sentences. Write in $language.
                """,
                book,
            ),
            out.toString(),
        )
    }
}
