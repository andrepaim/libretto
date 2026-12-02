package io.github.andrepaim.libretto.companion

import io.github.andrepaim.libretto.ai.AiProblem
import io.github.andrepaim.libretto.data.RulesBook
import libretto.core.Position
import libretto.core.companion.BookSoFar
import libretto.core.companion.CompanionLimits
import libretto.core.companion.OffReason
import java.util.Locale
import io.github.andrepaim.libretto.ai.AccountState as AiAccount
import libretto.core.companion.Availability as CoreAvailability

/** Where the companion stops now, as the real companion works it out: the book cut there, or why there is none. */
internal sealed interface Place {
    data class On(val book: BookSoFar) : Place {
        val limit: Limit get() = Limit.TextPlace(book.limit, book.label.chapter, book.label.opening)
    }

    data class Off(val why: NoPlace) : Place
}

/** How core's and ai/'s states and problems reach the seam the screens read. */
internal object SeamMapping {
    /**
     * P36 for [position] in [book] (core's [CompanionLimits]); this build has no transcripts.
     * No book yet, or no stored place, is no place.
     */
    fun placeOf(position: Position?, book: RulesBook?): Place {
        if (book == null) return Place.Off(NoPlace.NO_TEXT)
        val hasText = book.edition != null
        if (position == null) return Place.Off(if (hasText) NoPlace.NOT_STARTED else NoPlace.NO_TEXT)
        return when (val a = CompanionLimits.of(position, book, hasTranscript = false)) {
            is CoreAvailability.On -> Place.On(a.book)
            is CoreAvailability.Off -> Place.Off(noPlaceOf(a.reason, hasText))
        }
    }

    fun noPlaceOf(reason: OffReason, hasText: Boolean): NoPlace = when (reason) {
        OffReason.NO_PLACE -> if (hasText) NoPlace.NOT_STARTED else NoPlace.NO_TEXT
        OffReason.NO_TEXT -> NoPlace.NO_TEXT
        OffReason.OTHER_EDITION, OffReason.PLACE_NOT_IN_TEXT -> NoPlace.NOT_IN_THIS_TEXT
        OffReason.TRANSCRIPT_NOT_SUPPORTED -> NoPlace.TRANSCRIPT_NOT_SUPPORTED
    }

    /**
     * The account as the sheets show it. [cancelled]: the person pressed Cancel during the sign-in,
     * which the account reports as declined; the seam goes back to signed out with no problem.
     */
    fun accountOf(s: AiAccount, cancelled: Boolean): AccountState = when (s) {
        AiAccount.Checking -> AccountState.Checking
        is AiAccount.SignedOut -> AccountState.SignedOut(
            if (cancelled && s.problem == AiProblem.SignInDeclined) null else s.problem?.let(::signInProblemOf),
        )
        is AiAccount.SigningIn -> AccountState.SigningIn
        is AiAccount.SignedIn -> AccountState.SignedIn(usingPlan = true)
        is AiAccount.NeedsReconnecting -> AccountState.NeedsReconnecting
    }

    fun signInProblemOf(p: AiProblem): SignInProblem = when (p) {
        AiProblem.SignInDeclined -> SignInProblem.DECLINED
        AiProblem.NoAccess -> SignInProblem.NO_ACCESS
        AiProblem.NoNetwork -> SignInProblem.NO_NETWORK
        AiProblem.ServiceUnavailable -> SignInProblem.SERVICE_BUSY
        AiProblem.AllowanceUsedUp, AiProblem.NeedsReconnecting, AiProblem.Failed -> SignInProblem.FAILED
    }

    fun problemOf(p: AiProblem): Problem = when (p) {
        AiProblem.AllowanceUsedUp -> Problem.AllowanceUsedUp(null)
        AiProblem.NoNetwork -> Problem.NoNetwork
        AiProblem.ServiceUnavailable -> Problem.ServiceBusy
        AiProblem.NeedsReconnecting -> Problem.NeedsReconnecting
        AiProblem.NoAccess -> Problem.NoAccess
        AiProblem.SignInDeclined, AiProblem.Failed -> Problem.Failed
    }

    /** "Explain" in [tag] (BCP 47, from the screen): the language's English name, for the request. */
    fun languageName(tag: String): String {
        val locale = Locale.forLanguageTag(tag)
        if (locale.language.isEmpty() || locale.language == "und") return "English"
        return locale.getDisplayName(Locale.ENGLISH).ifBlank { "English" }
    }
}
