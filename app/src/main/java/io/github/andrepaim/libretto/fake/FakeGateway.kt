package io.github.andrepaim.libretto.fake

import io.github.andrepaim.libretto.ai.AiFailure
import io.github.andrepaim.libretto.ai.AiGateway
import io.github.andrepaim.libretto.ai.AiProblem
import io.github.andrepaim.libretto.ai.AiText
import kotlinx.coroutines.delay
import java.util.Collections

/**
 * A gateway that sends nothing anywhere: it streams [answer] word by word (each piece keeps the
 * space before the next word), [pieceDelayMs] apart, and returns it whole. With [failure] it throws
 * that problem as an [AiFailure], at once or after [failAfterPieces] pieces. The properties may be
 * changed between requests; [requests] records each one. With [respond], the answer is what it
 * gives for the request instead of [answer] ([standInAnswer] for a check by eye on a device).
 */
class FakeGateway(
    @Volatile var answer: String = DEFAULT_ANSWER,
    @Volatile var model: String = "fake-model",
    @Volatile var pieceDelayMs: Long = 0,
    @Volatile var failure: AiProblem? = null,
    @Volatile var failAfterPieces: Int = 0,
) : AiGateway {
    data class Request(val instructions: String, val input: String)

    val requests: MutableList<Request> = Collections.synchronizedList(mutableListOf())

    @Volatile var respond: ((Request) -> String)? = null

    override suspend fun complete(instructions: String, input: String, onDelta: (String) -> Unit): AiText {
        val request = Request(instructions, input)
        requests += request
        val text = respond?.invoke(request) ?: answer
        val problem = failure
        if (problem != null && failAfterPieces <= 0) throw AiFailure(problem)
        pieces(text).forEachIndexed { i, piece ->
            if (pieceDelayMs > 0) delay(pieceDelayMs)
            onDelta(piece)
            if (problem != null && i + 1 == failAfterPieces) throw AiFailure(problem)
        }
        if (problem != null) throw AiFailure(problem)
        return AiText(text, model)
    }

    companion object {
        const val DEFAULT_ANSWER = "This is a scripted answer from the test gateway. Nothing was sent anywhere, and no account was used."

        const val STAND_IN = "This is a stand-in answer from the test gateway: nothing was sent to ChatGPT."

        /** Words of the book text [standInAnswer] quotes. */
        const val QUOTED_WORDS = 12

        /**
         * An answer for a check by eye on a device where no account exists: it says it is a
         * stand-in and quotes the last words of the book text in [input] (the text up to the
         * reader's place; for a passage, the text after it up to the place, or the passage; for a
         * recap, its piece), so a person can see on the screen that the request stopped at the place.
         */
        fun standInAnswer(input: String): String {
            val blocks = Regex("(?m)^== (.*) ==\\n").findAll(input).toList()
            fun body(i: Int): String {
                val end = if (i + 1 < blocks.size) blocks[i + 1].range.first else input.length
                return input.substring(blocks[i].range.last + 1, end).trim()
            }
            val heads = blocks.map { it.groupValues[1] }
            val i = heads.indexOfLast { "up to the reader's place" in it }.takeIf { it >= 0 }
                ?: heads.indexOfFirst { it == "The passage to explain" }.takeIf { it >= 0 }
                ?: if (blocks.isEmpty()) -1 else 0
            val text = if (i < 0) input.trim() else body(i)
            val words = text.split(Regex("\\s+")).filter { it.isNotEmpty() }
            return "$STAND_IN The book text it was given ends: “…" + words.takeLast(QUOTED_WORDS).joinToString(" ") + "”"
        }

        /** Words with the spaces after them, so that the pieces joined give the text back. */
        fun pieces(text: String): List<String> = Regex("\\S+\\s*|\\s+").findAll(text).map { it.value }.toList()
    }
}
