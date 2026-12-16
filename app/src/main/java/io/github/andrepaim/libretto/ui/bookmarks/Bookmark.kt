package io.github.andrepaim.libretto.ui.bookmarks

import io.github.andrepaim.libretto.data.RulesBook
import io.github.andrepaim.libretto.download.AudioStore
import libretto.core.AudioPlace
import libretto.core.EditionVersion
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.util.UUID

/** Keep the exact listening time separately from the start of the corresponding sentence. */
data class BookmarkTarget(
    val recording: String,
    val audio: AudioPlace?,
    val sentence: Int?,
    val edition: EditionVersion?,
) {
    init {
        require(audio != null || sentence != null)
        require(audio == null || (audio.recording == recording && audio.file >= 0 && audio.ms >= 0))
        require((sentence == null) == (edition == null))
    }

    companion object {
        fun listening(rules: RulesBook, file: Int, ms: Long): BookmarkTarget? {
            if (ms < 0 || file !in rules.files.indices) return null
            val place = AudioPlace(rules.recording, file, rules.sha1Of(file).orEmpty(), ms)
            val text = rules.edition
            val sentence = if (text != null && rules.linked(file)) rules.map?.litAt(file, ms)?.takeIf(text::contains) else null
            return BookmarkTarget(rules.recording, place, sentence, sentence?.let { text?.version })
        }

        fun reading(rules: RulesBook, sentence: Int): BookmarkTarget? {
            val text = rules.edition?.takeIf { it.contains(sentence) } ?: return null
            val audio = rules.map?.timeOf(sentence)?.takeIf { rules.linked(it.file) }?.let {
                AudioPlace(rules.recording, it.file, rules.sha1Of(it.file).orEmpty(), it.startMs)
            }
            return BookmarkTarget(rules.recording, audio, sentence, text.version)
        }
    }

    /** A later download can link an audio-only or text-only bookmark. Never reuse an ID in a different edition. */
    internal fun resolve(rules: RulesBook): BookmarkTarget? {
        if (rules.recording != recording) return null
        val listening = audio?.takeIf { it.sha1.isEmpty() || it.sha1 == rules.sha1Of(it.file) }
            ?.let { listening(rules, it.file, it.ms) }
        val reading = sentence?.takeIf { edition == rules.edition?.version }?.let { reading(rules, it) }
        return when {
            reading == null -> listening
            listening == null -> reading
            else -> reading.copy(audio = listening.audio)
        }
    }
}

internal data class Bookmark(
    val id: String = UUID.randomUUID().toString(),
    val target: BookmarkTarget,
    val note: String,
)

/** One private file per recording. All operations run off the UI thread. A sheet recreated
 * during a write must see the previous edit, so reload under the same lock before changing it. */
internal class BookmarkStore(private val dir: File, private val recording: String) {
    private val file = File(dir, AudioStore.safe(recording) + ".json")
    private companion object { val lock = Any() }

    fun load(): List<Bookmark> = synchronized(lock) {
        if (Files.notExists(file.toPath())) return@synchronized emptyList()
        val root = JSONObject(file.readText())
        require(root.getInt("version") == 1 && root.getString("recording") == recording)
        val rows = root.getJSONArray("bookmarks")
        List(rows.length()) { i ->
            val row = rows.getJSONObject(i)
            val audio = row.optJSONObject("audio")?.let {
                AudioPlace(recording, it.getInt("file"), it.getString("sha1"), it.getLong("ms"))
            }
            val text = row.optJSONObject("text")
            val version = text?.let { EditionVersion(it.getString("sha256"), it.getString("importer")) }
            Bookmark(row.getString("id"), BookmarkTarget(recording, audio, text?.getInt("sentence"), version), row.getString("note"))
        }
    }

    fun save(mark: Bookmark) = update { marks ->
        require(mark.target.recording == recording)
        if (marks.any { it.id == mark.id }) marks.map { if (it.id == mark.id) mark else it } else listOf(mark) + marks
    }

    fun remove(id: String) = update { marks -> marks.filterNot { it.id == id } }

    private fun update(change: (List<Bookmark>) -> List<Bookmark>): List<Bookmark> = synchronized(lock) {
        val marks = change(load())
        val rows = JSONArray()
        for (mark in marks) {
            val row = JSONObject().put("id", mark.id).put("note", mark.note)
            mark.target.audio?.let {
                row.put("audio", JSONObject().put("file", it.file).put("ms", it.ms).put("sha1", it.sha1))
            }
            mark.target.edition?.let {
                row.put("text", JSONObject().put("sentence", mark.target.sentence).put("sha256", it.textSha256).put("importer", it.importer))
            }
            rows.put(row)
        }
        val root = JSONObject().put("version", 1).put("recording", recording).put("bookmarks", rows)
        dir.mkdirs()
        val temp = File.createTempFile("bookmark-", ".tmp", dir)
        try {
            temp.writeText(root.toString())
            Files.move(temp.toPath(), file.toPath(), ATOMIC_MOVE)
        } finally {
            temp.delete()
        }
        marks
    }
}
