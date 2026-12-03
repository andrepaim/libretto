package io.github.andrepaim.libretto.fake

import io.github.andrepaim.libretto.companion.AccountState
import io.github.andrepaim.libretto.companion.Answer
import io.github.andrepaim.libretto.companion.AnswerRef
import io.github.andrepaim.libretto.companion.AnswerReport
import io.github.andrepaim.libretto.companion.ReadingCompanion
import io.github.andrepaim.libretto.companion.CompanionState
import io.github.andrepaim.libretto.companion.Exchange
import io.github.andrepaim.libretto.companion.Limit
import io.github.andrepaim.libretto.companion.NoPlace
import io.github.andrepaim.libretto.companion.Problem
import io.github.andrepaim.libretto.companion.SignInProblem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Collections

/**
 * A companion that sends nothing anywhere: it signs in without signing in and streams scripted
 * answers in pieces, [stepMs] apart. Its [limit] is given (the app derives it from the stored
 * place; a test sets it). [script] makes every state and problem: a problem for the next requests,
 * how sign-in ends, part-way failures.
 *
 * In the app it stands in for the engine until that exists, so its answers say they are stand-ins.
 * There, a question can name a problem, for checking the screens on a device: "[busy]",
 * "[offline]", "[allowance]", "[reconnect]", "[no access]".
 */
class FakeCompanion(
    private val scope: CoroutineScope,
    private val limit: StateFlow<Limit?>,
    private val noPlace: NoPlace = NoPlace.NO_TEXT,
    signedIn: Boolean = false,
    private val bookTitle: String? = null,
    private val stepMs: Long = 60,
) : ReadingCompanion {

    /** What the fake answers and how its requests and sign-in end. Change it at any time. */
    class Script {
        var storySoFar: String = STAND_IN + " The story so far would be told here, chapter by chapter, stopping at your place."
        var ask: (String) -> String = { STAND_IN + " The answer would use only the text before your place, and say so when the book has not told yet." }
        var whoIs: (String) -> String = { name -> "$STAND_IN Who $name is, as far as the book has said up to your place, would be told here." }
        var explain: (String) -> String = { language ->
            if (language.startsWith("pt")) "Esta é uma resposta provisória: o companheiro ainda não está ligado ao ChatGPT. A explicação da passagem apareceria aqui."
            else "$STAND_IN An explanation of the passage, its old words and references, would be given here."
        }

        /** Names Who is this? answers [Answer.NotInBookYet] for. */
        var notYetNamed: Set<String> = emptySet()

        /**
         * For a limit [Limit.Heard]: whether phrase (part, phrase), both from 0, was heard. When
         * null, every phrase of a part up to the heard part is, and none after it; a test sets it
         * to say where in the heard part the place falls.
         */
        var phraseHeard: ((part: Int, phrase: Int) -> Boolean)? = null

        /** For a limit [Limit.Heard]: parts (from 0) with no transcript, where a phrase answers [Answer.NotInBookYet]. */
        var noTranscript: Set<Int> = emptySet()

        /** Recap requests before the answer, each shown as [Answer.Preparing]. */
        var preparing: Int = 0

        /** While set, every request fails with it (after [failAfterPieces] pieces, if set). */
        var problem: Problem? = null
        var failAfterPieces: Int? = null

        /** How the next sign-in ends: null signs in, a problem leaves the account signed out with it. */
        var signIn: SignInProblem? = null

        /** True: the sign-in stays under way until [cancelSignIn] or [finishSignIn]. */
        var holdSignIn: Boolean = false
        var usingPlan: Boolean = true

        /** Words per piece of an arriving answer. */
        var wordsPerPiece: Int = 3

        /** False: a report cannot be kept. */
        var keepsReports: Boolean = true
    }

    val script = Script()

    private val account = MutableStateFlow<AccountState>(if (signedIn) AccountState.SignedIn(true) else AccountState.SignedOut())
    private val declined = MutableStateFlow(false)
    private val _conversation = MutableStateFlow<List<Exchange>>(emptyList())
    private var serial = 0
    private var signing: Job? = null

    /**
     * What was sent, one line a request: "storySoFar", "ask <question>", "whoIs <name> <sentence>",
     * "explain <sentence> <language>", "whoIsInPhrase <name> <part> <phrase>", "explainPhrase <part> <phrase> <language>".
     */
    val requests: MutableList<String> = Collections.synchronizedList(mutableListOf())
    val reports: MutableList<AnswerReport> = Collections.synchronizedList(mutableListOf())
    var manageUsageOpened = 0
        private set

    override val state: StateFlow<CompanionState> = combine(limit, account, declined) { l, a, d ->
        CompanionState(limit = l, noPlace = noPlace, account = a, declined = d, bookTitle = bookTitle)
    }.stateIn(scope, SharingStarted.Eagerly, CompanionState(limit.value, noPlace, account.value, declined.value, bookTitle))

    override val conversation: StateFlow<List<Exchange>> = _conversation.asStateFlow()

    /** Opens nothing: the fake never visits OpenAI. */
    override fun signIn(browser: (url: String) -> Unit) {
        signing?.cancel()
        account.value = AccountState.SigningIn
        if (script.holdSignIn) return
        signing = scope.launch {
            delay(stepMs * 10)
            finishSignIn()
        }
    }

    /** Ends a sign-in under way as [Script.signIn] says. */
    fun finishSignIn() {
        if (account.value != AccountState.SigningIn) return
        val problem = script.signIn
        account.value = if (problem == null) AccountState.SignedIn(script.usingPlan) else AccountState.SignedOut(problem)
        if (problem == null) declined.value = false
    }

    override fun cancelSignIn() {
        signing?.cancel()
        if (account.value == AccountState.SigningIn) account.value = AccountState.SignedOut()
    }

    override fun notNow() {
        declined.value = true
    }

    override fun signOut() {
        signing?.cancel()
        account.value = AccountState.SignedOut()
        _conversation.value = emptyList()
    }

    /** Counts, and opens nothing. */
    override fun manageUsage(browser: (url: String) -> Unit) {
        manageUsageOpened++
    }

    override fun storySoFar(): Flow<Answer> = answer("storySoFar", null) { script.storySoFar }

    /** The exchange is added to [conversation] just before its [Answer.Done]. */
    override fun ask(question: String): Flow<Answer> = answer("ask $question", magic(question)) { script.ask(question) }

    override fun whoIs(name: String, sentence: Int): Flow<Answer> =
        when {
            past(sentence) -> flow { emit(Answer.PastYourPlace) }
            name in script.notYetNamed -> flow { emit(Answer.NotInBookYet) }
            else -> answer("whoIs $name $sentence", null) { script.whoIs(name) }
        }

    override fun explain(sentence: Int, language: String): Flow<Answer> =
        if (past(sentence)) flow { emit(Answer.PastYourPlace) } else answer("explain $sentence $language", null) { script.explain(language) }

    /** For a transcript recording (a limit [Limit.Heard]); on any other, [Answer.Failed], as the real one. */
    override fun whoIsInPhrase(name: String, part: Int, phrase: Int): Flow<Answer> =
        when {
            limit.value !is Limit.Heard -> flow { emit(Answer.Failed(Problem.Failed)) }
            part in script.noTranscript -> flow { emit(Answer.NotInBookYet) }
            !heard(part, phrase) -> flow { emit(Answer.PastYourPlace) }
            name in script.notYetNamed -> flow { emit(Answer.NotInBookYet) }
            else -> answer("whoIsInPhrase $name $part $phrase", null) { script.whoIs(name) }
        }

    override fun explainPhrase(part: Int, phrase: Int, language: String): Flow<Answer> =
        when {
            limit.value !is Limit.Heard -> flow { emit(Answer.Failed(Problem.Failed)) }
            part in script.noTranscript -> flow { emit(Answer.NotInBookYet) }
            !heard(part, phrase) -> flow { emit(Answer.PastYourPlace) }
            else -> answer("explainPhrase $part $phrase $language", null) { script.explain(language) }
        }

    override suspend fun report(report: AnswerReport): Boolean {
        if (!script.keepsReports) return false
        reports += report
        return true
    }

    private fun past(sentence: Int): Boolean = (limit.value as? Limit.TextPlace)?.let { sentence > it.sentence } ?: false

    private fun heard(part: Int, phrase: Int): Boolean =
        script.phraseHeard?.invoke(part, phrase) ?: ((limit.value as? Limit.Heard)?.let { part + 1 <= it.part } ?: false)

    /** A problem named in a question, for the device check. */
    private fun magic(question: String): Problem? = when {
        "[busy]" in question -> Problem.ServiceBusy
        "[offline]" in question -> Problem.NoNetwork
        "[allowance]" in question -> Problem.AllowanceUsedUp(null)
        "[reconnect]" in question -> Problem.NeedsReconnecting
        "[no access]" in question -> Problem.NoAccess
        else -> null
    }

    private fun answer(request: String, named: Problem?, text: () -> String): Flow<Answer> {
        val question = request.removePrefix("ask ").takeIf { request.startsWith("ask ") }
        return flow {
            requests += request
            emit(Answer.Waiting)
            delay(stepMs * 3)
            for (i in 1..script.preparing) {
                emit(Answer.Preparing(i, script.preparing))
                delay(stepMs * 3)
            }
            val problem = named ?: script.problem
            val after = script.failAfterPieces
            if (problem != null && after == null) {
                fail(problem)
                emit(Answer.Failed(problem))
                return@flow
            }
            val words = text().split(" ")
            val pieces = words.chunked(script.wordsPerPiece.coerceAtLeast(1))
            var sofar = ""
            for ((i, piece) in pieces.withIndex()) {
                if (problem != null && i == after) {
                    fail(problem)
                    emit(Answer.Failed(problem))
                    return@flow
                }
                sofar = if (sofar.isEmpty()) piece.joinToString(" ") else sofar + " " + piece.joinToString(" ")
                emit(Answer.Arriving(sofar))
                delay(stepMs)
            }
            val ref = AnswerRef("fake-" + (++serial))
            if (question != null) _conversation.update { it + Exchange(question, sofar, ref) }
            // As the real one: an answer made from a transcript names the parts it lacked.
            emit(Answer.Done(sofar, ref, (limit.value as? Limit.Heard)?.missing.orEmpty()))
        }
    }

    private fun fail(problem: Problem) {
        if (problem == Problem.NeedsReconnecting) account.value = AccountState.NeedsReconnecting
    }

    companion object {
        const val STAND_IN = "This is a stand-in answer: the companion is not connected to ChatGPT in this build."
    }
}
