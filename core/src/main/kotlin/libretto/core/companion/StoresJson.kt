package libretto.core.companion

import libretto.core.EditionVersion
import libretto.core.JsonException
import libretto.core.JsonReader
import libretto.core.JsonValue
import libretto.core.JsonWriter
import libretto.core.intOrNull
import libretto.core.repr
import libretto.core.str

/** Why a stored file of recaps or conversation was not read. */
enum class StoreReason { NOT_JSON, WRONG_KIND, UNKNOWN_VERSION, DAMAGED }

/**
 * The file form of the stored recaps (docs/formats.md section 14): compact JSON,
 * `{"libretto_recaps":1,"recaps":[…]}`, the recaps in a fixed order so the same recaps always give
 * the same text. [decode] is all or nothing and never throws, as PositionCodec's.
 */
object RecapsJson {
    const val VERSION = 1
    private const val KEY = "libretto_recaps"

    sealed class Decoded {
        data class Ok(val recaps: List<Recap>) : Decoded()
        data class Refused(val reason: StoreReason, val message: String) : Decoded()
    }

    fun encode(recaps: List<Recap>): String {
        val w = JsonWriter().beginObject().name(KEY).value(VERSION).name("recaps").beginArray()
        for (r in recaps.sortedWith(compareBy({ it.edition.textSha256 }, { it.edition.importer }, { it.kind }, { it.from }, { it.to }))) {
            w.beginObject()
            w.name("edition"); StoreJson.edition(w, r.edition)
            w.name("kind").value(r.kind.name.lowercase()).name("from").value(r.from).name("to").value(r.to).name("text").value(r.text)
            w.endObject()
        }
        return w.endArray().endObject().toString()
    }

    fun decode(s: String): Decoded = when (val d = StoreJson.open(s, KEY, VERSION, "recaps")) {
        is StoreJson.Opened.Refused -> Decoded.Refused(d.reason, d.message)
        is StoreJson.Opened.Ok -> try {
            Decoded.Ok(d.items.map { item ->
                with(StoreJson) {
                    val o = item as? JsonValue.Obj ?: damaged("a recap is not an object")
                    val kind = when (val k = o.str("kind")) {
                        "part" -> Recap.Kind.PART
                        "story" -> Recap.Kind.STORY
                        else -> damaged("a recap's `kind` is '$k', not part or story")
                    }
                    val from = o.int("from")
                    val to = o.int("to")
                    if (from > to) damaged("a recap's `from` ($from) is after its `to` ($to)")
                    Recap(edition(o.obj("edition")), kind, from, to, o.str("text"))
                }
            })
        } catch (e: StoreJson.Damaged) {
            Decoded.Refused(StoreReason.DAMAGED, "The stored recaps are damaged: ${e.message}.")
        }
    }
}

/**
 * The file form of the conversation (docs/formats.md section 14):
 * `{"libretto_conversation":1,"turns":[…]}`, the turns in the order they were made.
 */
object ConversationJson {
    const val VERSION = 1
    private const val KEY = "libretto_conversation"

    sealed class Decoded {
        data class Ok(val turns: List<Turn>) : Decoded()
        data class Refused(val reason: StoreReason, val message: String) : Decoded()
    }

    fun encode(turns: List<Turn>): String {
        val w = JsonWriter().beginObject().name(KEY).value(VERSION).name("turns").beginArray()
        for (t in turns) {
            w.beginObject()
            w.name("edition"); StoreJson.edition(w, t.edition)
            w.name("limit").value(t.limit).name("question").value(t.question).name("answer").value(t.answer).name("at").value(t.at)
            w.endObject()
        }
        return w.endArray().endObject().toString()
    }

    fun decode(s: String): Decoded = when (val d = StoreJson.open(s, KEY, VERSION, "turns")) {
        is StoreJson.Opened.Refused -> Decoded.Refused(d.reason, d.message)
        is StoreJson.Opened.Ok -> try {
            Decoded.Ok(d.items.map { item ->
                with(StoreJson) {
                    val o = item as? JsonValue.Obj ?: damaged("a turn is not an object")
                    Turn(edition(o.obj("edition")), o.int("limit"), o.str("question"), o.str("answer"), o.long("at"))
                }
            })
        } catch (e: StoreJson.Damaged) {
            Decoded.Refused(StoreReason.DAMAGED, "The stored conversation is damaged: ${e.message}.")
        }
    }
}

internal object StoreJson {
    class Damaged(message: String) : Exception(message)

    fun damaged(message: String): Nothing = throw Damaged(message)

    sealed class Opened {
        class Ok(val items: List<JsonValue>) : Opened()
        class Refused(val reason: StoreReason, val message: String) : Opened()
    }

    fun open(s: String, key: String, version: Int, list: String): Opened {
        val value = try {
            JsonReader.fromString(s).let { r -> r.readValue().also { r.endDocument() } }
        } catch (e: JsonException) {
            return Opened.Refused(StoreReason.NOT_JSON, "The stored file is not valid JSON (${e.message}).")
        }
        val o = value as? JsonValue.Obj ?: return Opened.Refused(StoreReason.WRONG_KIND, "The stored file is not an object.")
        val v = o[key] ?: return Opened.Refused(StoreReason.WRONG_KIND, "The stored file has no `$key` version.")
        if (v.intOrNull() != version.toLong()) return Opened.Refused(StoreReason.UNKNOWN_VERSION, "The stored file is version ${repr(v)}; this app reads version $version.")
        val items = (o[list] as? JsonValue.Arr)?.items ?: return Opened.Refused(StoreReason.DAMAGED, "The stored file's `$list` is not a list.")
        return Opened.Ok(items)
    }

    private val HEX64 = Regex("[0-9a-f]{64}")

    fun edition(w: JsonWriter, e: EditionVersion) {
        w.beginObject().name("text_sha256").value(e.textSha256).name("importer").value(e.importer).endObject()
    }

    fun JsonValue.Obj.field(name: String): JsonValue = fields[name] ?: damaged("`$name` is missing")

    fun JsonValue.Obj.obj(name: String): JsonValue.Obj = field(name) as? JsonValue.Obj ?: damaged("`$name` is not an object")

    fun JsonValue.Obj.str(name: String): String = field(name).str() ?: damaged("`$name` is not a string")

    fun JsonValue.Obj.long(name: String): Long = field(name).intOrNull()?.takeIf { it >= 0 } ?: damaged("`$name` is not a whole number of at least 0")

    fun JsonValue.Obj.int(name: String): Int = long(name).also { if (it > Int.MAX_VALUE) damaged("`$name` is too large") }.toInt()

    fun edition(o: JsonValue.Obj): EditionVersion {
        val sha = o.str("text_sha256")
        if (!HEX64.matches(sha)) damaged("a `text_sha256` is not 64 lower-case hex digits")
        return EditionVersion(sha, o.str("importer"))
    }
}
