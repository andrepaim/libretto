package libretto.core

/**
 * The values docs/position-rules.md stores, one Position per work. Immutable: every event of
 * [PositionRules] returns a new one, which the caller stores. Times ([LastSet.at], [ViewPlace.at],
 * [Position.changedAt]) are whatever clock the caller passes, in milliseconds; the rules only
 * compare them.
 */
data class Position(
    /**
     * The current recording. Not in the rules' table, which keeps the recording inside the audio
     * place; it is needed because after switching to a recording with no timings (P32) there is
     * a current recording and no audio place until the person chooses.
     */
    val recording: String? = null,
    val audio: AudioPlace? = null,
    val text: TextPlace? = null,
    val lastSet: LastSet? = null,
    /**
     * When the audio place or the text place last changed, for P14 ("if no place has changed
     * since the view place was saved"). [LastSet.at] is not enough: a place can change without
     * being set (P26, P27, P28).
     */
    val changedAt: Long? = null,
    /** Recording memory: for every other recording of the work played before, its last audio place. */
    val memory: Map<String, AudioPlace> = emptyMap(),
    /** View place per edition and per transcript; a view setting that never decides where Play starts. */
    val views: Map<ViewKey, ViewPlace> = emptyMap(),
    /** P27 case 5: the text place that could not be found in the updated edition, kept for the screen. */
    val lostText: TextPlace? = null,
)

/**
 * The exact audio place: a file of a recording (its index in listening order), the checksum of
 * that file, milliseconds. [sha1] is empty when the checksum was not known when the place was
 * set: a file streamed from an address the catalog gives no checksum for. Such a place is never
 * taken for a changed file (P24), since nothing shows that it changed.
 */
data class AudioPlace(val recording: String, val file: Int, val sha1: String, val ms: Long)

/** The quote kept with a text place: the sentence's first twelve words, with the twelve before and after them. */
data class Quote(val before: String, val opening: String, val after: String)

/**
 * A chapter as a text place remembers it, so that P27 step 4 can look for it in an edition that
 * replaces this one, and the screens can name it. Not in the rules' table; see the report.
 * [number] is the chapter's position in its edition's list of chapters (the edition's and the
 * pack's chapter `id`), which tells apart chapters of one title; null for a place stored before
 * chapters had numbers.
 */
data class ChapterRef(val title: String, val level: Int?, val number: Int? = null)

data class TextPlace(val edition: EditionVersion, val sentence: Int, val quote: Quote, val chapter: ChapterRef?)

enum class Which { AUDIO, TEXT }

enum class SetBy { LISTENING, READING, SWITCHING, UPDATE }

data class LastSet(val which: Which, val by: SetBy, val at: Long)

sealed class ViewKey {
    data class Edition(val edition: EditionVersion) : ViewKey()
    data class Transcript(val recording: String, val file: Int, val sha1: String) : ViewKey()
}

/** The sentence (or transcript phrase) at the reading line when the reader was left, and when. */
data class ViewPlace(val sentence: Int, val at: Long)

// --- what the app knows when an event happens ------------------------------------------------

/** One audio file of the current recording as the phone has it. */
data class AudioFileState(
    /** The checksum of the file now available: the downloaded file's, or the one the catalog lists for a stream. */
    val sha1: String?,
    /** Whether [sha1] is of a file downloaded to the phone (only downloaded files can be linked). */
    val downloaded: Boolean,
)

/**
 * The current recording, its files and, when installed and validated, its timing map for
 * [edition]: the context every event is decided in. The caller builds it from what it has.
 */
class Book(
    val recording: String,
    val files: List<AudioFileState>,
    val timeline: Timeline? = null,
    /** The edition being read, or null when the book has no text on the phone. */
    val edition: EditionText? = null,
) {
    /** The timing map, if it is for this recording and for the edition being read. */
    val map: Timeline? = timeline?.takeIf { it.recording == recording && (edition == null || edition.version == it.edition) }

    /** A linked file: of the current recording, with a timing map, downloaded, with the map's checksum. */
    fun linked(file: Int): Boolean {
        val m = map ?: return false
        val f = files.getOrNull(file) ?: return false
        return file < m.fileCount && f.downloaded && f.sha1 == m.sha1Of(file) && m.hasTiming(file)
    }

    fun sha1Of(file: Int): String? = files.getOrNull(file)?.sha1
}

/** A transcript of one audio file, made from bytes with checksum [sha1]: phrases in time order. */
class Transcript(val recording: String, val file: Int, val sha1: String, private val starts: LongArray, private val ends: LongArray) {
    val size get() = starts.size
    fun start(i: Int) = starts[i]

    /** The phrase whose span holds [ms], or null. O(log n). */
    fun phraseAt(ms: Long): Int? {
        var lo = 0
        var hi = starts.size - 1
        var found = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (starts[mid] <= ms) { found = mid; lo = mid + 1 } else hi = mid - 1
        }
        return if (found >= 0 && ms < ends[found]) found else null
    }
}

// --- what an event asks of the app ---------------------------------------------------------

/** What the player must do. */
sealed class PlayCommand {
    /** Start playing from [place]. */
    data class PlayFrom(val place: AudioPlace) : PlayCommand()

    /** Be at [place], paused. */
    data class Load(val place: AudioPlace) : PlayCommand()

    /** Jump over a checked skip to [to] and keep playing (P20). */
    data class SkipTo(val to: AudioPlace, val skip: Skip) : PlayCommand()

    /** Move from the stream to the checked download at the same millisecond, without a gap (P22). */
    data class ToDownloadedFile(val place: AudioPlace) : PlayCommand()

    /** Be paused, with no place to be at (P12: Undo back to a Position with no audio place). */
    object Pause : PlayCommand() { override fun toString() = "Pause" }
}

enum class Follow { ON, OFF }

/** A message for the screen, as data; the app words it. */
sealed class Notice {
    /** P10: "Moved from …" with Undo; the place before the tap. */
    data class Moved(val fromAudio: AudioPlace?, val fromText: TextPlace?) : Notice()

    /** P17: the passage is not in the recording; playing from [playingFrom]. */
    data class NotInRecording(val playingFrom: Int) : Notice()

    /** P18: the recording ends before this passage; [lastReadAloud] is for "Play the last part read aloud". */
    data class RecordingEndsBefore(val lastReadAloud: Int?) : Notice()

    /** P20: "Skipped the LibriVox notice (0:18) · Play it". */
    data class Skipped(val file: Int, val skip: Skip) : Notice()

    /** P21: read-along starts when [file] has downloaded; the reader opens at [firstSentence]. */
    data class WaitingForDownload(val file: Int, val firstSentence: Int?) : Notice()

    /** P22: "Read-along is on". */
    object ReadAlongOn : Notice() { override fun toString() = "ReadAlongOn" }

    /** P23: this part changed since its read-along was made; it plays without read-along. */
    data class PartChanged(val file: Int) : Notice()

    /** P24: the file changed; it starts again from its beginning, or from the place in the text. */
    data class FileChanged(val fromText: Boolean) : Notice()

    /** P25: the recording changed. */
    data class RecordingChanged(val fromText: Boolean) : Notice()

    /** P27 case 4: the place is now the start of [chapter]. */
    data class EditionUpdatedToChapter(val chapter: ChapterRef) : Notice()

    /** P27 case 5: the place could not be found; it was [was]. */
    data class EditionUpdatedPlaceLost(val was: TextPlace) : Notice()

    /** P28: the overwritten place, offered once ("You had also read up to …" / "listened up to …"). */
    data class AlsoHad(val readUpTo: TextPlace?, val listenedUpTo: AudioPlace?) : Notice()

    /**
     * P32: the section chooser; [readingPlace] for reference, [continueFrom] when the recording
     * was played before. [placeNotFound]: P35 could not carry the text place into the
     * recording's edition (the note of P27 case 5).
     */
    data class ChooseSection(val readingPlace: TextPlace?, val continueFrom: AudioPlace?, val placeNotFound: Boolean = false) : Notice()

    /** P31/P34: where the recording will start. */
    data class WillStartAt(val text: TextPlace?, val audio: AudioPlace?) : Notice()

    /** P6: the transcript is of other bytes. */
    object NoTranscript : Notice() { override fun toString() = "NoTranscript" }
}

/** What Undo restores (P12): the places and last set just before the action, and whether it was playing. */
data class Undo(
    val audio: AudioPlace?,
    val text: TextPlace?,
    val lastSet: LastSet?,
    val changedAt: Long?,
    val wasPlaying: Boolean,
    val offeredAt: Long,
) {
    fun expired(now: Long) = now - offeredAt > SHOWN_MS

    companion object {
        const val SHOWN_MS = 5_000L
    }
}

/** Why the Position should be saved now (P4). */
enum class SaveReason { PAUSE, SEEK, FILE_CHANGED, ELAPSED, BACKGROUND, EXPLICIT }

/** The result of one event: the new Position, and what the app must do about it. */
data class Outcome(
    val position: Position,
    val play: PlayCommand? = null,
    val follow: Follow? = null,
    val notice: Notice? = null,
    val undo: Undo? = null,
    val save: SaveReason? = null,
    /** P11: a tap with no timings shows or hides the reader's controls. */
    val toggleControls: Boolean = false,
    /** P20 "Play it": the skip being played on purpose, not applied again until another file plays. */
    val replaying: SkipRef? = null,
    /** P3, P30: Play opens the section chooser. */
    val openSectionChooser: Boolean = false,
)

data class SkipRef(val recording: String, val file: Int, val startMs: Long)

/** The player's state the events need. */
data class Playback(
    val playing: Boolean,
    /** The setting "Skip checked LibriVox notices" (P20), on by default. */
    val skipsOn: Boolean = true,
    /** The skip the person chose to play (P20 "Play it"), from the last [Outcome.replaying]. */
    val replaying: SkipRef? = null,
)

// --- what the screens show -----------------------------------------------------------------

enum class ResumeButton { RESUME, CONTINUE_LISTENING, CONTINUE_READING }

/** The place shown to resume (P1 to P3), with the buttons the Continue card offers. */
sealed class ResumeView {
    abstract val main: ResumeButton?
    abstract val second: ResumeButton?

    /** P1: one place, both converted into each other. */
    data class One(val audio: AudioPlace, val text: TextPlace) : ResumeView() {
        override val main get() = ResumeButton.RESUME
        override val second: ResumeButton? get() = null
    }

    /** P2: two places that cannot be converted; [leader] is the one set last and is shown first. */
    data class Two(val leader: Which, val audio: AudioPlace, val text: TextPlace) : ResumeView() {
        override val main get() = if (leader == Which.AUDIO) ResumeButton.CONTINUE_LISTENING else ResumeButton.CONTINUE_READING
        override val second get() = if (leader == Which.AUDIO) ResumeButton.CONTINUE_READING else ResumeButton.CONTINUE_LISTENING
    }

    /** P3: only an audio place. */
    data class OnlyAudio(val audio: AudioPlace) : ResumeView() {
        override val main get() = ResumeButton.CONTINUE_LISTENING
        override val second: ResumeButton? get() = null
    }

    /** P3: only a text place; [playOpensChooser] when there is no timing map to start the audio at it. */
    data class OnlyText(val text: TextPlace, val playOpensChooser: Boolean) : ResumeView() {
        override val main get() = ResumeButton.CONTINUE_READING
        override val second: ResumeButton? get() = null
    }

    /** P3: neither. The book is not on the Continue shelf; the reader says "No place yet". */
    object Nothing : ResumeView() {
        override val main: ResumeButton? get() = null
        override val second: ResumeButton? get() = null
        override fun toString() = "Nothing"
    }
}

/** Where the reader opens (P14), and what it offers there. */
data class ReaderTarget(
    val sentence: Int?,
    /** P8/P14: the "Back to your place" pill, when the reader opens away from the text place. */
    val backToPlace: Boolean,
    /** P14: "Move my place here" while paused. */
    val offerMoveHere: Boolean,
)

/** P8: the pill above the controls when the place is off screen. */
enum class Pill { BACK_TO_THE_VOICE, BACK_TO_YOUR_PLACE }

/** The AI companion's limit (P36). */
sealed class CompanionLimit {
    data class Text(val place: TextPlace, val otherAudio: AudioPlace?) : CompanionLimit()
    data class TranscriptUpTo(val place: AudioPlace, val otherText: TextPlace?) : CompanionLimit()
    object Off : CompanionLimit() { override fun toString() = "Off" }
}

/** What the reader lights at the playing position (P4, P5, P19). */
sealed class Lit {
    data class Sentence(val id: Int) : Lit()
    data class Between(val gap: Gap) : Lit()
    object Nothing : Lit() { override fun toString() = "Nothing" }
}
