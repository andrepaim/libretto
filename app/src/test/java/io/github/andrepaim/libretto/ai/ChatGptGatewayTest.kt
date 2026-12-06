// The first two tests are copied from DistillPod's
// app/src/test/java/dev/distillpod/android/ChatGptGatewayTest.kt at commit
// 8b204f715d3d175b49089420c0f31e17b79effee (GPL-3.0-only). Changes: the package; plain JUnit instead
// of Robolectric; a failed request is an AiFailure carrying the copied error. The rest are Libretto's.
package io.github.andrepaim.libretto.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.TimeUnit

/** #227: a saved model missing from the account catalog must not block AI; the catalog is cached briefly. */
class ChatGptGatewayTest {
    private fun credentials(token: String) = JSONObject().put("access_token", token).put("refresh_token", "refresh").put("client_id", "client")
        .put("subject", "account").put("expires_at", Long.MAX_VALUE / 2).toString()
    private fun catalog(vararg slugs: String) = MockResponse().setBody(JSONObject().put("models",
        JSONArray(slugs.map { JSONObject().put("slug", it).put("visibility", "list") })).toString())
    private fun reply(text: String) = MockResponse().setHeader("Content-Type", "text/event-stream")
        .setBody("data: {\"type\":\"response.output_text.delta\",\"delta\":\"$text\"}\n\ndata: {\"type\":\"response.completed\",\"response\":{\"status\":\"completed\"}}\n\n")
    private fun MockWebServer.paths() = (0 until requestCount).map { takeRequest().let { r -> r.path + if (r.path!!.endsWith("responses")) ":" + JSONObject(r.body.readUtf8()).getString("model") else "" } }

    @Test fun `an unavailable saved model falls back to the first available model`() = runBlocking {
        MockWebServer().use { server ->
            var saved = "retired-model"
            val gateway = ChatGptGateway(AuthSession({ credentials("token") }, { error("No credential write expected") }, server.url("/auth/")),
                { saved }, SubscriptionProvider(server.url("/v1/")), clock = { 0L })
            server.enqueue(catalog("gpt-a", "gpt-b")); server.enqueue(reply("fallback"))
            assertEquals(AiText("fallback", "gpt-a"), gateway.complete("instructions", "input"))
            saved = "gpt-b"; server.enqueue(reply("saved"))
            assertEquals(AiText("saved", "gpt-b"), gateway.complete("instructions", "input"))
            saved = ""; server.enqueue(reply("default"))
            assertEquals(AiText("default", "gpt-a"), gateway.complete("instructions", "input"))
            assertEquals(listOf("/v1/models", "/v1/responses:gpt-a", "/v1/responses:gpt-b", "/v1/responses:gpt-a"), server.paths())
        }
    }

    @Test fun `the catalog is refetched after it expires, after a failed request and when the account changes`() = runBlocking {
        MockWebServer().use { server ->
            var now = 0L; var token = "token"
            val gateway = ChatGptGateway(AuthSession({ credentials(token) }, { error("No credential write expected") }, server.url("/auth/")),
                { "gpt-b" }, SubscriptionProvider(server.url("/v1/")), clock = { now })
            server.enqueue(catalog("gpt-a", "gpt-b")); server.enqueue(reply("one")); server.enqueue(reply("two"))
            gateway.complete("i", "x"); now += 60_000; gateway.complete("i", "x")
            // The plan lost gpt-b after the catalog was cached: the request is rejected and the next one refetches.
            server.enqueue(MockResponse().setResponseCode(400)); server.enqueue(catalog("gpt-a")); server.enqueue(reply("three"))
            val rejected = assertThrows(AiFailure::class.java) { runBlocking { gateway.complete("i", "x") } }
            assertTrue(rejected.cause is AiRequestRejected)
            assertEquals("gpt-a", gateway.complete("i", "x").model)
            now += ChatGptGateway.CATALOG_TTL_MS + 1
            server.enqueue(catalog("gpt-a", "gpt-b")); server.enqueue(reply("four"))
            assertEquals("gpt-b", gateway.complete("i", "x").model)
            token = "other-account"
            server.enqueue(catalog("gpt-a")); server.enqueue(reply("five"))
            assertEquals("gpt-a", gateway.complete("i", "x").model)
            assertEquals(listOf("/v1/models", "/v1/responses:gpt-b", "/v1/responses:gpt-b", "/v1/responses:gpt-b", "/v1/models", "/v1/responses:gpt-a",
                "/v1/models", "/v1/responses:gpt-b", "/v1/models", "/v1/responses:gpt-a"), server.paths())
        }
    }

    private fun gateway(server: MockWebServer, saved: String? = credentials("token")) =
        ChatGptGateway(AuthSession({ saved }, { error("No credential write expected") }, server.url("/auth/")),
            { "" }, SubscriptionProvider(server.url("/v1/")), clock = { 0L })
    private fun problemOf(block: suspend () -> Unit): AiProblem =
        assertThrows(AiFailure::class.java) { runBlocking { block() } }.problem

    @Test fun `the answer streams in pieces, and the request is the documented one`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(catalog("gpt-a"))
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(
                "data: {\"type\":\"response.output_text.delta\",\"delta\":\"Call me \"}\n\n" +
                    "data: {\"type\":\"response.output_text.delta\",\"delta\":\"Ishmael.\"}\n\n" +
                    "data: {\"type\":\"response.completed\",\"response\":{\"status\":\"completed\"}}\n\ndata: [DONE]\n\n"))
            val pieces = mutableListOf<String>()
            assertEquals(AiText("Call me Ishmael.", "gpt-a"), gateway(server).complete("Be brief.", "Who speaks?") { pieces += it })
            assertEquals(listOf("Call me ", "Ishmael."), pieces)
            server.takeRequest()
            val request = server.takeRequest()
            assertEquals("Bearer token", request.getHeader("Authorization"))
            val body = JSONObject(request.body.readUtf8())
            // OpenAI's preview limitations: store false, stream true; text only.
            assertFalse(body.getBoolean("store")); assertTrue(body.getBoolean("stream"))
            assertEquals("Be brief.", body.getString("instructions"))
            assertEquals("Who speaks?", body.getJSONArray("input").getJSONObject(0).getString("content"))
        }
    }

    @Test fun `each failure reaches the caller as its problem`() {
        MockWebServer().use { server ->
            server.enqueue(catalog("gpt-a"))
            server.enqueue(MockResponse().setResponseCode(429).setBody("""{"error":{"code":"subscription_sharing_usage_limit_exceeded"}}"""))
            assertEquals(AiProblem.AllowanceUsedUp, problemOf { gateway(server).complete("i", "x") })
            server.enqueue(MockResponse().setResponseCode(403))
            assertEquals(AiProblem.NoAccess, problemOf { gateway(server).complete("i", "x") })
            server.enqueue(MockResponse().setResponseCode(503))
            assertEquals(AiProblem.ServiceUnavailable, problemOf { gateway(server).complete("i", "x") })
            server.enqueue(catalog("gpt-a"))
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(
                "data: {\"type\":\"response.output_text.delta\",\"delta\":\"half\"}\n\n" +
                    "data: {\"type\":\"response.failed\",\"response\":{\"error\":{\"code\":\"insufficient_quota\"}}}\n\n"))
            assertEquals(AiProblem.AllowanceUsedUp, problemOf { gateway(server).complete("i", "x") })
            // A reply that stops before "completed" broke off on the service's side.
            server.enqueue(catalog("gpt-a"))
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
                .setBody("data: {\"type\":\"response.output_text.delta\",\"delta\":\"half\"}\n\n"))
            assertEquals(AiProblem.ServiceUnavailable, problemOf { gateway(server).complete("i", "x") })
        }
    }

    @Test fun `a service the phone cannot reach is no network`() {
        val closed = MockWebServer().apply { start(); shutdown() }
        assertEquals(AiProblem.NoNetwork, problemOf { gateway(closed).complete("i", "x") })
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
            assertEquals(AiProblem.NoNetwork, problemOf { gateway(server).complete("i", "x") })
        }
    }

    @Test fun `an account that offers no text model has no access`() {
        MockWebServer().use { server ->
            server.enqueue(catalog())
            assertEquals(AiProblem.NoAccess, problemOf { gateway(server).complete("i", "x") })
        }
    }

    @Test fun `without a saved connection the gateway asks for reconnecting and sends nothing`() {
        MockWebServer().use { server ->
            assertEquals(AiProblem.NeedsReconnecting, problemOf { gateway(server, saved = null).complete("i", "x") })
            assertEquals(0, server.requestCount)
        }
    }

    @Test fun `cancelling the caller cancels the request`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(catalog("gpt-a"))
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val job = async(Dispatchers.Default) { gateway(server).complete("i", "x") }
            server.takeRequest(5, TimeUnit.SECONDS); server.takeRequest(5, TimeUnit.SECONDS)
            withTimeout(5_000) { job.cancel(); job.join() }
            assertTrue(job.isCancelled)
        }
    }

    @Test fun `the saved model while the account offers it, otherwise the first offered`() {
        assertEquals("gpt-b", resolveAiModel("gpt-b", listOf("gpt-a", "gpt-b")))
        assertEquals("gpt-a", resolveAiModel("retired", listOf("gpt-a", "gpt-b")))
        assertEquals("gpt-a", resolveAiModel("", listOf("gpt-a", "gpt-b")))
        assertNull(resolveAiModel("gpt-a", emptyList()))
    }

    @Test fun `after a refresh removed the plan scope no request carries the text`() = runBlocking {
        MockWebServer().use { server ->
            var saved: String? = JSONObject(credentials("old")).put("expires_at", 0).put("scope", "chatgpt.tokens.use.direct").toString()
            var now = 1_000_000L
            val gateway = ChatGptGateway(AuthSession({ saved }, { saved = it }, server.url("/auth/"), clock = { now }), { "" }, SubscriptionProvider(server.url("/v1/")), clock = { 0L })
            server.enqueue(MockResponse().setBody("""{"access_token":"new","refresh_token":"r2","expires_in":3600,"scope":"openid"}"""))
            assertEquals(AiProblem.NoAccess, problemOf { gateway.complete("i", "BOOK TEXT") })
            // Asked again: the reduced token is not expired, and still may not be used.
            assertEquals(AiProblem.NoAccess, problemOf { gateway.complete("i", "BOOK TEXT") })
            val paths = (0 until server.requestCount).map { server.takeRequest().path }
            assertEquals("only the refresh went out: $paths", listOf("/auth/api/accounts/oauth/token"), paths)
            // Once it expires, a refresh that brings the plan scope back is used again.
            now += 3_600_000
            server.enqueue(MockResponse().setBody("""{"access_token":"back","refresh_token":"r3","expires_in":3600,"scope":"openid chatgpt.tokens.use.direct"}"""))
            server.enqueue(catalog("gpt-a")); server.enqueue(reply("answer"))
            assertEquals("answer", gateway.complete("i", "BOOK TEXT").text)
        }
    }

    @Test fun `a refusal with no text is not a finished answer`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(catalog("gpt-a"))
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(
                "data: {\"type\":\"response.refusal.delta\",\"delta\":\"I can't help with that.\"}\n\n" +
                    "data: {\"type\":\"response.refusal.done\",\"refusal\":\"I can't help with that.\"}\n\n" +
                    "data: {\"type\":\"response.completed\",\"response\":{\"status\":\"completed\"}}\n\n"))
            val outcome = runCatching { gateway(server).complete("Write a recap of the part", "text") }
            assertTrue("a refusal came back as the answer ${outcome.getOrNull()}", outcome.isFailure)
            assertEquals(AiProblem.Declined, (outcome.exceptionOrNull() as AiFailure).problem)
        }
    }

    @Test fun `a completed reply with no text is declined too, and a refusal after text is not an answer`() {
        val empty = ResponseStream()
        empty.accept("""{"type":"response.completed","response":{"status":"completed"}}""")
        assertThrows(AiDeclined::class.java) { empty.result() }
        val blank = ResponseStream()
        blank.accept("""{"type":"response.output_text.delta","delta":"  \n"}""")
        blank.accept("""{"type":"response.completed","response":{"status":"completed"}}""")
        assertThrows(AiDeclined::class.java) { blank.result() }
        val mixed = ResponseStream()
        mixed.accept("""{"type":"response.output_text.delta","delta":"Some text"}""")
        mixed.accept("""{"type":"response.refusal.delta","delta":"but no."}""")
        mixed.accept("""{"type":"response.completed","response":{"status":"completed"}}""")
        assertThrows(AiDeclined::class.java) { mixed.result() }
        assertEquals(AiProblem.Declined, aiProblemOf(AiDeclined()))
    }
}
