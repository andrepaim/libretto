package libretto.core.companion

/**
 * How much the companion puts in one request, in characters of input (the instructions and a
 * few headings come on top). Of [chars]:
 * - [pieceChars], half, for book text: the size of the pieces a chapter is cut into for recaps,
 *   and so the most of the current chapter sent fresh;
 * - [recapChars], a quarter, for the recaps of everything before the current piece; when they
 *   grow past it, the oldest are folded into one recap of the story so far;
 * - [extraChars], a quarter, for what a feature adds: search excerpts, earlier conversation, the
 *   text around a passage.
 *
 * The pieces depend on [pieceChars], so a stored recap is reused only by a driver with the same
 * budget (a recap is found by the sentences it covers, which then match).
 */
class Budget(val chars: Int = DEFAULT_CHARS) {
    init {
        require(chars >= 400) { "a budget of $chars characters is too small to hold a sentence and its headings" }
    }

    val pieceChars: Int get() = chars / 2
    val recapChars: Int get() = chars / 4
    val extraChars: Int get() = chars / 4

    companion object {
        /**
         * 80,000 characters, about 20,000 tokens of English at four characters a token. A piece
         * is then 40,000 characters, about 7,000 words: most novel chapters (typically 3,000 to
         * 6,000 words) are one piece, so recaps are made chapter by chapter, and only long
         * chapters are split. 20,000 tokens is far inside the context of any model a ChatGPT
         * account offers today (128,000 tokens or more), leaves room for the instructions and
         * the answer, and keeps each request quick and its share of the person's allowance
         * modest; a larger budget would mean fewer, slower requests for a first recap of a long
         * book, a smaller one more of them.
         */
        const val DEFAULT_CHARS = 80_000
    }
}
