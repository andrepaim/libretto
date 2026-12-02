package io.github.andrepaim.libretto.download

import io.github.andrepaim.libretto.data.DownloadProblem
import io.github.andrepaim.libretto.data.InstalledBook
import io.github.andrepaim.libretto.recordings.RecordingInfo
import libretto.core.Fit
import libretto.core.JsonException
import libretto.core.JsonReader
import libretto.core.JsonValue
import libretto.core.LocalFile
import libretto.core.Pack
import libretto.core.PackFit

/**
 * One audio file of the recording as `recording.json` lists it (docs/formats.md, section 2): where
 * to fetch it and what the fetch tool found there. [etag] and [lastModified] are the headers the
 * server sent with those bytes; [sectionTitle] and [readers] are LibriVox's, for the screens.
 */
data class RemoteFile(
    val index: Int,
    val name: String,
    val url: String,
    val size: Long,
    val sha1: String,
    val etag: String?,
    val lastModified: String?,
    val sectionTitle: String? = null,
    val readers: List<String> = emptyList(),
)

/**
 * The recording's files, in listening order, from the `recording.json` bundled beside the pack.
 * Read once, by [parse], when the book is installed ([io.github.andrepaim.libretto.data.BundledPack]);
 * the download and the screens take it from the same [InstalledBook].
 */
data class RecordingList(val librivoxId: String, val files: List<RemoteFile>, val title: String? = null) {
    /**
     * The pack against what the list says the archive holds, before a byte is fetched: a pack for
     * another recording, or for another set of files, is refused here (proposal, section 11:
     * "a prepared edition that does not fit the audio is refused").
     */
    fun fit(pack: Pack): PackFit = Fit.recording(pack, librivoxId, files.map { LocalFile(it.sha1, it.size) })

    companion object {
        private val SHA1 = Regex("[0-9a-f]{40}")

        /**
         * Throws [IllegalArgumentException], in words, for a list that cannot be downloaded from.
         * Read with core's JSON reader, as the pack is: one parser for every bundled file.
         */
        fun parse(text: String): RecordingList {
            val root = try {
                JsonReader.fromString(text).let { r -> r.readValue().also { r.endDocument() } }
            } catch (e: JsonException) {
                throw IllegalArgumentException("recording.json is not JSON: ${e.message}")
            }
            if (root !is JsonValue.Obj) throw IllegalArgumentException("recording.json is not a JSON object")
            if ((root["partial"] as? JsonValue.Bool)?.value == true) {
                throw IllegalArgumentException("recording.json lists a partial fetch, not the whole recording")
            }
            val id = when (val v = root["librivox_id"]) {
                is JsonValue.Num -> if (v.isInt) v.long.toString() else null
                is JsonValue.Str -> v.value.takeIf { it.isNotBlank() }
                else -> null
            } ?: throw IllegalArgumentException("recording.json is incomplete: it has no librivox_id")
            val files = (root["files"] as? JsonValue.Arr)?.items
                ?: throw IllegalArgumentException("recording.json is incomplete: it has no list of files")
            require(files.isNotEmpty()) { "recording.json lists no audio files" }
            val list = files.mapIndexed { i, item ->
                val f = item as? JsonValue.Obj ?: throw IllegalArgumentException("file $i of recording.json is not an object")
                val name = f["name"].text() ?: throw IllegalArgumentException("file $i of recording.json has no name")
                val url = f["url"].text()
                require(url != null && (url.startsWith("https://") || url.startsWith("http://"))) { "$name has no web address" }
                val size = (f["size"] as? JsonValue.Num)?.takeIf { it.isInt }?.long
                require(size != null && size > 0) { "$name has no size" }
                val sha1 = f["sha1"].text()?.lowercase()
                require(sha1 != null && SHA1.matches(sha1)) { "$name has no SHA-1" }
                RemoteFile(
                    i, name, url, size, sha1, f["etag"].text(), f["last_modified"].text(),
                    sectionTitle = f["section_title"].text(),
                    readers = (f["readers"] as? JsonValue.Arr)?.items?.mapNotNull { it.text() } ?: emptyList(),
                )
            }
            return RecordingList(id, list, root["title"].text())
        }

        /** A JSON null, a missing key or a blank string is no value. */
        private fun JsonValue?.text(): String? = (this as? JsonValue.Str)?.value?.takeIf { it.isNotBlank() }
    }
}

/** What [AudioDownloads] downloads: one recording's files and what they are checked against, or why there is none. */
sealed interface RecordingSource {
    data class Ready(val target: DownloadTarget) : RecordingSource {
        /** A prepared recording: the pack, with the addresses of the recording's list. */
        constructor(pack: Pack, list: RecordingList) : this(DownloadTarget.prepared(pack, list))
    }

    /** Why the book's audio cannot be downloaded at all; the screens word it. */
    data class Unavailable(val problem: DownloadProblem) : RecordingSource

    companion object {
        /**
         * The download's source from the one installed book (the same validated pack and list the
         * screens use), or why there is none: no book, or no usable `recording.json` beside it.
         */
        fun of(book: InstalledBook?): RecordingSource {
            if (book == null) return Unavailable(DownloadProblem.NoBook)
            val list = book.list ?: return Unavailable(DownloadProblem.NoList(book.listProblem))
            return Ready(book.pack, list)
        }

        /** The download's source for [info]: fitted to [pack] when the recording is prepared. */
        fun of(info: RecordingInfo, pack: Pack? = null): RecordingSource = Ready(DownloadTarget.of(info, pack))
    }
}
