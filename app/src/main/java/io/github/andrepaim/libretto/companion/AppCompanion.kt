package io.github.andrepaim.libretto.companion

import io.github.andrepaim.libretto.AppContainer
import io.github.andrepaim.libretto.ai.Account
import io.github.andrepaim.libretto.ai.AiFailure
import io.github.andrepaim.libretto.ai.AiGateway
import io.github.andrepaim.libretto.ai.Browser
import io.github.andrepaim.libretto.ai.ChatGptWording
import io.github.andrepaim.libretto.data.BookRepository
import io.github.andrepaim.libretto.data.BookState
import io.github.andrepaim.libretto.data.PositionStore
import io.github.andrepaim.libretto.data.Settings
import io.github.andrepaim.libretto.fake.InMemorySettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import libretto.core.EditionVersion
import libretto.core.JsonWriter
import libretto.core.companion.BookSoFar
import libretto.core.companion.Budget
import libretto.core.companion.CompanionDriver
import libretto.core.companion.Completer
import libretto.core.companion.Progress
import libretto.core.companion.Reply
import libretto.core.companion.Turn
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import io.github.andrepaim.libretto.ai.AccountState as AiAccount

/**
 * The companion the app uses: core's [CompanionDriver] over the person's ChatGPT account ([account],
 * [gateway]), the stored recaps and conversation of the open recording in [files] (each
 * recording has its own).
 *
 * - **The limit** is P36 on the stored place ([positions]) in the installed book ([books]),
 *   worked out by core ([libretto.core.companion.CompanionLimits]); [state] follows it. Each
 *   answer stops at the limit of the moment its feature is called: the place and the book are
 *   taken then, and the book is cut there before anything else happens.
 * - **Nothing is sent** unless the account is signed in, and only what core's driver builds
 *   from the book so far. A passage past the limit sends nothing.
 * - **An answer** is a cold flow: nothing starts until it is collected, and cancelling the
 *   collection cancels the request. The driver runs on [compute]; the gateway's pieces arrive on
 *   its own threads and are passed on through a conflated channel, so the screen gets the latest
 *   text, in order, ending with the outcome.
 * - **One [budget]** for every request: stored recaps are found again only with the same one.
 *
 * Made the first time the person opens the companion, never at app start
 * ([io.github.andrepaim.libretto.DefaultAppContainer.companion] is lazy); making it reads the
 * stored files on [CompanionFiles]'s io dispatcher.
 */
class AppCompanion(
    private val books: BookRepository,
    private val positions: PositionStore,
    private val account: Account,
    gateway: AiGateway,
    private val files: CompanionShelf,
    private val scope: CoroutineScope,
    val budget: Budget = Budget(),
    private val compute: CoroutineDispatcher = Dispatchers.Default,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Where "Not now" is remembered across restarts: the person's settings. */
    private val settings: Settings = InMemorySettings(),
) : ReadingCompanion {
    private val completer = Completer { instructions, input, onDelta -> gateway.complete(instructions, input, onDelta).text }

    /** Cancel was pressed during the sign-in, which the account reports as declined. */
    private val cancelled = MutableStateFlow(false)
    private val declined: StateFlow<Boolean> get() = settings.companionNotNow
    private val turns = MutableStateFlow<List<Turn>>(emptyList())

    private val place: StateFlow<Place> = combine(positions.position, books.rulesBook, ::Pair)
        .map { (p, b) -> SeamMapping.placeOf(p, b) }
        .flowOn(compute)
        .stateIn(scope, SharingStarted.Eagerly, SeamMapping.placeOf(positions.position.value, books.rulesBook.value))

    override val state: StateFlow<CompanionState> =
        combine(place, account.state, cancelled, declined, books.book) { p, a, c, d, b -> stateOf(p, a, c, d, b) }
            .stateIn(scope, SharingStarted.Eagerly, stateOf(place.value, account.state.value, cancelled.value, declined.value, books.book.value))

    private fun stateOf(p: Place, a: AiAccount, cancelled: Boolean, declined: Boolean, b: BookState) = CompanionState(
        limit = (p as? Place.On)?.limit,
        noPlace = (p as? Place.Off)?.why ?: NoPlace.NO_TEXT,
        account = SeamMapping.accountOf(a, cancelled),
        declined = declined,
        bookTitle = (b as? BookState.Ready)?.book?.title,
    )

    override val conversation: StateFlow<List<Exchange>> = combine(place, turns) { p, all ->
        val book = (p as? Place.On)?.book ?: return@combine emptyList()
        all.filter { book.mayUse(it) }.map { Exchange(it.question, it.answer, refOf(it)) }
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    /** The open recording, whose files the companion uses. */
    private val recording: String? get() = books.rulesBook.value?.recording

    init {
        scope.launch {
            books.rulesBook.map { it?.recording }.distinctUntilChanged().collectLatest { id ->
                if (id == null) turns.value = emptyList() else files.of(id).stores().turns.collect { turns.value = it }
            }
        }
    }

    // --- the account ---------------------------------------------------------------------------

    override fun signIn(browser: (url: String) -> Unit) {
        cancelled.value = false
        settings.setCompanionNotNow(false)
        // A sign-in whose last step failed for the network finishes without a new visit to the browser.
        val retry = when (val s = account.state.value) {
            is AiAccount.SignedOut -> s.canRetry
            is AiAccount.NeedsReconnecting -> s.canRetry
            else -> false
        }
        if (retry) account.retrySignIn() else account.signIn(Browser { browser(it) })
    }

    override fun cancelSignIn() {
        cancelled.value = true
        account.cancelSignIn()
    }

    override fun notNow() {
        settings.setCompanionNotNow(true)
    }

    /** Signs out of ChatGPT on this phone and forgets every recording's conversation; the recaps stay (they hold only the book). */
    override fun signOut() {
        account.signOut()
        scope.launch {
            for (id in files.recordings()) {
                val talk = files.of(id).stores().conversation
                for (e in talk.all().map { it.edition }.distinct()) talk.clear(e)
            }
        }
    }

    override fun manageUsage(browser: (url: String) -> Unit) {
        runCatching { browser(ChatGptWording.MANAGE_USAGE_URL) }
    }

    // --- the four features ---------------------------------------------------------------------

    override fun storySoFar(): Flow<Answer> = answer(Feature.STORY_SO_FAR, null) { d, book, onDelta, onProgress ->
        d.storySoFar(book, onDelta, onProgress)
    }

    override fun ask(question: String): Flow<Answer> = answer(Feature.ASK, question) { d, book, onDelta, onProgress ->
        d.ask(book, question, onDelta, onProgress)
    }

    /** A name pressed in a sentence after the limit sends nothing, as a passage there does. */
    override fun whoIs(name: String, sentence: Int): Flow<Answer> = answer(Feature.WHO_IS, name) { d, book, onDelta, onProgress ->
        if (sentence > book.limit) Reply.PastYourPlace(sentence) else d.whoIs(book, name, sentence, onDelta, onProgress)
    }

    override fun explain(sentence: Int, language: String): Flow<Answer> {
        val name = SeamMapping.languageName(language)
        return answer(Feature.EXPLAIN, "sentence $sentence, in $name") { d, book, onDelta, _ ->
            d.explain(book, sentence, sentence, name, onDelta)
        }
    }

    private fun answer(
        feature: Feature,
        asked: String?,
        request: suspend (CompanionDriver, BookSoFar, (String) -> Unit, (Progress) -> Unit) -> Reply,
    ): Flow<Answer> {
        // The limit of the moment of the call.
        val position = positions.position.value
        val rules = books.rulesBook.value
        val id = rules?.recording
        return channelFlow {
            send(Answer.Waiting)
            if (account.state.value !is AiAccount.SignedIn) return@channelFlow send(Answer.Failed(Problem.NeedsReconnecting))
            val book = (SeamMapping.placeOf(position, rules) as? Place.On)?.book ?: return@channelFlow send(Answer.Failed(Problem.Failed))
            val stores = files.of(id ?: return@channelFlow send(Answer.Failed(Problem.Failed))).stores()
            val driver = CompanionDriver(completer, stores.recaps, stores.conversation, budget, clock)
            val sofar = StringBuilder()
            val reply = try {
                request(
                    driver,
                    book,
                    { piece -> trySend(Answer.Arriving(synchronized(sofar) { sofar.append(piece).toString() })) },
                    { p -> trySend(Answer.Preparing(p.done, p.total)) },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: AiFailure) {
                return@channelFlow send(Answer.Failed(SeamMapping.problemOf(e.problem)))
            } catch (e: Exception) {
                return@channelFlow send(Answer.Failed(Problem.Failed))
            }
            send(outcome(reply, feature, book, asked, stores.conversation.turns(book.edition)))
        }.buffer(Channel.CONFLATED).flowOn(compute)
    }

    private fun outcome(reply: Reply, feature: Feature, book: BookSoFar, asked: String?, kept: List<Turn>): Answer = when (reply) {
        is Reply.PastYourPlace -> Answer.PastYourPlace
        is Reply.NotInBookYet -> Answer.NotInBookYet
        is Reply.Answered -> {
            // An answer to Ask is the turn the driver stored, so a report names it the same way from the page and from the conversation.
            val turn = if (feature == Feature.ASK) kept.lastOrNull { it.question == asked && it.answer == reply.text && it.limit == book.limit } else null
            val ref = turn?.let(::refOf) ?: AnswerRef("answer-${clock()}-${serial.incrementAndGet()}")
            answers[ref.id] = Kept(feature, book.edition, book.limit, asked, reply.text)
            Answer.Done(reply.text, ref)
        }
    }

    // --- reports -------------------------------------------------------------------------------

    private class Kept(val feature: Feature, val edition: EditionVersion, val limit: Int, val asked: String?, val answer: String)

    private val answers = ConcurrentHashMap<String, Kept>()
    private val serial = AtomicLong()

    private fun refOf(t: Turn) = AnswerRef("turn-${t.at}-${t.limit}")

    /** Kept on the phone in `reports.jsonl` (docs/formats.md section 14); sent nowhere. */
    override suspend fun report(report: AnswerReport): Boolean {
        val kept = answers[report.ref.id] ?: recording?.let { files.of(it).stores().conversation.all().firstOrNull { t -> refOf(t) == report.ref } }
            ?.let { Kept(Feature.ASK, it.edition, it.limit, it.question, it.answer) }
        val w = JsonWriter().beginObject()
            .name("libretto_report").value(REPORT_VERSION)
            .name("at").value(clock())
            .name("answer_ref").value(report.ref.id)
            .name("feature").value(report.feature.name.lowercase())
            .name("reason").value(report.reason.name.lowercase())
            .name("note").value(report.note)
        if (kept != null) {
            w.name("edition").beginObject().name("text_sha256").value(kept.edition.textSha256).name("importer").value(kept.edition.importer).endObject()
            w.name("limit").value(kept.limit).name("asked").value(kept.asked).name("answer").value(kept.answer)
        }
        return files.keepReport(w.endObject().toString())
    }

    companion object {
        const val REPORT_VERSION = 1

        /** The companion's folder in the app's storage: `<id>/` for each recording, and the reports. */
        const val DIR = "companion"

        /**
         * How a container makes the real companion: over its books, positions, account and
         * gateway, keeping its files in [dir] (read and written on [io]).
         */
        fun factory(
            dir: File,
            io: CoroutineDispatcher = Dispatchers.IO,
            report: (String) -> Unit = {},
            budget: Budget = Budget(),
            compute: CoroutineDispatcher = Dispatchers.Default,
            clock: () -> Long = System::currentTimeMillis,
        ): (AppContainer, CoroutineScope) -> ReadingCompanion = { c, scope ->
            AppCompanion(c.books, c.positions, c.account, c.ai, CompanionShelf(dir, io, scope, report), scope, budget, compute, clock, c.settings)
        }
    }
}
