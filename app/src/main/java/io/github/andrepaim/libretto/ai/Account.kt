package io.github.andrepaim.libretto.ai

import android.app.Activity
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import kotlinx.coroutines.flow.StateFlow
import libretto.core.companion.ConversationOwner

/**
 * The person's ChatGPT account, for the screens. Every call returns at once and does its work off
 * the main thread; what happens shows in [state]. Nothing here throws, and no state of the account
 * stops listening or reading.
 */
interface Account {
    val state: StateFlow<AccountState>

    /** Verified account label for Settings only. No network request. */
    suspend fun displayEmail(): String? = null

    /**
     * Starts the sign-in ("Continue with ChatGPT"): the app listens on 127.0.0.1 and asks [browser]
     * to open OpenAI's page; the person approves there and comes back to the app, which finishes.
     * Ignored while a sign-in is already under way.
     */
    fun signIn(browser: Browser)

    /** Stops a sign-in under way, or forgets one that could be retried. */
    fun cancelSignIn()

    /** Finishes a sign-in whose last step failed for the network ([AccountState.SignedOut.canRetry]) without a new visit to the browser. */
    fun retrySignIn()

    /** Removes the stored tokens from the phone. The connection stays listed in the person's ChatGPT settings until they disconnect it there. */
    fun signOut()

    /** Fetches the models the account offers into [AccountState.SignedIn.models]; for a screen that shows them. */
    fun refreshModels()

    /**
     * The owner record of the connected account with [salt] (core's `ConversationOwner.of` of its
     * verified subject), for the companion to tell whose conversation it keeps; null when no
     * account is connected or its connection cannot be read. The subject itself never leaves the
     * account. Reads the stored connection: call off the main thread.
     */
    suspend fun owner(salt: String): ConversationOwner?
}

sealed interface AccountState {
    /** The stored connection is being read, just after the app started. */
    data object Checking : AccountState

    /** No connection. [problem] says why the last sign-in ended, if it did not succeed; with [canRetry], [Account.retrySignIn] may finish it. */
    data class SignedOut(val problem: AiProblem? = null, val canRetry: Boolean = false) : AccountState

    data class SigningIn(val step: Step) : AccountState {
        enum class Step {
            /** Preparing the page's address; the browser opens next. */
            STARTING,
            /** OpenAI's page is open in the browser (or an attempt from before a restart still listens). */
            IN_BROWSER,
            /** The browser came back with the approval; it finishes when the person is back in the app. */
            RETURN_TO_APP,
            /** Exchanging the approval for tokens and checking the identity. */
            FINISHING,
        }
    }

    /** Connected; requests use the person's ChatGPT plan. [models] once [Account.refreshModels] fetched them; [problem] if that failed. */
    data class SignedIn(val models: List<String> = emptyList(), val problem: AiProblem? = null) : AccountState

    /** There was a connection, and it can no longer be used (revoked, expired, or unreadable on this phone): sign in again. */
    data class NeedsReconnecting(val problem: AiProblem? = null, val canRetry: Boolean = false) : AccountState
}

/**
 * Opens an address in the person's browser; throws when the phone has no app for it. A screen gets
 * one from its context ([Context.browser]); a test gives its own and plays the browser.
 */
fun interface Browser {
    fun open(url: String)
}

/**
 * The phone's browser, opened from this context: in the activity's task from an activity (Back
 * from the browser returns to the app), in a new task otherwise. Throws ActivityNotFoundException
 * when nothing can open a web page.
 */
fun Context.browser(): Browser = Browser { url ->
    val intent = Intent(Intent.ACTION_VIEW, url.toUri()).addCategory(Intent.CATEGORY_BROWSABLE)
    if (this !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    startActivity(intent)
}
