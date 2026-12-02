package io.github.andrepaim.libretto.fake

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The test gateway's answer for a check by eye on the emulator: a stand-in that quotes where the text it was sent stops. */
class FakeGatewayStandInTest {
    private val story = """
        == Recap of CHAPTER I. The Ferry ==
        Seen: quenneth.

        == The text of CHAPTER II. The Inn, from its start up to the reader's place (the place is its last sentence) ==
        The inn stood at the crossing. A lamp burned in its one window, and the door was shut against the rain.

        == The reader's question ==
        Who keeps the inn?
    """.trimIndent()

    @Test fun itSaysItIsAStandInAndQuotesTheLastWordsOfTheBookTextUpToThePlace() {
        val answer = FakeGateway.standInAnswer(story)
        assertTrue(answer, answer.startsWith(FakeGateway.STAND_IN))
        assertTrue(answer, answer.endsWith("“…in its one window, and the door was shut against the rain.”"))
    }

    @Test fun forAPassageItQuotesTheTextAfterItUpToThePlaceOrThePassage() {
        val withAfter = "== The passage to explain ==\nShe rowed.\n\n== The text after the passage, up to the reader's place ==\nThe river was wide and slow."
        assertTrue(FakeGateway.standInAnswer(withAfter).endsWith("“…The river was wide and slow.”"))
        assertTrue(FakeGateway.standInAnswer("== The passage to explain ==\nShe rowed.").endsWith("“…She rowed.”"))
    }

    @Test fun aRecapRequestQuotesThePieceItWasGiven() {
        assertTrue(FakeGateway.standInAnswer("== CHAPTER I. The Ferry ==\nThe ferry left at dawn.").endsWith("“…The ferry left at dawn.”"))
    }

    @Test fun theGatewayAnswersWithWhatRespondGives() = runBlocking {
        val g = FakeGateway()
        g.respond = { FakeGateway.standInAnswer(it.input) }
        val pieces = StringBuilder()
        val text = g.complete("instructions", story) { pieces.append(it) }.text
        assertEquals(FakeGateway.standInAnswer(story), text)
        assertEquals(text, pieces.toString())
    }
}
