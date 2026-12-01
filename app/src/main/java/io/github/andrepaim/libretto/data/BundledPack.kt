package io.github.andrepaim.libretto.data

import android.content.res.AssetManager
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.FileNotFoundException

/** The files in the app's `pack/` assets folder, where the build's `bundlePack` step puts them. */
interface PackFiles {
    fun list(): List<String>
    fun read(name: String): String?
}

class AssetPackFiles(private val assets: AssetManager, private val folder: String = BundledPack.FOLDER) : PackFiles {
    override fun list(): List<String> = assets.list(folder)?.toList() ?: emptyList()
    override fun read(name: String): String? = try {
        assets.open("$folder/$name").bufferedReader(Charsets.UTF_8).use { it.readText() }
    } catch (_: FileNotFoundException) {
        null
    }
}

/**
 * Finds the prepared edition that came with the build and reads the little the screens need:
 * title, author, readers, the audio files and whether the pack was checked. It does not validate
 * the pack; the `core` module does that before anything plays or is lit.
 */
object BundledPack {
    const val FOLDER = "pack"
    const val SUFFIX = ".edition-pack.json"
    const val RECORDING = "recording.json"

    fun load(files: PackFiles): BookState {
        val packs = files.list().filter { it.endsWith(SUFFIX) }.sorted()
        if (packs.isEmpty()) return BookState.NoBook
        if (packs.size > 1) return BookState.Unreadable("The build holds ${packs.size} prepared editions (${packs.joinToString()}); it should hold one.")
        val name = packs.single()
        return try {
            val pack = JSONObject(files.read(name) ?: return BookState.Unreadable("$name could not be opened."))
            val recording = files.read(RECORDING)?.let { runCatching { JSONObject(it) }.getOrNull() }
            BookState.Ready(read(pack, recording))
        } catch (e: JSONException) {
            BookState.Unreadable("$name is not a prepared edition: ${e.message}")
        } catch (e: UnreadablePack) {
            BookState.Unreadable("$name: ${e.message}")
        }
    }

    private class UnreadablePack(message: String) : Exception(message)

    private fun read(pack: JSONObject, recording: JSONObject?): Book {
        val format = pack.getInt("format")
        if (format != 1) throw UnreadablePack("format $format is not one this app reads")
        val rec = pack.getJSONObject("recording")
        val id = rec.getLong("librivox_id")
        val sections = recording?.optJSONArray("files")?.objects()?.associateBy { it.optString("name") } ?: emptyMap()
        val files = rec.getJSONArray("files").objects().map { f ->
            val name = f.getString("name")
            AudioFile(
                name = name,
                title = sections[name]?.optString("section_title")?.takeIf { it.isNotBlank() },
                sizeBytes = f.getLong("size"),
                sha1 = f.getString("sha1"),
                durationMs = f.getLong("duration_ms"),
            )
        }
        if (files.isEmpty()) throw UnreadablePack("it lists no audio files")
        val readers = rec.getJSONArray("files").objects()
            .flatMap { sections[it.getString("name")]?.optJSONArray("readers")?.strings() ?: emptyList() }
            .distinct()
        val text = pack.getJSONObject("text")
        val chapters = text.optJSONArray("chapters")?.objects()?.map { ChapterTitle(it.getString("title"), it.getInt("level")) } ?: emptyList()
        val review = pack.getJSONObject("review")
        return Book(
            librivoxId = id,
            title = ownTitle(text) ?: recording?.optString("title")?.takeIf { it.isNotBlank() } ?: "LibriVox recording $id",
            author = text.optJSONArray("notices")?.strings()?.firstNotNullOfOrNull { notice -> AUTHOR.find(notice)?.groupValues?.get(1)?.trim() },
            readers = readers,
            files = files,
            readAlong = if (review.optBoolean("reviewed", false)) ReadAlong.READY else ReadAlong.NOT_CHECKED,
            chapters = chapters,
        )
    }

    /** "End of the Project Gutenberg EBook of Short Stories, by Fiodor Dostoievski". */
    private val AUTHOR = Regex("""EBook of .+?, by (.+?)\s*$""", RegexOption.IGNORE_CASE)

    /**
     * The text's own title: the one top-level chapter of the included text, when it spans all of
     * it, as a story inside a collection does (*The Crocodile* in Gutenberg 40745).
     */
    private fun ownTitle(text: JSONObject): String? {
        if (!text.optBoolean("included", false)) return null
        val chapters = text.optJSONArray("chapters")?.objects() ?: return null
        val top = chapters.filter { it.optInt("level") == 1 }
        val length = text.optLong("end") - text.optLong("start")
        val only = top.singleOrNull() ?: return null
        if (only.optLong("start") != 0L || only.optLong("end") != length) return null
        return titleCase(only.getString("title")).takeIf { it.isNotBlank() }
    }

    private val SMALL = setOf("a", "an", "and", "as", "at", "but", "by", "for", "from", "in", "into", "nor", "of", "on", "or", "the", "to", "with")

    /** A title set in capitals, in title case; one in mixed case is left as the edition spells it. */
    fun titleCase(title: String): String {
        if (title.any { it.isLowerCase() }) return title
        var first = true
        return title.split(' ').joinToString(" ") { word ->
            val lower = word.lowercase()
            val out = if (!first && lower in SMALL) lower else lower.replaceFirstChar { it.titlecase() }
            if (word.isNotEmpty()) first = false
            out
        }
    }

    private fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }
    private fun JSONArray.strings(): List<String> = (0 until length()).map { getString(it) }
}
