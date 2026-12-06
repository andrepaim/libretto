package io.github.andrepaim.libretto.ai

import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.CancellationException

/**
 * What went wrong with the ChatGPT account or a request, as far as the screens need to tell it
 * apart. Each one leaves listening and reading as they were: none is ever thrown into the player,
 * and the screens decide what to say.
 */
sealed interface AiProblem {
    /** The sign-in did not happen: declined on OpenAI's page, cancelled in the app, or left until it expired. Start again. */
    data object SignInDeclined : AiProblem
    /** The saved connection is gone or can no longer be used (revoked, expired, unreadable on this phone). Sign in again. */
    data object NeedsReconnecting : AiProblem
    /** The plan's allowance, or the cap the person set for Libretto, is used up for now ("Manage usage"). */
    data object AllowanceUsedUp : AiProblem
    /** The account has no access: its plan does not allow use by apps, or it offers no text model. */
    data object NoAccess : AiProblem
    /** The service is busy (rate limited) or down, or a reply broke off on its side. Try later. */
    data object ServiceUnavailable : AiProblem
    /** The model refused the request, or answered with nothing. Asking another way may help. */
    data object Declined : AiProblem
    /** The phone could not reach the service. */
    data object NoNetwork : AiProblem
    /** Anything else: a rejected request, an identity that did not verify, an account switched meanwhile. Try again. */
    data object Failed : AiProblem
}

/** The one exception a gateway throws for a failed request; [problem] says which. A cancelled request throws CancellationException instead. */
class AiFailure(val problem: AiProblem, cause: Throwable? = null) : Exception("AI request failed: $problem", cause) {
    companion object {
        fun of(error: Throwable): AiFailure = error as? AiFailure ?: AiFailure(aiProblemOf(error), error)
    }
}

/**
 * The problem behind an [error] thrown by the copied DistillPod code. While [signingIn], a timeout
 * or a cancel means the attempt is over (DistillPod: "Sign-in expired. Start a fresh attempt.").
 */
fun aiProblemOf(error: Throwable, signingIn: Boolean = false): AiProblem = when (error) {
    is AiFailure -> error.problem
    is ConsentDenied, is AuthorizationCodeRejected -> AiProblem.SignInDeclined
    is CancellationException -> if (signingIn) AiProblem.SignInDeclined else AiProblem.Failed
    is SocketTimeoutException -> if (signingIn) AiProblem.SignInDeclined else AiProblem.NoNetwork
    is ReauthorizationRequired -> AiProblem.NeedsReconnecting
    is QuotaExceeded -> AiProblem.AllowanceUsedUp
    is AccountEntitlementDenied, is PlanUsageNotAuthorized -> AiProblem.NoAccess
    is AiDeclined -> AiProblem.Declined
    is AiRateLimited, is AiServiceUnavailable, is AiResponseFailed -> AiProblem.ServiceUnavailable
    is AccountServerError -> if (error.status == 429 || error.status >= 500) AiProblem.ServiceUnavailable else AiProblem.Failed
    is IOException -> AiProblem.NoNetwork
    else -> AiProblem.Failed
}
