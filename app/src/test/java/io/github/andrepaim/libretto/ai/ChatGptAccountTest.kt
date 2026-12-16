// The tests down to "a token server failure" are adapted from DistillPod's
// app/src/test/java/dev/distillpod/android/AccountRepositoryTest.kt at commit
// 8b204f715d3d175b49089420c0f31e17b79effee (GPL-3.0-only). Changes: the package; plain JUnit instead
// of Robolectric (the account takes no Context); Libretto's AccountState instead of messages; the
// browser is handed to signIn. The rest are Libretto's.
package io.github.andrepaim.libretto.ai

import com.nimbusds.jose.*
import com.nimbusds.jose.crypto.RSASSASigner
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator
import com.nimbusds.jwt.*
import java.util.Date
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.crypto.AEADBadTagException
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class ChatGptAccountTest {
    /** Behaves like a vault whose Keystore key was invalidated: the old blob cannot be opened, a new write succeeds. */
    /** [gate], when given, holds a read back until the test opens it: what is seen before then does not depend on which thread is quicker. */
    private class Store(@Volatile var value: String?, @Volatile var unreadable: Boolean = false, private val gate: CountDownLatch? = null) : CredentialStore {
        val readers = CopyOnWriteArrayList<Thread>()
        override fun read(): String? {
            readers += Thread.currentThread()
            gate?.let { check(it.await(10, TimeUnit.SECONDS)) { "the test never let the read go on" } }
            return if (unreadable) throw AEADBadTagException("invalidated key") else value
        }
        override fun write(value: String?) { this.value = value; unreadable = false }
    }

    /** Records each address it is asked to open; the test plays the browser. */
    private class TestBrowser(private val fails: Boolean = false) : Browser {
        val opened = MutableStateFlow<String?>(null)
        override fun open(url: String) { if (fails) throw IllegalStateException("No browser on this phone"); opened.value = url }
        suspend fun authorize(): HttpUrl = withTimeout(10_000) { opened.first { it != null } }!!.toHttpUrl()
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val server = MockWebServer()
    private val foreground = MutableStateFlow(true)
    @After fun close() { scope.cancel(); server.shutdown() }

    private fun account(vault: Store = Store(null), pending: Store = Store(null), models: (String) -> List<String> = { listOf("gpt-test") }) =
        ChatGptAccount(scope, vault, pending, server.url("/"), models, installationId = { "urn:uuid:00000000-0000-0000-0000-000000000001" },
            foreground = foreground, main = Dispatchers.Unconfined)
    /** Waits until the account is in [wanted]; fails after ten seconds, naming the state it stayed in. */
    private suspend fun ChatGptAccount.reaches(wanted: AccountState) {
        val seen = withTimeoutOrNull(10_000) { state.first { it == wanted } }
        assertEquals(wanted, seen ?: state.value)
    }
    private suspend fun ChatGptAccount.settle(): AccountState = withTimeout(10_000) { state.first { it !is AccountState.Checking && it !is AccountState.SigningIn } }

    private val key = RSAKeyGenerator(2048).keyID("key").generate()
    private fun tokens(nonce: String?): MockResponse {
        val jwt = SignedJWT(JWSHeader.Builder(JWSAlgorithm.RS256).keyID("key").build(), JWTClaimsSet.Builder()
            .issuer("https://auth.openai.com").subject("account").claim("email", "reader@example.org").audience("issued").claim("nonce", nonce)
            .expirationTime(Date(System.currentTimeMillis() + 60_000)).build())
        jwt.sign(RSASSASigner(key))
        return MockResponse().setBody(JSONObject().put("access_token", "access").put("refresh_token", "refresh").put("id_token", jwt.serialize())
            .put("expires_in", 3600).put("scope", "chatgpt.tokens.use.direct").toString())
    }
    private fun keys() = MockResponse().setBody(JWKSet(key.toPublicJWK()).toString())
    private fun grant(nonce: String?) { server.enqueue(tokens(nonce)); server.enqueue(keys()) }
    private fun callback(authorize: HttpUrl, vararg extra: Pair<String, String>): HttpUrl =
        authorize.queryParameter("redirect_uri")!!.toHttpUrl().newBuilder().addQueryParameter("state", authorize.queryParameter("state"))
            .apply { extra.forEach { (k, v) -> addQueryParameter(k, v) } }.build()
    private fun approved(authorize: HttpUrl) = callback(authorize, "code" to "code", "client_id" to "issued")
    private fun browserGet(url: HttpUrl): Pair<Int, String> =
        OkHttpClient.Builder().retryOnConnectionFailure(false).build().newCall(Request.Builder().url(url).build()).execute().use { it.code to it.body!!.string() }
    private fun assertPortClosed(url: HttpUrl) {
        val until = System.nanoTime() + 2_000_000_000L
        while (System.nanoTime() < until) {
            try { java.net.Socket("127.0.0.1", url.port).close() } catch (_: java.net.ConnectException) { return } catch (_: java.net.SocketException) {
                // A connection made while the listener is closing is reset; only a refused connection shows it closed.
            }
            Thread.sleep(20)
        }
        fail("The callback listener is still open")
    }

    @Test fun `connect replaces a credential vault that can no longer be opened`() = runBlocking {
        val vault = Store("old-sealed-blob", unreadable = true)
        val account = account(vault)
        assertEquals(AccountState.NeedsReconnecting(), account.settle())
        val browser = TestBrowser()
        account.signIn(browser)
        val authorize = browser.authorize()
        assertEquals("dynamic_agent_client", authorize.queryParameter("client_id"))
        grant(authorize.queryParameter("nonce"))
        browserGet(approved(authorize))
        val connected = withTimeout(10_000) { account.state.first { it is AccountState.SignedIn && it.models.isNotEmpty() } }
        assertEquals(AccountState.SignedIn(listOf("gpt-test")), connected)
        assertEquals("reader@example.org", account.displayEmail())
        val saved = JSONObject(vault.read()!!)
        assertEquals("account", saved.getString("subject"))
        assertEquals("issued", saved.getString("client_id"))
        // The scope granted is kept, for a refresh that names none (issue 153).
        assertEquals("chatgpt.tokens.use.direct", saved.getString("granted_scope"))
    }

    @Test fun `the browser can request the callback again while the app waits to finish`() = runBlocking {
        foreground.value = false
        val account = account()
        val browser = TestBrowser()
        account.signIn(browser)
        val callback = approved(browser.authorize())
        val first = browserGet(callback)
        assertEquals(200, first.first)
        withTimeout(10_000) { account.state.first { it == AccountState.SigningIn(AccountState.SigningIn.Step.RETURN_TO_APP) } }
        // A browser preload or retry of the same redirect must see the same page, not a refused connection.
        assertEquals(first, browserGet(callback))
        account.cancelSignIn()
        assertPortClosed(callback)
        assertEquals(AccountState.SignedOut(AiProblem.SignInDeclined), account.settle())
    }

    @Test fun `an expired or rejected authorization code asks for a fresh attempt`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":"invalid_grant","error_description":"Authorization code expired"}"""))
        val account = account()
        val browser = TestBrowser()
        account.signIn(browser)
        val callback = approved(browser.authorize())
        assertEquals(200, browserGet(callback).first)
        assertEquals(AccountState.SignedOut(AiProblem.SignInDeclined), account.settle())
        assertPortClosed(callback)
    }

    @Test fun `a token server failure keeps the connection message`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(503).setBody("""{"error":"temporarily_unavailable"}"""))
        val account = account()
        val browser = TestBrowser()
        account.signIn(browser)
        assertEquals(200, browserGet(approved(browser.authorize())).first)
        assertEquals(AccountState.SignedOut(AiProblem.ServiceUnavailable), account.settle())
    }

    @Test fun `the stored connection is read off the calling thread, and starts as checking`() = runBlocking {
        val reading = CountDownLatch(1)
        val vault = Store("""{"access_token":"a"}""", gate = reading)
        val account = account(vault)
        // The read is held back, so this is the state before the stored connection is known.
        assertEquals(AccountState.Checking, account.state.value)
        reading.countDown()
        assertEquals(AccountState.SignedIn(), account.settle())
        assertFalse(vault.readers.contains(Thread.currentThread()))
        assertEquals(AccountState.SignedOut(), account(Store(null)).settle())
        // Nothing is fetched until a screen asks for the models.
        assertEquals(0, server.requestCount)
    }

    @Test fun `the first sign-in registers Libretto with the documented parameters`() = runBlocking {
        val account = account()
        val browser = TestBrowser()
        account.signIn(browser)
        val authorize = browser.authorize()
        assertEquals("https", authorize.scheme); assertEquals("auth.openai.com", authorize.host)
        assertEquals("/api/accounts/authorize", authorize.encodedPath)
        assertEquals("dynamic_agent_client", authorize.queryParameter("client_id"))
        assertEquals("Libretto", authorize.queryParameter("agent_name_hint"))
        assertEquals("urn:uuid:00000000-0000-0000-0000-000000000001", authorize.queryParameter("ext_agent_host_id"))
        assertEquals("code", authorize.queryParameter("response_type"))
        assertEquals("openid profile email offline_access resource.invoke chatgpt.tokens.use.direct", authorize.queryParameter("scope"))
        assertEquals("https://api.openai.com/v1", authorize.queryParameter("resource"))
        assertEquals("S256", authorize.queryParameter("code_challenge_method"))
        assertTrue(authorize.queryParameter("redirect_uri")!!.matches(Regex("http://127\\.0\\.0\\.1:\\d+/auth/callback")))
        listOf("state", "nonce", "code_challenge").forEach { assertTrue(it, authorize.queryParameter(it)!!.length >= 43) }
        // The step is set after the browser has been opened, on the account's own thread: wait for it.
        account.reaches(AccountState.SigningIn(AccountState.SigningIn.Step.IN_BROWSER))
        account.cancelSignIn()
        assertPortClosed(authorize.queryParameter("redirect_uri")!!.toHttpUrl())
        // Nothing went to the token server.
        assertEquals(0, server.requestCount)
    }

    @Test fun `a later sign-in uses the registered client and no name hint`() = runBlocking {
        val vault = Store("""{"client_id":"issued","subject":"account","access_token":"a","refresh_token":"r","expires_at":0}""")
        val account = account(vault)
        account.settle()
        val browser = TestBrowser()
        account.signIn(browser)
        val authorize = browser.authorize()
        assertEquals("issued", authorize.queryParameter("client_id"))
        assertNull(authorize.queryParameter("agent_name_hint"))
        account.cancelSignIn()
    }

    @Test fun `declining on OpenAI's page ends the attempt as declined`() = runBlocking {
        val account = account()
        val browser = TestBrowser()
        account.signIn(browser)
        val authorize = browser.authorize()
        assertEquals(200, browserGet(callback(authorize, "error" to "access_denied")).first)
        assertEquals(AccountState.SignedOut(AiProblem.SignInDeclined), account.settle())
        assertEquals(0, server.requestCount)
    }

    @Test fun `a phone with no browser ends the attempt and frees the port`() = runBlocking {
        val account = account()
        account.signIn(TestBrowser(fails = true))
        assertEquals(AccountState.SignedOut(AiProblem.Failed), account.settle())
    }

    @Test fun `a network failure after the browser came back can be retried without a new sign-in`() = runBlocking {
        val account = account()
        val browser = TestBrowser()
        account.signIn(browser)
        val authorize = browser.authorize()
        // The tokens arrive, then the connection drops before the identity keys are read.
        server.enqueue(tokens(authorize.queryParameter("nonce")))
        server.enqueue(MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AFTER_REQUEST))
        browserGet(approved(authorize))
        assertEquals(AccountState.SignedOut(AiProblem.NoNetwork, canRetry = true), account.settle())
        // The retry reads the keys again and never sends the used code a second time.
        server.enqueue(keys())
        account.retrySignIn()
        assertEquals(AccountState.SignedIn(listOf("gpt-test")), withTimeout(10_000) { account.state.first { it is AccountState.SignedIn && it.models.isNotEmpty() } })
        assertEquals(listOf("/api/accounts/oauth/token", "/.well-known/jwks.json", "/.well-known/jwks.json"), List(3) { server.takeRequest().path })
    }

    @Test fun `signing out removes the stored tokens`() = runBlocking {
        val vault = Store("""{"client_id":"issued","subject":"account","access_token":"a","refresh_token":"r","expires_at":0}""")
        val account = account(vault)
        assertEquals(AccountState.SignedIn(), account.settle())
        account.signOut()
        assertEquals(AccountState.SignedOut(), withTimeout(10_000) { account.state.first { it is AccountState.SignedOut } })
        assertNull(vault.value)
    }

    @Test fun `a refresh refused by OpenAI during a request turns into needs reconnecting`() = runBlocking {
        val vault = Store("""{"client_id":"issued","subject":"account","access_token":"a","refresh_token":"r","expires_at":0}""")
        val account = account(vault)
        assertEquals(AccountState.SignedIn(), account.settle())
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":"invalid_grant"}"""))
        val gateway = ChatGptGateway(account.session, { "" }, SubscriptionProvider(server.url("/v1/")))
        val failure = assertThrows(AiFailure::class.java) { runBlocking { gateway.complete("i", "x") } }
        assertEquals(AiProblem.NeedsReconnecting, failure.problem)
        account.reaches(AccountState.NeedsReconnecting())
        assertNull(vault.value)
    }

    @Test fun `the models are fetched when asked, and a failure leaves the account signed in`() = runBlocking {
        val vault = Store("""{"client_id":"issued","subject":"account","access_token":"a","refresh_token":"r","expires_at":${Long.MAX_VALUE / 2}}""")
        var fails = true
        val account = account(vault, models = { if (fails) throw AiRateLimited() else listOf("gpt-a", "gpt-b") })
        assertEquals(AccountState.SignedIn(), account.settle())
        account.refreshModels()
        assertEquals(AccountState.SignedIn(problem = AiProblem.ServiceUnavailable), withTimeout(10_000) { account.state.first { it is AccountState.SignedIn && it.problem != null } })
        fails = false
        account.refreshModels()
        assertEquals(AccountState.SignedIn(listOf("gpt-a", "gpt-b")), withTimeout(10_000) { account.state.first { it is AccountState.SignedIn && it.models.isNotEmpty() } })
    }

    @Test fun `cancelling while the tokens are being written leaves no connection`() = runBlocking {
        val writing = CountDownLatch(1)
        val proceed = CountDownLatch(1)
        val vault = object : CredentialStore {
            @Volatile var value: String? = null
            override fun read() = value
            override fun write(value: String?) {
                // The Keystore-backed write of the new tokens takes a moment; Cancel is pressed during it.
                if (value != null && writing.count > 0) { writing.countDown(); check(proceed.await(10, TimeUnit.SECONDS)) }
                this.value = value
            }
        }
        val account = ChatGptAccount(scope, vault, Store(null), server.url("/"), { listOf("gpt-test") },
            installationId = { "urn:uuid:00000000-0000-0000-0000-000000000001" }, foreground = foreground, main = Dispatchers.Unconfined)
        assertEquals(AccountState.SignedOut(), account.settle())
        val browser = TestBrowser()
        account.signIn(browser)
        val authorize = browser.authorize()
        grant(authorize.queryParameter("nonce"))
        assertEquals(200, browserGet(approved(authorize)).first)
        assertTrue(writing.await(10, TimeUnit.SECONDS))
        account.cancelSignIn()
        Thread.sleep(100)
        proceed.countDown()
        val end = account.settle()
        assertNull("the tokens written as the sign-in was cancelled are kept", vault.value)
        assertEquals(AccountState.SignedOut(AiProblem.SignInDeclined), end)
    }

    /**
     * The browser's callback arrives and the attempt starts saving it as received (a Keystore
     * write, a moment); Cancel is pressed during that write. Whatever the order the two writes
     * would take, the pending vault ends empty, the attempt shows declined, and after a restart
     * within the attempt's ten minutes the saved code is not exchanged: the person cancelled.
     */
    @Test fun `a callback saved as Cancel is pressed is not taken up after a restart`() = runBlocking {
        val saving = CountDownLatch(1)
        val proceed = CountDownLatch(1)
        val pending = object : CredentialStore {
            @Volatile var value: String? = null
            override fun read() = value
            override fun write(value: String?) {
                if (value != null && JSONObject(value).optString("phase") == "received" && saving.count > 0) {
                    saving.countDown(); check(proceed.await(10, TimeUnit.SECONDS))
                }
                this.value = value
            }
        }
        val vault = Store(null)
        foreground.value = false
        val first = ChatGptAccount(scope, vault, pending, server.url("/"), { listOf("gpt-test") },
            installationId = { "urn:uuid:00000000-0000-0000-0000-000000000001" }, foreground = foreground, main = Dispatchers.Unconfined)
        assertEquals(AccountState.SignedOut(), first.settle())
        val browser = TestBrowser()
        first.signIn(browser)
        val authorize = browser.authorize()
        assertEquals(200, browserGet(approved(authorize)).first)
        assertTrue(saving.await(10, TimeUnit.SECONDS))
        first.cancelSignIn()
        // Cancel's clean-up gets as far as it can while the write is held, then the write goes on.
        Thread.sleep(100)
        proceed.countDown()
        val firstEnd = withTimeoutOrNull(10_000) { first.state.first { it == AccountState.SignedOut(AiProblem.SignInDeclined) } } ?: first.state.value
        val until = System.nanoTime() + 5_000_000_000L
        while (System.nanoTime() < until && pending.value != null) delay(10)
        assertNull("the cancelled attempt is still in the pending vault", pending.value)
        // The old attempt's job, released, changes nothing more.
        delay(300)
        assertEquals("the cancelled attempt shows as", AccountState.SignedOut(AiProblem.SignInDeclined), first.state.value)
        assertEquals(AccountState.SignedOut(AiProblem.SignInDeclined), firstEnd)

        // A restart, the app in front: the next start takes up whatever the pending vault holds.
        foreground.value = true
        grant(authorize.queryParameter("nonce"))
        val second = account(vault, Store(pending.value))
        val secondEnd = second.settle()
        assertEquals("the cancelled attempt's code was exchanged after the restart (now $secondEnd)", 0, server.requestCount)
        assertNull("the cancelled attempt connected after the restart", vault.value)
        assertEquals(AccountState.SignedOut(), secondEnd)
    }

    @Test fun `an attempt left pending when the app stopped is taken up again`() = runBlocking {
        // The process died while the browser was open: its attempt is in the pending vault, as signIn saves it.
        // Bind the mock authorization server before choosing a separate port for the saved callback.
        server.start()
        val port = java.net.ServerSocket(0).use { it.localPort }
        val redirect = "http://127.0.0.1:$port/auth/callback"
        val pending = Store(JSONObject().put("state", "saved-state").put("nonce", "saved-nonce").put("verifier", "saved-verifier")
            .put("redirectUri", redirect).put("clientId", "").put("callback", "").put("createdAt", System.currentTimeMillis())
            .put("phase", "listening").toString())
        // The next start listens again on the same address and finishes when the browser comes back.
        val vault = Store(null)
        val second = account(vault, pending)
        second.reaches(AccountState.SigningIn(AccountState.SigningIn.Step.IN_BROWSER))
        grant("saved-nonce")
        val callback = "$redirect?state=saved-state&code=code&client_id=issued".toHttpUrl()
        val until = System.nanoTime() + 5_000_000_000L
        var answer: Pair<Int, String>? = null
        while (answer == null && System.nanoTime() < until) answer = runCatching { browserGet(callback) }.getOrNull() ?: run { delay(20); null }
        assertEquals(200, answer!!.first)
        assertTrue(answer.second.contains("Return to Libretto"))
        assertEquals(AccountState.SignedIn(listOf("gpt-test")), withTimeout(10_000) { second.state.first { it is AccountState.SignedIn && it.models.isNotEmpty() } })
        assertNull(pending.value)
    }
}
