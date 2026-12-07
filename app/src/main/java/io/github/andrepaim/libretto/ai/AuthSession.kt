// Copied from DistillPod's app/src/main/java/dev/distillpod/android/AuthSession.kt at commit
// 8b204f715d3d175b49089420c0f31e17b79effee (GPL-3.0-only). Changes: the package; a missing plan
// scope and a failed token request throw their own types (PlanUsageNotAuthorized,
// AccountServerError), subtypes of the ones thrown before, so that AiProblem can tell them apart; a
// stored token whose scope lacks the plan scope is refused on every read, not only on the refresh
// that removed it (review round 1, issue 68); the tokens an attempt wrote can be taken back by
// Cancel until the account takes the connection up (withdraw, settle; issue 67); the scope the
// exchange granted is kept (granted_scope), a refresh that names no scope restores it (OAuth), and
// the scope is judged the same way on the refreshing call and on later ones (review round 2, issue 153).
package io.github.andrepaim.libretto.ai
import com.nimbusds.jose.jwk.JWKSet
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.net.UnknownHostException

/** The token endpoint refused the authorization code (OAuth `invalid_grant`): it expired, was used or does not match. */
class AuthorizationCodeRejected : IllegalStateException("The sign-in code expired or was rejected")
/** The tokens came without `chatgpt.tokens.use.direct`: the account did not allow plan use by this app. */
class PlanUsageNotAuthorized : IllegalArgumentException("ChatGPT plan usage was not authorized")
/** The token endpoint answered [status] (anything but a refused grant). */
class AccountServerError(val status: Int) : IllegalStateException("Account connection failed ($status)")

/** All credential mutation and refresh is serialized within the app process. */
class AuthSession(private val read: () -> String?, private val write: (String?) -> Unit,
                  private val authBase: HttpUrl = "https://auth.openai.com/".toHttpUrl(), private val http: OkHttpClient = OkHttpClient.Builder().retryOnConnectionFailure(false).build(),
                  private val clock: () -> Long = System::currentTimeMillis,
                  private val onCredentialsChanged: (Boolean) -> Unit = {}) {
    private data class PendingExchange(val attempt: OAuthAttempt, val callbackUrl: String, var tokens: JSONObject? = null)
    private var pending: PendingExchange? = null
    @Synchronized fun canRetryConnection(): Boolean = pending != null
    @Synchronized fun clearPendingConnection() { pending = null }
    @Synchronized fun retryConnection(canCommit: () -> Boolean = { true }) {
        val retry = checkNotNull(pending) { "Start a new ChatGPT sign-in" }
        exchange(retry.attempt, retry.callbackUrl, canCommit)
    }
    /** The last attempt whose tokens were written, and what the vault held before: until the account takes the connection up. */
    private class Committed(val attempt: OAuthAttempt, val before: String?)
    private var committed: Committed? = null

    /**
     * Cancel pressed while [attempt]'s tokens were being written: puts back what the vault held
     * before them (any connection that existed, or none). True when there was something to take back.
     */
    @Synchronized fun withdraw(attempt: OAuthAttempt): Boolean {
        val c = committed?.takeIf { it.attempt == attempt } ?: return false
        committed = null
        write(c.before)
        return true
    }

    /**
     * The connection [attempt] made is taken up by the account: Cancel can no longer take it back.
     * False when Cancel took it back first.
     */
    @Synchronized fun settle(attempt: OAuthAttempt): Boolean {
        if (committed?.attempt != attempt) return false
        committed = null
        return true
    }

    @Synchronized fun exchange(attempt: OAuthAttempt, callbackUrl: String, canCommit: () -> Boolean = { true }) {
        committed = null
        val callback = attempt.callback(callbackUrl)
        val current = pending?.takeIf { it.attempt == attempt && it.callbackUrl == callbackUrl }
            ?: PendingExchange(attempt, callbackUrl)
        pending = current
        try {
            val response = current.tokens ?: codeTokens(attempt, callback).also {
                    if (!it.optString("scope").split(' ').contains("chatgpt.tokens.use.direct")) throw PlanUsageNotAuthorized()
                    it.put("expires_at", clock() + it.getLong("expires_in") * 1000)
                    current.tokens = it
                }
            if (!response.optString("scope").split(' ').contains("chatgpt.tokens.use.direct")) throw PlanUsageNotAuthorized()
            val keysRequest = Request.Builder().url(authBase.resolve(".well-known/jwks.json")!!).build()
            val keys = http.newCall(keysRequest).execute().use { r -> check(r.isSuccessful); JWKSet.parse(r.body!!.string()) }
            val identity = verifyIdentity(response.getString("id_token"), keys, callback.clientId, attempt.nonce)
            if (attempt.clientId != null) {
                // A vault that can no longer be opened holds nothing to protect: replace it.
                val original = runCatching { read()?.let(::JSONObject) }.getOrNull()
                if (original != null && original.optString("client_id") == attempt.clientId) {
                    require(original.getString("subject") == identity.subject) { "Sign in with the previously connected ChatGPT account" }
                }
            }
            response.put("client_id", callback.clientId).put("subject", identity.subject).put("granted_scope", response.getString("scope"))
            if (!canCommit()) throw java.util.concurrent.CancellationException("Sign-in cancelled")
            val before = runCatching { read() }.getOrNull()
            write(response.toString())
            committed = Committed(attempt, before)
            onCredentialsChanged(true)
            pending = null
        } catch (error: Exception) {
            // DNS failure means the token request was not sent. Once tokens were received,
            // retry only identity verification; never exchange a consumed code again.
            if (error !is UnknownHostException && !(current.tokens != null && error is IOException)) pending = null
            throw error
        }
    }
    @Synchronized fun accessToken(forceRefresh: Boolean = false): String {
        val saved = JSONObject(readSaved() ?: throw ReauthorizationRequired())
        if (forceRefresh || saved.getLong("expires_at") <= clock() + 30000) {
            val renewed = try {
                token(FormBody.Builder().add("grant_type", "refresh_token").add("client_id", saved.getString("client_id"))
                    .add("refresh_token", saved.getString("refresh_token")).add("resource", "https://api.openai.com/v1").build())
            } catch (e: InvalidGrant) {
                val current = read()?.let(::JSONObject)
                if (current?.optString("refresh_token") == saved.getString("refresh_token")) {
                    write(null)
                    onCredentialsChanged(false)
                    throw ReauthorizationRequired()
                }
                throw IllegalStateException("The account connection changed. Try again.")
            }
            val current = read()?.let(::JSONObject)
            if (current?.optString("refresh_token") != saved.getString("refresh_token")) {
                if (current != null && current.optString("client_id") == saved.optString("client_id") &&
                    current.optString("subject") == saved.optString("subject") &&
                    current.optLong("expires_at") > clock() + 30000 && current.optString("access_token").isNotBlank()) {
                    return current.getString("access_token")
                }
                throw IllegalStateException("The account connection changed. Try again.")
            }
            if (renewed.has("scope")) saved.put("scope", renewed.getString("scope"))
            else {
                // OAuth: a refresh that names no scope keeps the scope first granted, not one an
                // earlier refresh narrowed (that scope was kept at the exchange; a connection made
                // before it was has none to check, as it had none before).
                val granted = saved.optString("granted_scope").ifBlank { null }
                if (granted != null) saved.put("scope", granted) else saved.remove("scope")
            }
            saved.put("access_token", renewed.getString("access_token"))
            if (renewed.has("refresh_token")) saved.put("refresh_token", renewed.getString("refresh_token"))
            saved.put("expires_at", clock() + renewed.getLong("expires_in") * 1000)
            write(saved.toString())
        }
        // A token whose scope lacks the plan scope is never used, on the call that refreshed it as
        // on every later one; once it expires, a refresh may bring the scope back.
        if (saved.has("scope") && !saved.getString("scope").split(' ').contains("chatgpt.tokens.use.direct")) throw AccountEntitlementDenied()
        return saved.getString("access_token")
    }
    fun <T> withAccessToken(request: (String) -> T): T {
        val (token, identity) = synchronized(this) {
            val token = accessToken()
            val current = JSONObject(readSaved() ?: throw ReauthorizationRequired())
            token to (current.optString("client_id") to current.optString("subject"))
        }
        return try { request(token) } catch (error: ReauthorizationRequired) {
            val refreshed = synchronized(this) {
                val current = JSONObject(readSaved() ?: throw ReauthorizationRequired())
                if ((current.optString("client_id") to current.optString("subject")) != identity)
                    throw IllegalStateException("The account connection changed. Try again.")
                accessToken(forceRefresh = current.optString("access_token") == token)
            }
            request(refreshed)
        }
    }
    /** An unreadable vault (e.g. an invalidated Keystore key) needs a new sign-in, like a missing one. */
    private fun readSaved(): String? = try { read() } catch (error: Exception) { throw ReauthorizationRequired() }
    @Synchronized fun disconnect() { pending = null; committed = null; write(null); onCredentialsChanged(false) }
    private class InvalidGrant : IllegalStateException()
    /** An `invalid_grant` here means the code expired, was already used or does not match: only a fresh sign-in helps. */
    private fun codeTokens(attempt: OAuthAttempt, callback: OAuthCallback): JSONObject = try {
        token(FormBody.Builder().add("grant_type", "authorization_code").add("client_id", callback.clientId)
            .add("code", callback.code).add("code_verifier", attempt.verifier).add("redirect_uri", attempt.redirectUri)
            .add("resource", "https://api.openai.com/v1").build())
    } catch (_: InvalidGrant) { throw AuthorizationCodeRejected() }
    private fun token(body: FormBody): JSONObject = http.newCall(Request.Builder().url(authBase.resolve("api/accounts/oauth/token")!!).post(body).build()).execute().use { r ->
        val response = r.body?.string().orEmpty()
        if (!r.isSuccessful) {
            val error = runCatching { JSONObject(response).optString("error") }.getOrDefault("")
            if (r.code in 400..499 && error == "invalid_grant") throw InvalidGrant()
            throw AccountServerError(r.code)
        }
        JSONObject(response)
    }
}
