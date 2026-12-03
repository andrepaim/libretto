package libretto.core.transcript

import libretto.core.JsonException
import libretto.core.JsonReader
import libretto.core.JsonValue
import libretto.core.JsonWriter

/** Why a stored transcript file, or the queue's file, was not read. */
enum class TranscriptReason { NOT_JSON, WRONG_KIND, UNKNOWN_VERSION, DAMAGED }

/**
 * The file of one part's transcript (docs/formats.md section 17): compact JSON whose first key,
 * `libretto_transcript`, is the version; phrases as `[start_ms, end_ms, text]`. [decode] is all or
 * nothing and never throws: a file that breaks any rule is refused with a reason.
 */
object TranscriptJson {
    const val VERSION = 1
    private const val KEY = "libretto_transcript"

    sealed class Decoded {
        data class Ok(val transcript: PartTranscript) : Decoded()
        data class Refused(val reason: TranscriptReason, val message: String) : Decoded()
    }

    fun encode(t: PartTranscript): String {
        val w = JsonWriter().beginObject().name(KEY).value(VERSION)
            .name("recording").value(t.recording)
            .name("part").value(t.part)
            .name("name").value(t.partName)
        w.name("audio").beginObject()
        w.name("size"); t.audio.sizeBytes?.let { w.value(it) } ?: w.nullValue()
        w.name("sha1").value(t.audio.sha1)
        w.endObject()
        w.name("duration_ms"); t.durationMs?.let { w.value(it) } ?: w.nullValue()
        w.name("model").beginObject().name("name").value(t.model.name).name("sha256").value(t.model.sha256).endObject()
        w.name("language").value(t.language).name("detected").value(t.detected)
        w.name("through_ms").value(t.throughMs).name("complete").value(t.complete)
        w.name("phrases").beginArray()
        for (p in t.phrases) w.beginArray().value(p.startMs).value(p.endMs).value(p.text).endArray()
        return w.endArray().endObject().toString()
    }

    fun decode(s: String): Decoded = when (val o = Fields.open(s, KEY, VERSION)) {
        is Fields.Opened.Refused -> Decoded.Refused(o.reason, o.message)
        is Fields.Opened.Ok -> try {
            with(Fields) {
                val f = o.fields
                val audio = f.obj("audio")
                val model = f.obj("model")
                val phrases = f.list("phrases").mapIndexed { i, v ->
                    val a = (v as? JsonValue.Arr)?.items ?: damaged("phrase $i is not a list")
                    if (a.size != 3) damaged("phrase $i does not have three items")
                    val start = (a[0] as? JsonValue.Num)?.takeIf { it.isInt }?.long ?: damaged("phrase $i's start is not a whole number")
                    val end = (a[1] as? JsonValue.Num)?.takeIf { it.isInt }?.long ?: damaged("phrase $i's end is not a whole number")
                    val text = (a[2] as? JsonValue.Str)?.value ?: damaged("phrase $i's text is not a string")
                    Phrase(start, end, text)
                }
                val t = try {
                    PartTranscript(
                        recording = f.str("recording"),
                        part = f.int("part"),
                        partName = f.str("name"),
                        audio = AudioIdentity(audio.longOrNull("size"), audio.strOrNull("sha1")),
                        durationMs = f.longOrNull("duration_ms"),
                        model = SpeechModel(model.str("name"), model.strOrNull("sha256")),
                        language = f.strOrNull("language"),
                        detected = f.strOrNull("detected"),
                        throughMs = f.long("through_ms"),
                        complete = f.bool("complete"),
                        phrases = phrases,
                    )
                } catch (e: IllegalArgumentException) {
                    damaged(e.message ?: "a rule is broken")
                }
                Decoded.Ok(t)
            }
        } catch (e: Fields.Damaged) {
            Decoded.Refused(TranscriptReason.DAMAGED, "The stored transcript is damaged: ${e.message}.")
        }
    }
}

/** A part that failed and is not tried again until the person asks: why, and the words for it. */
data class PartFailure(val reason: FailReason, val message: String)

/** Why recognising one part failed. Problems of the phone as a whole (no model, no room) are not part failures. */
enum class FailReason {
    /** The audio file cannot be decoded. */
    DAMAGED_AUDIO,

    /** The recogniser stopped with an error of its own. */
    RECOGNISER,
}

/**
 * A recording the person asked a transcript of, in the queue: [focus] is the part recognised
 * first (the part being listened to when the queue last heard), and [failed] the parts that
 * failed, by part.
 */
data class QueuedRecording(val id: String, val focus: Int, val failed: Map<Int, PartFailure> = emptyMap())

/**
 * The file of the queue (docs/formats.md section 17): `{"libretto_transcript_queue":1,"recordings":[…]}`,
 * in the order asked for.
 */
object TranscriptQueueJson {
    const val VERSION = 1
    private const val KEY = "libretto_transcript_queue"

    sealed class Decoded {
        data class Ok(val recordings: List<QueuedRecording>) : Decoded()
        data class Refused(val reason: TranscriptReason, val message: String) : Decoded()
    }

    fun encode(recordings: List<QueuedRecording>): String {
        val w = JsonWriter().beginObject().name(KEY).value(VERSION).name("recordings").beginArray()
        for (r in recordings) {
            w.beginObject().name("id").value(r.id).name("focus").value(r.focus).name("failed").beginArray()
            for ((part, f) in r.failed.toSortedMap()) {
                w.beginObject().name("part").value(part).name("reason").value(f.reason.name.lowercase()).name("message").value(f.message).endObject()
            }
            w.endArray().endObject()
        }
        return w.endArray().endObject().toString()
    }

    fun decode(s: String): Decoded = when (val o = Fields.open(s, KEY, VERSION)) {
        is Fields.Opened.Refused -> Decoded.Refused(o.reason, o.message)
        is Fields.Opened.Ok -> try {
            with(Fields) {
                val seen = HashSet<String>()
                val list = o.fields.list("recordings").map { v ->
                    val r = v as? JsonValue.Obj ?: damaged("a recording is not an object")
                    val id = r.str("id")
                    if (id.isBlank()) damaged("a recording's id is empty")
                    if (!seen.add(id)) damaged("recording $id is listed twice")
                    val failed = LinkedHashMap<Int, PartFailure>()
                    for (fv in r.list("failed")) {
                        val f = fv as? JsonValue.Obj ?: damaged("a failure is not an object")
                        val part = f.int("part")
                        val reason = FailReason.entries.firstOrNull { it.name.lowercase() == f.str("reason") } ?: damaged("a failure's reason is '${f.str("reason")}'")
                        if (failed.put(part, PartFailure(reason, f.str("message"))) != null) damaged("part $part of $id fails twice")
                    }
                    QueuedRecording(id, r.int("focus"), failed)
                }
                Decoded.Ok(list)
            }
        } catch (e: Fields.Damaged) {
            Decoded.Refused(TranscriptReason.DAMAGED, "The stored queue of transcripts is damaged: ${e.message}.")
        }
    }
}

/** Strict reading of the fields of the two files above. */
internal object Fields {
    class Damaged(message: String) : Exception(message)

    fun damaged(message: String): Nothing = throw Damaged(message)

    sealed class Opened {
        class Ok(val fields: JsonValue.Obj) : Opened()
        class Refused(val reason: TranscriptReason, val message: String) : Opened()
    }

    fun open(s: String, key: String, version: Int): Opened {
        val value = try {
            JsonReader.fromString(s).let { r -> r.readValue().also { r.endDocument() } }
        } catch (e: JsonException) {
            return Opened.Refused(TranscriptReason.NOT_JSON, "The stored file is not valid JSON (${e.message}).")
        }
        val o = value as? JsonValue.Obj ?: return Opened.Refused(TranscriptReason.WRONG_KIND, "The stored file is not an object.")
        val v = o[key] ?: return Opened.Refused(TranscriptReason.WRONG_KIND, "The stored file has no `$key` version.")
        val n = (v as? JsonValue.Num)?.takeIf { it.isInt }?.long
        if (n != version.toLong()) return Opened.Refused(TranscriptReason.UNKNOWN_VERSION, "The stored file is version $v; this app reads version $version.")
        return Opened.Ok(o)
    }

    fun JsonValue.Obj.field(name: String): JsonValue = fields[name] ?: damaged("`$name` is missing")

    fun JsonValue.Obj.obj(name: String): JsonValue.Obj = field(name) as? JsonValue.Obj ?: damaged("`$name` is not an object")

    fun JsonValue.Obj.list(name: String): List<JsonValue> = (field(name) as? JsonValue.Arr)?.items ?: damaged("`$name` is not a list")

    fun JsonValue.Obj.str(name: String): String = (field(name) as? JsonValue.Str)?.value ?: damaged("`$name` is not a string")

    fun JsonValue.Obj.strOrNull(name: String): String? = when (val v = field(name)) {
        JsonValue.Null -> null
        is JsonValue.Str -> v.value
        else -> damaged("`$name` is not a string or null")
    }

    fun JsonValue.Obj.bool(name: String): Boolean = (field(name) as? JsonValue.Bool)?.value ?: damaged("`$name` is not true or false")

    fun JsonValue.Obj.long(name: String): Long =
        (field(name) as? JsonValue.Num)?.takeIf { it.isInt && it.long >= 0 }?.long ?: damaged("`$name` is not a whole number of at least 0")

    fun JsonValue.Obj.longOrNull(name: String): Long? = if (field(name) == JsonValue.Null) null else long(name)

    fun JsonValue.Obj.int(name: String): Int = long(name).also { if (it > Int.MAX_VALUE) damaged("`$name` is too large") }.toInt()
}
