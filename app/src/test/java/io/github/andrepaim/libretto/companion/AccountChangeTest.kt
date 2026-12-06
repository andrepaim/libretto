package io.github.andrepaim.libretto.companion

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.RSASSASigner
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import io.github.andrepaim.libretto.ai.AccountState
import io.github.andrepaim.libretto.ai.ChatGptAccount
import io.github.andrepaim.libretto.ai.CredentialStore
import io.github.andrepaim.libretto.ai.ReauthorizationRequired
import io.github.andrepaim.libretto.fake.FakeGateway
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Date

/**
 * The real account over a test server, under the real companion: a conversation made with one
 * ChatGPT account must never be sent to another. A connection OpenAI refused (or a vault that can
 * no longer be opened) is replaced by any account the next sign-in brings, without signing out.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AccountChangeTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()
    private val server = MockWebServer()
    private val accountScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Before fun setUp() = Dispatchers.setMain(dispatcher)

    @After fun tearDown() {
        Dispatchers.resetMain()
        accountScope.cancel()
        server.shutdown()
    }

    /** [slowMs]: how long a read takes, as a Keystore-backed read can on a slow phone. */
    private class Vault(@Volatile var value: String?, @Volatile var slowMs: Long = 0) : CredentialStore {
        override fun read(): String? {
            if (slowMs > 0) Thread.sleep(slowMs)
            return value
        }
        override fun write(value: String?) { this.value = value }
    }

    private val key = RSAKeyGenerator(2048).keyID("key").generate()

    private fun tokens(nonce: String, subject: String): MockResponse {
        val jwt = SignedJWT(JWSHeader.Builder(JWSAlgorithm.RS256).keyID("key").build(), JWTClaimsSet.Builder()
            .issuer("https://auth.openai.com").subject(subject).audience("issued").claim("nonce", nonce)
            .expirationTime(Date(System.currentTimeMillis() + 60_000)).build())
        jwt.sign(RSASSASigner(key))
        return MockResponse().setBody(JSONObject().put("access_token", "access").put("refresh_token", "refresh").put("id_token", jwt.serialize())
            .put("expires_in", 3600).put("scope", "chatgpt.tokens.use.direct").toString())
    }

    private suspend fun <T> real(block: suspend () -> T): T = withContext(Dispatchers.IO) { withTimeout(10_000) { block() } }

    private val question = "Reader A's private question about the ferry?"

    /**
     * Waits for [ok], which work on other threads and on the test's dispatcher makes true: the
     * test's dispatcher is run, then real time is given to the other threads, until it holds.
     */
    private suspend fun TestScope.until(what: String, ok: () -> Boolean) {
        val end = System.nanoTime() + 10_000_000_000L
        while (true) {
            advanceUntilIdle()
            if (ok()) return
            check(System.nanoTime() < end) { "waited ten seconds for $what" }
            real { delay(10) }
        }
    }

    private class Seen(val sent: String, val whileChecking: List<Exchange>, val afterTheCheck: List<Exchange>)

    @Test fun aConversationMadeWithOneAccountIsNotSentToAnotherAfterTheConnectionWasLost() = runTest(dispatcher) {
        val seen = scenario("reader-b")
        assertFalse("reader A's conversation was sent to reader B's account:\n${seen.sent}", seen.sent.contains(question))
        assertFalse("reader A's conversation is shown to reader B", seen.afterTheCheck.any { it.question == question })
    }

    @Test fun theSameAccountSigningInAgainAfterALostConnectionKeepsItsConversation() = runTest(dispatcher) {
        val seen = scenario("reader-a")
        assertTrue("reader A's own conversation goes on:\n${seen.sent}", seen.sent.contains(question))
        // Never shown empty for a moment while the sign-in is checked (a slow phone), nor after.
        assertTrue("shown while the sign-in is checked: ${seen.whileChecking}", seen.whileChecking.any { it.question == question })
        assertTrue("shown after the check: ${seen.afterTheCheck}", seen.afterTheCheck.any { it.question == question })
        // Only a salted record of the subject is kept with it.
        val file = File(tmp.root, "companion/${SaltRoadApp.installed.recording}/conversation.json").readText()
        assertTrue(file, file.contains("\"owner\":{\"salt\":"))
        assertFalse(file, file.contains("reader-a"))
    }

    /**
     * Reader A asks, OpenAI refuses the refresh, and the account [subject] signs in on the same
     * phone and asks again. Gives what that last request held, and the conversation shown while
     * the sign-in was being checked and once it was.
     */
    private suspend fun TestScope.scenario(subject: String): Seen {
        // Reader A is connected; the access token is due for a refresh.
        val vault = Vault("""{"client_id":"issued","subject":"reader-a","access_token":"a","refresh_token":"r","expires_at":0,"scope":"chatgpt.tokens.use.direct"}""")
        val account = ChatGptAccount(accountScope, vault, Vault(null), server.url("/"), { listOf("gpt-test") },
            installationId = { "urn:uuid:00000000-0000-0000-0000-000000000001" }, foreground = MutableStateFlow(true), main = Dispatchers.Unconfined)
        real { account.state.first { it is AccountState.SignedIn } }
        val gateway = FakeGateway().also { it.respond = SaltRoadApp::echo }
        val rig = SaltRoadRig(this, dispatcher, tmp.root, gateway = gateway, otherAccount = account)
        val app = rig.process()
        app.markPlace(SaltRoadApp.chapter(SaltRoadApp.firstWithTitle("CHAPTER I.")).last())
        assertTrue(app.companion.ask(question).toList().last() is Answer.Done)
        advanceUntilIdle()

        // OpenAI refuses the refresh: the account needs reconnecting, nothing was signed out.
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":"invalid_grant"}"""))
        assertTrue(real { runCatching { account.session.accessToken() }.exceptionOrNull() is ReauthorizationRequired })
        real { account.state.first { it is AccountState.NeedsReconnecting } }

        // Someone signs in on the same phone.
        val opened = MutableStateFlow<String?>(null)
        app.companion.signIn { opened.value = it }
        val authorize = real { opened.first { it != null } }!!.toHttpUrl()
        server.enqueue(tokens(authorize.queryParameter("nonce")!!, subject))
        server.enqueue(MockResponse().setBody(JWKSet(key.toPublicJWK()).toString()))
        val callback = authorize.queryParameter("redirect_uri")!!.toHttpUrl().newBuilder()
            .addQueryParameter("state", authorize.queryParameter("state")).addQueryParameter("code", "code").addQueryParameter("client_id", "issued").build()
        // From now on the vault is slow to read, as on a slow phone: the check of whose
        // conversation it is, after the sign-in, takes a while.
        vault.slowMs = 300
        real { OkHttpClient().newCall(Request.Builder().url(callback).build()).execute().use { it.code } }
        real { account.state.first { it is AccountState.SignedIn } }
        assertEquals(subject, JSONObject(vault.value!!).getString("subject"))
        // The companion hears of the sign-in (on its own dispatcher, from the account's thread)
        // and starts its check, which the slow vault holds up.
        val c = app.companion as AppCompanion
        repeat(5) { real { delay(20) }; advanceUntilIdle() }
        val whileChecking = shown(c)
        until("the check after the sign-in") { c.checksDone.get() >= 1 }
        val afterTheCheck = shown(c)

        app.companion.ask("Who rows the ferry?").toList()
        advanceUntilIdle()
        return Seen(gateway.requests.last().input, whileChecking, afterTheCheck)
    }
}
