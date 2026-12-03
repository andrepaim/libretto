package io.github.andrepaim.libretto.data

import libretto.core.AudioFileState

/**
 * What the screens show of the one book. Called `BookInfo` so that `Book` stays the name of
 * core's [libretto.core.Book], the context the position rules decide in (see [RulesBook]).
 *
 * For the bundled book it comes from the validated pack (docs/formats.md section 5) and, when the
 * build bundled it, the recording's `recording.json` (section 2); [InstalledBook] holds it with the
 * pack itself.
 */
data class BookInfo(
    /** The LibriVox id as core has it ([libretto.core.PackRecording.librivoxId]). */
    val librivoxId: String,
    /** The pack's `work.title`; for an older pack without one, the best the text and recording.json offer. */
    val title: String,
    /** The pack's `work.authors`, joined ("A and B"); for an older pack, from the source's closing notice. */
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

    /**
     * The book as the position rules see it when there is no installed pack to give a timing map
     * (a fake, in tests): every file streamed, none linked.
     */
    fun withoutTimings(): RulesBook = RulesBook(librivoxId, files.map { AudioFileState(it.sha1, downloaded = false) })
}

/** One file of the recording, in listening order: a part, in the screens' words. */
data class AudioFile(
    val name: String,
    /** LibriVox's section title ("Chapter One"), when the recording came with the pack. */
    val title: String?,
    val sizeBytes: Long,
    /** The SHA-1 the pack's timings were made from (`recording.files[].sha1`). */
    val sha1: String,
    val durationMs: Long,
    /** Where LibriVox says the file is (recording.json's `url`, before any redirect); null without recording.json. */
    val url: String? = null,
)

data class ChapterTitle(val title: String, val level: Int)

/** The recording's label on the book page (design/README.md, "Book page"). */
enum class ReadAlong {
    /** The pack was checked by a person and accepted (`review.reviewed`). Every bundled pack the app installs is. */
    READY,

    /** A pack built for inspection only. The app refuses to install one (core's `not_reviewed`); kept for the label. */
    NOT_CHECKED,

    /** No prepared edition for this recording: it plays as audio only, with no text and no companion. */
    AUDIO_ONLY,
}

sealed interface BookState {
    data object Loading : BookState

    /** The build was made without a prepared edition. */
    data object NoBook : BookState

    /** A prepared edition came with the build but cannot be installed; [reason] says why, in words. */
    data class Unreadable(val reason: String) : BookState

    /**
     * [book] is what the screens show; [installed] is the validated pack behind it, null only for
     * a book made up in a test.
     */
    data class Ready(val book: BookInfo, val installed: InstalledBook? = null) : BookState

    /** This book under [name] (a recording's one name, kept on the shelf); anything but [Ready] as it is. */
    fun titled(name: String): BookState =
        if (this !is Ready || name.isBlank() || name == book.title) this else Ready(book.copy(title = name), installed?.titled(name))
}
