package io.github.andrepaim.libretto.ui.transcript

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.andrepaim.libretto.data.BookRepository
import io.github.andrepaim.libretto.data.BookState
import io.github.andrepaim.libretto.data.Player
import io.github.andrepaim.libretto.data.PositionStore
import io.github.andrepaim.libretto.data.RulesBook
import io.github.andrepaim.libretto.transcripts.PartState
import io.github.andrepaim.libretto.transcripts.TranscriptProgress
import io.github.andrepaim.libretto.transcripts.Transcripts
import io.github.andrepaim.libretto.transcripts.Wait
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import libretto.core.Outcome
import libretto.core.PlayCommand
import libretto.core.Playback
import libretto.core.Position
import libretto.core.PositionRules
import libretto.core.Transcript
import libretto.core.Undo
import libretto.core.transcript.PartTranscript
import libretto.core.transcript.PhraseRef
import libretto.core.transcript.RecogniserTags
import libretto.core.transcript.RecordingTranscript

/** A phrase as the page shows it: its index in its part, and its words without the recogniser's tags. */
data class ShownPhrase(val index: Int, val text: String)

/** What the page shows of a part that is not wholly transcribed, after what it has. */
sealed interface PartGap {
    /** No transcript, and none asked for. */
    data object None : PartGap
    /** Being made, [percent] of it; [estimate], how long the rest will take, once measured. */
    data class Making(val percent: Int, val estimate: io.github.andrepaim.libretto.transcripts.Estimate? = null) : PartGap

    /** Queued, [percent] made, and waiting for [wait]. */
    data class Waits(val percent: Int, val wait: Wait = Wait.TURN) : PartGap
    data object WaitsForAudio : PartGap
    data class Stopped(val percent: Int) : PartGap
    data object Failed : PartGap

    /** Made from audio the part no longer has: not shown. */
    data object OtherAudio : PartGap
}

/** One row of the page, keyed so that the page keeps its place while text is added above or below. */
sealed interface TranscriptItem {
    val part: Int
    val key: String

    /** Part [part] (from 0) and its title: LibriVox's section title, or none. */
    data class Heading(override val part: Int, val title: String?) : TranscriptItem {
        override val key get() = "h$part"
    }

    /** A paragraph of part [part]: its phrases in order. Its key is its first phrase, which never changes as the part grows. */
    data class Para(override val part: Int, val phrases: List<ShownPhrase>) : TranscriptItem {
        override val key get() = "p$part-${phrases.first().index}"
    }

    data class Gap(override val part: Int, val gap: PartGap) : TranscriptItem {
        override val key get() = "g$part"
    }
}

/** The long-press menu on a phrase: Play from here, and the companion's rows. */
data class PhraseMenu(val phrase: PhraseRef, val text: String)

/** P7's chip after a tap on a phrase: "Moved from Part 1, 1:41" ([fromPart] counted from 1), with Undo (P12) while [undo]. */
data class TranscriptChip(val fromPart: Int?, val fromMs: Long?, val undo: Boolean)

sealed interface TranscriptUiState {
    data object Loading : TranscriptUiState

    /** No recording is open, or it has no transcript asked for or made. */
    data object NoBook : TranscriptUiState

    data class Ready(
        val recording: String,
        val bookTitle: String,
        val items: List<TranscriptItem>,
        val partNumber: Int,
        val partCount: Int,
        val positionMs: Long,
        val partDurationMs: Long,
        val isPlaying: Boolean,
        /** The page moves with the phrase being spoken. Off after a scroll by hand, until "Back to the voice". */
        val following: Boolean,
        /** "Back to the voice": shown while not following and a phrase is being spoken. */
        val pill: Boolean,
        /** A move of the page to the phrase being spoken, asked for by [serial]. */
        val scrollSerial: Int,
        val menu: PhraseMenu? = null,
        /** P7, P12: where a tap moved the audio from, with Undo, for five seconds. */
        val chip: TranscriptChip? = null,
    ) : TranscriptUiState {
        /** Nothing is transcribed yet in any part. */
        val empty: Boolean get() = items.none { it is TranscriptItem.Para }
    }
}

/**
 * The transcript page: the open recording's transcript as far as it is made, part by part with
 * each part's title, paragraphs of phrases (the recogniser's tags left out), and each part not
 * wholly transcribed named as such. The phrase being spoken ([lit]) is highlighted and followed;
 * a scroll by hand stops following until "Back to the voice"; a tap on a phrase plays from it
 * with Undo (P7, P12); a long-press opens [PhraseMenu]. Follows the reader's "Follow the voice" ([followVoice]).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TranscriptViewModel(
    private val transcripts: Transcripts,
    private val books: BookRepository,
    private val player: Player,
    private val followVoice: StateFlow<Boolean>,
    /** The open recording's Position, which a tap on a phrase sets by the rules (P7) and Undo puts back (P12). */
    private val positions: PositionStore,
    private val wallClock: () -> Long = System::currentTimeMillis,
    /** Where the page's rows are made: off the main thread. */
    private val work: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {
    /** [undoFor]: the recording [undo] was made for; it is never applied to another (#156). */
    private data class Ui(val following: Boolean, val serial: Int, val menu: PhraseMenu?, val chip: TranscriptChip? = null, val undo: Undo? = null, val undoFor: String? = null)

    private val ui = MutableStateFlow(Ui(followVoice.value, 0, null))
    private var chipTimer: Job? = null

    private val recording = books.book.map { (it as? BookState.Ready)?.book }.distinctUntilChanged()

    // The page watches the transcript only while it is on the screen (and a few seconds after, through a rotation).
    // Once it has stopped, nothing of the last recording is kept to show first when it is watched again (#161).
    private val shown = SharingStarted.WhileSubscribed(SHOWN_FOR_MS, replayExpirationMillis = 0)

    private val text: StateFlow<RecordingTranscript?> = recording.flatMapLatest { b -> if (b == null) flowOf(null) else transcripts.transcript(b.librivoxId).map { t -> t?.takeIf { it.recording == b.librivoxId } } }
        .stateIn(viewModelScope, shown, null)
    private val progress = recording.flatMapLatest { b -> if (b == null) flowOf(null) else transcripts.status(b.librivoxId).map { p -> p.takeIf { it.recording == b.librivoxId } } }

    /** The open recording's transcript: never another's, while the page's flows move on from it (#161). */
    private fun textOfOpen(): RecordingTranscript? = text.value?.takeIf { t -> t.recording == (books.book.value as? BookState.Ready)?.book?.librivoxId && t.recording == rules()?.recording }

    /**
     * The phrase being spoken (P6), where recognition has heard the player's place: the one whose
     * span holds the place, or the one just before it in a gap shorter than [LIT_GAP_MS] to the
     * next phrase. In a longer silence, and after a part's last phrase, nothing is lit.
     */
    val lit: StateFlow<PhraseRef?> = combine(recording, text, player.state) { b, t, p ->
        if (t == null || t.recording != b?.librivoxId || !p.loaded) null
        else t.at(p.fileIndex, p.positionMs).takeIf { it.covered }
            ?.let { at -> at.phrase?.takeIf { at.speaking || bridged(t, it) } }
            ?.takeIf { RecogniserTags.shown(t.phrase(it)) }
    }.distinctUntilChanged().stateIn(viewModelScope, shown, null)

    /** Each part's paragraphs as last made, used again while its transcript is the same. Only [items] touches it, one change at a time. */
    private val made = HashMap<Int, Pair<PartTranscript, List<TranscriptItem.Para>>>()

    /** The page's rows and the recording they were made for. */
    private class Rows(val recording: String, val items: List<TranscriptItem>)

    private val items = combine(recording, text, progress) { b, t, p ->
        if (b == null) null
        else Rows(b.librivoxId, items(b.files.map { it.title }, t?.takeIf { it.recording == b.librivoxId }, p?.takeIf { it.recording == b.librivoxId }, made))
    }.flowOn(work)

    val state: StateFlow<TranscriptUiState> = combine(recording, items, player.state, ui, lit) { b, rows, p, u, l ->
        val list = rows?.takeIf { it.recording == b?.librivoxId }?.items
        if (b == null || list == null) {
            // Rows still being made for the recording open now (#161): loading, not the last recording's.
            if (books.book.value is BookState.Loading || (b != null && rows != null)) TranscriptUiState.Loading else TranscriptUiState.NoBook
        } else {
            val index = p.fileIndex.coerceIn(0, (b.files.size - 1).coerceAtLeast(0))
            TranscriptUiState.Ready(
                recording = b.librivoxId,
                bookTitle = b.title,
                items = list,
                partNumber = index + 1,
                partCount = b.files.size,
                positionMs = p.positionMs,
                partDurationMs = p.fileDurationsMs.getOrNull(index)?.takeIf { it > 0 } ?: b.files.getOrNull(index)?.durationMs ?: 0,
                isPlaying = p.isPlaying,
                following = u.following,
                pill = !u.following && l != null,
                scrollSerial = u.serial,
                menu = u.menu,
                chip = u.chip,
            )
        }
    }.stateIn(viewModelScope, shown, TranscriptUiState.Loading)

    init {
        // "Follow the voice" changed in the text sheet.
        viewModelScope.launch { followVoice.collect { on -> ui.update { it.copy(following = on) } } }
        // Another recording opened: the chip and the Undo of the one before go (#156).
        viewModelScope.launch {
            recording.collect { b -> ui.update { if (it.undoFor != null && it.undoFor != b?.librivoxId) it.copy(chip = null, undo = null, undoFor = null) else it } }
        }
    }

    /** The page was opened: it follows the voice (if the setting says so) and goes to the phrase being spoken. */
    fun opened() = ui.update { it.copy(following = followVoice.value, serial = it.serial + 1, menu = null) }

    /** A drag by the person: the page stops following. */
    fun scrolledByHand() = ui.update { if (it.following) it.copy(following = false) else it }

    fun backToTheVoice() = ui.update { it.copy(following = true, serial = it.serial + 1) }

    /**
     * P7: a tap on phrase [ref] plays from its start, and the page follows from there; the chip
     * offers Undo (P12) for five seconds.
     */
    fun tap(ref: PhraseRef) {
        val t = textOfOpen() ?: return
        val part = t.part(ref.part) ?: return
        if (ref.index !in part.phrases.indices) return
        val book = rules() ?: return
        val p = current(book)
        val transcript = Transcript(book.recording, ref.part, book.sha1Of(ref.part) ?: "", part.phrases.map { it.startMs }.toLongArray(), part.phrases.map { it.endMs }.toLongArray())
        val o = PositionRules.tapPhrase(p, book, transcript, ref.index, wallClock(), player.state.value.isPlaying)
        apply(o, p)
        chipTimer?.cancel()
        val from = p.audio
        ui.update {
            it.copy(following = followVoice.value || it.following, chip = TranscriptChip(from?.let { a -> a.file + 1 }, from?.ms, undo = o.undo != null), undo = o.undo, undoFor = book.recording)
        }
        chipTimer = viewModelScope.launch {
            delay(Undo.SHOWN_MS)
            ui.update { it.copy(chip = null, undo = null, undoFor = null) }
        }
    }

    /**
     * The companion's "Move my place here" for phrase [ref], not heard yet: the audio place moves
     * to the phrase's end, so that the companion, which uses the phrases that ended at or before
     * the place, has it; playback does not start (as P13's mark). Last set is audio, by reading.
     */
    fun moveHereToAsk(ref: PhraseRef) {
        val phrase = textOfOpen()?.part(ref.part)?.phrases?.getOrNull(ref.index) ?: return
        val book = rules() ?: return
        val p = current(book)
        // P7's rule, at the phrase's end rather than its start, and without playing.
        val end = Transcript(book.recording, ref.part, book.sha1Of(ref.part) ?: "", longArrayOf(phrase.endMs), longArrayOf(phrase.endMs + 1))
        val o = PositionRules.tapPhrase(p, book, end, 0, wallClock(), player.state.value.isPlaying)
        apply(o.copy(play = (o.play as? PlayCommand.PlayFrom)?.let { PlayCommand.Load(it.place) }), p)
    }

    /** P12: the chip's Undo puts the place, and playing or paused, back as they were before the tap. */
    fun undo() {
        val now = ui.value
        val u = now.undo ?: return
        val book = rules() ?: return
        chipTimer?.cancel()
        ui.update { it.copy(chip = null, undo = null, undoFor = null) }
        // Made for another recording than the one open now (#156): nothing to put back here.
        if (now.undoFor != book.recording) return
        val p = current(book)
        val o = PositionRules.undo(p, u, wallClock())
        apply(o, p)
    }

    private fun rules(): RulesBook? = books.rulesBook.value ?: (books.book.value as? BookState.Ready)?.book?.withoutTimings()

    /** The Position now: the stored one, brought to the playing position while audio plays (P4, P5). */
    private fun current(book: RulesBook): Position {
        val stored = positions.position.value ?: Position()
        val s = player.state.value
        if (!s.loaded || !s.isPlaying) return stored
        return PositionRules.listen(stored, book, s.fileIndex, s.positionMs, wallClock(), Playback(playing = true)).position
    }

    /** Does what [o] asks of the player, and stores its Position. */
    private fun apply(o: Outcome, before: Position) {
        // The seek is the rule's: its save point stores nothing over the Position stored here.
        // Play and Pause are sent whatever the state says now: the service carries commands out in
        // order, a moment later, so a Play or a Pause on its way is not in the state yet (#163).
        when (val c = o.play) {
            is PlayCommand.PlayFrom -> { player.willMoveTo(c.place); player.seekTo(c.place.file, c.place.ms); player.play() }
            is PlayCommand.Load -> { player.willMoveTo(c.place); player.seekTo(c.place.file, c.place.ms); player.pause() }
            // P12: undone back to no audio place, as it was paused.
            PlayCommand.Pause -> player.pause()
            else -> Unit
        }
        if (o.position != before) viewModelScope.launch { positions.save(o.position) }
    }

    fun longPress(ref: PhraseRef) {
        val t = textOfOpen() ?: return
        val words = runCatching { t.phrase(ref) }.getOrNull()?.let { RecogniserTags.clean(it.text) } ?: return
        ui.update { it.copy(menu = PhraseMenu(ref, words)) }
    }

    fun dismissMenu() = ui.update { it.copy(menu = null) }

    /** The menu's Play from here: the audio moves to the phrase and plays (P7). */
    fun playFrom(ref: PhraseRef) {
        dismissMenu()
        tap(ref)
    }

    fun togglePlay() = if (player.state.value.isPlaying) player.pause() else player.play()
    fun back15() = player.seekBy(-15_000)
    fun forward30() = player.seekBy(30_000)

    /** Where the player is now, for the page's follow. */
    fun playhead(): Pair<Int, Long> = player.state.value.let { it.fileIndex to it.positionMs }

    companion object {
        /**
         * P6's tolerance: a phrase stays lit through a gap to the next phrase shorter than this, so
         * the highlight does not blink between phrases; a longer gap is a silence and lights nothing.
         */
        const val LIT_GAP_MS = 1_000L

        /** How long the page's work goes on once it is no longer watched: a rotation does not start it again. */
        const val SHOWN_FOR_MS = 5_000L

        /** After [ref] ended, the next phrase of its part starts less than [LIT_GAP_MS] later. */
        private fun bridged(t: RecordingTranscript, ref: PhraseRef): Boolean {
            val phrases = t.part(ref.part)?.phrases ?: return false
            val next = phrases.getOrNull(ref.index + 1) ?: return false
            return next.startMs - phrases[ref.index].endMs < LIT_GAP_MS
        }

        /**
         * The page's rows: per part its heading, its paragraphs, and what is missing of it. With
         * [made], a part's paragraphs made before from the same part transcript are taken again
         * rather than made anew: progress alone changes only the gaps.
         */
        fun items(
            titles: List<String?>,
            t: RecordingTranscript?,
            p: TranscriptProgress?,
            made: MutableMap<Int, Pair<PartTranscript, List<TranscriptItem.Para>>>? = null,
        ): List<TranscriptItem> {
            val out = ArrayList<TranscriptItem>()
            for (part in titles.indices) {
                out += TranscriptItem.Heading(part, titles[part])
                val part0 = t?.part(part)
                if (t != null && part0 != null) {
                    val before = made?.get(part)?.takeIf { it.first === part0 }?.second
                    val paras = before ?: t.paragraphs(part).mapNotNull { para ->
                        val shown = (para.first..para.last).mapNotNull { i -> RecogniserTags.clean(part0.phrases[i].text)?.let { ShownPhrase(i, it) } }
                        if (shown.isNotEmpty()) TranscriptItem.Para(part, shown) else null
                    }
                    if (made != null && before == null) made[part] = part0 to paras
                    out += paras
                } else {
                    made?.remove(part)
                }
                val state = p?.parts?.getOrNull(part)
                val gap = when {
                    part0?.complete == true || state == PartState.Done -> null
                    state is PartState.Running -> PartGap.Making(state.percent, p.estimateMs?.let(io.github.andrepaim.libretto.transcripts.Estimate::of))
                    state is PartState.Queued && state.wait == Wait.DOWNLOAD -> PartGap.WaitsForAudio
                    state is PartState.Queued -> PartGap.Waits(state.percent, state.wait)
                    state is PartState.Partly -> PartGap.Stopped(state.percent)
                    state is PartState.Failed -> PartGap.Failed
                    state is PartState.None && state.otherAudio -> PartGap.OtherAudio
                    else -> PartGap.None
                }
                if (gap != null) out += TranscriptItem.Gap(part, gap)
            }
            return out
        }
    }
}
