package io.github.andrepaim.libretto.companion

import io.github.andrepaim.libretto.ai.AiProblem
import io.github.andrepaim.libretto.data.RulesBook
import libretto.core.Position
import libretto.core.companion.BookSoFar
import libretto.core.companion.CompanionLimits
import libretto.core.companion.LimitNow
import libretto.core.companion.OffReason
import libretto.core.transcript.Coverage
import libretto.core.transcript.RecordingTranscript
import java.util.Locale
import io.github.andrepaim.libretto.ai.AccountState as AiAccount
import libretto.core.companion.Availability as CoreAvailability
import libretto.core.companion.MissingPart as CoreMissingPart

/** Where the companion stops now, as the real companion works it out: the book cut there, or why there is none. */
internal sealed interface Place {
    /** [placeTitle]: for a transcript, the title of the part the place heard is in. */
    data class On(val book: BookSoFar, val placeTitle: String? = null) : Place {
        val limit: Limit
            get() {
                val heard = book.heard ?: return Limit.TextPlace(book.limit, book.label.chapter, book.label.opening)
                return Limit.Heard(heard.part + 1, heard.ms, placeTitle, book.label.opening, SeamMapping.missingOf(book))
            }
    }

    data class Off(val why: NoPlace) : Place
}

/** How core's and ai/'s states and problems reach the seam the screens read. */
internal object SeamMapping {
    /**
     * P36 for [position] in [book] (core's [CompanionLimits]). A recording with a prepared edition
     * never uses a transcript; one without is followed from [transcript], its parts named by
     * [partTitle]. No book yet, or no stored place, is no place.
     */
    fun placeOf(position: Position?, book: RulesBook?, transcript: RecordingTranscript? = null, partTitle: (Int) -> String? = { null }): Place {
        if (book == null) return Place.Off(NoPlace.NO_TEXT)
        val hasText = book.edition != null
        val t = if (hasText) null else transcript?.takeIf { r -> r.recording == book.recording && (0 until r.partCount).any { r.part(it) != null } }
        val hasSomething = hasText || t != null
        if (position == null) return Place.Off(if (hasSomething) NoPlace.NOT_STARTED else NoPlace.NO_TEXT)
        val a = if (hasText) CompanionLimits.of(position, book, hasTranscript = false) else CompanionLimits.of(position, book, t, partTitle)
        return when (a) {
            is CoreAvailability.On -> Place.On(a.book, a.book.heard?.let { partTitle(it.part) })
            is CoreAvailability.Off -> Place.Off(noPlaceOf(a.reason, hasSomething))
        }
    }

    /**
     * What the sheets show of [placeOf], without cutting the book (core's [CompanionLimits.where]):
     * the same limit, or the same reason there is none. Null limit: off, for [NoPlace].
     */
    fun limitOf(position: Position?, book: RulesBook?, transcript: RecordingTranscript? = null, partTitle: (Int) -> String? = { null }): Pair<Limit?, NoPlace> {
        if (book == null) return null to NoPlace.NO_TEXT
        val hasText = book.edition != null
        val t = if (hasText) null else transcript?.takeIf { r -> r.recording == book.recording && (0 until r.partCount).any { r.part(it) != null } }
        val hasSomething = hasText || t != null
        if (position == null) return null to if (hasSomething) NoPlace.NOT_STARTED else NoPlace.NO_TEXT
        return when (val w = if (hasText) CompanionLimits.where(position, book, hasTranscript = false) else CompanionLimits.where(position, book, t, partTitle)) {
            is LimitNow.Text -> Limit.TextPlace(w.sentence, w.label.chapter, w.label.opening) to NoPlace.NO_TEXT
            is LimitNow.Heard -> Limit.Heard(w.place.part + 1, w.place.ms, partTitle(w.place.part), w.label.opening, w.missing.map(::missingPartOf)) to NoPlace.NO_TEXT
            is LimitNow.Off -> null to noPlaceOf(w.reason, hasSomething)
        }
    }

    /** [hasText]: the recording has a text, or a transcript, to have a place in. */
    fun noPlaceOf(reason: OffReason, hasText: Boolean): NoPlace = when (reason) {
        OffReason.NO_PLACE -> if (hasText) NoPlace.NOT_STARTED else NoPlace.NO_TEXT
        OffReason.NO_TEXT -> NoPlace.NO_TEXT
        OffReason.OTHER_EDITION, OffReason.PLACE_NOT_IN_TEXT -> NoPlace.NOT_IN_THIS_TEXT
        OffReason.NO_TRANSCRIPT_YET -> NoPlace.TRANSCRIPT_NOT_SUPPORTED
    }

    /** The parts a book cut from a transcript lacks, as the seam names them. */
    fun missingOf(book: BookSoFar): List<MissingPart> = book.missing.map(::missingPartOf)

    fun missingPartOf(m: CoreMissingPart): MissingPart =
        MissingPart(m.part, m.title, (m.coverage as? Coverage.Partly)?.throughMs)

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
        AiProblem.AllowanceUsedUp, AiProblem.NeedsReconnecting, AiProblem.Declined, AiProblem.Failed -> SignInProblem.FAILED
    }

    fun problemOf(p: AiProblem): Problem = when (p) {
        AiProblem.AllowanceUsedUp -> Problem.AllowanceUsedUp(null)
        AiProblem.NoNetwork -> Problem.NoNetwork
        AiProblem.ServiceUnavailable -> Problem.ServiceBusy
        AiProblem.NeedsReconnecting -> Problem.NeedsReconnecting
        AiProblem.NoAccess -> Problem.NoAccess
        AiProblem.Declined -> Problem.Declined
        AiProblem.SignInDeclined, AiProblem.Failed -> Problem.Failed
    }

    /** "Explain" in [tag] (BCP 47, from the screen): the language's English name, for the request. */
    fun languageName(tag: String): String {
        val locale = Locale.forLanguageTag(tag)
        if (locale.language.isEmpty() || locale.language == "und") return "English"
        return locale.getDisplayName(Locale.ENGLISH).ifBlank { "English" }
    }
}
