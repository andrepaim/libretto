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
import io.github.andrepaim.libretto.data.RulesBook
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import libretto.core.EditionVersion
import libretto.core.JsonWriter
import libretto.core.Position
import libretto.core.companion.BookSoFar
import libretto.core.companion.Budget
import libretto.core.companion.CompanionDriver
import libretto.core.companion.Completer
import libretto.core.companion.ConversationOwner
import libretto.core.companion.EmptyAnswer
import libretto.core.companion.ConversationStore
import libretto.core.companion.InMemoryConversationStore
import libretto.core.companion.PhraseIds
import libretto.core.companion.Progress
import libretto.core.companion.Reply
import libretto.core.companion.Turn
import libretto.core.transcript.RecordingTranscript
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
 * - **A recording without a prepared edition** is followed from its transcript ([transcriptOf]):
 *   the limit is the transcript cut at the stored audio place (part and time), its label the
 *   part and the opening of the last phrase heard, and [CompanionState.missingParts] the parts up
 *   to the place it lacks. A recording with a prepared edition never uses a transcript, and its
 *   transcript is not even asked for.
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
    /**
     * Recording [id]'s transcript as far as it is made ([io.github.andrepaim.libretto.transcripts.Transcripts.transcript]).
     * Asked for only while the open recording has no prepared edition: a recording with one never
     * uses a transcript.
     */
    private val transcriptOf: (id: String) -> StateFlow<RecordingTranscript?> = { NO_TRANSCRIPT },
) : ReadingCompanion {
    private val completer = Completer { instructions, input, onDelta -> gateway.complete(instructions, input, onDelta).text }

    /** Cancel was pressed during the sign-in, which the account reports as declined. */
    private val cancelled = MutableStateFlow(false)

    /**
     * Sign out was pressed and the account is not signed out yet: the companion shows it signed
     * out, refuses every request, and keeps no turn ([signOut]).
     */
    private val signingOut = MutableStateFlow(false)

    /** The account as the companion uses it: signed out from the moment Sign out is pressed. */
    private val accountNow = combine(account.state, signingOut) { a, out -> if (out && a is AiAccount.SignedIn) AiAccount.SignedOut() else a }
    private val declined: StateFlow<Boolean> get() = settings.companionNotNow
    /** The open recording and the turns of its conversation, as its files have them. */
    private val turns = MutableStateFlow<Pair<String?, List<Turn>>>(null to emptyList())

    /**
     * The recordings whose conversation has been checked for its owner in this process, against
     * the account connected now ([checkOwners]). Nothing of any other conversation is shown or sent.
     */
    private val checked = MutableStateFlow<Set<String>>(emptySet())

    /**
     * A sign-in has begun or finished since the conversations were last checked: every one is
     * checked again, and one with no owner is forgotten, before anything is sent or shown. Kept on
     * the disk as well ([CompanionShelf.markOwnersDue]), so a kill cannot lose it.
     */
    private val due = MutableStateFlow(false)

    /** The recording to follow from its transcript: the open one, when it has no prepared edition. */
    private fun transcribed(b: RulesBook?): String? = b?.takeIf { it.edition == null }?.recording

    /** The open recording's transcript, while it is followed from one; null otherwise. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val transcript: StateFlow<RecordingTranscript?> = books.rulesBook.map(::transcribed).distinctUntilChanged()
        .flatMapLatest { id -> if (id == null) flowOf(null) else transcriptOf(id) }
        .stateIn(scope, SharingStarted.Eagerly, transcribed(books.rulesBook.value)?.let { transcriptOf(it).value })

    /** The parts' titles of the open recording, as its book lists them (LibriVox's section titles). */
    private fun titlesOf(b: BookState): (Int) -> String? {
        val files = (b as? BookState.Ready)?.book?.files.orEmpty()
        return { i -> files.getOrNull(i)?.title }
    }

    /**
     * The book cut at the place: for an answer, or the conversation while it is shown, both on
     * [compute]. Never while the companion is closed, never on the main thread.
     */
    private fun placeNow(p: Position?, b: RulesBook?, t: RecordingTranscript?, book: BookState): Place {
        cutsMade.incrementAndGet()
        return SeamMapping.placeOf(p, b, t?.takeIf { b != null && transcribed(b) == it.recording }, titlesOf(book))
    }

    /** How many times the book was cut, for the tests. */
    internal val cutsMade = java.util.concurrent.atomic.AtomicInteger()

    /** What the sheets show of the limit, worked out without cutting the book: cheap enough for every saved place. */
    private fun limitNow(p: Position?, b: RulesBook?, t: RecordingTranscript?, book: BookState): Pair<Limit?, NoPlace> =
        SeamMapping.limitOf(p, b, t?.takeIf { b != null && transcribed(b) == it.recording }, titlesOf(book))

    private class Where(val position: Position?, val rules: RulesBook?, val transcript: RecordingTranscript?, val book: BookState)

    private val where = combine(positions.position, books.rulesBook, transcript, books.book) { p, b, t, k -> Where(p, b, t, k) }

    private val limit: StateFlow<Pair<Limit?, NoPlace>> = where.map { limitNow(it.position, it.rules, it.transcript, it.book) }
        .distinctUntilChanged()
        .flowOn(compute)
        .stateIn(scope, SharingStarted.Eagerly, limitNow(positions.position.value, books.rulesBook.value, transcript.value, books.book.value))

    override val state: StateFlow<CompanionState> =
        combine(limit, accountNow, cancelled, declined, books.book) { l, a, c, d, b -> stateOf(l, a, c, d, b) }
            .stateIn(scope, SharingStarted.Eagerly, stateOf(limit.value, account.state.value, cancelled.value, declined.value, books.book.value))

    private fun stateOf(l: Pair<Limit?, NoPlace>, a: AiAccount, cancelled: Boolean, declined: Boolean, b: BookState) = CompanionState(
        limit = l.first,
        noPlace = l.second,
        account = SeamMapping.accountOf(a, cancelled),
        declined = declined,
        bookTitle = (b as? BookState.Ready)?.book?.title,
    )

    /**
     * The exchanges kept for the limit now, always worked out on [compute] ([sortTurns]). Its value
     * is ready before the Ask page opens, so the page never shows an empty conversation that then
     * fills in, and is never emptied for a moment when the same account signs in again.
     */
    private val shownTalk = MutableStateFlow<List<Exchange>>(emptyList())
    override val conversation: StateFlow<List<Exchange>> = shownTalk.asStateFlow()

    /** Someone shows the conversation (the Ask page follows it). */
    private val talkShown = shownTalk.subscriptionCount.map { it > 0 }.distinctUntilChanged()

    private class TalkInput(val where: Where, val recording: String?, val turns: List<Turn>, val checked: Boolean, val shown: Boolean)

    /** The turns [shownTalk] was last sorted from; null when it must be sorted again. */
    private var sortedFrom: List<Turn>? = null

    /** The recording whose conversation [shownTalk] holds. */
    private var sortedFor: String? = null

    /**
     * Keeps [shownTalk] up to date, cutting the book only when it must:
     * - a conversation not yet checked for its owner in this process is never shown; while a
     *   sign-in's check goes on, nothing new is shown: the conversation stays as it was before
     *   the sign-in (what this phone showed a moment ago, checked then), then is sorted again,
     *   kept whole for the same account or emptied for another;
     * - with no turns, the conversation is empty, no cut needed;
     * - while the conversation is shown, every change of the place is followed (a cut each time);
     * - while it is not shown, the book is cut only when the turns themselves change (read at
     *   first, an answer kept, a check done), never when the place moves: then only what may lie
     *   past the new place is taken out, from the limit alone ([notPast]); the place is caught up
     *   the moment the page shows it again.
     */
    private suspend fun sortTurns(i: TalkInput) {
        if (!i.checked) {
            if (sortedFor != i.recording) {
                shownTalk.value = emptyList()
                sortedTurns = emptyList()
                sortedFor = i.recording
            }
            sortedFrom = null
            return
        }
        sortedFor = i.recording
        if (i.turns.isEmpty()) { shownTalk.value = emptyList(); sortedFrom = i.turns; sortedTurns = emptyList(); return }
        if (!i.shown && i.turns === sortedFrom) {
            // The place moved while nobody shows the conversation: what may now lie past it
            // leaves at once, worked out from the limit alone (no cut), so the page never opens
            // on it; the rest is sorted again when the page shows it.
            val l = withContext(compute) { limitNow(i.where.position, i.where.rules, i.where.transcript, i.where.book).first }
            val kept = sortedTurns.filter { notPast(it, l, i.where.rules) }
            if (kept.size != sortedTurns.size) {
                sortedTurns = kept
                shownTalk.value = kept.map(::exchangeOf)
            }
            return
        }
        val sorted = withContext(compute) {
            val w = i.where
            val book = (placeNow(w.position, w.rules, w.transcript, w.book) as? Place.On)?.book
            book?.let { b -> i.turns.filter { b.mayUse(it) } }.orEmpty()
        }
        shownTalk.value = sorted.map(::exchangeOf)
        sortedTurns = sorted
        sortedFrom = i.turns
    }

    /** The turns [shownTalk] shows. */
    private var sortedTurns: List<Turn> = emptyList()

    private fun exchangeOf(t: Turn) = Exchange(t.question, t.answer, refOf(t))

    /**
     * Whether turn [t] stops at or before limit [l] (no later than the place), from the limit
     * alone: of the edition read, at or before its sentence; or of this recording's transcript, in
     * an earlier part or no later in the same one. Coarser than [BookSoFar.mayUse], never looser
     * about the place.
     */
    private fun notPast(t: Turn, l: Limit?, rules: RulesBook?): Boolean = when (l) {
        is Limit.TextPlace -> t.edition != null && t.edition == rules?.edition?.version && t.limit <= l.sentence
        is Limit.Heard -> t.transcript?.let { s -> s.recording == rules?.recording && (s.part < l.part - 1 || (s.part == l.part - 1 && s.ms <= l.ms)) } ?: false
        null -> false
    }

    /** The open recording, whose files the companion uses. */
    private val recording: String? get() = books.rulesBook.value?.recording

    init {
        scope.launch {
            books.rulesBook.map { it?.recording }.distinctUntilChanged().collectLatest { id ->
                if (id == null) turns.value = null to emptyList() else files.of(id).stores().turns.collect { turns.value = id to it }
            }
        }
        scope.launch {
            val ok = combine(checked, due) { c, d -> c to d }
            combine(where, turns, ok, talkShown) { w, (id, t), (c, d), s -> TalkInput(w, id, t, id != null && id in c && !d, s) }.collectLatest { sortTurns(it) }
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
        // Whoever signs in, every conversation is checked again before anything of it is shown or
        // sent; that is on the disk before the account can take a new connection up.
        dueNow()
        scope.launch {
            files.markOwnersDue()
            if (retry) account.retrySignIn() else account.signIn(Browser { browser(it) })
        }
    }

    override fun cancelSignIn() {
        cancelled.value = true
        account.cancelSignIn()
    }

    override fun notNow() {
        settings.setCompanionNotNow(true)
    }

    /**
     * Signs out of ChatGPT on this phone and forgets every recording's conversation, owner record
     * and set-aside copy included ([CompanionFiles.forgetConversation]); the recaps stay (they hold
     * only the book). The answers under way end at once and keep nothing ([session]); from the
     * moment it is pressed the companion shows the account signed out and asks nothing
     * ([signingOut]) until the account is. The account is signed out once the conversations are
     * forgotten. A forgetting that could not finish is
     * finished at the next start, before the conversation is read, so it is never offered back.
     */
    override fun signOut() {
        synchronized(sessionLock) {
            session.value++
            signingOut.value = true
        }
        scope.launch {
            try {
                forgetConversations()
            } finally {
                account.signOut()
                // Nothing is asked until the account is signed out: then a new session begins.
                withTimeoutOrNull(SIGN_OUT_WAIT_MS) { account.state.first { it !is AiAccount.SignedIn } }
                synchronized(sessionLock) {
                    session.value++
                    signingOut.value = false
                }
            }
        }
    }

    /** Forgets every recording's conversation, on the disk too. */
    private suspend fun forgetConversations() {
        for (id in files.recordings()) files.of(id).forgetConversation()
    }

    /**
     * The sign-in session the companion is in: sign-out moves it on. An answer belongs to the
     * session it started in; once that is over it is stopped, and its turn is never kept.
     */
    private val session = MutableStateFlow(0L)
    private val sessionLock = Any()

    /**
     * [inner], keeping a turn only while [session] is still [at] and the conversation is still
     * [owner]'s: a turn is never added after sign-out has begun, nor after another account claimed it.
     */
    private inner class SessionConversation(
        private val inner: InMemoryConversationStore,
        private val at: Long,
        private val owner: ConversationOwner?,
    ) : ConversationStore by inner {
        override fun add(turn: Turn) = synchronized(sessionLock) { if (session.value == at && !signingOut.value) inner.addFor(owner, turn) }
    }

    /** The session ended while an answer was under way. */
    private class SessionOver : Exception()

    // --- whose conversation it is (docs/formats.md section 14) ---------------------------------

    /** The account's state the companion last saw, to tell a sign-in from the app opening signed in. */
    private var seen: AiAccount? = null
    private val seenLock = Any()

    private val owners = Mutex()

    /** Whether the mark of a check due was read from the disk in this process. Under [owners]. */
    private var dueRead = false

    /** A sign-in's check is due: no conversation counts as checked until it is done. */
    private fun dueNow() {
        due.value = true
        checked.value = emptySet()
    }

    /**
     * Notes the account's state [s]. Signed in after being signed out, signing in or needing to
     * reconnect is a sign-in (also marked on the disk, though [signIn] has marked it before);
     * signed in when the companion is made, or after the stored connection was read at start, is
     * the app opening, not a sign-in.
     */
    private fun noteState(s: AiAccount) = synchronized(seenLock) {
        val before = seen
        seen = s
        if (s is AiAccount.SignedIn && before != null && before !is AiAccount.SignedIn && before !is AiAccount.Checking && !due.value) {
            dueNow()
            scope.launch { files.markOwnersDue() }
        }
    }

    init {
        scope.launch {
            account.state.collect { s ->
                noteState(s)
                if (s is AiAccount.SignedIn) owners.withLock { checkOwners(recording) }
            }
        }
        // The open recording's conversation is checked as soon as an account is signed in to check it against.
        scope.launch {
            combine(books.rulesBook.map { it?.recording }.distinctUntilChanged(), account.state.map { it is AiAccount.SignedIn }.distinctUntilChanged(), checked, due) { id, on, c, d ->
                id?.takeIf { on && (d || it !in c) }
            }.distinctUntilChanged().collect { id -> if (id != null) owners.withLock { checkOwners(id) } }
        }
    }

    /**
     * Checks whose conversations they are, with the account signed in. Call holding [owners]. The
     * mark of a check due is read from the disk first (once a process); while one is due, every
     * recording's conversation is checked ([checkAfterSignIn]); otherwise recording [id]'s, if not
     * yet checked in this process.
     */
    private suspend fun checkOwners(id: String?) {
        if (!dueRead) {
            dueRead = true
            if (files.ownersDue()) dueNow()
        }
        if (due.value) checkAfterSignIn()
        else if (id != null && id !in checked.value) own(files.of(id).stores().conversation, afterSignIn = false)?.let { checked.update { c -> c + id } }
    }

    /**
     * After a sign-in: every recording's conversation that is not the account's own, or has no
     * owner, is forgotten, and the account claims it; then the mark is taken off the disk. Call
     * holding [owners], with the account signed in.
     */
    private suspend fun checkAfterSignIn() {
        val done = HashSet<String>()
        for (id in files.recordings()) {
            val f = files.of(id)
            val talk = f.stores().conversation
            if (own(talk, afterSignIn = true) == null) talk.claim(null) else done += id
            f.flush()
        }
        files.clearOwnersDue()
        checked.value = done
        due.value = false
        checksDone.incrementAndGet()
    }

    /** How many sign-in checks have finished, for the tests. */
    internal val checksDone = java.util.concurrent.atomic.AtomicInteger()

    /** What [own] found: the conversation is [owner]'s. */
    private class Owned(val owner: ConversationOwner)

    /**
     * Makes [talk] the connected account's, forgetting it if it was another's. A file kept before
     * owners were recorded (no owner, some turns) is taken up by the account connected when it is
     * first checked, turns and all, unless [afterSignIn]: then it is forgotten too (nothing tells
     * whether the account that signed in made it). Null when the connected account cannot be
     * read: nothing may be sent or shown.
     */
    private suspend fun own(talk: InMemoryConversationStore, afterSignIn: Boolean): Owned? {
        val o = talk.owner
        if (o != null) {
            val mine = account.owner(o.salt) ?: return null
            if (mine == o) return Owned(o)
        }
        val fresh = account.owner(ConversationOwner.newSalt()) ?: return null
        if (o == null && !afterSignIn && talk.adopt(fresh)) return Owned(fresh)
        talk.claim(fresh)
        return Owned(fresh)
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

    override fun askBookmark(question: String, bookmark: BookmarkedPassage): Flow<Answer> {
        val quoted = bookmark.quoted(question)
        return answer(Feature.ASK, quoted) { d, book, onDelta, onProgress ->
            // A seek, an edition change or a reconnect can intervene between opening Ask and sending.
            check(!book.isTranscript)
            if (bookmark.sentence > book.limit) return@answer Reply.PastYourPlace(bookmark.sentence)
            check(book.passage(bookmark.sentence)?.text == bookmark.text)
            d.ask(book, quoted, onDelta, onProgress)
        }
    }

    /** A name pressed in a sentence after the limit sends nothing, as a passage there does. Only for a recording followed from its text. */
    override fun whoIs(name: String, sentence: Int): Flow<Answer> = answer(Feature.WHO_IS, name) { d, book, onDelta, onProgress ->
        check(!book.isTranscript) { "a sentence is a place in a text" }
        if (sentence > book.limit) Reply.PastYourPlace(sentence) else d.whoIs(book, name, sentence, onDelta, onProgress)
    }

    override fun explain(sentence: Int, language: String): Flow<Answer> {
        val name = SeamMapping.languageName(language)
        return answer(Feature.EXPLAIN, "sentence $sentence, in $name") { d, book, onDelta, _ ->
            check(!book.isTranscript) { "a sentence is a place in a text" }
            d.explain(book, sentence, sentence, name, onDelta)
        }
    }

    /** Who is this? in a phrase of the transcript; one not yet heard sends nothing. Only for a recording followed from its transcript. */
    override fun whoIsInPhrase(name: String, part: Int, phrase: Int): Flow<Answer> = answer(Feature.WHO_IS, name) { d, book, onDelta, onProgress ->
        check(book.isTranscript) { "a phrase is a place in a transcript" }
        d.whoIsInPhrase(book, name, part, phrase, onDelta, onProgress)
    }

    override fun explainPhrase(part: Int, phrase: Int, language: String): Flow<Answer> {
        val name = SeamMapping.languageName(language)
        return answer(Feature.EXPLAIN, "phrase $phrase of part $part, in $name") { d, book, onDelta, _ ->
            check(book.isTranscript) { "a phrase is a place in a transcript" }
            d.explainPhrase(book, part, phrase, name, onDelta)
        }
    }

    private fun answer(
        feature: Feature,
        asked: String?,
        request: suspend (CompanionDriver, BookSoFar, (String) -> Unit, (Progress) -> Unit) -> Reply,
    ): Flow<Answer> {
        // The limit of the moment of the call: the place, the book and the transcript as they are now.
        val position = positions.position.value
        val rules = books.rulesBook.value
        val heardSoFar = transcript.value
        val bookNow = books.book.value
        val id = rules?.recording
        return channelFlow {
            send(Answer.Waiting)
            val (at, out) = synchronized(sessionLock) { session.value to signingOut.value }
            // While Sign out is under way nothing is asked: the account is as good as signed out.
            if (out || account.state.value !is AiAccount.SignedIn) return@channelFlow send(Answer.Failed(Problem.NeedsReconnecting))
            val book = (placeNow(position, rules, heardSoFar, bookNow) as? Place.On)?.book ?: return@channelFlow send(Answer.Failed(Problem.Failed))
            val stores = files.of(id ?: return@channelFlow send(Answer.Failed(Problem.Failed))).stores()
            // Whose conversation it is, before anything of it is sent.
            noteState(account.state.value)
            val owned = owners.withLock {
                checkOwners(id)
                own(stores.conversation, afterSignIn = false)?.also { checked.update { c -> c + id } }
            } ?: return@channelFlow send(Answer.Failed(Problem.NeedsReconnecting))
            val driver = CompanionDriver(completer, stores.recaps, SessionConversation(stores.conversation, at, owned.owner), budget, clock)
            val sofar = StringBuilder()
            val reply = try {
                coroutineScope {
                    // Sign-out stops the answer: its request is cancelled, and nothing of it is kept.
                    val watch = launch { session.first { it != at }; throw SessionOver() }
                    request(
                        driver,
                        book,
                        { piece -> trySend(Answer.Arriving(synchronized(sofar) { sofar.append(piece).toString() })) },
                        { p -> trySend(Answer.Preparing(p.done, p.total)) },
                    ).also { watch.cancel() }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: SessionOver) {
                return@channelFlow send(Answer.Failed(Problem.NeedsReconnecting))
            } catch (e: AiFailure) {
                return@channelFlow send(Answer.Failed(SeamMapping.problemOf(e.problem)))
            } catch (e: EmptyAnswer) {
                return@channelFlow send(Answer.Failed(Problem.Declined))
            } catch (e: Exception) {
                return@channelFlow send(Answer.Failed(Problem.Failed))
            }
            send(outcome(reply, feature, book, asked, book.storedTurns(stores.conversation)))
        }.buffer(Channel.CONFLATED).flowOn(compute)
    }

    private fun outcome(reply: Reply, feature: Feature, book: BookSoFar, asked: String?, kept: List<Turn>): Answer = when (reply) {
        is Reply.PastYourPlace -> Answer.PastYourPlace
        is Reply.NotInBookYet -> Answer.NotInBookYet
        is Reply.Answered -> {
            // An answer to Ask is the turn the driver stored, so a report names it the same way from the page and from the conversation.
            val turn = if (feature == Feature.ASK) kept.lastOrNull { it.question == asked && it.answer == reply.text && it.limit == book.limit } else null
            val ref = turn?.let(::refOf) ?: AnswerRef("answer-${clock()}-${serial.incrementAndGet()}")
            val heard = book.heard?.let { h -> Heard(recording ?: "", h.part, h.ms) }
            answers[ref.id] = Kept(feature, book.edition, heard, book.limit, reply.name ?: asked, reply.text)
            // Never a recap shown as complete when parts are missing: the answer carries what it lacked.
            Answer.Done(reply.text, ref, SeamMapping.missingOf(book), reply.name)
        }
    }

    // --- reports -------------------------------------------------------------------------------

    /** The place heard an answer made from a transcript stopped at. */
    private class Heard(val recording: String, val part: Int, val ms: Long)

    /** An answer as a report names it: made from [edition] at sentence [limit], or from a transcript up to [heard] (phrase [limit]). */
    private class Kept(val feature: Feature, val edition: EditionVersion?, val heard: Heard?, val limit: Int, val asked: String?, val answer: String)

    private val answers = ConcurrentHashMap<String, Kept>()
    private val serial = AtomicLong()

    private fun refOf(t: Turn) = AnswerRef("turn-${t.at}-${t.limit}")

    /** Kept on the phone in `reports.jsonl` (docs/formats.md section 14); sent nowhere. */
    override suspend fun report(report: AnswerReport): Boolean {
        val kept = answers[report.ref.id] ?: recording?.let { files.of(it).stores().conversation.all().firstOrNull { t -> refOf(t) == report.ref } }
            ?.let { t -> Kept(Feature.ASK, t.edition, t.transcript?.let { Heard(it.recording, it.part, it.ms) }, t.limit, t.question, t.answer) }
        val w = JsonWriter().beginObject()
            .name("libretto_report").value(REPORT_VERSION)
            .name("at").value(clock())
            .name("answer_ref").value(report.ref.id)
            .name("feature").value(report.feature.name.lowercase())
            .name("reason").value(report.reason.name.lowercase())
            .name("note").value(report.note)
        if (kept != null) {
            if (kept.edition != null) {
                w.name("edition").beginObject().name("text_sha256").value(kept.edition.textSha256).name("importer").value(kept.edition.importer).endObject()
                w.name("limit").value(kept.limit)
            } else if (kept.heard != null) {
                w.name("heard").beginObject().name("recording").value(kept.heard.recording).name("part").value(kept.heard.part).name("ms").value(kept.heard.ms).endObject()
                w.name("limit").beginObject().name("part").value(PhraseIds.part(kept.limit)).name("phrase").value(PhraseIds.phrase(kept.limit)).endObject()
            }
            w.name("asked").value(kept.asked).name("answer").value(kept.answer)
        }
        return files.keepReport(w.endObject().toString())
    }

    companion object {
        const val REPORT_VERSION = 1

        /** How long a sign-out waits for the account to be signed out before the companion takes requests again. */
        const val SIGN_OUT_WAIT_MS = 10_000L

        private val NO_TRANSCRIPT: StateFlow<RecordingTranscript?> = MutableStateFlow<RecordingTranscript?>(null).asStateFlow()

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
            AppCompanion(c.books, c.positions, c.account, c.ai, CompanionShelf(dir, io, scope, report), scope, budget, compute, clock, c.settings) { id ->
                // The container's transcripts are made only now, and only for a recording followed from its transcript.
                c.transcripts.transcript(id)
            }
        }
    }
}
