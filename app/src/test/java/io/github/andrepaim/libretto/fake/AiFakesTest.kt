package io.github.andrepaim.libretto.fake

import io.github.andrepaim.libretto.ai.AccountState
import io.github.andrepaim.libretto.ai.AiFailure
import io.github.andrepaim.libretto.ai.AiProblem
import io.github.andrepaim.libretto.ai.AiText
import io.github.andrepaim.libretto.ai.Browser
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AiFakesTest {
    private val noBrowser = Browser { error("The fake account never opens a browser") }

    @Test fun `the fake gateway streams its scripted answer in pieces and records the request`() = runBlocking {
        val gateway = FakeGateway(answer = "Call me Ishmael. Some years ago", model = "fake-a")
        val pieces = mutableListOf<String>()
        assertEquals(AiText("Call me Ishmael. Some years ago", "fake-a"), gateway.complete("Be brief.", "Who speaks?") { pieces += it })
        assertTrue(pieces.size > 1)
        assertEquals("Call me Ishmael. Some years ago", pieces.joinToString(""))
        assertEquals(listOf(FakeGateway.Request("Be brief.", "Who speaks?")), gateway.requests)
    }

    @Test fun `the fake gateway fails with each problem, before or during the answer`() = runBlocking {
        val all = listOf(AiProblem.SignInDeclined, AiProblem.NeedsReconnecting, AiProblem.AllowanceUsedUp, AiProblem.NoAccess,
            AiProblem.ServiceUnavailable, AiProblem.NoNetwork, AiProblem.Failed)
        for (problem in all) {
            val before = FakeGateway(failure = problem)
            val seen = mutableListOf<String>()
            assertEquals(problem, assertThrows(AiFailure::class.java) { runBlocking { before.complete("i", "x") { seen += it } } }.problem)
            assertTrue(seen.isEmpty())
            val during = FakeGateway(answer = "one two three four", failure = problem, failAfterPieces = 2)
            assertEquals(problem, assertThrows(AiFailure::class.java) { runBlocking { during.complete("i", "x") { seen += it } } }.problem)
            assertEquals(2, seen.size)
        }
    }

    @Test fun `the pieces can be paced, on the test's clock`() = runTest {
        val gateway = FakeGateway(answer = "one two three", pieceDelayMs = 100)
        val pieces = mutableListOf<String>()
        val answer = async { gateway.complete("i", "x") { pieces += it } }
        runCurrent(); assertTrue(pieces.isEmpty())
        advanceTimeBy(101); assertEquals(1, pieces.size)
        advanceTimeBy(300); assertEquals("one two three", answer.await().text)
    }

    @Test fun `the fake account signs in at once, or waits, or fails as scripted`() {
        val account = FakeAccount()
        assertEquals(AccountState.SignedOut(), account.state.value)
        account.signIn(noBrowser)
        assertEquals(AccountState.SignedIn(FakeAccount.MODELS), account.state.value)
        account.signOut()
        assertEquals(AccountState.SignedOut(), account.state.value)

        account.signInResult = FakeAccount.SignInResult.Waits
        account.signIn(noBrowser)
        assertEquals(AccountState.SigningIn(AccountState.SigningIn.Step.IN_BROWSER), account.state.value)
        account.cancelSignIn()
        assertEquals(AccountState.SignedOut(AiProblem.SignInDeclined), account.state.value)
        account.signIn(noBrowser)
        account.finishSignIn(AiProblem.NoAccess)
        assertEquals(AccountState.SignedOut(AiProblem.NoAccess), account.state.value)

        account.signInResult = FakeAccount.SignInResult.Fails(AiProblem.NoNetwork)
        account.signIn(noBrowser)
        assertEquals(AccountState.SignedOut(AiProblem.NoNetwork), account.state.value)
        assertEquals(4, account.signIns)
        assertEquals(1, account.signOuts)
    }

    @Test fun `the fake account can start in any state and loses its connection on demand`() {
        val account = FakeAccount(AccountState.SignedIn())
        account.refreshModels()
        assertEquals(AccountState.SignedIn(FakeAccount.MODELS), account.state.value)
        account.loseConnection()
        assertEquals(AccountState.NeedsReconnecting(), account.state.value)
        account.state.value = AccountState.Checking
        assertEquals(AccountState.Checking, account.state.value)
    }
}
