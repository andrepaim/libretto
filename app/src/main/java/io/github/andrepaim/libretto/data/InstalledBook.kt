package io.github.andrepaim.libretto.data

import libretto.core.AudioFileState
import libretto.core.EditionText
import libretto.core.Fit
import libretto.core.LocalFile
import libretto.core.Pack
import libretto.core.PackFit
import libretto.core.Timeline
import io.github.andrepaim.libretto.download.RecordingList

/** core's [libretto.core.Book] under the name the app uses for it: the context the position rules decide in. */
typealias RulesBook = libretto.core.Book

/**
 * The one installed book: the prepared edition that came with the build, read and validated by
 * core's `PackReader`, with everything the rest of the app needs of it. Immutable; built once,
 * off the main thread, by [BundledPack].
 *
 * For the download: [files] lists the recording's audio files in listening order, each with the
 * address LibriVox gives (from the bundled `recording.json`), its size and the SHA-1 the timings
 * were made from; [list] is that `recording.json` as read once at install, which the download
 * fits the pack to before any request (or [listProblem] says why there is none). A file counts as linked (position-rules.md, "Linked file") only once the bytes on
 * the phone have that checksum; [fit] and [linked] say which do, given what is on the phone.
 *
 * For playback and the rules: [rules] is core's [RulesBook] for what is on the phone now, which
 * every `PositionRules` call takes.
 */
class InstalledBook(
    /** The validated pack. */
    val pack: Pack,
    /** The pack's timing lookups. */
    val timeline: Timeline,
    /** The pack's text, or null when the pack does not include it. */
    val edition: EditionText?,
    /** What the screens show: title, author, readers, the files with their addresses, chapters. */
    val info: BookInfo,
    /** The bundled `recording.json`, read and checked; null when the build has none or it cannot be used. */
    val list: RecordingList? = null,
    /** Why [list] is null, in the parser's words; null when there was no `recording.json` at all. */
    val listProblem: String? = null,
    /** Digest of the APK asset, when this copy came from the build. */
    val bundledSha256: String? = null,
) {
    /** The LibriVox id, as core has it. */
    val recording: String get() = pack.recording.librivoxId
    val title: String get() = info.title
    val author: String? get() = info.author

    /** The same book under the name the shelf keeps for it (the catalog's, once it has said). */
    fun titled(name: String): InstalledBook =
        if (name.isBlank() || name == info.title) this else InstalledBook(pack, timeline, edition, info.copy(title = name), list, listProblem, bundledSha256)

    /** The recording's audio files in listening order: name, URL (or null), size, SHA-1, duration. */
    val files: List<AudioFile> get() = info.files

    /**
     * The pack against the files on the phone: [onPhone] in listening order, the checked digest of
     * each downloaded file (`Checksums.Sink` while it is written), or null where none is there yet.
     */
    fun fit(onPhone: List<LocalFile?>): PackFit = Fit.recording(pack, recording, onPhone.padded())

    /** The indexes of the linked files, given what is on the phone. */
    fun linked(onPhone: List<LocalFile?>): Set<Int> = fit(onPhone).linked

    /** The book as the position rules see it, given what is on the phone. */
    fun rules(onPhone: List<LocalFile?>): RulesBook {
        val local = onPhone.padded()
        // A file not on the phone is streamed: its checksum is the one the recording lists.
        return RulesBook(
            recording,
            files.indices.map { i -> AudioFileState(sha1 = local[i]?.sha1 ?: streamSha1(i), downloaded = local[i] != null) },
            timeline,
            edition,
        )
    }

    /**
     * The checksum of part [index] as it is streamed: the one the bundled `recording.json` lists for
     * the file of that name, which may be other bytes than the pack's (the archive replaced the file
     * after the pack was made); the pack's when the list has none for it.
     */
    fun streamSha1(index: Int): String {
        val f = files[index]
        return list?.files?.firstOrNull { it.name == f.name }?.sha1 ?: f.sha1
    }

    private fun List<LocalFile?>.padded(): List<LocalFile?> = List(files.size) { getOrNull(it) }
}
