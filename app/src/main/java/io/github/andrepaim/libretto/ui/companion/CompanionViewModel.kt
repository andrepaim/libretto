package io.github.andrepaim.libretto.ui.companion

import libretto.core.companion.BookCharacter
import libretto.core.transcript.PhraseRef
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.andrepaim.libretto.companion.AccountState
import io.github.andrepaim.libretto.companion.Answer
import io.github.andrepaim.libretto.companion.AnswerRef
import io.github.andrepaim.libretto.companion.AnswerReport
import io.github.andrepaim.libretto.companion.Availability
import io.github.andrepaim.libretto.companion.BookmarkedPassage
import io.github.andrepaim.libretto.companion.ReadingCompanion
import io.github.andrepaim.libretto.companion.CompanionState
import io.github.andrepaim.libretto.companion.Feature
import io.github.andrepaim.libretto.companion.Limit
import io.github.andrepaim.libretto.companion.NoPlace
import io.github.andrepaim.libretto.companion.Problem
import io.github.andrepaim.libretto.companion.ReportReason
import io.github.andrepaim.libretto.companion.SignInProblem
import io.github.andrepaim.libretto.data.Player
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

/** Where the companion was opened from: in the player, "Who is this?" and "Explain" lead to the text. */
enum class Origin { READER, PLAYER }

/** What the companion sheet shows, from the companion's state (design/mockups/screens/companion.html). */
sealed interface MenuContent {
    /** P36: off for this recording. */
    data class NoPlace(val why: io.github.andrepaim.libretto.companion.NoPlace) : MenuContent

    /** Libretto's own consent, before ChatGPT's sign-in: what is sent ([sent]), Continue with ChatGPT, Not now. */
    data class Consent(val sent: Sent = Sent.BOOK_TEXT) : MenuContent

    /** The stored ChatGPT connection is being read: a moment, then the features or the consent. */
    data object Checking : MenuContent
    data object SigningIn : MenuContent

    /** "The companion is off." and why; Sign in leads back to the consent. */
    data class Off(val why: OffWhy) : MenuContent
    data object Reconnect : MenuContent

    /** The four features under the limit, and the account line. */
    data class Features(val limit: Limit, val account: AccountState.SignedIn) : MenuContent
}

enum class OffWhy { NOT_NOW, DECLINED, NO_ACCESS, NO_NETWORK, SERVICE_BUSY, FAILED }

/** What the companion sends of the book: its text, or the transcript made on the phone from its audio. */
enum class Sent { BOOK_TEXT, TRANSCRIPT }

/** The sheet's content for [state]; [consentAgain]: the person asked to sign in from "The companion is off". */
fun menuContent(state: CompanionState, consentAgain: Boolean = false): MenuContent {
    val limit = state.limit ?: return MenuContent.NoPlace(state.noPlace)
    // A place heard in a transcript: what is sent is that transcript, made on the phone.
    val sent = if (limit is Limit.Heard) Sent.TRANSCRIPT else Sent.BOOK_TEXT
    return when (val a = state.account) {
        is AccountState.SignedIn -> MenuContent.Features(limit, a)
        AccountState.Checking -> MenuContent.Checking
        AccountState.SigningIn -> MenuContent.SigningIn
        AccountState.NeedsReconnecting -> MenuContent.Reconnect
        is AccountState.SignedOut -> when {
            consentAgain -> MenuContent.Consent(sent)
            a.problem != null -> MenuContent.Off(
                when (a.problem) {
                    SignInProblem.DECLINED -> OffWhy.DECLINED
                    SignInProblem.NO_ACCESS -> OffWhy.NO_ACCESS
                    SignInProblem.NO_NETWORK -> OffWhy.NO_NETWORK
                    SignInProblem.SERVICE_BUSY -> OffWhy.SERVICE_BUSY
                    SignInProblem.FAILED -> OffWhy.FAILED
                },
            )
            state.declined -> MenuContent.Off(OffWhy.NOT_NOW)
            else -> MenuContent.Consent(sent)
        }
    }
}

sealed interface CompanionSheet {
    data class Menu(val from: Origin, val content: MenuContent) : CompanionSheet

    /** Who is this? [limit]: what the answer stops at. */
    data class WhoIs(
        val name: String,
        val sentence: Int,
        val limit: Limit?,
        val answer: Answer,
        /** For a transcript: the phrase pressed (part and index, from 0); [sentence] is then unused. */
        val phrase: PhraseRef? = null,
        val character: BookCharacter? = null,
        val localOnly: Boolean = false,
    ) : CompanionSheet {
        /** With [a]; once answered, [name] is the name as it was sent (its words up to the place), which "Ask more" asks about. */
        fun answered(a: Answer): WhoIs = copy(answer = a, name = (a as? Answer.Done)?.name ?: name)
    }

    /** Explain this passage, in [language], one of [languages] (BCP 47 tags; English first). */
    data class Explain(
        val sentence: Int,
        val passage: String,
        val limit: Limit?,
        val language: String,
        val languages: List<String>,
        val answer: Answer,
        /** For a transcript: the phrase explained (part and index, from 0); [sentence] is then unused. */
        val phrase: PhraseRef? = null,
    ) : CompanionSheet
}

/** The full-screen answers. */
sealed interface CompanionPage {
    data class StorySoFar(val limit: Limit?, val answer: Answer) : CompanionPage

    /** [turns]: the kept exchanges, then those of this visit, the last perhaps still arriving. */
    data class Ask(
        val limit: Limit?,
        val turns: List<Turn>,
        val draft: String,
        val bookmark: BookmarkedPassage? = null,
    ) : CompanionPage {
        val bookmarkBlocked get() = bookmark?.allowed(limit) == false
    }
}

/**
 * One exchange on the Ask page. [mine]: for a question of this visit, its place among them, so
 * that its own "Try again" asks it again ([CompanionViewModel.retry]); null for a kept exchange.
 */
data class Turn(val question: String, val answer: Answer, val mine: Int? = null)

/** This limit is earlier in the book than [other]: a text place by sentence, a place heard by part and time; limits of two kinds are not ordered. */
internal fun Limit.isBefore(other: Limit): Boolean = when {
    this is Limit.TextPlace && other is Limit.TextPlace -> sentence < other.sentence
    this is Limit.Heard && other is Limit.Heard -> part < other.part || (part == other.part && ms < other.ms)
    else -> false
}

/** An answer still being made: nothing else is asked until it ends. */
internal val Answer.inFlight: Boolean get() = this is Answer.Waiting || this is Answer.Preparing || this is Answer.Arriving

enum class ReportSaved { KEPT, NOT_KEPT }

/** The report sheet: what is wrong, an optional note; [saved] once the companion has taken it. */
data class ReportSheet(
    val ref: AnswerRef,
    val feature: Feature,
    val reason: ReportReason? = null,
    val note: String = "",
    val saved: ReportSaved? = null,
)

data class CompanionUiState(
    /** Null until the companion is first opened. */
    val companion: CompanionState? = null,
    val sheet: CompanionSheet? = null,
    val page: CompanionPage? = null,
    /** Over the sheet or the page that showed the answer. */
    val report: ReportSheet? = null,
    /** The companion paused the book for this answer, and it plays again when the answer is left. */
    val heldAudio: Boolean = false,
)

/**
 * The companion's sheets and pages. [provide] gives the companion, and is called the first time
 * the person opens it (✦, or a companion row of the long-press menu), never before: until then this
 * view model holds nothing and runs nothing. [languages] are the languages "Explain" offers.
 * [player] is the player the screens use: a request started while it plays pauses it, and leaving
 * the answer plays it again ([AnswerPause]).
 */
class CompanionViewModel(
    private val provide: () -> ReadingCompanion,
    private val languages: () -> List<String> = ::phoneLanguages,
    private val player: () -> Player? = { null },
) : ViewModel() {
    private val _state = MutableStateFlow(CompanionUiState())
    val state: StateFlow<CompanionUiState> = _state.asStateFlow()

    private var companion: ReadingCompanion? = null
    private var consentAgain = false
    private var request: Job? = null

    /** The request to run again by "Try again". */
    private var again: (() -> Unit)? = null

    /**
     * A passage asked about before the companion was on, or an answer's request waiting for the
     * sign-in to be renewed: asked once it is on, unless the sheet or page it was for is left first.
     */
    private var waiting: (() -> Unit)? = null

    /** What "Move my place here" does for the passage on the sheet. */
    private var move: (() -> Unit)? = null

    /** "Move my place here" waiting for the place to be stored before asking again; it ends with its sheet. */
    private var moving: Job? = null

    private val pause = AnswerPause(player, viewModelScope) { held -> _state.update { it.copy(heldAudio = held) } }

    /** Whether the book plays now, for the long-press menu's move ([moveAction]). */
    fun audioPlaying(): Boolean = player()?.state?.value?.isPlaying == true

    private fun companion(): ReadingCompanion = companion ?: provide().also { c ->
        companion = c
        viewModelScope.launch {
            c.state.collect { s ->
                _state.update { u ->
                    val sheet = (u.sheet as? CompanionSheet.Menu)?.copy(content = menuContent(s, consentAgain)) ?: u.sheet
                    u.copy(companion = s, sheet = sheet)
                }
                if (s.availability == Availability.ON) waiting?.let { w -> waiting = null; w() }
            }
        }
    }

    private val current: CompanionState get() = companion().state.value

    // --- the sheet ---------------------------------------------------------------------------------

    fun open(from: Origin) {
        val c = companion()
        consentAgain = false
        _state.update { it.copy(sheet = CompanionSheet.Menu(from, menuContent(c.state.value)), companion = c.state.value) }
    }

    fun closeSheet() {
        // A sheet's own answer stops with it; a page's goes on under a report or the menu.
        val sheet = _state.value.sheet
        if (sheet is CompanionSheet.WhoIs || sheet is CompanionSheet.Explain) stop()
        waiting = null
        move = null
        moving?.cancel()
        moving = null
        _state.update { it.copy(sheet = null) }
        leftIfDone()
    }

    /** No answer is on the screen any more (a menu sheet may be): the book plays again if the companion paused it. */
    private fun leftIfDone() {
        val u = _state.value
        if (u.page == null && u.sheet !is CompanionSheet.WhoIs && u.sheet !is CompanionSheet.Explain) pause.release()
    }

    private fun refreshMenu() = _state.update { u ->
        val m = u.sheet as? CompanionSheet.Menu ?: return@update u
        u.copy(sheet = m.copy(content = menuContent(current, consentAgain)))
    }

    /** [browser]: the screen's, for OpenAI's page. */
    fun continueWithChatGpt(browser: (url: String) -> Unit) {
        consentAgain = false
        companion().signIn(browser)
        refreshMenu()
    }

    fun notNow() {
        consentAgain = false
        waiting = null
        companion().notNow()
        refreshMenu()
    }

    /** "Sign in" where the companion is off: Libretto's consent again. */
    fun signInAgain() {
        consentAgain = true
        refreshMenu()
    }

    fun cancelSignIn() {
        companion().cancelSignIn()
        refreshMenu()
    }

    fun signOut() {
        companion().signOut()
        refreshMenu()
    }

    fun manageUsage(browser: (url: String) -> Unit) = companion().manageUsage(browser)

    /** "Continue with ChatGPT" under an answer that needs the sign-in renewed: signs in, then asks again. */
    fun reconnect(browser: (url: String) -> Unit) {
        waiting = again
        companion().signIn(browser)
    }

    // --- the pages ---------------------------------------------------------------------------------

    fun openStorySoFar() {
        val c = companion()
        val limit = c.state.value.limit
        _state.update { it.copy(sheet = null, page = CompanionPage.StorySoFar(limit, Answer.Waiting)) }
        fun ask() {
            run({ c.storySoFar() }) { a -> _state.update { u -> (u.page as? CompanionPage.StorySoFar)?.let { u.copy(page = it.copy(answer = a)) } ?: u } }
        }
        again = ::ask
        ask()
    }

    /**
     * A question asked on the open Ask page. [before]: the conversation's exchanges when it was
     * sent, to tell its own exchange from those read since. [kept]: its exchange has been in the
     * conversation, so if it leaves it (the place moved back before it) it leaves the page too.
     * [limit]: the companion's limit when it was last sent; while the place is before it, the
     * question is not on the page, whether its answer is kept yet or not (#158).
     */
    private class Asked(val question: String, var answer: Answer, val before: Set<AnswerRef>, var kept: Boolean = false, var limit: Limit? = null) {
        /** Sends this question, and shows its answer where it was asked. */
        var ask: () -> Unit = {}
    }

    /** The questions of this visit to the Ask page, oldest first. */
    private var asked = mutableListOf<Asked>()

    /** Follows the conversation and the limit while the Ask page is open. */
    private var askPage: Job? = null

    /** Consent opens an editable draft. Only Send starts the request or pauses playback. */
    fun askBookmark(sentence: Int, passage: String) {
        val c = companion()
        val bookmark = BookmarkedPassage(sentence, passage)
        val draft = { openAsk("What does this passage mean?", bookmark) }
        if (c.state.value.availability == Availability.ON) {
            draft()
        } else {
            waiting = draft.takeIf { c.state.value.limit is Limit.TextPlace }
            open(Origin.READER)
        }
    }

    /**
     * Ask about the book. The kept exchanges are followed while the page is open, so that those
     * read a moment after the companion is made still come; the questions of this visit stay after
     * them in the order asked. When the place moves back, exchanges past it leave the page, those
     * of this visit too, as they leave what the companion uses.
     */
    fun openAsk(draft: String = "", bookmark: BookmarkedPassage? = null) {
        val c = companion()
        stop()
        askPage?.cancel()
        asked = mutableListOf()
        _state.update { it.copy(sheet = null, page = CompanionPage.Ask(c.state.value.limit, emptyList(), draft, bookmark)) }
        showAsk()
        askPage = viewModelScope.launch {
            combine(c.state, c.conversation) { s, talk -> s.limit to talk }.distinctUntilChanged().collect { showAsk() }
        }
    }

    /** The Ask page's turns: the kept exchanges, then this visit's questions. */
    private fun showAsk() {
        val c = companion ?: return
        if (_state.value.page !is CompanionPage.Ask) return
        val talk = c.conversation.value
        val inTalk = talk.mapTo(HashSet()) { it.ref }
        for (a in asked) if ((a.answer as? Answer.Done)?.ref in inTalk) a.kept = true
        val mine = asked.mapNotNullTo(HashSet()) { (it.answer as? Answer.Done)?.ref }
        // An answer still being written may already be kept: shown once, where it was asked.
        val writing = asked.filter { it.answer !is Answer.Done }
        val kept = talk.filter { e -> e.ref !in mine && writing.none { w -> e.question == w.question && e.ref !in w.before } }
        // A kept exchange that has left the conversation leaves the page; one being asked again stays.
        // One asked at a place after the place now leaves it too, kept yet or not (#158).
        val limit = c.state.value.limit
        val shown = asked.withIndex().filter { (_, a) ->
            val past = limit != null && a.limit?.let { limit.isBefore(it) } == true
            !past && (!a.kept || (a.answer as? Answer.Done)?.let { it.ref in inTalk } ?: true)
        }
        val turns = kept.map { Turn(it.question, Answer.Done(it.answer, it.ref)) } + shown.map { (i, a) -> Turn(a.question, a.answer, mine = i) }
        _state.update { u -> (u.page as? CompanionPage.Ask)?.let { u.copy(page = it.copy(limit = limit, turns = turns)) } ?: u }
    }

    fun closePage() {
        stop()
        askPage?.cancel()
        askPage = null
        asked = mutableListOf()
        // A request kept for once the sign-in is renewed was this page's: it is not asked any more.
        waiting = null
        _state.update { it.copy(page = null, report = null) }
        leftIfDone()
    }

    fun setDraft(text: String) = _state.update { u -> (u.page as? CompanionPage.Ask)?.let { u.copy(page = it.copy(draft = text)) } ?: u }

    fun send() {
        val page = _state.value.page as? CompanionPage.Ask ?: return
        val draft = page.draft.trim()
        val bookmark = page.bookmark
        // An answer still being made, on the page or hidden there by a move back (#158): nothing else is asked.
        if (draft.isEmpty() || asked.any { it.answer.inFlight }) return
        val c = companion()
        if (bookmark?.allowed(c.state.value.limit) == false) return
        val question = bookmark?.quoted(draft) ?: draft
        val mine = Asked(question, Answer.Waiting, c.conversation.value.mapTo(HashSet()) { it.ref }, limit = c.state.value.limit)
        asked += mine
        _state.update { u -> (u.page as? CompanionPage.Ask)?.let { u.copy(page = it.copy(draft = "", bookmark = null)) } ?: u }
        showAsk()
        fun ask() {
            // The limit of the moment the feature is called, the answer's (after the pause, #160).
            run({
                c.state.value.limit?.let { mine.limit = it }
                if (bookmark == null) c.ask(question) else c.askBookmark(draft, bookmark)
            }) { a ->
                mine.answer = a
                showAsk()
                // Declined: the question comes back to the field, to be asked another way (unless another is being written).
                if (a == Answer.Failed(Problem.Declined)) {
                    _state.update { u -> (u.page as? CompanionPage.Ask)?.takeIf { it.draft.isBlank() }?.let { u.copy(page = it.copy(draft = draft, bookmark = bookmark)) } ?: u }
                }
            }
        }
        mine.ask = ::ask
        again = ::ask
        ask()
    }

    /** "Try again" under [turn], a question of this visit: that question is asked again, unless another answer is still being made. */
    fun retry(turn: Turn) {
        val a = turn.mine?.let { asked.getOrNull(it) } ?: return
        if (asked.any { it.answer.inFlight }) return
        again = a.ask
        a.ask()
    }

    /** "Continue with ChatGPT" under [turn]: signs in, then asks that question again. */
    fun reconnect(browser: (url: String) -> Unit, turn: Turn) {
        val a = turn.mine?.let { asked.getOrNull(it) } ?: return
        again = a.ask
        reconnect(browser)
    }

    /** "Ask more" under Who is this?: the conversation, with a question about the name to send or change. */
    fun askMore() {
        val name = (_state.value.sheet as? CompanionSheet.WhoIs)?.name ?: return
        move = null
        openAsk(draft = "Tell me more about $name.")
    }

    // --- the long-press menu's passages ------------------------------------------------------------

    /** Who is this? on [name] in [sentence]; [move] marks the place at [sentence], for a passage past it. */
    fun whoIs(sentence: Int, name: String, move: () -> Unit) {
        identify(sentence, null, name, null, move)
    }

    /** A tap on a marked name, or a row in Characters. The first mention works without an account. */
    fun character(person: BookCharacter, row: Int, phrase: PhraseRef?, move: () -> Unit) {
        identify(row, phrase, person.name, person, move)
    }

    private fun identify(sentence: Int, phrase: PhraseRef?, name: String, person: BookCharacter?, move: () -> Unit) {
        val c = companion()
        fun show(localOnly: Boolean) {
            val sheet = CompanionSheet.WhoIs(name, if (phrase == null) sentence else -1, c.state.value.limit,
                Answer.Waiting, phrase, person, localOnly)
            _state.update { it.copy(sheet = sheet) }
        }
        fun ask() {
            show(localOnly = false)
            run({
                if (phrase == null) c.whoIs(name, sentence) else c.whoIsInPhrase(name, phrase.part, phrase.index)
            }) { a -> _state.update { u -> (u.sheet as? CompanionSheet.WhoIs)?.let { u.copy(sheet = it.answered(a)) } ?: u } }
        }
        if (person != null && c.state.value.availability != Availability.ON) {
            pause.hold(STOP_WAIT_MS)
            show(localOnly = true)
            again = { passage(move, ::ask) }
        } else passage(move, ::ask)
    }

    /** Explain this passage: [sentence], whose words are [passage]. */
    fun explain(sentence: Int, passage: String, move: () -> Unit) {
        val choices = languages()
        val language = (_state.value.sheet as? CompanionSheet.Explain)?.takeIf { it.sentence == sentence && it.phrase == null }?.language ?: choices.first()
        passage(move) { explainIn(sentence, null, passage, language, choices) }
    }

    /**
     * Who is this? from the transcript page: [name] in phrase [phrase]; [move] moves the place to the end of
     * that phrase, for a phrase not heard yet.
     */
    fun whoIsInPhrase(phrase: PhraseRef, name: String, move: () -> Unit) {
        identify(-1, phrase, name, null, move)
    }

    /** Explain this passage from the transcript page: phrase [phrase], whose words are [passage]. */
    fun explainPhrase(phrase: PhraseRef, passage: String, move: () -> Unit) {
        val choices = languages()
        val language = (_state.value.sheet as? CompanionSheet.Explain)?.takeIf { it.phrase == phrase }?.language ?: choices.first()
        passage(move) { explainIn(-1, phrase, passage, language, choices) }
    }

    private fun explainIn(sentence: Int, phrase: PhraseRef?, passage: String, language: String, choices: List<String>) {
        val c = companion()
        _state.update { it.copy(sheet = CompanionSheet.Explain(sentence, passage, c.state.value.limit, language, choices, Answer.Waiting, phrase)) }
        val answers = { if (phrase != null) c.explainPhrase(phrase.part, phrase.index, language) else c.explain(sentence, language) }
        run(answers) { a -> _state.update { u -> (u.sheet as? CompanionSheet.Explain)?.let { u.copy(sheet = it.copy(answer = a)) } ?: u } }
    }

    fun chooseLanguage(language: String) {
        val s = _state.value.sheet as? CompanionSheet.Explain ?: return
        if (language == s.language || language !in s.languages) return
        val ask = { explainIn(s.sentence, s.phrase, s.passage, language, s.languages) }
        again = ask
        ask()
    }

    private fun passage(move: () -> Unit, ask: () -> Unit) {
        val c = companion()
        moving?.cancel()
        moving = null
        this.move = move
        again = ask
        if (c.state.value.availability == Availability.ON) {
            ask()
        } else {
            // The sheet says why first (consent, off, no place); the passage is asked once it is on.
            waiting = ask
            open(Origin.READER)
            if (c.state.value.limit == null) waiting = null
        }
    }

    /** "Move my place here", for a passage past the place: the place moves, then the passage is asked again. */
    fun movePlaceHere() {
        val m = move ?: return
        val ask = again ?: return
        val before = current.limit
        m()
        moving?.cancel()
        // Cancelled when the sheet is closed or another passage is asked about meanwhile.
        moving = viewModelScope.launch {
            withTimeoutOrNull(MOVE_WAIT_MS) { companion().state.first { it.limit != before } }
            moving = null
            ask()
        }
    }

    fun tryAgain() {
        again?.invoke()
    }

    // --- reporting ---------------------------------------------------------------------------------

    fun report(ref: AnswerRef, feature: Feature) = _state.update { it.copy(report = ReportSheet(ref, feature)) }

    fun chooseReason(reason: ReportReason) = _state.update { u -> u.report?.let { u.copy(report = it.copy(reason = reason)) } ?: u }

    fun setNote(note: String) = _state.update { u -> u.report?.let { u.copy(report = it.copy(note = note)) } ?: u }

    fun saveReport() {
        val r = _state.value.report ?: return
        val reason = r.reason ?: return
        if (r.saved == ReportSaved.KEPT) return
        viewModelScope.launch {
            val kept = runCatching { companion().report(AnswerReport(r.ref, r.feature, reason, r.note.trim())) }.getOrDefault(false)
            _state.update { u -> u.report?.let { u.copy(report = it.copy(saved = if (kept) ReportSaved.KEPT else ReportSaved.NOT_KEPT)) } ?: u }
        }
    }

    fun closeReport() = _state.update { it.copy(report = null) }

    // ---------------------------------------------------------------------------------------------

    /**
     * Starts a request: the book is paused first if it plays, then the feature is called (its limit
     * is the place of that moment) and its answers are shown. When the player stores where its
     * pause stopped a moment later (#160), the feature is called once that place is stored, or
     * after [STOP_WAIT_MS]; leaving the answer meanwhile cancels it before anything is asked.
     */
    private fun run(answers: () -> Flow<Answer>, show: (Answer) -> Unit) {
        request?.cancel()
        val stopped = pause.hold(STOP_WAIT_MS)
        if (stopped == null) {
            val flow = answers()
            request = viewModelScope.launch { flow.collect(show) }
        } else {
            request = viewModelScope.launch {
                stopped()
                answers().collect(show)
            }
        }
    }

    private fun stop() {
        request?.cancel()
        request = null
        again = null
    }

    companion object {
        /** How long "Move my place here" waits for the place to be stored before asking again. */
        const val MOVE_WAIT_MS = 3_000L

        /** How long a request waits for the place where the companion's pause stopped to be stored. */
        const val STOP_WAIT_MS = 1_000L
    }
}

/**
 * "English or your language": English, and the phone's language (Android's default locale: the
 * first of the phone's languages, or the one chosen for Libretto) when it is not English.
 */
fun phoneLanguages(): List<String> {
    val phone = Locale.getDefault()
    return if (phone.language.isEmpty() || phone.language == "en") listOf("en") else listOf("en", phone.toLanguageTag())
}
