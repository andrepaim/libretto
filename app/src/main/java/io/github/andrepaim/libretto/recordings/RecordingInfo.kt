package io.github.andrepaim.libretto.recordings

import io.github.andrepaim.libretto.data.AudioFile
import io.github.andrepaim.libretto.data.BookInfo
import io.github.andrepaim.libretto.data.BundledPack
import io.github.andrepaim.libretto.data.InstalledBook
import io.github.andrepaim.libretto.data.ReadAlong
import io.github.andrepaim.libretto.data.RulesBook
import libretto.core.AudioFileState
import libretto.core.LocalFile

/**
 * The app's own description of one LibriVox recording it can open: what the shelf keeps, so that
 * the recording can be shown and played without the catalog. The catalog's entries are mapped onto
 * this (the catalog's file format is its own); so is the prepared edition that comes with the build
 * ([of]).
 *
 * A recording is **prepared** when a prepared edition for it is on the phone ([prepared]; today
 * only the bundled one, found by the library's pack source through [id]): then it plays with
 * read-along, and the pack's sizes and checksums are the ones its files are checked against. Any
 * other recording is **audio only**: no text, no highlight, no companion, its place is an audio
 * place only (position-rules.md P3, P5).
 */
data class RecordingInfo(
    /** LibriVox's id: stable across catalog rebuilds, the key of every store on the phone. */
    val id: String,
    val title: String,
    val authors: List<String>,
    /** The readers LibriVox names, in order of first appearance; may be empty. */
    val readers: List<String>,
    /** The audio files in listening order. Never empty for a recording that can be played. */
    val parts: List<PartInfo>,
    /** The recording's language as the catalog names it, when known. */
    val language: String? = null,
    /** A prepared edition for this recording is on the phone: it opens with read-along. */
    val prepared: Boolean = false,
    // No catalog `work` id or `rank` is kept here: both can change between catalog rebuilds
    // (formats.md). The work a recording belongs to is looked up in the catalog when it is shown.
) {
    val durationMs: Long get() = parts.sumOf { it.durationMs }

    /** The sum of the parts' sizes, counting only those whose size is known. */
    val knownSizeBytes: Long get() = parts.sumOf { it.sizeBytes ?: 0 }

    /** Every part's address is known: what is not on the phone can stream and download. */
    val addressed: Boolean get() = parts.isNotEmpty() && parts.all { it.url.isNotBlank() }

    /** The same recording with no part's address: what a recording no longer listed is given to download from. */
    fun withoutAddresses(): RecordingInfo = copy(parts = parts.map { it.copy(url = "") })

    /** "A", "A and B", "A, B and C"; null when no author is named. */
    val author: String? get() = BundledPack.authors(authors)

    /**
     * What the screens show of an audio-only recording (as for the bundled book, `BookInfo`). A
     * size or checksum the catalog does not know is 0 or empty there; [parts] keeps them as
     * unknown.
     */
    fun bookInfo(): BookInfo = BookInfo(
        librivoxId = id,
        title = title,
        author = author,
        readers = readers,
        files = parts.map { AudioFile(it.name, it.title, it.sizeBytes ?: 0, it.sha1 ?: "", it.durationMs, it.url) },
        readAlong = ReadAlong.AUDIO_ONLY,
        chapters = emptyList(),
    )

    /**
     * The recording as the position rules see it without a timing map: a file on the phone has the
     * checksum of its bytes ([onPhone]); one that is not has the checksum the catalog gives, or none.
     */
    fun rules(onPhone: List<LocalFile?>): RulesBook =
        RulesBook(id, parts.mapIndexed { i, p -> AudioFileState(onPhone.getOrNull(i)?.sha1 ?: p.sha1, downloaded = onPhone.getOrNull(i) != null) })

    companion object {
        /**
         * The prepared recording that came with the build: its names from the pack and
         * `recording.json`, its files with the pack's sizes and checksums and the list's addresses
         * (empty when the build has no usable `recording.json`: the book still opens, and its
         * download says why it cannot start).
         */
        fun of(book: InstalledBook): RecordingInfo {
            val info = book.info
            val work = book.pack.work
            return RecordingInfo(
                id = book.recording,
                title = info.title,
                authors = work?.authors ?: listOfNotNull(info.author),
                readers = info.readers,
                parts = info.files.map { PartInfo(it.name, it.title, it.url ?: "", it.durationMs, it.sizeBytes, it.sha1) },
                prepared = true,
            )
        }
    }
}

/** One audio file of a recording, in listening order: a part, in the screens' words. */
data class PartInfo(
    /** The file's name on the archive (`..._64kb.mp3`): also its name on the phone. */
    val name: String,
    /** LibriVox's section title ("Chapter One"), when known. */
    val title: String?,
    /** Where LibriVox says the file is, before any redirect; empty when not known (it cannot be downloaded). */
    val url: String,
    /** Its length. LibriVox's playtime for an audio-only recording, the pack's measured one for a prepared one. */
    val durationMs: Long,
    /** Its size in bytes, when the catalog knows it. */
    val sizeBytes: Long? = null,
    /** The SHA-1 of its bytes, 40 lower-case hex digits, when the catalog knows it. */
    val sha1: String? = null,
)
