package libretto.core

/**
 * The stored text form of a [Position]: compact JSON with a version field, `"libretto_position": 1`.
 * Every field is always written (null where empty), maps are written in a fixed order, so the
 * same Position always gives the same text.
 *
 * [decode] is all or nothing: a value of another version, or with any field missing, of the wrong
 * kind or out of range, is refused with a reason, never half read, and it never throws.
 */
object PositionCodec {
    const val VERSION = 1
    private const val KEY = "libretto_position"

    enum class Reason { NOT_JSON, NOT_A_POSITION, UNKNOWN_VERSION, DAMAGED }

    sealed class Decoded {
        data class Ok(val position: Position) : Decoded()
        data class Refused(val reason: Reason, val message: String) : Decoded()
    }

    // --- writing -----------------------------------------------------------------------------

    fun encode(p: Position): String {
        val w = JsonWriter()
        w.beginObject()
        w.name(KEY).value(VERSION)
        w.name("recording").value(p.recording)
        w.name("audio"); audio(w, p.audio)
        w.name("text"); text(w, p.text)
        w.name("last_set")
        val l = p.lastSet
        if (l == null) w.nullValue() else {
            w.beginObject().name("which").value(l.which.name.lowercase()).name("by").value(l.by.name.lowercase()).name("at").value(l.at).endObject()
        }
        w.name("changed_at"); p.changedAt?.let { w.value(it) } ?: w.nullValue()
        w.name("memory").beginArray()
        for (key in p.memory.keys.sorted()) audio(w, p.memory[key])
        w.endArray()
        w.name("views").beginArray()
        for ((key, view) in p.views.entries.sortedBy { viewOrder(it.key) }) {
            w.beginObject()
            when (key) {
                is ViewKey.Edition -> { w.name("edition"); edition(w, key.edition) }
                is ViewKey.Transcript -> w.name("transcript").beginObject()
                    .name("recording").value(key.recording).name("file").value(key.file).name("sha1").value(key.sha1).endObject()
            }
            w.name("sentence").value(view.sentence).name("at").value(view.at)
            w.endObject()
        }
        w.endArray()
        w.name("lost_text"); text(w, p.lostText)
        w.endObject()
        return w.toString()
    }

    private fun viewOrder(k: ViewKey) = when (k) {
        is ViewKey.Edition -> "0 ${k.edition.textSha256} ${k.edition.importer}"
        is ViewKey.Transcript -> "1 ${k.recording} ${k.file.toString().padStart(10, '0')} ${k.sha1}"
    }

    private fun audio(w: JsonWriter, a: AudioPlace?) {
        if (a == null) { w.nullValue(); return }
        w.beginObject().name("recording").value(a.recording).name("file").value(a.file).name("sha1").value(a.sha1).name("ms").value(a.ms).endObject()
    }

    private fun edition(w: JsonWriter, e: EditionVersion) {
        w.beginObject().name("text_sha256").value(e.textSha256).name("importer").value(e.importer).endObject()
    }

    private fun text(w: JsonWriter, t: TextPlace?) {
        if (t == null) { w.nullValue(); return }
        w.beginObject()
        w.name("edition"); edition(w, t.edition)
        w.name("sentence").value(t.sentence)
        w.name("quote").beginObject().name("before").value(t.quote.before).name("opening").value(t.quote.opening).name("after").value(t.quote.after).endObject()
        w.name("chapter")
        val c = t.chapter
        if (c == null) w.nullValue() else {
            w.beginObject().name("title").value(c.title).name("level")
            c.level?.let { w.value(it) } ?: w.nullValue()
            w.name("number"); c.number?.let { w.value(it) } ?: w.nullValue()
            w.endObject()
        }
        w.endObject()
    }

    // --- reading -----------------------------------------------------------------------------

    private class Damaged(message: String) : Exception(message)

    fun decode(s: String): Decoded {
        val value = try {
            JsonReader.fromString(s).let { r -> r.readValue().also { r.endDocument() } }
        } catch (e: JsonException) {
            return Decoded.Refused(Reason.NOT_JSON, "The stored position is not valid JSON (${e.message}).")
        }
        val o = value as? JsonValue.Obj ?: return Decoded.Refused(Reason.NOT_A_POSITION, "The stored value is not a position.")
        val version = o[KEY] ?: return Decoded.Refused(Reason.NOT_A_POSITION, "The stored value has no `$KEY` version, so it is not a position.")
        if (version.intOrNull() != VERSION.toLong()) {
            return Decoded.Refused(Reason.UNKNOWN_VERSION, "The stored position is version ${repr(version)}; this app reads version $VERSION.")
        }
        return try {
            Decoded.Ok(position(o))
        } catch (e: Damaged) {
            Decoded.Refused(Reason.DAMAGED, "The stored position is damaged: ${e.message}.")
        }
    }

    private fun JsonValue.Obj.field(name: String): JsonValue = fields[name] ?: throw Damaged("`$name` is missing")

    private fun JsonValue.Obj.obj(name: String): JsonValue.Obj? = when (val v = field(name)) {
        JsonValue.Null -> null
        is JsonValue.Obj -> v
        else -> throw Damaged("`$name` is not an object")
    }

    private fun JsonValue.Obj.str(name: String): String = field(name).str() ?: throw Damaged("`$name` is not a string")

    private fun JsonValue.Obj.strOrNull(name: String): String? = when (val v = field(name)) {
        JsonValue.Null -> null
        is JsonValue.Str -> v.value
        else -> throw Damaged("`$name` is not a string")
    }

    private fun JsonValue.Obj.long(name: String, min: Long = 0): Long {
        val v = field(name).intOrNull() ?: throw Damaged("`$name` is not a whole number")
        if (v < min) throw Damaged("`$name` is $v, below $min")
        return v
    }

    private fun JsonValue.Obj.longOrNull(name: String): Long? = if (field(name) == JsonValue.Null) null else long(name, Long.MIN_VALUE + 1)

    private fun JsonValue.Obj.int(name: String): Int {
        val v = long(name)
        if (v > Int.MAX_VALUE) throw Damaged("`$name` is too large")
        return v.toInt()
    }

    private fun JsonValue.Obj.list(name: String): List<JsonValue> = (field(name) as? JsonValue.Arr)?.items ?: throw Damaged("`$name` is not a list")

    private val HEX40 = Regex("[0-9a-f]{40}")
    private val HEX64 = Regex("[0-9a-f]{64}")

    private fun sha1(o: JsonValue.Obj): String = o.str("sha1").also { if (!HEX40.matches(it)) throw Damaged("a `sha1` is not 40 lower-case hex digits") }

    /** An audio place's checksum: 40 hex digits, or empty when the file's checksum was not known ([AudioPlace]). */
    private fun placeSha1(o: JsonValue.Obj): String = o.str("sha1").also {
        if (it.isNotEmpty() && !HEX40.matches(it)) throw Damaged("a `sha1` is neither empty nor 40 lower-case hex digits")
    }

    private fun audio(o: JsonValue.Obj?): AudioPlace? = o?.let { AudioPlace(it.str("recording"), it.int("file"), placeSha1(it), it.long("ms")) }

    private fun edition(o: JsonValue.Obj?): EditionVersion {
        o ?: throw Damaged("an `edition` is null")
        val sha = o.str("text_sha256")
        if (!HEX64.matches(sha)) throw Damaged("a `text_sha256` is not 64 lower-case hex digits")
        return EditionVersion(sha, o.str("importer"))
    }

    private fun text(o: JsonValue.Obj?): TextPlace? = o?.let {
        val q = it.obj("quote") ?: throw Damaged("a `quote` is null")
        val c = it.obj("chapter")
        TextPlace(
            edition(it.obj("edition")), it.int("sentence"),
            Quote(q.str("before"), q.str("opening"), q.str("after")),
            c?.let { ch ->
                ChapterRef(
                    ch.str("title"),
                    ch.longOrNull("level")?.let { l -> if (l < Int.MIN_VALUE || l > Int.MAX_VALUE) throw Damaged("a chapter `level` is too large") else l.toInt() },
                    // Absent in a place stored before chapters had numbers: read as none.
                    if ("number" !in ch.fields || ch.fields["number"] == JsonValue.Null) null else ch.int("number"),
                )
            },
        )
    }

    private inline fun <reified T : Enum<T>> enumOf(o: JsonValue.Obj, name: String): T {
        val s = o.str(name)
        return enumValues<T>().firstOrNull { it.name.lowercase() == s } ?: throw Damaged("`$name` is '$s', not one of ${enumValues<T>().joinToString { it.name.lowercase() }}")
    }

    private fun position(o: JsonValue.Obj): Position {
        val lastSet = o.obj("last_set")?.let { LastSet(enumOf(it, "which"), enumOf(it, "by"), it.long("at", Long.MIN_VALUE + 1)) }
        val memory = LinkedHashMap<String, AudioPlace>()
        for (item in o.list("memory")) {
            val a = audio(item as? JsonValue.Obj ?: throw Damaged("a `memory` entry is not an object"))!!
            if (memory.put(a.recording, a) != null) throw Damaged("recording ${a.recording} is remembered twice")
        }
        val views = LinkedHashMap<ViewKey, ViewPlace>()
        for (item in o.list("views")) {
            val v = item as? JsonValue.Obj ?: throw Damaged("a `views` entry is not an object")
            val key: ViewKey = when {
                "edition" in v.fields && "transcript" !in v.fields -> ViewKey.Edition(edition(v.obj("edition")))
                "transcript" in v.fields && "edition" !in v.fields -> {
                    val t = v.obj("transcript") ?: throw Damaged("a `transcript` is null")
                    ViewKey.Transcript(t.str("recording"), t.int("file"), sha1(t))
                }
                else -> throw Damaged("a `views` entry names neither one edition nor one transcript")
            }
            if (views.put(key, ViewPlace(v.int("sentence"), v.long("at", Long.MIN_VALUE + 1))) != null) throw Damaged("a view place is stored twice")
        }
        return Position(
            recording = o.strOrNull("recording"),
            audio = audio(o.obj("audio")),
            text = text(o.obj("text")),
            lastSet = lastSet,
            changedAt = o.longOrNull("changed_at"),
            memory = memory,
            views = views,
            lostText = text(o.obj("lost_text")),
        )
    }
}
