package io.github.andrepaim.libretto.data

/**
 * The one book of this build: what the screens show of the prepared edition that came with it.
 * Read from the pack (docs/formats.md, section 5) and, when the build bundled it, the recording's
 * `recording.json` (section 2). The timings and the text itself are not here: reading and
 * validating a pack in full is the `core` module's work.
 */
data class Book(
    val librivoxId: Long,
    val title: String,
    /** From the source's closing notice ("…EBook of X, by Y"); a pack names no author of its own. */
    val author: String?,
    /** The readers LibriVox names on the files, in order of first appearance; empty without recording.json. */
    val readers: List<String>,
    val files: List<AudioFile>,
    val readAlong: ReadAlong,
    /** The included text's chapters, in order, as titled in the edition. */
    val chapters: List<ChapterTitle>,
) {
    val durationMs: Long get() = files.sumOf { it.durationMs }
    val sizeBytes: Long get() = files.sumOf { it.sizeBytes }
}

/** One file of the recording, in listening order: a part, in the screens' words. */
data class AudioFile(
    val name: String,
    /** LibriVox's section title ("Chapter One"), when the recording came with the pack. */
    val title: String?,
    val sizeBytes: Long,
    val sha1: String,
    val durationMs: Long,
)

data class ChapterTitle(val title: String, val level: Int)

/** The recording's label on the book page (design/README.md, "Book page"). */
enum class ReadAlong {
    /** The pack was checked by a person and accepted (`review.reviewed`). */
    READY,

    /** A pack built for inspection only. The real reader will refuse it; the label says so. */
    NOT_CHECKED,
}

sealed interface BookState {
    data object Loading : BookState

    /** The build was made without a prepared edition. */
    data object NoBook : BookState

    /** A prepared edition came with the build but cannot be read; [reason] says why, in words. */
    data class Unreadable(val reason: String) : BookState

    data class Ready(val book: Book) : BookState
}
