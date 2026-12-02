package io.github.andrepaim.libretto.download

import libretto.core.Fit
import libretto.core.LocalFile
import libretto.core.Pack
import libretto.core.PackFit
import org.json.JSONException
import org.json.JSONObject

/**
 * One audio file of the recording as `recording.json` lists it (docs/formats.md, section 2): where
 * to fetch it and what the fetch tool found there. [etag] and [lastModified] are the headers the
 * server sent with those bytes.
 */
data class RemoteFile(
    val index: Int,
    val name: String,
    val url: String,
    val size: Long,
    val sha1: String,
    val etag: String?,
    val lastModified: String?,
)

/** The recording's files, in listening order, from the `recording.json` bundled beside the pack. */
data class RecordingList(val librivoxId: String, val files: List<RemoteFile>) {
    /**
     * The pack against what the list says the archive holds, before a byte is fetched: a pack for
     * another recording, or for another set of files, is refused here (proposal, section 11:
     * "a prepared edition that does not fit the audio is refused").
     */
    fun fit(pack: Pack): PackFit = Fit.recording(pack, librivoxId, files.map { LocalFile(it.sha1, it.size) })

    companion object {
        private val SHA1 = Regex("[0-9a-f]{40}")

        /** Throws [IllegalArgumentException], in words, for a list that cannot be downloaded from. */
        fun parse(text: String): RecordingList {
            val root = try {
                JSONObject(text)
            } catch (e: JSONException) {
                throw IllegalArgumentException("recording.json is not JSON: ${e.message}")
            }
            try {
                if (root.optBoolean("partial", false)) {
                    throw IllegalArgumentException("recording.json lists a partial fetch, not the whole recording")
                }
                val id = root.get("librivox_id").toString()
                val files = root.getJSONArray("files")
                require(files.length() > 0) { "recording.json lists no audio files" }
                val list = (0 until files.length()).map { i ->
                    val f = files.getJSONObject(i)
                    val name = f.getString("name")
                    val url = f.getString("url")
                    val size = f.getLong("size")
                    val sha1 = f.getString("sha1").lowercase()
                    require(name.isNotBlank()) { "file $i of recording.json has no name" }
                    require(url.startsWith("https://") || url.startsWith("http://")) { "$name has no web address" }
                    require(size > 0) { "$name has no size" }
                    require(SHA1.matches(sha1)) { "$name has no SHA-1" }
                    RemoteFile(i, name, url, size, sha1, f.text("etag"), f.text("last_modified"))
                }
                return RecordingList(id, list)
            } catch (e: JSONException) {
                throw IllegalArgumentException("recording.json is incomplete: ${e.message}")
            }
        }

        /** A JSON null or a missing key is no value, not the word "null" (as optString would give). */
        private fun JSONObject.text(key: String): String? = if (isNull(key)) null else getString(key).takeIf { it.isNotBlank() }
    }
}

/** What [AudioDownloads] downloads from: the pack and the recording's list, or why there is none. */
sealed interface RecordingSource {
    data class Ready(val pack: Pack, val list: RecordingList) : RecordingSource

    /** In words, for the book page. */
    data class Unavailable(val reason: String) : RecordingSource
}
