package io.github.andrepaim.libretto.fake

import io.github.andrepaim.libretto.companion.AccountState
import io.github.andrepaim.libretto.companion.Answer
import io.github.andrepaim.libretto.companion.AnswerReport
import io.github.andrepaim.libretto.companion.Availability
import io.github.andrepaim.libretto.companion.Feature
import io.github.andrepaim.libretto.companion.Limit
import io.github.andrepaim.libretto.companion.NoPlace
import io.github.andrepaim.libretto.companion.Problem
import io.github.andrepaim.libretto.companion.ReportReason
import io.github.andrepaim.libretto.companion.SignInProblem
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The stand-in companion: scripted answers in pieces, every state and problem on demand, nothing sent anywhere. */
@OptIn(ExperimentalCoroutinesApi::class)
class FakeCompanionTest {
    /** The fake's state is kept by a collector in the background scope, which advanceUntilIdle leaves alone. */
    private fun TestScope.settle() {
        advanceTimeBy(60_000)
        runCurrent()
    }

    private val place = Limit.TextPlace(sentence = 40, chapter = "Chapter II", opening = "Curiouser and curiouser!")

    @Test fun anAnswerArrivesInPiecesAndEndsDone() = runTest {
        val fake = FakeCompanion(backgroundScope, MutableStateFlow(place), signedIn = true)
        fake.script.storySoFar = "Alice follows a White Rabbit down a hole and falls for a long time."
        val states = fake.storySoFar().toList()
        assertEquals(Answer.Waiting, states.first())
        val arriving = states.filterIsInstance<Answer.Arriving>().map { it.text }
        assertTrue("at least two pieces: $arriving", arriving.size >= 2)
        // Each piece holds everything so far, and it only grows.
        arriving.zipWithNext().forEach { (a, b) -> assertTrue("$a then $b", b.startsWith(a) && b.length > a.length) }
        val done = states.last() as Answer.Done
        assertEquals("Alice follows a White Rabbit down a hole and falls for a long time.", done.text)
    }

    @Test fun aProblemEndsTheAnswer() = runTest {
        val fake = FakeCompanion(backgroundScope, MutableStateFlow(place), signedIn = true)
        for (problem in listOf(Problem.AllowanceUsedUp(123L), Problem.NoNetwork, Problem.ServiceBusy, Problem.NoAccess, Problem.Failed)) {
            fake.script.problem = problem
            assertEquals(listOf(Answer.Waiting, Answer.Failed(problem)), fake.storySoFar().toList())
        }
        // Part-way through: some text has arrived, then the network goes.
        fake.script.problem = Problem.NoNetwork
        fake.script.failAfterPieces = 2
        val states = fake.storySoFar().toList()
        assertEquals(2, states.filterIsInstance<Answer.Arriving>().size)
        assertEquals(Answer.Failed(Problem.NoNetwork), states.last())
    }

    @Test fun needingToReconnectAlsoChangesTheAccount() = runTest {
        val fake = FakeCompanion(backgroundScope, MutableStateFlow(place), signedIn = true)
        fake.script.problem = Problem.NeedsReconnecting
        assertEquals(Answer.Failed(Problem.NeedsReconnecting), fake.storySoFar().toList().last())
        settle()
        assertEquals(AccountState.NeedsReconnecting, fake.state.value.account)
    }

    @Test fun aPassagePastThePlaceSendsNothing() = runTest {
        val fake = FakeCompanion(backgroundScope, MutableStateFlow(place), signedIn = true)
        assertEquals(listOf(Answer.PastYourPlace), fake.explain(41, "en").toList())
        assertEquals(listOf(Answer.PastYourPlace), fake.whoIs("White Rabbit", 41).toList())
        assertTrue(fake.requests.isEmpty())
        assertTrue(fake.explain(40, "en").toList().last() is Answer.Done)
        assertTrue(fake.whoIs("White Rabbit", 3).toList().last() is Answer.Done)
        assertEquals(listOf("explain 40 en", "whoIs White Rabbit 3"), fake.requests)
    }

    @Test fun aNameTheBookHasNotMentionedYetSendsNothing() = runTest {
        val fake = FakeCompanion(backgroundScope, MutableStateFlow(place), signedIn = true)
        fake.script.notYetNamed = setOf("Mock Turtle")
        assertEquals(listOf(Answer.NotInBookYet), fake.whoIs("Mock Turtle", 3).toList())
        assertTrue(fake.requests.isEmpty())
    }

    @Test fun aLongRecapSaysHowFarItHasGot() = runTest {
        val fake = FakeCompanion(backgroundScope, MutableStateFlow(place), signedIn = true)
        fake.script.preparing = 3
        val states = fake.storySoFar().toList()
        assertEquals(listOf(Answer.Waiting, Answer.Preparing(1, 3), Answer.Preparing(2, 3), Answer.Preparing(3, 3)), states.take(4))
        assertTrue(states.last() is Answer.Done)
    }

    @Test fun theConversationKeepsFinishedExchanges() = runTest {
        val fake = FakeCompanion(backgroundScope, MutableStateFlow(place), signedIn = true)
        fake.script.ask = { q -> "An answer to: $q" }
        fake.ask("Why does Alice keep changing size?").toList()
        fake.script.problem = Problem.ServiceBusy
        fake.ask("And then?").toList()
        assertEquals(listOf("Why does Alice keep changing size?"), fake.conversation.value.map { it.question })
        assertEquals("An answer to: Why does Alice keep changing size?", fake.conversation.value.single().answer)
    }

    /** The fake never opens a page: no request to OpenAI, ever. */
    private val opened = mutableListOf<String>()
    private val browser: (String) -> Unit = { opened += it }

    @Test fun signingInEndsAsTheScriptSays() = runTest {
        val fake = FakeCompanion(backgroundScope, MutableStateFlow(place))
        settle()
        assertEquals(Availability.NOT_SIGNED_IN, fake.state.value.availability)
        fake.notNow()
        settle()
        assertEquals(Availability.NOT_NOW, fake.state.value.availability)

        fake.script.signIn = SignInProblem.DECLINED
        fake.signIn(browser)
        runCurrent()
        assertEquals(AccountState.SigningIn, fake.state.value.account)
        settle()
        assertEquals(Availability.SIGN_IN_DECLINED, fake.state.value.availability)

        fake.script.signIn = null
        fake.signIn(browser)
        settle()
        assertEquals(AccountState.SignedIn(usingPlan = true), fake.state.value.account)
        assertFalse(fake.state.value.declined)
        fake.manageUsage(browser)
        assertEquals(1, fake.manageUsageOpened)
        fake.signOut()
        settle()
        assertEquals(AccountState.SignedOut(), fake.state.value.account)
        assertTrue("the fake opens nothing", opened.isEmpty())
    }

    @Test fun theLimitFollowsThePlace() = runTest {
        val limits = MutableStateFlow<Limit?>(null)
        val fake = FakeCompanion(backgroundScope, limits, noPlace = NoPlace.NOT_STARTED, signedIn = true)
        settle()
        assertEquals(Availability.NO_PLACE, fake.state.value.availability)
        assertEquals(NoPlace.NOT_STARTED, fake.state.value.noPlace)
        limits.value = place
        settle()
        assertEquals(place, fake.state.value.limit)
        assertEquals(Availability.ON, fake.state.value.availability)
    }

    @Test fun aReportIsKeptAndNotSent() = runTest {
        val fake = FakeCompanion(backgroundScope, MutableStateFlow(place), signedIn = true)
        val done = fake.storySoFar().toList().last() as Answer.Done
        val report = AnswerReport(done.ref, Feature.STORY_SO_FAR, ReportReason.GIVES_AWAY_LATER, "It says who wins.")
        assertTrue(fake.report(report))
        assertEquals(listOf(report), fake.reports)
    }

    @Test fun theAppsWordsInAQuestionProduceEachProblem() = runTest {
        // For the emulator check, where no test can set the script: the question names the problem.
        val fake = FakeCompanion(backgroundScope, MutableStateFlow(place), signedIn = true)
        assertEquals(Answer.Failed(Problem.ServiceBusy), fake.ask("[busy] Who is she?").toList().last())
        assertEquals(Answer.Failed(Problem.NoNetwork), fake.ask("[offline] Who is she?").toList().last())
        assertTrue(fake.ask("[allowance] Who is she?").toList().last().let { it is Answer.Failed && it.problem is Problem.AllowanceUsedUp })
        assertEquals(Answer.Failed(Problem.NoAccess), fake.ask("[no access] Who is she?").toList().last())
    }

    @Test fun aTranscriptRecordingHasAHeardLimitItsMissingPartsAndPhrases() = runTest {
        val missing = listOf(io.github.andrepaim.libretto.companion.MissingPart(1, "Chapter Two", null))
        val heard = Limit.Heard(part = 3, ms = 250_000, title = "Chapter Three", opening = "The bridge was gone…", missing = missing)
        val fake = FakeCompanion(backgroundScope, MutableStateFlow(heard), signedIn = true)
        assertEquals(missing, fake.state.value.missingParts)
        // An answer made without part 2 says so.
        assertEquals(missing, (fake.storySoFar().toList().last() as Answer.Done).missing)
        // A phrase of the heard part or before it is heard by default; one of a later part is not.
        assertTrue(fake.explainPhrase(2, 14, "en").toList().last() is Answer.Done)
        assertTrue(fake.whoIsInPhrase("Mara", 0, 3).toList().last() is Answer.Done)
        assertEquals(listOf(Answer.PastYourPlace), fake.explainPhrase(3, 0, "en").toList())
        // A test says where in the part the place falls, and which parts have no transcript.
        fake.script.phraseHeard = { part, phrase -> part < 2 || (part == 2 && phrase <= 20) }
        fake.script.noTranscript = setOf(1)
        assertEquals(listOf(Answer.PastYourPlace), fake.whoIsInPhrase("Mara", 2, 21).toList())
        assertEquals(listOf(Answer.NotInBookYet), fake.explainPhrase(1, 0, "en").toList())
        assertEquals(listOf("storySoFar", "explainPhrase 2 14 en", "whoIsInPhrase Mara 0 3"), fake.requests.toList())
        // On a text recording, the phrase features are not for it.
        val text = FakeCompanion(backgroundScope, MutableStateFlow(place), signedIn = true)
        assertEquals(Answer.Failed(Problem.Failed), text.explainPhrase(0, 0, "en").toList().last())
        assertEquals(emptyList<io.github.andrepaim.libretto.companion.MissingPart>(), (text.storySoFar().toList().last() as Answer.Done).missing)
    }
}
