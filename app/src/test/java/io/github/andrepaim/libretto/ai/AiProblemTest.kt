package io.github.andrepaim.libretto.ai

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.CancellationException

/** Every error the copied code throws becomes one of the problems the screens tell apart. */
class AiProblemTest {
    @Test fun `each known error maps to its problem`() {
        val cases = listOf(
            ConsentDenied() to AiProblem.SignInDeclined,
            AuthorizationCodeRejected() to AiProblem.SignInDeclined,
            ReauthorizationRequired() to AiProblem.NeedsReconnecting,
            QuotaExceeded() to AiProblem.AllowanceUsedUp,
            AccountEntitlementDenied() to AiProblem.NoAccess,
            PlanUsageNotAuthorized() to AiProblem.NoAccess,
            AiRateLimited() to AiProblem.ServiceUnavailable,
            AiServiceUnavailable(503) to AiProblem.ServiceUnavailable,
            AccountServerError(502) to AiProblem.ServiceUnavailable,
            AccountServerError(429) to AiProblem.ServiceUnavailable,
            AiResponseFailed() to AiProblem.ServiceUnavailable,
            UnknownHostException("auth.example") to AiProblem.NoNetwork,
            ConnectException("refused") to AiProblem.NoNetwork,
            SocketTimeoutException("read") to AiProblem.NoNetwork,
            IOException("unexpected end of stream") to AiProblem.NoNetwork,
            AccountServerError(400) to AiProblem.Failed,
            AiRequestRejected(400) to AiProblem.Failed,
            IllegalStateException("The account connection changed. Try again.") to AiProblem.Failed,
            IllegalArgumentException("Invalid identity token") to AiProblem.Failed,
        )
        cases.forEach { (error, problem) -> assertEquals(error.toString(), problem, aiProblemOf(error)) }
    }

    @Test fun `during sign-in a timeout or a cancel means the attempt is over, not the network`() {
        assertEquals(AiProblem.SignInDeclined, aiProblemOf(SocketTimeoutException("Sign-in timed out"), signingIn = true))
        assertEquals(AiProblem.SignInDeclined, aiProblemOf(CancellationException("Sign-in cancelled"), signingIn = true))
        assertEquals(AiProblem.NoNetwork, aiProblemOf(UnknownHostException("auth.example"), signingIn = true))
    }

    @Test fun `a failure carries its problem and the cause`() {
        val cause = QuotaExceeded()
        val failure = AiFailure.of(cause)
        assertEquals(AiProblem.AllowanceUsedUp, failure.problem)
        assertEquals(cause, failure.cause)
        assertEquals(failure, AiFailure.of(failure))
    }

    @Test fun `the token server being down is told apart from a refused code`() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(503).setBody("""{"error":"temporarily_unavailable"}"""))
            val auth = AuthSession({ null }, {}, server.url("/"))
            val attempt = OAuthAttempt("s", "n", "v", "http://127.0.0.1:1455/auth/callback")
            val error = assertThrows(IllegalStateException::class.java) { auth.exchange(attempt, attempt.redirectUri + "?state=s&code=c&client_id=i") }
            assertEquals(AiProblem.ServiceUnavailable, aiProblemOf(error, signingIn = true))
        }
    }

    @Test fun `a sign-in without the plan's permission is no access`() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"access_token":"access","scope":"openid","expires_in":3600}"""))
            val auth = AuthSession({ null }, {}, server.url("/"))
            val attempt = OAuthAttempt("s", "n", "v", "http://127.0.0.1:1455/auth/callback")
            val error = assertThrows(IllegalArgumentException::class.java) { auth.exchange(attempt, attempt.redirectUri + "?state=s&code=c&client_id=i") }
            assertEquals(AiProblem.NoAccess, aiProblemOf(error, signingIn = true))
        }
    }

    @Test fun `a stream that fails or stops early is the service, not the request`() {
        val failed = ResponseStream()
        val error = assertThrows(IllegalStateException::class.java) { failed.accept("""{"type":"response.failed"}""") }
        assertEquals(AiProblem.ServiceUnavailable, aiProblemOf(error))
        val cut = ResponseStream()
        cut.accept("""{"type":"response.output_text.delta","delta":"half"}""")
        assertEquals(AiProblem.ServiceUnavailable, aiProblemOf(assertThrows(IllegalStateException::class.java) { cut.result() }))
    }
}
