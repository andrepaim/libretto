package io.github.andrepaim.libretto.recordings

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import libretto.core.JsonException
import libretto.core.JsonReader
import libretto.core.JsonValue
import libretto.core.JsonWriter
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** One recording on the person's shelf, with what the shelf needs to show and play it without the catalog. */
data class StoredRecording(
    val recording: RecordingInfo,
    /** When it was put on the shelf, in milliseconds since 1970. */
    val addedAt: Long,
    /** When it last played, or null when it never has. */
    val lastPlayedAt: Long? = null,
    /** When the person finished it (playback reached its end, or they said so); null while it is not finished. */
    val finishedAt: Long? = null,
) {
    val id: String get() = recording.id
    val finished: Boolean get() = finishedAt != null
}

/** The person's recordings, in the order they were added, and the one open in the player. */
data class Shelf(val entries: List<StoredRecording> = emptyList(), val open: String? = null) {
    operator fun get(id: String): StoredRecording? = entries.firstOrNull { it.id == id }

    /** [entry] in place of the one with its id, or added at the end. */
    fun with(entry: StoredRecording): Shelf =
        if (get(entry.id) == null) copy(entries = entries + entry) else copy(entries = entries.map { if (it.id == entry.id) entry else it })
}

/** Where the shelf is kept. One per installation. */
interface ShelfStore {
    /** The stored shelf; empty until [loaded]. */
    val shelf: StateFlow<Shelf>
    val loaded: StateFlow<Boolean>

    /** Changes the shelf at once and stores it; never on the caller's thread. Changes are applied in order. */
    suspend fun update(change: (Shelf) -> Shelf)
}

class InMemoryShelfStore(initial: Shelf = Shelf()) : ShelfStore {
    private val _shelf = MutableStateFlow(initial)
    override val shelf: StateFlow<Shelf> = _shelf.asStateFlow()
    override val loaded: StateFlow<Boolean> = MutableStateFlow(true).asStateFlow()

    override suspend fun update(change: (Shelf) -> Shelf) {
        synchronized(this) { _shelf.value = change(_shelf.value) }
    }
}

/**
 * The shelf in one file, [ShelfCodec]'s form, as FilePositionStore keeps the place: read once on
 * [io] (after [before], which the library uses to move alpha 2's files into place), written to
 * `<name>.tmp`, flushed and renamed over the old file in one step. A missing file is an empty
 * shelf. A file that cannot be used is moved aside to `<name>.refused`, [report] is told, and the
 * shelf starts empty. A file that cannot be read (an I/O error), or that cannot be moved aside,
 * is never written over: the shelf stays not [loaded], changes wait, and it is read again, every
 * [retryMs] at first, then less often.
 */
class FileShelfStore(
    private val file: File,
    private val io: CoroutineDispatcher,
    scope: CoroutineScope,
    private val report: (String) -> Unit,
    before: suspend () -> Unit = {},
    private val retryMs: Long = 1_000,
) : ShelfStore {
    private val _shelf = MutableStateFlow(Shelf())
    override val shelf: StateFlow<Shelf> = _shelf.asStateFlow()
    private val _loaded = MutableStateFlow(false)
    override val loaded: StateFlow<Boolean> = _loaded.asStateFlow()
    private val lock = Mutex()
    private val tmp get() = File(file.parentFile, file.name + ".tmp")

    /** What reading the file came to: a shelf, or an I/O error that may pass. */
    private class Unreadable(val message: String?)

    init {
        scope.launch {
            withContext(io) {
                try {
                    before()
                } catch (e: Exception) {
                    report("Moving the files of an earlier version failed: ${e.message}")
                }
            }
            var wait = retryMs
            var told = false
            while (true) {
                when (val r = lock.withLock { withContext(io) { read() } }) {
                    is Shelf -> {
                        _shelf.value = r
                        _loaded.value = true
                        if (told) report("The shelf could be read again.")
                        return@launch
                    }
                    is Unreadable -> {
                        if (!told) report("The shelf could not be read (${r.message}); it is kept as it is and read again.")
                        told = true
                        delay(wait)
                        wait = (wait * 2).coerceAtMost(MAX_RETRY_MS)
                    }
                }
            }
        }
    }

    /** Changes wait for the shelf to have been read: one that could not be read is never written over. */
    override suspend fun update(change: (Shelf) -> Shelf) {
        loaded.first { it }
        lock.withLock {
            val next = synchronized(this) { change(_shelf.value).also { _shelf.value = it } }
            withContext(io) {
                try {
                    write(next)
                } catch (e: IOException) {
                    report("The shelf could not be saved (${e.message}); it is kept until the app closes.")
                }
            }
        }
    }

    /** The stored shelf ([Shelf]), or [Unreadable]. */
    private fun read(): Any {
        if (!file.exists()) return Shelf()
        val text = try {
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(file.readBytes())).toString()
        } catch (e: CharacterCodingException) {
            return refuse("it is not UTF-8 text")
        } catch (e: IOException) {
            return Unreadable(e.message)
        }
        return when (val d = ShelfCodec.decode(text)) {
            is ShelfCodec.Decoded.Ok -> d.shelf
            is ShelfCodec.Decoded.Refused -> refuse(d.message)
        }
    }

    /** Sets a shelf that cannot be used aside; one that cannot be moved aside is [Unreadable], and kept as it is. */
    private fun refuse(why: String): Any {
        try {
            Files.move(file.toPath(), File(file.parentFile, file.name + ".refused").toPath(), StandardCopyOption.REPLACE_EXISTING)
        } catch (e: IOException) {
            return Unreadable("it could not be used: $why; and it could not be moved aside: ${e.message}")
        }
        report("The stored shelf could not be used: $why. It is kept as ${file.name}.refused.")
        return Shelf()
    }

    private fun write(shelf: Shelf) {
        file.parentFile?.mkdirs()
        FileOutputStream(tmp).use { out ->
            out.write(ShelfCodec.encode(shelf).toByteArray(Charsets.UTF_8))
            out.fd.sync()
        }
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    private companion object {
        /** The longest wait between two reads of a shelf that could not be read. */
        const val MAX_RETRY_MS = 30_000L
    }
}

/**
 * The stored form of the shelf: compact JSON, `{"libretto_shelf": 1, "open": id or null,
 * "recordings": [...]}`, every field always written, so the same shelf always gives the same text.
 * Read all or nothing: anything missing, of the wrong kind or of another version is refused with a
 * reason, never half read.
 */
object ShelfCodec {
    const val VERSION = 1
    private const val KEY = "libretto_shelf"

    sealed class Decoded {
        data class Ok(val shelf: Shelf) : Decoded()
        data class Refused(val message: String) : Decoded()
    }

    fun encode(shelf: Shelf): String {
        val w = JsonWriter().beginObject().name(KEY).value(VERSION).name("open").value(shelf.open).name("recordings").beginArray()
        for (e in shelf.entries) {
            val r = e.recording
            w.beginObject()
                .name("id").value(r.id).name("title").value(r.title)
                .name("authors").beginArray().also { a -> r.authors.forEach { a.value(it) } }.endArray()
                .name("readers").beginArray().also { a -> r.readers.forEach { a.value(it) } }.endArray()
                .name("language").value(r.language).name("prepared").value(r.prepared)
                .name("parts").beginArray()
            for (p in r.parts) {
                w.beginObject().name("name").value(p.name).name("title").value(p.title).name("url").value(p.url)
                    .name("duration_ms").value(p.durationMs)
                w.name("size"); p.sizeBytes?.let { w.value(it) } ?: w.nullValue()
                w.name("sha1").value(p.sha1).endObject()
            }
            w.endArray().name("added_at").value(e.addedAt)
            w.name("last_played_at"); e.lastPlayedAt?.let { w.value(it) } ?: w.nullValue()
            w.name("finished_at"); e.finishedAt?.let { w.value(it) } ?: w.nullValue()
            w.endObject()
        }
        return w.endArray().endObject().toString()
    }

    private class Damaged(message: String) : Exception(message)

    fun decode(text: String): Decoded {
        val root = try {
            JsonReader.fromString(text).let { r -> r.readValue().also { r.endDocument() } }
        } catch (e: JsonException) {
            return Decoded.Refused("it is not JSON (${e.message})")
        }
        val o = root as? JsonValue.Obj ?: return Decoded.Refused("it is not a shelf")
        val v = o[KEY] as? JsonValue.Num ?: return Decoded.Refused("it has no `$KEY` version")
        if (!v.isInt || v.long != VERSION.toLong()) return Decoded.Refused("it is version ${v.long}; this app reads version $VERSION")
        return try {
            val open = o.strOrNull("open")
            val entries = o.list("recordings").map { entry(it as? JsonValue.Obj ?: throw Damaged("a recording is not an object")) }
            if (entries.map { it.id }.toSet().size != entries.size) throw Damaged("a recording is on it twice")
            Decoded.Ok(Shelf(entries, open))
        } catch (e: Damaged) {
            Decoded.Refused("it is damaged: ${e.message}")
        }
    }

    private fun entry(o: JsonValue.Obj): StoredRecording {
        val parts = o.list("parts").map {
            val p = it as? JsonValue.Obj ?: throw Damaged("a part is not an object")
            PartInfo(p.str("name"), p.strOrNull("title"), p.str("url"), p.long("duration_ms"), p.longOrNull("size"), p.strOrNull("sha1"))
        }
        val recording = RecordingInfo(
            id = o.str("id"), title = o.str("title"), authors = o.strings("authors"), readers = o.strings("readers"), parts = parts,
            language = o.strOrNull("language"), prepared = (o.field("prepared") as? JsonValue.Bool ?: throw Damaged("`prepared` is not true or false")).value,
        )
        return StoredRecording(recording, o.long("added_at"), o.longOrNull("last_played_at"), o.longOrNull("finished_at"))
    }

    private fun JsonValue.Obj.field(name: String): JsonValue = fields[name] ?: throw Damaged("`$name` is missing")
    private fun JsonValue.Obj.str(name: String): String = (field(name) as? JsonValue.Str)?.value ?: throw Damaged("`$name` is not a string")
    private fun JsonValue.Obj.strOrNull(name: String): String? = when (val v = field(name)) {
        JsonValue.Null -> null
        is JsonValue.Str -> v.value
        else -> throw Damaged("`$name` is not a string")
    }
    private fun JsonValue.Obj.long(name: String): Long = (field(name) as? JsonValue.Num)?.takeIf { it.isInt && it.long >= 0 }?.long
        ?: throw Damaged("`$name` is not a whole number")
    private fun JsonValue.Obj.longOrNull(name: String): Long? = if (field(name) == JsonValue.Null) null else long(name)
    private fun JsonValue.Obj.list(name: String): List<JsonValue> = (field(name) as? JsonValue.Arr)?.items ?: throw Damaged("`$name` is not a list")
    private fun JsonValue.Obj.strings(name: String): List<String> = list(name).map { (it as? JsonValue.Str)?.value ?: throw Damaged("`$name` holds something other than a string") }
}
