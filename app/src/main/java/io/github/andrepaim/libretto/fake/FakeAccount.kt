package io.github.andrepaim.libretto.fake

import io.github.andrepaim.libretto.ai.Account
import io.github.andrepaim.libretto.ai.AccountState
import io.github.andrepaim.libretto.ai.AiProblem
import io.github.andrepaim.libretto.ai.Browser
import kotlinx.coroutines.flow.MutableStateFlow
import libretto.core.companion.ConversationOwner

/**
 * An account that holds no tokens and never opens the browser. Everything happens at once, on the
 * calling thread. [state] may be set directly to show any state; a sign-in ends as [signInResult] says.
 */
class FakeAccount(initial: AccountState = AccountState.SignedOut()) : Account {
    sealed interface SignInResult {
        /** Signed in at once, with [MODELS]. */
        data object Succeeds : SignInResult
        /** Stays in the browser step until [finishSignIn] or [cancelSignIn]. */
        data object Waits : SignInResult
        /** Ends signed out with [problem]. */
        data class Fails(val problem: AiProblem) : SignInResult
    }

    override val state = MutableStateFlow(initial)

    @Volatile var signInResult: SignInResult = SignInResult.Succeeds
    var signIns = 0
        private set
    var signOuts = 0
        private set
    var retries = 0
        private set

    override fun signIn(browser: Browser) {
        if (state.value is AccountState.SigningIn) return
        signIns++
        state.value = AccountState.SigningIn(AccountState.SigningIn.Step.IN_BROWSER)
        when (val result = signInResult) {
            SignInResult.Succeeds -> finishSignIn()
            SignInResult.Waits -> Unit
            is SignInResult.Fails -> finishSignIn(result.problem)
        }
    }

    /** Ends a sign-in: signed in with [MODELS], or, with a [problem], signed out with it. */
    fun finishSignIn(problem: AiProblem? = null) {
        state.value = if (problem == null) AccountState.SignedIn(MODELS) else AccountState.SignedOut(problem)
    }

    override fun cancelSignIn() {
        if (state.value is AccountState.SigningIn) state.value = AccountState.SignedOut(AiProblem.SignInDeclined)
    }

    override fun retrySignIn() {
        retries++
        finishSignIn((signInResult as? SignInResult.Fails)?.problem)
    }

    override fun signOut() {
        signOuts++
        state.value = AccountState.SignedOut()
    }

    override fun refreshModels() {
        if (state.value is AccountState.SignedIn) state.value = AccountState.SignedIn(MODELS)
    }

    /** What a refresh refused by OpenAI does to the real account. */
    fun loseConnection() {
        state.value = AccountState.NeedsReconnecting()
    }

    /** The verified subject of the account connected, as the real one keeps it; a test may sign in as another. */
    @Volatile var subject: String = "fake-subject"

    override suspend fun owner(salt: String): ConversationOwner? =
        if (state.value is AccountState.SignedIn) ConversationOwner.of(salt, subject) else null

    companion object {
        val MODELS = listOf("fake-model", "fake-model-mini")
    }
}
