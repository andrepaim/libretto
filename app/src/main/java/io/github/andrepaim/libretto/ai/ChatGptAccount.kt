// Adapted from DistillPod's app/src/main/java/dev/distillpod/android/ai/AccountRepository.kt at
// commit 8b204f715d3d175b49089420c0f31e17b79effee (GPL-3.0-only): the sign-in itself (loopback
// listener, PKCE attempt kept encrypted while it is pending, waiting for the app to be in front
// before the exchange, the retry that never sends a used code twice, the attempt taken up again
// after a restart) is DistillPod's. Changes: the package; agent_name_hint=Libretto; no Context (the
// installation id comes from AiSettingsFile, being in front from the process lifecycle, the
// browser from the caller of signIn); Libretto's AccountState instead of DistillPod's messages; the
// stored connection read off the main thread after construction instead of in it; the models
// fetched only when a screen asks; owner(), the salted record of the verified subject for the
// companion's conversation (review round 1, issue 59); Cancel pressed while the tokens are being
// written takes them back, and a Cancel that comes after the sign-in finished leaves it signed in
// with nothing declined (issue 67); the pending vault's writes and the attempt's own steps are
// serialized with Cancel and dropped once the attempt's generation is over, so a callback saved
// as Cancel is pressed is never taken up after a restart (review round 2, issue 151).
package io.github.andrepaim.libretto.ai

import android.content.Context
import android.util.Log
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import java.io.File
import java.net.URI
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import libretto.core.companion.ConversationOwner
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject

/** Owns authorization independently of Activity instances. Pending PKCE state stays encrypted. */
class ChatGptAccount internal constructor(
    private val scope: CoroutineScope,
    private val vault: CredentialStore, private val pendingVault: CredentialStore,
    authBase: HttpUrl, private val modelCatalog: (String) -> List<String>,
    private val installationId: () -> String,
    private val foreground: Flow<Boolean>,
    /** Where the browser is opened from: the main thread in the app. */
    private val main: CoroutineContext = Dispatchers.Main,
) : Account {
    private val mutable = MutableStateFlow<AccountState>(AccountState.Checking)
    override val state: StateFlow<AccountState> = mutable.asStateFlow()

    /** Set when a connection that existed can no longer be used, until a sign-in succeeds or the person signs out. */
    @Volatile private var lost = false
    @Volatile private var signingOut = false
    @Volatile private var models: List<String> = emptyList()

    /** Shared with the gateway, so that refreshes are serialized and a revoked connection shows here. */
    val session = AuthSession(vault::read, vault::write, authBase, onCredentialsChanged = { connected ->
        if (!connected && !signingOut) {
            lost = true; models = emptyList()
            mutable.value = AccountState.NeedsReconnecting()
        }
    })
    private var operation: Job? = null
    private var server: LoopbackCallbackServer? = null
    private var pendingAttempt: OAuthAttempt? = null
    private var pendingCallback: String? = null
    private var pendingCreatedAt = 0L
    private val generation = AtomicLong()

    init {
        operation = scope.launch(Dispatchers.IO) {
            val stored = runCatching { vault.read() != null }
            lost = stored.isFailure
            if (mutable.value == AccountState.Checking) mutable.value = when {
                stored.isFailure -> AccountState.NeedsReconnecting()
                stored.getOrThrow() -> AccountState.SignedIn()
                else -> AccountState.SignedOut()
            }
            restorePending()
        }
    }

    private val signingIn get() = mutable.value is AccountState.SigningIn
    private fun step(step: AccountState.SigningIn.Step) { mutable.value = AccountState.SigningIn(step) }

    /**
     * Serializes the pending vault's writes, and the attempt's own changes of state, with Cancel:
     * an attempt whose [generation] is over (Cancel, sign-out or a new attempt) changes nothing.
     */
    private val pendingLock = Any()

    /** Runs [change] only while [epoch] is still the attempt under way; otherwise the job stops here. */
    private fun <T> current(epoch: Long, change: () -> T): T = synchronized(pendingLock) {
        if (generation.get() != epoch) throw CancellationException("Sign-in attempt is over")
        change()
    }

    /** Where the account rests after a sign-in ended: decided by what the vault holds now. Call off the main thread. */
    private fun resting(problem: AiProblem?, canRetry: Boolean = false): AccountState {
        val stored = runCatching { vault.read() != null }
        return when {
            stored.getOrNull() == true -> AccountState.SignedIn(models, problem)
            stored.isFailure || lost -> AccountState.NeedsReconnecting(problem, canRetry)
            else -> AccountState.SignedOut(problem, canRetry)
        }
    }

    override fun signIn(browser: Browser) {
        if (signingIn) return
        val epoch = generation.incrementAndGet()
        operation?.cancel(); server?.close()
        step(AccountState.SigningIn.Step.STARTING)
        operation = scope.launch(Dispatchers.IO) {
            var owned: LoopbackCallbackServer? = null
            try {
                session.clearPendingConnection()
                pendingCreatedAt = System.currentTimeMillis()
                val listener = LoopbackCallbackServer(); owned = listener; server = listener
                // An unreadable vault (e.g. an invalidated Keystore key) counts as empty: sign in afresh and replace it.
                val saved = runCatching { vault.read()?.let(::JSONObject) }.getOrNull()
                val clientId = saved?.optString("client_id")?.takeIf { it.isNotBlank() && it != "dynamic_agent_client" }
                val attempt = OAuthAttempt(random(), random(), random(), listener.redirectUri, clientId)
                pendingAttempt = attempt; pendingCallback = null; savePending(attempt, null, epoch)
                val host = installationId()
                val url = AUTHORIZE.toHttpUrl().newBuilder()
                    .addQueryParameter("client_id", clientId ?: "dynamic_agent_client")
                    .apply { if (clientId == null) addQueryParameter("agent_name_hint", "Libretto") }
                    .addQueryParameter("ext_agent_host_id", host).addQueryParameter("response_type", "code")
                    .addQueryParameter("redirect_uri", attempt.redirectUri)
                    .addQueryParameter("scope", "openid profile email offline_access resource.invoke chatgpt.tokens.use.direct")
                    .addQueryParameter("resource", "https://api.openai.com/v1").addQueryParameter("state", attempt.state)
                    .addQueryParameter("nonce", attempt.nonce).addQueryParameter("code_challenge_method", "S256")
                    .addQueryParameter("code_challenge", pkceChallenge(attempt.verifier)).build()
                try {
                    withContext(main) { browser.open(url.toString()) }
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    throw NoBrowser(error)
                }
                current(epoch) { step(AccountState.SigningIn.Step.IN_BROWSER) }
                // The listener answers browser repeats of this callback until finish() ends or the attempt is cancelled.
                val callback = listener.awaitCallback(attempt)
                current(epoch) { pendingCallback = callback; savePending(attempt, callback, epoch) }
                finish(attempt, callback, epoch)
            } catch (error: Exception) { if (currentCoroutineContext().isActive) fail(error) }
            finally { owned?.close(); if (server === owned) server = null }
        }
    }

    /** Clears the attempt under way, if any, without deciding the state. */
    private fun stopAttempt(): Long {
        val epoch = generation.incrementAndGet()
        server?.close(); operation?.cancel()
        pendingAttempt = null; pendingCallback = null
        return epoch
    }

    override fun cancelSignIn() {
        val wasSigningIn = signingIn || canRetry()
        val attempt = pendingAttempt
        val epoch = stopAttempt()
        scope.launch(Dispatchers.IO) {
            if (generation.get() != epoch) return@launch
            // Waits for an exchange under way (the session's lock). Tokens it wrote just as Cancel
            // was pressed are taken back: Cancel wins until the account has taken the connection up.
            attempt?.let(session::withdraw)
            // After any write of the attempt under way: one that comes later sees the attempt is over.
            synchronized(pendingLock) { pendingVault.write(null) }
            session.clearPendingConnection()
            if (!wasSigningIn) return@launch
            val s = resting(AiProblem.SignInDeclined)
            // Cancel came after the sign-in had finished: it stays, with nothing declined.
            mutable.value = if (s is AccountState.SignedIn) s.copy(problem = null) else s
        }
    }

    private fun canRetry() = when (val s = mutable.value) {
        is AccountState.SignedOut -> s.canRetry
        is AccountState.NeedsReconnecting -> s.canRetry
        else -> false
    }

    override fun retrySignIn() {
        if (signingIn) return
        val epoch = generation.get()
        operation = scope.launch(Dispatchers.IO) {
            val attempt = pendingAttempt
            val callback = pendingCallback
            if (attempt == null || callback == null) { mutable.value = resting(AiProblem.SignInDeclined); return@launch }
            step(AccountState.SigningIn.Step.FINISHING)
            try {
                val job = currentCoroutineContext().job
                markExchanging(epoch)
                if (session.canRetryConnection()) session.retryConnection { job.isActive } else session.exchange(attempt, callback) { job.isActive }
                currentCoroutineContext().ensureActive()
                connected(attempt)
            } catch (error: Exception) { if (currentCoroutineContext().isActive) fail(error) }
        }
    }

    override fun signOut() {
        val epoch = stopAttempt()
        scope.launch(Dispatchers.IO) {
            signingOut = true
            try {
                runCatching { pendingVault.write(null) }
                session.disconnect()
                lost = false; models = emptyList()
                if (generation.get() == epoch) mutable.value = AccountState.SignedOut()
            } finally { signingOut = false }
        }
    }

    override fun refreshModels() { val epoch = generation.get(); scope.launch(Dispatchers.IO) {
        try {
            val offered = session.withAccessToken(modelCatalog)
            if (generation.get() == epoch && mutable.value is AccountState.SignedIn) { models = offered; mutable.value = AccountState.SignedIn(offered) }
        } catch (error: Exception) {
            if (generation.get() != epoch) return@launch
            if (error is ReauthorizationRequired) { lost = true; mutable.value = AccountState.NeedsReconnecting() }
            else mutable.update { if (it is AccountState.SignedIn) it.copy(problem = aiProblemOf(error)) else it }
        }
    } }

    override suspend fun displayEmail(): String? = withContext(Dispatchers.IO) {
        if (state.value !is AccountState.SignedIn) return@withContext null
        // The identity token was verified before being saved in the encrypted vault.
        runCatching {
            val saved = JSONObject(vault.read() ?: return@withContext null)
            val claims = com.nimbusds.jwt.SignedJWT.parse(saved.getString("id_token")).jwtClaimsSet
            claims.getStringClaim("email")?.takeIf { claims.subject == saved.getString("subject") && it.isNotBlank() }
        }.getOrNull()
    }

    override suspend fun owner(salt: String): ConversationOwner? = withContext(Dispatchers.IO) {
        val subject = runCatching { vault.read()?.let(::JSONObject)?.optString("subject") }.getOrNull()
        subject?.takeIf { it.isNotBlank() }?.let { ConversationOwner.of(salt, it) }
    }

    private suspend fun finish(attempt: OAuthAttempt, callback: String, epoch: Long) {
        current(epoch) { step(AccountState.SigningIn.Step.RETURN_TO_APP) }
        foreground.first { it }
        val job = currentCoroutineContext().job
        current(epoch) { step(AccountState.SigningIn.Step.FINISHING) }
        markExchanging(epoch)
        session.exchange(attempt, callback) { job.isActive }
        currentCoroutineContext().ensureActive()
        connected(attempt)
    }

    private fun connected(attempt: OAuthAttempt) {
        // Cancel took the tokens back first: nothing to connect.
        if (!session.settle(attempt)) return
        pendingVault.write(null); pendingAttempt = null; pendingCallback = null
        lost = false; models = emptyList()
        mutable.value = AccountState.SignedIn()
        refreshModels()
    }

    private fun fail(error: Exception) {
        if (error is CancellationException || error is java.net.SocketException && operation?.isCancelled == true) return
        val retry = session.canRetryConnection()
        if (!retry) { runCatching { pendingVault.write(null) }; pendingAttempt = null; pendingCallback = null }
        val problem = when {
            error is NoBrowser -> AiProblem.Failed
            retry -> aiProblemOf(error)
            else -> aiProblemOf(error, signingIn = true)
        }
        mutable.value = resting(problem, canRetry = retry)
    }

    private suspend fun restorePending() {
        val epoch = generation.get()
        var owned: LoopbackCallbackServer? = null
        try {
            // Pending PKCE state is short-lived; an unreadable copy is discarded rather than reported as a failed sign-in.
            val json = runCatching { pendingVault.read()?.let(::JSONObject) }.getOrElse { pendingVault.write(null); null } ?: return
            currentCoroutineContext().ensureActive()
            if (System.currentTimeMillis() - json.getLong("createdAt") > 600_000) { pendingVault.write(null); return }
            if (json.optString("phase") == "exchanging") {
                pendingVault.write(null)
                // The app stopped during the exchange: the code may be used, so only a fresh sign-in helps.
                mutable.value = resting(AiProblem.SignInDeclined)
                return
            }
            val attempt = OAuthAttempt(json.getString("state"), json.getString("nonce"), json.getString("verifier"), json.getString("redirectUri"), json.optString("clientId").takeIf(String::isNotBlank))
            pendingAttempt = attempt; pendingCreatedAt = json.getLong("createdAt")
            pendingCallback = json.optString("callback").takeIf(String::isNotBlank)
            if (pendingCallback != null) finish(attempt, pendingCallback!!, epoch) else {
                current(epoch) { step(AccountState.SigningIn.Step.IN_BROWSER) }
                val remaining = (600_000 - (System.currentTimeMillis() - pendingCreatedAt)).coerceAtLeast(1)
                val listener = LoopbackCallbackServer(timeoutMs = remaining, port = URI(attempt.redirectUri).port); owned = listener; server = listener
                check(listener.redirectUri == attempt.redirectUri)
                val callback = listener.awaitCallback(attempt)
                current(epoch) { pendingCallback = callback; savePending(attempt, callback, epoch) }
                finish(attempt, callback, epoch)
            }
        } catch (error: Exception) { if (currentCoroutineContext().isActive) fail(error) }
        finally { owned?.close(); if (server === owned) server = null }
    }

    /** Keeps [attempt] (and its [callback]) in the pending vault, while [epoch] is still the attempt under way. */
    private fun savePending(attempt: OAuthAttempt, callback: String?, epoch: Long) = current(epoch) {
        pendingVault.write(JSONObject().put("state", attempt.state).put("nonce", attempt.nonce).put("verifier", attempt.verifier)
            .put("redirectUri", attempt.redirectUri).put("clientId", attempt.clientId ?: "").put("callback", callback ?: "").put("createdAt", pendingCreatedAt).put("phase", if (callback == null) "listening" else "received").toString())
    }
    private fun markExchanging(epoch: Long) = current(epoch) { pendingVault.read()?.let { pendingVault.write(JSONObject(it).put("phase", "exchanging").toString()) } }
    private fun random(): String = ByteArray(32).also { SecureRandom().nextBytes(it) }.let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }

    /** The browser could not be opened (no app on the phone opens web pages). */
    private class NoBrowser(cause: Exception) : IllegalStateException("No browser could open the sign-in page", cause)

    companion object {
        /** OpenAI's authorization page (docs/phase0-desk-checks.md section 2). */
        const val AUTHORIZE = "https://auth.openai.com/api/accounts/authorize"

        /**
         * The app's account: tokens in the Keystore-protected vault, the attempt under way in a
         * second one, its own scope so that no failure here reaches the rest of the app. Making it
         * reads nothing; the vault is read on a background thread right after.
         */
        fun forApp(context: Context, settings: AiSettingsFile): ChatGptAccount {
            val app = context.applicationContext
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, error ->
                // Never the message: it could hold an address with a code in it.
                Log.w("Libretto", "ChatGPT account: ${error.javaClass.simpleName}")
            })
            return ChatGptAccount(
                scope = scope,
                vault = TokenVault(app),
                pendingVault = TokenVault(app, "chatgpt-pending", "libretto-pending"),
                authBase = "https://auth.openai.com/".toHttpUrl(),
                modelCatalog = { SubscriptionProvider().models(it) },
                installationId = settings::installationId,
                foreground = ProcessLifecycleOwner.get().lifecycle.currentStateFlow.map { it.isAtLeast(Lifecycle.State.STARTED) },
            )
        }

        /** Where AiSettingsFile lives in app storage. */
        fun settingsFile(context: Context) = File(context.applicationContext.filesDir, "chatgpt.properties")
    }
}
