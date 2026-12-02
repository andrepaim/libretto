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
 * changed between requests; [requests] records each one.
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

    override suspend fun complete(instructions: String, input: String, onDelta: (String) -> Unit): AiText {
        requests += Request(instructions, input)
        val text = answer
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

        /** Words with the spaces after them, so that the pieces joined give the text back. */
        fun pieces(text: String): List<String> = Regex("\\S+\\s*|\\s+").findAll(text).map { it.value }.toList()
    }
}
