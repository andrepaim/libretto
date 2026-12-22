package libretto.core

/**
 * A prepared edition (docs/formats.md section 5), read and validated by [PackReader]. Immutable.
 *
 * Tables that grow with the book (blocks, sentences, sentence times) are kept as primitive
 * arrays, not as one object per row, so a long novel costs a few bytes per sentence besides its
 * text. Identifiers are the edition's (formats.md section 1): a sentence's identifier is its
 * index in the whole edition, also when the pack carries only part of the text.
 */
class Pack internal constructor(
    val format: Int,
    val version: Int,
    val tool: Tool,
    val recording: PackRecording,
    val text: PackText,
    val timing: Timing,
    val review: Review,
    /** The work the recording reads, or null in a pack built before the format named it. */
    val work: Work? = null,
)

data class Tool(val name: String, val version: String)

/** The work a pack names (formats.md section 5, `work`): LibriVox's title and the authors' names. */
data class Work(val title: String, val authors: List<String>)

/** One edition version, as the position rules name it: the text checksum and the importer version. */
data class EditionVersion(val textSha256: String, val importer: String)

data class PackRecording(val librivoxId: String, val iaIdentifier: String, val files: List<PackAudioFile>)

/** One audio file of the recording, in listening order; [index] is its place in that order. */
data class PackAudioFile(
    val index: Int,
    val name: String,
    val size: Long,
    val sha1: String,
    val durationMs: Long,
    /** The strong ETag the server sent with the bytes the timings were made from, or null. */
    val etag: String?,
)

class PackText internal constructor(
    val sourceUrl: String,
    val sourceSha256: String,
    val importer: String,
    val textSha256: String,
    val gutenbergId: Long,
    /** The number of sentences of the whole edition. */
    val sentenceCount: Int,
    /** The part of the text the recording covers, or null when the pack does not carry it. */
    val included: IncludedText?,
) {
    val edition: EditionVersion get() = EditionVersion(textSha256, importer)
}

enum class BlockKind { HEADING, PARAGRAPH, VERSE, OTHER }

/**
 * The part of the edition's text the pack carries. Offsets count UTF-16 code units from the
 * start of [text], which lies at [start] in the edition's text.
 */
class IncludedText internal constructor(
    val start: Int,
    val end: Int,
    val sha256: String,
    val text: String,
    val blocks: Blocks,
    val chapters: List<Chapter>,
    val sentences: Sentences,
    val notices: List<String>,
    val highlights: List<LiteraryHighlight> = emptyList(),
) {
    private val chapterIndex: Map<Int, Chapter> = chapters.associateBy { it.id }

    /** The text of sentence [id], or null when it is not included. */
    fun sentenceText(id: Int): String? {
        val i = sentences.indexOf(id)
        return if (i < 0) null else text.substring(sentences.start(i), sentences.end(i))
    }

    /** The innermost chapter holding sentence [id] (its block's chapter), or null. */
    fun chapterOfSentence(id: Int): Chapter? {
        val i = sentences.indexOf(id)
        if (i < 0) return null
        val b = blocks.indexOf(sentences.block(i))
        if (b < 0) return null
        return chapterIndex[blocks.chapter(b)]
    }

    fun chapter(id: Int): Chapter? = chapterIndex[id]
}

/** Rows ordered by increasing identifier; [indexOf] is a binary search, O(log n). */
abstract class IdTable internal constructor(protected val ids: IntArray) {
    val size: Int get() = ids.size
    fun id(i: Int): Int = ids[i]

    /** The row of identifier [id], or -1. */
    fun indexOf(id: Int): Int = java.util.Arrays.binarySearch(ids, id).let { if (it < 0) -1 else it }
}

class Blocks internal constructor(
    ids: IntArray,
    private val starts: IntArray,
    private val ends: IntArray,
    private val chapters: IntArray,
    private val kinds: Array<BlockKind>,
) : IdTable(ids) {
    fun start(i: Int) = starts[i]
    fun end(i: Int) = ends[i]

    /** The block's chapter identifier, or -1 for none (front matter). */
    fun chapter(i: Int) = chapters[i]
    fun kind(i: Int) = kinds[i]
}

class Sentences internal constructor(
    ids: IntArray,
    private val starts: IntArray,
    private val ends: IntArray,
    private val blockIds: IntArray,
) : IdTable(ids) {
    fun start(i: Int) = starts[i]
    fun end(i: Int) = ends[i]
    fun block(i: Int) = blockIds[i]
}

data class Chapter(val id: Int, val title: String, val start: Int, val end: Int, val level: Int)

class Timing internal constructor(
    val method: String,
    /** One entry per audio file the timing names, in the timing's order. */
    val files: List<FileTiming>,
    /** Stretches `[first, last]` of sentences no audio was paired with. */
    val unread: List<IntRange>,
)

class FileTiming internal constructor(
    val name: String,
    /** Copied from the timing file: "matched", "partly_matched", "not_matched" or "no_book_text". */
    val state: String,
    /** In time order, not overlapping. */
    val sentences: TimedSentences,
    /** Checked skips, in the order the pack gives them. */
    val skips: List<Skip>,
)

class TimedSentences internal constructor(
    private val ids: IntArray,
    private val starts: LongArray,
    private val ends: LongArray,
) {
    val size: Int get() = ids.size
    fun id(i: Int) = ids[i]
    fun start(i: Int) = starts[i]
    fun end(i: Int) = ends[i]
}

/** A checked skip: audio a person listened to and confirmed, `[startMs, endMs)`. */
data class Skip(val startMs: Long, val endMs: Long, val kind: String)

data class Review(
    val reviewed: Boolean,
    val checklist: String?,
    val reviewedAt: String?,
    val minutes: Double?,
    val problems: List<String>,
    val verdict: String?,
    val recordSha256: String?,
    val hasReviewEdits: Boolean = false,
)

/** One reason to refuse a pack: a stable [code] (shared with tools/tests/test_pack_vectors.py) and a sentence. */
data class Problem(val code: String, val message: String)

sealed class PackResult {
    class Valid(val pack: Pack) : PackResult() {
        override fun toString() = "Valid"
    }

    data class Refused(val problems: List<Problem>) : PackResult()
}
