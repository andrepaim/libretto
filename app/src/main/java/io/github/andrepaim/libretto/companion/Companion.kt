package io.github.andrepaim.libretto.companion

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf

/**
 * The AI companion as its screens need it (design/mockups/screens/companion.html; proposal.md
 * section 6; position-rules.md P36): what it may use now, the account, the four features, and
 * reporting an answer. In the app it is [AppCompanion] (core's driver over the ChatGPT account);
 * in the screens' tests, and in a container made without it, the stand-in
 * [io.github.andrepaim.libretto.fake.FakeCompanion].
 *
 * Nothing here runs before the person opens the companion: the app makes it on first use
 * ([io.github.andrepaim.libretto.AppContainer.companion] is lazy) and the screens ask for it only
 * then.
 *
 * Every feature is a cold [Flow] of [Answer]s: nothing is sent until it is collected, and leaving
 * the screen (cancelling the collection) stops the request. It emits [Answer.Waiting] first,
 * perhaps [Answer.Preparing] while recaps are built, then [Answer.Arriving] with all the text so
 * far as it grows, and ends with [Answer.Done], [Answer.Failed], [Answer.PastYourPlace] or
 * [Answer.NotInBookYet]. The limit an answer stops at is [CompanionState.limit]
 * at the moment of the call; the screens name it above the answer.
 */
interface ReadingCompanion {
    val state: StateFlow<CompanionState>

    /**
     * After Libretto's own consent ("Continue with ChatGPT"): starts ChatGPT's sign-in, opening
     * OpenAI's page with [browser] (the screen's: it opens an address in the person's browser,
     * from the activity, so that Back returns to Libretto; ai/'s `Browser`). The account goes to
     * [AccountState.SigningIn], then [AccountState.SignedIn] or back to [AccountState.SignedOut]
     * with the problem. Also "Reconnect".
     */
    fun signIn(browser: (url: String) -> Unit)

    /** Stops a sign-in under way; the account goes back to signed out, with no problem. */
    fun cancelSignIn()

    /** "Not now" at Libretto's consent: remembered ([CompanionState.declined]) until [signIn]. */
    fun notNow()

    fun signOut()

    /** OpenAI's "Manage usage" link, shown with "Using ChatGPT plan" (phase0-desk-checks.md section 2), opened with [browser]. */
    fun manageUsage(browser: (url: String) -> Unit)

    /** The story so far: a recap up to the limit. */
    fun storySoFar(): Flow<Answer>

    /**
     * The exchanges of "Ask about the book" that are kept for the current limit, oldest first.
     * An exchange is added when its answer is [Answer.Done]. One that went past what the limit
     * now allows (the person went back) is not in it.
     */
    val conversation: StateFlow<List<Exchange>>

    /** Ask about the book: answered from the text before the limit and [conversation]. */
    fun ask(question: String): Flow<Answer>

    /** The question and its selected sentence, with the place checked again when the request starts. */
    fun askBookmark(question: String, bookmark: BookmarkedPassage): Flow<Answer> =
        if (bookmark.allowed(state.value.limit)) ask(bookmark.quoted(question)) else flowOf(Answer.PastYourPlace)

    /**
     * Who is this? [name] as the person long-pressed it, in [sentence] (the sentence id of the
     * book's text). [Answer.PastYourPlace] when [sentence] is after the limit: nothing is sent.
     */
    fun whoIs(name: String, sentence: Int): Flow<Answer>

    /**
     * Explain this passage: [sentence], explained in [language] (a BCP 47 tag: "en", or the
     * phone's language). [Answer.PastYourPlace] when [sentence] is after the limit: nothing is sent.
     */
    fun explain(sentence: Int, language: String): Flow<Answer>

    /**
     * [whoIs] for a recording followed from its transcript (docs/formats.md section 17): the
     * name was pressed in phrase [phrase] (its index, from 0) of part [part] (from 0).
     * [Answer.PastYourPlace] when the phrase ends after what was heard: nothing is sent.
     * [Answer.NotInBookYet] when the transcript up to the limit never names it, or the phrase's
     * part has no transcript. On a recording followed from its text, [Answer.Failed].
     */
    fun whoIsInPhrase(name: String, part: Int, phrase: Int): Flow<Answer> = flowOf(Answer.Failed(Problem.Failed))

    /**
     * [explain] for a recording followed from its transcript: phrase [phrase] of part [part], both
     * from 0, explained in [language]. [Answer.PastYourPlace] when the phrase ends after what was
     * heard, [Answer.NotInBookYet] when its part has no transcript: nothing is sent. A phrase that
     * is only a notice or a tag is explained by the nearest phrase of the book in its part.
     */
    fun explainPhrase(part: Int, phrase: Int, language: String): Flow<Answer> = flowOf(Answer.Failed(Problem.Failed))

    /**
     * Report this answer, from inside the app (Google Play's rule; proposal.md section 9). Until
     * the endpoint of Phase 7 exists the report is kept on the phone and sent nowhere. False when
     * it could not even be kept.
     */
    suspend fun report(report: AnswerReport): Boolean
}

/** The sentence in the current text. A private note is never part of a companion question. */
data class BookmarkedPassage(val sentence: Int, val text: String) {
    fun allowed(limit: Limit?) = limit is Limit.TextPlace && sentence <= limit.sentence

    fun quoted(question: String) = "$question\n\n“$text”"
}

data class CompanionState(
    /** Where the companion stops (P36), or null when there is no place in the text: see [noPlace]. */
    val limit: Limit?,
    /** Why there is no [limit]; ignored when there is one. */
    val noPlace: NoPlace = NoPlace.NO_TEXT,
    val account: AccountState = AccountState.SignedOut(),
    /** The person said "Not now" to Libretto's consent, and has not signed in since. */
    val declined: Boolean = false,
    /** The book's title, for the answer pages' top bar. */
    val bookTitle: String? = null,
) {
    /**
     * For a recording followed from its transcript, the parts up to the limit the transcript does
     * not have (all or some of): the sheets name them ("Part 2 has no transcript yet"), and an
     * answer made without them says so ([Answer.Done.missing]). Empty otherwise.
     */
    val missingParts: List<MissingPart> get() = (limit as? Limit.Heard)?.missing.orEmpty()

    val availability: Availability
        get() = when {
            limit == null -> Availability.NO_PLACE
            account is AccountState.SignedIn -> Availability.ON
            account is AccountState.SignedOut && account.problem == SignInProblem.DECLINED -> Availability.SIGN_IN_DECLINED
            declined -> Availability.NOT_NOW
            else -> Availability.NOT_SIGNED_IN
        }
}

enum class Availability {
    ON,

    /** No place in the text (P36): the companion is off for this recording. */
    NO_PLACE,

    /** Not signed in, and never declined: Libretto's consent comes first. */
    NOT_SIGNED_IN,

    /** "Not now" at Libretto's consent: "The companion is off." */
    NOT_NOW,

    /** ChatGPT's sign-in was declined: "The companion is off." */
    SIGN_IN_DECLINED,
}

/** P36's limit, as the sheets name it. */
sealed interface Limit {
    /** "Up to your place: Chapter II, ‘Curiouser and curiouser!’": the text place. */
    data class TextPlace(val sentence: Int, val chapter: String?, val opening: String) : Limit

    /**
     * "Up to what you have heard: Part 2, 4:10, from the transcript": [part] counted from 1, and
     * [ms] into it, the place heard. [title]: that part's title (LibriVox's section title), when
     * known. [opening]: the opening words of the last phrase heard that the companion uses, as
     * [TextPlace.opening] is of the sentence. [missing]: the parts up to the place the transcript
     * does not have, all or some of ([CompanionState.missingParts]).
     */
    data class Heard(
        val part: Int,
        val ms: Long,
        val title: String? = null,
        val opening: String? = null,
        val missing: List<MissingPart> = emptyList(),
    ) : Limit
}

/**
 * A part up to the limit that the transcript does not have, all or some of: [index] counted from
 * 0 ([number], from 1, as the screens say it), its [title] when known, and [transcribedToMs], how
 * far into it the transcript goes (null: none of it, or only a transcript of audio the part no
 * longer has).
 */
data class MissingPart(val index: Int, val title: String?, val transcribedToMs: Long?) {
    val number: Int get() = index + 1
}

enum class NoPlace {
    /** The recording has no linked text and no transcript (P36). */
    NO_TEXT,

    /** The book has a text or a transcript, and the person has no place in it yet. */
    NOT_STARTED,

    /** The place is in another edition of the text, or names a sentence this text does not include. */
    NOT_IN_THIS_TEXT,

    /**
     * P36 makes the transcript up to what was heard the limit, and nothing of it is heard yet: no
     * part up to the place has a transcript, or no phrase of them ended before the place (core's
     * `OffReason.NO_TRANSCRIPT_YET`). "The transcript has not reached your place yet." The name is
     * kept from alpha 2, when a transcript could not be used at all.
     */
    TRANSCRIPT_NOT_SUPPORTED,
}

sealed interface AccountState {
    /** The stored connection is being read, just after the companion was first opened. */
    data object Checking : AccountState

    /** [problem]: why the last sign-in did not finish, if it did not. */
    data class SignedOut(val problem: SignInProblem? = null) : AccountState

    /** Waiting for ChatGPT's sign-in in the browser. */
    data object SigningIn : AccountState

    /** [usingPlan]: requests use the person's ChatGPT plan ("Using ChatGPT plan", with "Manage usage"). */
    data class SignedIn(val usingPlan: Boolean = true) : AccountState

    /** Was signed in, and the sign-in has to be renewed: "Reconnect". */
    data object NeedsReconnecting : AccountState
}

enum class SignInProblem {
    /** The person or ChatGPT declined the sign-in. */
    DECLINED,

    /** The account cannot be used for this (no plan that allows it). */
    NO_ACCESS,
    NO_NETWORK,
    SERVICE_BUSY,

    /** Anything else. */
    FAILED,
}

/** One state of an answer as it arrives. */
sealed interface Answer {
    data object Waiting : Answer

    /** Recaps are being built before the answer: [done] of [total] requests (the total may grow). */
    data class Preparing(val done: Int, val total: Int) : Answer

    /** [text]: everything that has arrived so far. */
    data class Arriving(val text: String) : Answer

    /**
     * [ref]: what a report of this answer names. [missing]: for a recording followed from its
     * transcript, the parts up to the limit the answer was made without (all or some of them);
     * the screen says so beside the answer, so that a recap is never shown as complete when it
     * is not. Empty when nothing was missing.
     */
    data class Done(
        val text: String,
        val ref: AnswerRef,
        val missing: List<MissingPart> = emptyList(),
        /**
         * For "Who is this?": the name as it was sent, only its words heard or read up to the
         * place (a name read from the page can run on past it); what "Ask more" asks about. Null
         * for the other features.
         */
        val name: String? = null,
    ) : Answer

    data class Failed(val problem: Problem) : Answer

    /** The passage asked about is after the limit: nothing was sent. The screen offers "Move my place here". */
    data object PastYourPlace : Answer

    /** Who is this? on a name the book has not mentioned up to the limit: nothing was sent. */
    data object NotInBookYet : Answer
}

/** Why an answer did not come; the screens word it. */
sealed interface Problem {
    /** The ChatGPT allowance is used up; [resetsAtMs], when known, is when it comes back (wall clock). */
    data class AllowanceUsedUp(val resetsAtMs: Long? = null) : Problem
    data object NoNetwork : Problem
    data object ServiceBusy : Problem
    data object NeedsReconnecting : Problem

    /** The account cannot be used for this. */
    data object NoAccess : Problem

    /** ChatGPT declined to answer (it refused, or wrote nothing); nothing of it was kept. Asking another way may help. */
    data object Declined : Problem

    /** Anything else: trying again may help. */
    data object Failed : Problem
}

/** An answer as the companion knows it, for a report. Opaque to the screens. */
data class AnswerRef(val id: String)

data class Exchange(val question: String, val answer: String, val ref: AnswerRef)

enum class Feature { STORY_SO_FAR, ASK, WHO_IS, EXPLAIN }

enum class ReportReason {
    /** It tells what happens after the place. */
    GIVES_AWAY_LATER,

    /** It is wrong about the book. */
    WRONG,

    /** It is offensive or harmful. */
    OFFENSIVE,
    OTHER,
}

/** What the report sheet takes: the answer, what is wrong with it, and the person's note (may be empty). */
data class AnswerReport(val ref: AnswerRef, val feature: Feature, val reason: ReportReason, val note: String)
