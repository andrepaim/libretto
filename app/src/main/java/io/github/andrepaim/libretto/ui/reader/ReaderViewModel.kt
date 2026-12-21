package io.github.andrepaim.libretto.ui.reader

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.andrepaim.libretto.data.BookRepository
import io.github.andrepaim.libretto.data.BookState
import io.github.andrepaim.libretto.data.DownloadState
import io.github.andrepaim.libretto.data.Player
import io.github.andrepaim.libretto.data.PositionStore
import io.github.andrepaim.libretto.data.RulesBook
import io.github.andrepaim.libretto.reader.LitTracker
import io.github.andrepaim.libretto.reader.LitView
import io.github.andrepaim.libretto.reader.Playhead
import io.github.andrepaim.libretto.reader.ReaderText
import io.github.andrepaim.libretto.ui.bookTimeLeftMs
import io.github.andrepaim.libretto.ui.isEditionUpdate
import io.github.andrepaim.libretto.ui.snapshots
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import libretto.core.ChapterRef
import libretto.core.Follow
import libretto.core.Notice
import libretto.core.Outcome
import libretto.core.Pill
import libretto.core.PlayCommand
import libretto.core.Playback
import libretto.core.Position
import libretto.core.PositionRules
import libretto.core.Undo
import libretto.core.ViewKey

/** How the text and the audio stand to each other for the part being played. */
enum class ReadAlongMode {
    /** The part is linked: the spoken sentence is lit (P4). */
    LINKED,

    /** The part has timings but is not on the phone yet: read-along waits for it (P21). */
    WAITING,

    /** This part of the recording has no timings for the text (a part the timing map leaves out). */
    UNTIMED_PART,

    /** The recording has no timing map for this text: the text keeps its own place (P2, P5, P11). */
    NO_TIMINGS,

    /** The pack carries no text of the book. */
    NO_TEXT,
}

/** Where the text place is marked (P13, P29): the lit sentence, or a margin bar. */
data class PlaceMarkView(val sentence: Int, val kind: PositionRules.PlaceMark)

/** What a chip above the dock says; the screen words it. */
sealed interface ReaderChip {
    /** P10: "Moved from Part 1, 1:41" (or the chapter, when there was no audio place). */
    data class Moved(val fromPart: Int?, val fromMs: Long?, val fromChapter: String?) : ReaderChip

    /** P13: "Your place is Chapter II". */
    data class PlaceMarked(val chapter: String?) : ReaderChip
}

data class ChipView(val chip: ReaderChip, val undo: Boolean)

enum class SentenceAction { PLAY_FROM_HERE, MARK_MY_PLACE }

/** The long-press menu of P13 on [sentence], titled with its [opening] words. */
data class SentenceMenu(val sentence: Int, val opening: String, val actions: List<SentenceAction>)

enum class Anchor {
    /** The sentence's first line at the top third: where follow puts the lit sentence. */
    TOP_THIRD,

    /** The sentence's first line at the top of the text: the reading line. */
    READING_LINE,
}

data class ScrollTarget(val sentence: Int, val anchor: Anchor)

/** A move of the view the screen makes once, then reports with [ReaderActions.scrollDone]. */
data class ScrollRequest(val serial: Long, val target: ScrollTarget)

/** What the screen reports of its view: the reading line, and whether the place is on screen. */
data class ReaderViewport(val readingLine: Int?, val placeOnScreen: Boolean, val screensAway: Double)

sealed interface ReaderUiState {
    data object Loading : ReaderUiState
    data object NoBook : ReaderUiState

    data class Ready(
        val bookTitle: String,
        /** The book's text, laid out by block; null when the pack carries none. */
        val text: ReaderText?,
        val readAlong: ReadAlongMode,
        val download: DownloadState,
        /** The playing part's own download (P21's banner), or null before the files were looked at. */
        val part: io.github.andrepaim.libretto.data.PartDownload? = null,
        val partNumber: Int,
        val partCount: Int,
        val positionMs: Long,
        val partDurationMs: Long,
        val isPlaying: Boolean,
        /** The text place as the reader marks it, when it is in this text. */
        val place: PlaceMarkView? = null,
        val following: Boolean = false,
        val pill: Pill? = null,
        val offerMoveHere: Boolean = false,
        val chip: ChipView? = null,
        /** P27: the text of the book was updated, and where the place is now (or was); OK dismisses it. */
        val notice: Notice? = null,
        /** P11: a tap where there are no timings shows or hides the top bar and the dock. */
        val controlsVisible: Boolean = true,
        val menu: SentenceMenu? = null,
        val contentsOpen: Boolean = false,
        val searchOpen: Boolean = false,
        val browsing: Int? = null,
        val scroll: ScrollRequest? = null,
        val bookTimeLeftMs: Long? = null,
    ) : ReaderUiState
}

/** What the reader's screen can ask of its view model. */
interface ReaderActions {
    fun opened()
    fun left()
    fun viewMoved(view: ReaderViewport)
    fun scrolledByHand()
    fun scrollDone(serial: Long)
    fun tap(sentence: Int)
    fun longPress(sentence: Int)
    fun dismissMenu()
    fun playFrom(sentence: Int)
    fun markPlace(sentence: Int)
    fun moveMyPlaceHere()
    fun undo()
    fun backToTheVoice()
    fun backToYourPlace()
    fun openContents()
    fun closeContents()
    fun chooseChapter(index: Int)
    fun openSearch() {}
    fun closeSearch() {}
    fun browseSentence(sentence: Int) {}
    fun canPlay(sentence: Int): Boolean = false
    fun chapterAudio(index: Int): Int? = null
    fun togglePlay()
    fun back15()
    fun forward30()
    fun previousSentence()
    fun nextSentence()

    /** Where the audio is now, for following a sentence taller than the screen; null when nothing is loaded. */
    fun playheadNow(): Playhead?

    /** OK under P27's notice of an updated edition. */
    fun dismissNotice() {}
}

/**
 * The reader (design/mockups/screens/reader.html and read-along.html). Every decision about a
 * place is core's [PositionRules]: this view model asks it, does what the [Outcome] says (moves the
 * player, stores the Position, turns follow on or off, offers Undo) and keeps the view settings
 * the rules leave to the screen (follow, the pill, the chip, the menus).
 *
 * The rules are asked about the Position as P4 says it is now: while audio plays, the stored
 * Position (saved every 10 s) is brought to the playing position with [PositionRules.listen]
 * first, without storing it; that is what the stored one would be if it were saved this instant.
 *
 * [wallClock] stamps the Position (the clock [io.github.andrepaim.libretto.data.SavingPlayer]
 * uses); [ticks] is monotonic, for the highlight and the chip's five seconds.
 */
class ReaderViewModel(
    private val books: BookRepository,
    private val player: Player,
    private val positions: PositionStore,
    private val wallClock: () -> Long = System::currentTimeMillis,
    // The player stamps its position on SystemClock.elapsedRealtime (PlayerState.positionAtMs); on the JVM there is none.
    ticks: () -> Long = { runCatching { android.os.SystemClock.elapsedRealtime() }.getOrElse { System.nanoTime() / 1_000_000 } },
    /** The text sheet's "Follow the voice" (Settings.followVoice): off, the page never follows (P15). */
    followVoice: StateFlow<Boolean> = MutableStateFlow(true),
) : ViewModel(), ReaderActions {

    private val tracker = LitTracker(viewModelScope, ticks, books.rulesBook, player.state)

    /** What is lit now; it changes once per sentence, apart from [state], so that only the blocks it touches are drawn again. */
    val lit: StateFlow<LitView> = tracker.view

    private val text: StateFlow<ReaderText?> = books.rulesBook
        .map { it?.edition to it?.map }
        .distinctUntilChanged { a, b -> a.first === b.first && a.second === b.second }
        .map { (edition, map) -> edition?.let { ReaderText(it, map) } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** The view settings: none of them is stored in the Position. */
    private data class View(
        val following: Boolean = false,
        val controlsVisible: Boolean = true,
        val chip: ChipView? = null,
        val undo: Undo? = null,
        val menu: SentenceMenu? = null,
        val contentsOpen: Boolean = false,
        val searchOpen: Boolean = false,
        val browsing: Int? = null,
        val scroll: ScrollRequest? = null,
        val viewport: ReaderViewport = ReaderViewport(null, placeOnScreen = true, screensAway = 0.0),
        /** P14: the reader opened at its view place, away from the text place. */
        val openedAway: Boolean = false,
        /** P27: the player's notice of an updated edition, when there is one. */
        val notice: Notice? = null,
    )

    private val view = MutableStateFlow(View())
    private var serial = 0L
    private var chipTimer: Job? = null
    private data class PreviousView(val sentence: Int, val following: Boolean, val edition: libretto.core.EditionVersion)
    private var previousView: PreviousView? = null
    private var pendingBrowse: Pair<libretto.core.EditionVersion, Int>? = null

    private val mode = lit.map { it.linked to it.waiting }.distinctUntilChanged()

    /** The view as shown: follow is on only while "Follow the voice" is. */
    private val shown = combine(view, followVoice, player.notice) { v, follow, n ->
        (if (follow) v else v.copy(following = false)).copy(notice = n?.takeIf { it.isEditionUpdate() })
    }

    val state: StateFlow<ReaderUiState> = combine(snapshots(books, player, positions), text, mode, shown, books.parts) { s, text, (linked, waiting), v, parts ->
        when (val b = s.book) {
            BookState.Loading -> ReaderUiState.Loading
            BookState.NoBook, is BookState.Unreadable -> ReaderUiState.NoBook
            // A recording with no parts (a damaged shelf) has nothing to show.
            is BookState.Ready -> if (b.book.files.isEmpty()) ReaderUiState.NoBook else {
                val rules = s.rulesBook ?: b.book.withoutTimings()
                val index = s.player.fileIndex.coerceIn(0, b.book.files.lastIndex)
                val playing = s.player.isPlaying
                val voice = playing && linked
                val p = s.position ?: Position()
                val placeSentence = p.text?.takeIf { text != null && it.edition == text.version }?.sentence
                val pill = when {
                    voice -> if (!v.following) PositionRules.pill(true) else null
                    linked && v.browsing != null && v.browsing != lit.value.sentence -> PositionRules.pill(true)
                    placeSentence != null && !v.viewport.placeOnScreen -> PositionRules.pill(false)
                    else -> null
                }
                val offer = text != null && (PositionRules.offerMoveHere(voice, v.viewport.screensAway) || (v.openedAway && !voice && !v.viewport.placeOnScreen))
                val lengths = io.github.andrepaim.libretto.ui.player.partLengths(b.book.files, s.player)
                ReaderUiState.Ready(
                    bookTitle = b.book.title,
                    text = text,
                    readAlong = when {
                        text == null -> ReadAlongMode.NO_TEXT
                        rules.map == null -> ReadAlongMode.NO_TIMINGS
                        linked -> ReadAlongMode.LINKED
                        waiting -> ReadAlongMode.WAITING
                        else -> ReadAlongMode.UNTIMED_PART
                    },
                    download = s.download,
                    part = parts.getOrNull(index),
                    partNumber = index + 1,
                    partCount = b.book.files.size,
                    positionMs = s.player.positionMs,
                    partDurationMs = lengths[index],
                    bookTimeLeftMs = bookTimeLeftMs(lengths, index, s.player.positionMs, s.player.speed),
                    isPlaying = playing,
                    place = placeSentence?.let { PlaceMarkView(it, PositionRules.placeMark(p, rules)) },
                    following = v.following,
                    pill = pill,
                    offerMoveHere = offer,
                    chip = v.chip,
                    notice = v.notice,
                    controlsVisible = v.controlsVisible,
                    menu = v.menu,
                    contentsOpen = v.contentsOpen,
                    searchOpen = v.searchOpen,
                    browsing = v.browsing,
                    scroll = v.scroll,
                )
            }
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, ReaderUiState.Loading)

    // --- the rules' context ----------------------------------------------------------------------

    private fun rules(): RulesBook? = books.rulesBook.value ?: (books.book.value as? BookState.Ready)?.book?.withoutTimings()

    private val playing get() = player.state.value.isPlaying

    /** The Position now: the stored one, brought to the playing position while audio plays (P4, P5). */
    private fun current(book: RulesBook): Position {
        val stored = positions.position.value ?: Position()
        val s = player.state.value
        if (!s.loaded || !s.isPlaying) return stored
        val head = tracker.playheadNow() ?: Playhead(s.fileIndex, s.positionMs)
        return PositionRules.listen(stored, book, head.file, head.ms, wallClock(), Playback(playing = true)).position
    }

    private fun request(target: ScrollTarget) {
        val next = ScrollRequest(++serial, target)
        view.update { it.copy(scroll = next) }
    }

    /** Does what [o] asks: moves the player, stores the Position, sets follow; offers its Undo with [chip]. */
    private fun apply(o: Outcome, before: Position, chip: ReaderChip?) {
        previousView = if (o.undo != null) previousViewNow() else null
        // The seek below is the rule's: its save point stores nothing over the Position stored here.
        when (val c = o.play) {
            is PlayCommand.PlayFrom -> { player.willMoveTo(c.place); player.seekTo(c.place.file, c.place.ms); player.play() }
            // Pause whatever the state says now: a Play on its way to the service is not in it yet (#163).
            is PlayCommand.Load -> { player.willMoveTo(c.place); player.seekTo(c.place.file, c.place.ms); player.pause() }
            is PlayCommand.SkipTo -> { player.willMoveTo(c.to); player.seekTo(c.to.file, c.to.ms) }
            PlayCommand.Pause -> player.pause() // P12: undone back to no audio place
            is PlayCommand.ToDownloadedFile, null -> Unit
        }
        if (o.position != before) viewModelScope.launch { positions.save(o.position) }
        when (o.follow) {
            Follow.ON -> view.update { it.copy(following = true, browsing = null) }
            Follow.OFF -> view.update { it.copy(following = false) }
            null -> Unit
        }
        chipTimer?.cancel()
        val undo = o.undo
        view.update { it.copy(chip = chip?.let { c -> ChipView(c, undo != null) }, undo = undo) }
        if (chip != null) {
            chipTimer = viewModelScope.launch {
                delay(Undo.SHOWN_MS)
                previousView = null
                view.update { it.copy(chip = null, undo = null) }
            }
        }
    }

    // --- P14: opening and leaving ------------------------------------------------------------------

    /** The reader is on the screen: from [opened] until [left]. */
    private var onScreen = false

    /** The edition the reader opened at (P14), whose view leaving it stores; null until it has opened at one. */
    private var openedAt: libretto.core.EditionVersion? = null

    init {
        // Read on a book page opens its recording a moment after the reader is shown: P14's
        // opening is done again once that book's text (and its place) is there.
        viewModelScope.launch {
            combine(text, positions.loaded) { t, loaded -> t?.version?.takeIf { loaded } }.collect { v -> if (v != null && onScreen && v != openedAt) opened() }
        }
    }

    override fun opened() {
        onScreen = true
        val book = rules()
        val text = text.value
        openedAt = text?.version?.takeIf { book != null && positions.loaded.value }
        if (book == null) return
        val p = current(book)
        val lit = lit.value
        // P21: the part playing, or waiting to play until it has downloaded, while it is not linked.
        val file = player.state.value.fileIndex
        val waits = (player.issue.value as? io.github.andrepaim.libretto.playback.PlaybackIssue.FileMissing)?.takeIf { it.playsWhenDownloaded }?.file
        val waitingFor = waits ?: file.takeIf { playing && !book.linked(it) }
        val target = PositionRules.readerOpens(p, book, playing, lit.sentence, waitingFor)
        val viewPlace = text?.let { p.views[ViewKey.Edition(it.version)]?.sentence }
        view.update {
            it.copy(following = playing && lit.linked, browsing = null, menu = null, contentsOpen = false, controlsVisible = true, openedAway = target.offerMoveHere || target.backToPlace)
        }
        val browse = pendingBrowse
        if (openedAt != null) pendingBrowse = null
        if (browse != null && browse.first == openedAt) {
            browseSentence(browse.second)
            return
        }
        val s = target.sentence ?: return
        if (text == null || text.blockOf(s) < 0) return
        val anchor = if (s == lit.sentence || (s == p.text?.sentence && s != viewPlace)) Anchor.TOP_THIRD else Anchor.READING_LINE
        request(ScrollTarget(s, anchor))
    }

    override fun left() {
        onScreen = false
        chipTimer?.cancel()
        previousView = null
        view.update { it.copy(searchOpen = false, chip = null, undo = null) }
        val text = text.value ?: return
        // Only the view of the edition the reader opened at: not the top of a book that came after,
        // and not before its place was read (#162): a view saved over no place would replace the place.
        if (openedAt == null || text.version != openedAt || !positions.loaded.value) return
        val s = view.value.viewport.readingLine ?: return
        val p = positions.position.value ?: Position()
        val saved = PositionRules.readerLeft(p, ViewKey.Edition(text.version), s, wallClock())
        viewModelScope.launch { positions.save(saved) }
    }

    override fun viewMoved(view: ReaderViewport) {
        this.view.update { it.copy(viewport = view, openedAway = it.openedAway && !view.placeOnScreen) }
    }

    override fun scrollDone(serial: Long) {
        view.update { if (it.scroll?.serial == serial) it.copy(scroll = null) else it }
    }

    // --- P8, P9, P15: the view ---------------------------------------------------------------------

    override fun scrolledByHand() {
        val book = rules() ?: return
        val o = PositionRules.scroll(current(book), playing)
        view.update { it.copy(following = it.following && o.follow != Follow.OFF, browsing = null) }
    }

    override fun backToTheVoice() {
        val book = rules() ?: return
        val o = PositionRules.backToTheVoice(current(book))
        if (o.follow == Follow.ON) view.update { it.copy(following = true, browsing = null) }
        val target = lit.value.sentence ?: playheadNow()?.let { book.map?.textAt(it.file, it.ms) }
        target?.let { request(ScrollTarget(it, Anchor.TOP_THIRD)) }
    }

    override fun backToYourPlace() {
        val book = rules() ?: return
        val t = current(book).text?.takeIf { it.edition == text.value?.version } ?: return
        view.update { it.copy(openedAway = false, browsing = null) }
        request(ScrollTarget(t.sentence, Anchor.TOP_THIRD))
    }

    override fun openContents() = view.update { it.copy(contentsOpen = true, searchOpen = false, menu = null) }
    override fun openSearch() = view.update { it.copy(searchOpen = true, contentsOpen = false, menu = null) }
    override fun closeSearch() = view.update { it.copy(searchOpen = false) }

    fun visibleSentence(): Int? {
        val t = text.value ?: return null
        val v = view.value
        return (v.browsing ?: v.viewport.readingLine ?: lit.value.sentence ?: v.scroll?.target?.sentence)
            ?.takeIf { t.edition.contains(it) }
    }

    private fun previousViewNow(): PreviousView? {
        val text = text.value ?: return null
        val sentence = visibleSentence() ?: return null
        return PreviousView(sentence, view.value.following, text.version)
    }

    override fun canPlay(sentence: Int): Boolean {
        val book = rules() ?: return false
        val time = book.map?.timeOf(sentence) ?: return false
        return book.linked(time.file)
    }

    /** An untimed heading can play from the first spoken sentence within this same chapter. */
    override fun chapterAudio(index: Int): Int? {
        val t = text.value ?: return null
        val entry = t.contents.getOrNull(index) ?: return null
        val first = t.sentenceAt(entry.firstBlock, 0) ?: return null
        val map = rules()?.map ?: return null
        val id = if (map.isTimed(first)) first else map.firstTimedAfter(first) ?: return null
        val rows = t.edition.included.sentences
        val row = rows.indexOf(id)
        return id.takeIf { row >= 0 && rows.start(row) < entry.chapter.end && canPlay(id) }
    }

    override fun browseSentence(sentence: Int) {
        val t = text.value ?: return
        if (!t.edition.contains(sentence)) return
        if (!onScreen || openedAt != t.version) {
            pendingBrowse = t.version to sentence
            return
        }
        val before = previousViewNow()
        view.update { it.copy(searchOpen = false, contentsOpen = false, following = false, controlsVisible = true, browsing = sentence) }
        request(ScrollTarget(sentence, Anchor.READING_LINE))
        if (before == null || before.sentence == sentence) return
        chipTimer?.cancel()
        previousView = before
        val message = ReaderChip.Moved(null, null, t.edition.chapterOf(before.sentence)?.title)
        view.update { it.copy(chip = ChipView(message, true), undo = null) }
        chipTimer = viewModelScope.launch {
            delay(Undo.SHOWN_MS)
            previousView = null
            view.update { it.copy(chip = null) }
        }
    }

    override fun closeContents() = view.update { it.copy(contentsOpen = false) }

    override fun chooseChapter(index: Int) {
        val book = rules() ?: return
        val text = text.value ?: return
        val entry = text.contents.getOrNull(index) ?: return
        val (_, sentence) = PositionRules.contents(current(book), book, ChapterRef(entry.chapter.title, entry.chapter.level, entry.chapter.id), playing)
        closeContents()
        // The rules find the chapter by its number, so a repeated title is no obstacle; should they
        // find none, the view goes to the chosen entry's own first sentence.
        val target = sentence ?: text.sentenceIds(entry.firstBlock).firstOrNull() ?: return
        browseSentence(target)
    }

    // --- P10 to P13: a sentence --------------------------------------------------------------------

    override fun tap(sentence: Int) {
        val book = rules() ?: return
        val p = current(book)
        val o = PositionRules.tapSentence(p, book, sentence, wallClock(), playing)
        if (o.toggleControls) {
            view.update { it.copy(controlsVisible = !it.controlsVisible) }
            return
        }
        val moved = o.notice as? Notice.Moved
        val chip = ReaderChip.Moved(
            fromPart = moved?.fromAudio?.let { it.file + 1 },
            fromMs = moved?.fromAudio?.ms,
            fromChapter = moved?.fromText?.chapter?.title,
        )
        view.update { it.copy(menu = null) }
        apply(o, p, chip)
    }

    override fun longPress(sentence: Int) {
        val book = rules() ?: return
        val text = text.value ?: return
        val p = current(book)
        val actions = when (PositionRules.longPress(p, book, playing)) {
            PositionRules.LongPress.PLAY_FROM_HERE -> listOf(SentenceAction.PLAY_FROM_HERE)
            PositionRules.LongPress.MARK_MY_PLACE -> {
                // The mockup's paused menu also offers Play from here: only where a tap would play.
                val plays = PositionRules.tapSentence(p, book, sentence, wallClock(), playing).play != null
                if (plays) listOf(SentenceAction.PLAY_FROM_HERE, SentenceAction.MARK_MY_PLACE) else listOf(SentenceAction.MARK_MY_PLACE)
            }
        }
        val opening = text.edition.included.sentenceText(sentence) ?: return
        view.update { it.copy(menu = SentenceMenu(sentence, opening, actions)) }
    }

    override fun dismissMenu() = view.update { it.copy(menu = null) }

    override fun dismissNotice() = player.dismissNotice()

    override fun playFrom(sentence: Int) {
        if (!canPlay(sentence)) return
        view.update { it.copy(menu = null, contentsOpen = false, searchOpen = false) }
        tap(sentence)
        request(ScrollTarget(sentence, Anchor.TOP_THIRD))
    }

    override fun markPlace(sentence: Int) {
        view.update { it.copy(menu = null) }
        val book = rules() ?: return
        val p = current(book)
        val o = PositionRules.markPlace(p, book, sentence, wallClock(), playing)
        if (o.undo == null) return // nothing was marked (a linked file plays: the menu offers Play from here)
        view.update { it.copy(openedAway = false, browsing = null) }
        apply(o, p, ReaderChip.PlaceMarked(o.position.text?.chapter?.title))
    }

    override fun moveMyPlaceHere() {
        val s = view.value.viewport.readingLine ?: return
        markPlace(s)
    }

    override fun undo() {
        val u = view.value.undo
        val before = previousView
        previousView = null
        chipTimer?.cancel()
        view.update { it.copy(chip = null, undo = null) }
        if (before != null && before.edition != text.value?.version) return
        if (u != null) {
            val book = rules() ?: return
            val p = current(book)
            val o = PositionRules.undo(p, u, wallClock())
            if (o.position == p && o.play == null) return
            apply(o, p, null)
        }
        if (before != null) {
            view.update { it.copy(following = before.following, browsing = before.sentence.takeUnless { before.following }) }
            request(ScrollTarget(before.sentence, Anchor.READING_LINE))
        }
    }

    // --- the dock ----------------------------------------------------------------------------------

    override fun togglePlay() {
        if (playing) {
            player.pause() // P15: pausing does not change follow
        } else {
            player.play()
            if (lit.value.linked || rules()?.linked(player.state.value.fileIndex) == true) view.update { it.copy(following = true, browsing = null) } // P15: playback starts from Play
        }
    }

    override fun back15() = player.seekBy(-15_000)
    override fun forward30() = player.seekBy(30_000)

    /** The sentence after the lit one (or the next one after a gap), from its start: a seek (P4). */
    override fun nextSentence() {
        val book = rules() ?: return
        val m = book.map ?: return
        val head = playheadNow() ?: return
        val now = lit.value.sentence
        val next = if (now != null) m.firstTimedAfter(now) else m.textAt(head.file, head.ms)
        val t = next?.let { m.timeOf(it) } ?: return
        if (book.linked(t.file)) player.seekTo(t.file, t.startMs)
    }

    /** Back to the start of the lit sentence, or, within half a second of it, to the one before: a seek (P4). */
    override fun previousSentence() {
        val book = rules() ?: return
        val m = book.map ?: return
        val head = playheadNow() ?: return
        val now = lit.value.sentence ?: m.textAt(head.file, head.ms)
        val time = now?.let { m.timeOf(it) }
        val target = if (now != null && time != null && time.file == head.file && head.ms > time.startMs + 500 && lit.value.sentence != null) now else now?.let { m.lastTimedBefore(it) }
        val t = target?.let { m.timeOf(it) } ?: return
        if (book.linked(t.file)) player.seekTo(t.file, t.startMs)
    }

    override fun playheadNow(): Playhead? = tracker.playheadNow()
}
