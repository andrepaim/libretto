package io.github.andrepaim.libretto.recordings

import io.github.andrepaim.libretto.download.AudioStore
import libretto.core.PositionCodec
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Moves the files of alpha 2, which kept one book, into alpha 3's per-recording layout, in the
 * app's `files/` folder, before anything reads them:
 *
 * - `position.json` becomes `places/<id>.json`, as it is (a damaged one too, so that it is set
 *   aside where it is now read);
 * - `companion/recaps.json` and `companion/conversation.json` move to `companion/<id>/`;
 *   `companion/reports.jsonl` stays: the reports are kept for the installation.
 *
 * `<id>` is the recording the stored place names, else [bundled], the recording that came with
 * the build. Nothing else moves, because alpha 3 reads it where alpha 2 wrote it: the audio in
 * `audio/<id>/` (the same names, and its record of checked files), `settings.properties`,
 * `download-answers.properties`, the ChatGPT connection (`chatgpt.properties` and the encrypted
 * tokens in the app's preferences). Each move is one rename; a file already in alpha 3's place is
 * never overwritten, and running this again changes nothing. The place moves last, so that a run
 * stopped part-way still finds the recording it names when it runs again.
 */
object Alpha2Migration {
    const val OLD_POSITION = "position.json"
    const val PLACES = "places"
    const val COMPANION = "companion"
    private val COMPANION_FILES = listOf("recaps.json", "conversation.json")

    /** What was moved: [recording] is the recording the files went to, or null when there was nothing to move. */
    data class Moved(val recording: String?, val files: List<String>)

    fun run(files: File, bundled: String?): Moved {
        val old = File(files, OLD_POSITION)
        val oldCompanion = COMPANION_FILES.map { File(files, "$COMPANION/$it") }.filter { it.exists() }
        if (!old.exists() && oldCompanion.isEmpty()) return Moved(null, emptyList())
        val named = if (old.isFile) runCatching { (PositionCodec.decode(old.readText()) as? PositionCodec.Decoded.Ok)?.position?.recording }.getOrNull() else null
        val id = named ?: bundled ?: return Moved(null, emptyList())
        val moved = ArrayList<String>()
        // The place last: until it has moved it still names the recording, so a run stopped part-way
        // (a kill) sends what is left to the same recording when it runs again.
        for (f in oldCompanion) {
            if (move(f, File(files, "$COMPANION/${AudioStore.safe(id)}/${f.name}"))) moved += "$COMPANION/${f.name}"
        }
        if (old.isFile && move(old, FilePositionStores.fileOf(File(files, PLACES), id))) moved += OLD_POSITION
        return Moved(id.takeIf { moved.isNotEmpty() }, moved)
    }

    private fun move(from: File, to: File): Boolean {
        if (to.exists()) return false
        to.parentFile?.mkdirs()
        Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE)
        return true
    }
}
