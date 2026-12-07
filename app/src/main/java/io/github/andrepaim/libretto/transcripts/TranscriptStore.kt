package io.github.andrepaim.libretto.transcripts

import io.github.andrepaim.libretto.download.AudioStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import libretto.core.transcript.PartTranscript
import libretto.core.transcript.TranscriptJson
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.ConcurrentHashMap

/**
 * The transcripts kept on the phone (docs/formats.md section 17), in [root]: per recording a
 * folder `<librivox id>/`, per part a file `part-<NNN>.json` in core's [TranscriptJson] form.
 *
 * - A recording's files are read on [io] the first time it is asked for, and kept in memory.
 * - A file that cannot be used (not UTF-8, damaged, of another version, or of another recording
 *   or part than its name says) is left out: [report] is told and the file is moved aside to
 *   `<name>.refused`, so the next write starts afresh. Nothing here throws for a bad file.
 * - A file that cannot be read at all (an I/O error, tried twice) is left where it is and is
 *   [unreadable]: it is never written over, and the next [load] tries it again. When the folder
 *   cannot be listed, the whole recording is unreadable in the same way.
 * - Each write goes to `<name>.tmp`, is synced to the disk and renamed over the old file in one
 *   step: a killed app leaves the old file or the new one, never half of one. A write that fails
 *   (no room) throws [IOException] and changes nothing, on the disk or in memory.
 *
 * Deleting a recording's audio does not touch its transcripts; only [remove] does.
 */
class TranscriptStore(
    val root: File,
    private val io: CoroutineDispatcher,
    private val report: (String) -> Unit = {},
) {
    private class Slot {
        val lock = Mutex()
        val parts = MutableStateFlow<Map<Int, PartTranscript>?>(null)

        /** What could not be read, for the screens to follow (issue #92). */
        val unread = MutableStateFlow(Unread())

        /** Parts whose file is there but could not be read. */
        var unreadable: Set<Int>
            get() = unread.value.parts
            set(v) { unread.value = unread.value.copy(parts = v) }

        /** The folder could not be listed: every part is taken as unreadable. */
        var unlisted: Boolean
            get() = unread.value.all
            set(v) { unread.value = unread.value.copy(all = v) }
    }

    /** What of a recording could not be read when last tried: [parts], or every part ([all]: its folder could not be listed). */
    data class Unread(val parts: Set<Int> = emptySet(), val all: Boolean = false) {
        operator fun contains(part: Int): Boolean = all || part in parts
    }

    private class Read(val parts: Map<Int, PartTranscript>, val unreadable: Set<Int>, val unlisted: Boolean = false)

    private val slots = ConcurrentHashMap<String, Slot>()

    private fun slot(recording: String) = slots.getOrPut(recording) { Slot() }

    fun dir(recording: String): File = File(root, AudioStore.safe(recording))

    fun file(recording: String, part: Int): File = File(dir(recording), name(part))

    /**
     * Recording [recording]'s transcripts, by part, read on first use. While some could not be
     * read, each call reads those again (only those), and the whole folder when it could not be listed.
     */
    suspend fun load(recording: String): Map<Int, PartTranscript> {
        val s = slot(recording)
        s.parts.value?.takeIf { s.unreadable.isEmpty() && !s.unlisted }?.let { return it }
        return s.lock.withLock { loadLocked(recording, s, retry = true) }
    }

    /**
     * What is known of [recording], read first when nothing is. With [retry], the parts that could
     * not be read are read again; a write does not ask that, so a part that cannot be read does not
     * make every checkpoint of its siblings read the recording again (issue #97).
     */
    private suspend fun loadLocked(recording: String, s: Slot, retry: Boolean): Map<Int, PartTranscript> {
        val known = s.parts.value
        if (known != null && !s.unlisted) {
            if (!retry || s.unreadable.isEmpty()) return known
            val again = withContext(io) { readParts(recording, s.unreadable) }
            val parts = again.parts + known
            s.unreadable = again.unreadable
            s.parts.value = parts
            return parts
        }
        val read = withContext(io) { readAll(recording) }
        // Parts written since (none can be, while one is unreadable) are kept over what was read.
        val parts = read.parts + (known ?: emptyMap())
        s.unreadable = read.unreadable
        s.unlisted = read.unlisted
        s.parts.value = parts
        return parts
    }

    /** Recording [recording]'s transcripts as last read or written, without waiting; null when not read yet. */
    fun cached(recording: String): Map<Int, PartTranscript>? = slots[recording]?.parts?.value

    /**
     * The parts of [recording] whose file is on the phone but could not be read when last tried;
     * see [isUnreadable] for a folder that could not be listed. Nothing is written over
     * them, and the next [load] tries them again.
     */
    fun unreadable(recording: String): Set<Int> = slots[recording]?.unreadable ?: emptySet()

    /** What of [recording] could not be read when last tried, now and after every change. */
    fun unread(recording: String): StateFlow<Unread> = slot(recording).unread

    /** Whether part [part] of [recording] could not be read when last tried. */
    fun isUnreadable(recording: String, part: Int): Boolean = slots[recording]?.let { it.unlisted || part in it.unreadable } ?: false

    /** Part [part]'s transcript, or null. */
    suspend fun get(recording: String, part: Int): PartTranscript? = load(recording)[part]

    /** Recording [recording]'s transcripts in part order, now and after every change. */
    fun observe(recording: String): Flow<List<PartTranscript>> = flow {
        load(recording)
        emitAll(slot(recording).parts.filterNotNull().map { m -> m.toSortedMap().values.toList() })
    }

    /**
     * Keeps [t], replacing what its part had, when [still] holds at the moment of writing (under
     * the recording's lock, so a [remove] cannot cross it). Returns whether it was written.
     * Throws [IOException] when the file cannot be written.
     */
    suspend fun write(t: PartTranscript, still: () -> Boolean = { true }): Boolean {
        val s = slot(t.recording)
        return s.lock.withLock {
            val before = loadLocked(t.recording, s, retry = false)
            if (!still()) return@withLock false
            if (s.unlisted || t.part in s.unreadable) return@withLock false
            val text = TranscriptJson.encode(t)
            withContext(io) { writeAtomically(file(t.recording, t.part), text) }
            s.parts.value = before + (t.part to t)
            true
        }
    }

    /** Removes every transcript of [recording]. */
    suspend fun remove(recording: String) {
        val s = slot(recording)
        s.lock.withLock {
            withContext(io) {
                val dir = dir(recording)
                dir.deleteRecursively()
                if (dir.exists()) report("Some of the transcript of $recording could not be removed.")
            }
            s.unreadable = emptySet()
            s.unlisted = false
            s.parts.value = emptyMap()
        }
    }

    private fun readAll(recording: String): Read {
        val dir = dir(recording)
        if (!dir.exists()) return Read(emptyMap(), emptySet())
        val listed = dir.list()
        if (listed == null) {
            report("The transcripts of $recording could not be listed; they are tried again later.")
            return Read(emptyMap(), emptySet(), unlisted = true)
        }
        val out = HashMap<Int, PartTranscript>()
        val unreadable = HashSet<Int>()
        for (name in listed.filter { PART.matches(it) }.sorted()) {
            readPart(recording, File(dir, name), PART.matchEntire(name)!!.groupValues[1].toInt(), out, unreadable)
        }
        return Read(out, unreadable)
    }

    /** Parts [parts] of [recording] only, read again (their files may have gone meanwhile). */
    private fun readParts(recording: String, parts: Set<Int>): Read {
        val out = HashMap<Int, PartTranscript>()
        val unreadable = HashSet<Int>()
        for (part in parts.sorted()) readPart(recording, file(recording, part), part, out, unreadable)
        return Read(out, unreadable)
    }

    /** Reads part [part]'s file [f] into [out], or into [unreadable] when it cannot be read; sets a bad file aside. */
    private fun readPart(recording: String, f: File, part: Int, out: MutableMap<Int, PartTranscript>, unreadable: MutableSet<Int>) {
        // What the entry is, with an error when it cannot be looked at: File.isFile would say
        // "not a file" then, and a made part would be taken as absent and written over (issue #86).
        val regular = try {
            Files.readAttributes(f.toPath(), BasicFileAttributes::class.java).isRegularFile
        } catch (e: NoSuchFileException) {
            false
        } catch (e: IOException) {
            report("The transcript ${f.name} of $recording could not be looked at (${e.message}); it is kept and tried again later.")
            unreadable += part
            return
        }
        if (!regular) return
        val why: String = try {
            val bytes = try {
                f.readBytes()
            } catch (e: IOException) {
                f.readBytes() // once more: the error may have passed
            }
            val text = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString()
            when (val d = TranscriptJson.decode(text)) {
                is TranscriptJson.Decoded.Refused -> d.message.removeSuffix(".")
                is TranscriptJson.Decoded.Ok -> {
                    val t = d.transcript
                    if (t.recording == recording && t.part == part) {
                        out[part] = t
                        return
                    }
                    "it belongs to part ${t.part} of ${t.recording}"
                }
            }
        } catch (e: CharacterCodingException) {
            "it is not UTF-8 text"
        } catch (e: IOException) {
            report("The transcript ${f.name} of $recording could not be read (${e.message}); it is kept and tried again later.")
            unreadable += part
            return
        }
        setAside(f, recording, why)
    }

    private fun setAside(f: File, recording: String, why: String) {
        val aside = File(f.parentFile, f.name + ".refused")
        val kept = try {
            Files.move(f.toPath(), aside.toPath(), StandardCopyOption.REPLACE_EXISTING)
            " It is kept as ${aside.name}."
        } catch (e: IOException) {
            ""
        }
        report("The transcript ${f.name} of $recording could not be used: $why.$kept")
    }

    companion object {
        private val PART = Regex("part-(\\d{3,9})\\.json")

        fun name(part: Int): String = "part-" + part.toString().padStart(3, '0') + ".json"

        /** Writes [text] to [file] through a synced temporary file renamed over it. */
        fun writeAtomically(file: File, text: String) {
            val parent = file.parentFile!!
            if (!parent.isDirectory && !parent.mkdirs()) throw IOException("$parent cannot be made")
            val tmp = File(parent, file.name + ".tmp")
            try {
                FileOutputStream(tmp).use { out ->
                    out.write(text.toByteArray(Charsets.UTF_8))
                    out.fd.sync()
                }
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (e: IOException) {
                tmp.delete()
                throw e
            }
        }
    }
}
