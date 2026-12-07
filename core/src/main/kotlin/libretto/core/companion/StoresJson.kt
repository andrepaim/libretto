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
 * `{"libretto_recaps":2,"recaps":[…]}`, the recaps in a fixed order so the same recaps always give
 * the same text. Version 2 adds recaps made from a transcript; a file of version 1 (recaps of an
 * edition only) is read as before. [decode] is all or nothing and never throws, as PositionCodec's.
 */
object RecapsJson {
    const val VERSION = 2
    private const val KEY = "libretto_recaps"

    sealed class Decoded {
        data class Ok(val recaps: List<Recap>) : Decoded()
        data class Refused(val reason: StoreReason, val message: String) : Decoded()
    }

    private val ORDER = compareBy<Recap>(
        { it.edition?.textSha256 }, { it.edition?.importer }, { it.transcript?.recording }, { it.transcript?.sha256 },
        { it.kind }, { it.from }, { it.to },
    )

    fun encode(recaps: List<Recap>): String {
        val w = JsonWriter().beginObject().name(KEY).value(VERSION).name("recaps").beginArray()
        for (r in recaps.sortedWith(ORDER)) {
            w.beginObject()
            if (r.edition != null) {
                w.name("edition"); StoreJson.edition(w, r.edition)
                w.name("kind").value(r.kind.name.lowercase()).name("from").value(r.from).name("to").value(r.to)
            } else {
                val t = r.transcript!!
                w.name("transcript").beginObject().name("recording").value(t.recording).name("sha256").value(t.sha256).endObject()
                w.name("kind").value(r.kind.name.lowercase())
                w.name("from"); StoreJson.phrase(w, r.from)
                w.name("to"); StoreJson.phrase(w, r.to)
            }
            w.name("text").value(r.text)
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
                    when (source(o, d.version)) {
                        StoreJson.Source.EDITION -> {
                            val from = o.int("from")
                            val to = o.int("to")
                            if (from > to) damaged("a recap's `from` ($from) is after its `to` ($to)")
                            Recap(edition(o.obj("edition")), kind, from, to, o.str("text"))
                        }
                        StoreJson.Source.TRANSCRIPT -> {
                            val t = o.obj("transcript")
                            val key = TranscriptKey(t.str("recording").ifEmpty { damaged("a recap's `recording` is empty") }, t.sha256("sha256"))
                            val from = o.phrase("from")
                            val to = o.phrase("to")
                            if (from > to) damaged("a recap's `from` is after its `to`")
                            if (kind == Recap.Kind.PART && PhraseIds.part(from) != PhraseIds.part(to)) damaged("a recap of one piece runs across parts")
                            Recap(null, kind, from, to, o.str("text"), key)
                        }
                    }
                }
            })
        } catch (e: StoreJson.Damaged) {
            Decoded.Refused(StoreReason.DAMAGED, "The stored recaps are damaged: ${e.message}.")
        }
    }
}

/**
 * The file form of the conversation (docs/formats.md section 14):
 * `{"libretto_conversation":4,"owner":{…},"turns":[…]}`, the turns in the order they were made.
 * Version 2 adds turns made from a transcript, version 3 the conversation's owner (absent while no
 * account has claimed it), version 4 each turn's `rules` ([Turn.rules]; a turn of an earlier
 * file has rules 1); files of versions 1 to 3 are read as before.
 */
object ConversationJson {
    const val VERSION = 4
    private const val KEY = "libretto_conversation"

    sealed class Decoded {
        data class Ok(val turns: List<Turn>, val owner: ConversationOwner? = null) : Decoded()
        data class Refused(val reason: StoreReason, val message: String) : Decoded()
    }

    fun encode(turns: List<Turn>, owner: ConversationOwner? = null): String {
        val w = JsonWriter().beginObject().name(KEY).value(VERSION)
        if (owner != null) w.name("owner").beginObject().name("salt").value(owner.salt).name("sha256").value(owner.sha256).endObject()
        w.name("turns").beginArray()
        for (t in turns) {
            w.beginObject()
            if (t.edition != null) {
                w.name("edition"); StoreJson.edition(w, t.edition)
                w.name("limit").value(t.limit)
            } else {
                val s = t.transcript!!
                w.name("transcript").beginObject().name("recording").value(s.recording).name("part").value(s.part).name("ms").value(s.ms)
                    .name("audio_sha1").value(s.audioSha1)
                if (s.sent != null) {
                    w.name("sent").beginObject().name("from"); StoreJson.phrase(w, s.sent.from)
                    w.name("sha256").value(s.sent.sha256).endObject()
                }
                w.endObject()
                w.name("limit"); StoreJson.phrase(w, t.limit)
            }
            w.name("question").value(t.question).name("answer").value(t.answer).name("at").value(t.at).name("rules").value(t.rules)
            w.endObject()
        }
        return w.endArray().endObject().toString()
    }

    fun decode(s: String): Decoded = when (val d = StoreJson.open(s, KEY, VERSION, "turns")) {
        is StoreJson.Opened.Refused -> Decoded.Refused(d.reason, d.message)
        is StoreJson.Opened.Ok -> try {
            val owner = d.root.fields["owner"]?.let { v ->
                with(StoreJson) {
                    if (d.version < 3) damaged("an `owner` in a file of version ${d.version}")
                    val o = v as? JsonValue.Obj ?: damaged("`owner` is not an object")
                    val salt = o.str("salt")
                    if (!SALT.matches(salt)) damaged("an owner's `salt` is not 32 lower-case hex digits")
                    ConversationOwner(salt, o.sha256("sha256"))
                }
            }
            Decoded.Ok(d.items.map { item ->
                with(StoreJson) {
                    val o = item as? JsonValue.Obj ?: damaged("a turn is not an object")
                    val rules = if ("rules" in o.fields) {
                        if (d.version < 4) damaged("a turn's `rules` in a file of version ${d.version}")
                        o.int("rules").also { if (it < 1) damaged("a turn's `rules` is below 1") }
                    } else {
                        if (d.version >= 4) damaged("a turn has no `rules`")
                        1
                    }
                    when (source(o, d.version)) {
                        StoreJson.Source.EDITION -> Turn(edition(o.obj("edition")), o.int("limit"), o.str("question"), o.str("answer"), o.long("at"), rules = rules)
                        StoreJson.Source.TRANSCRIPT -> {
                            val t = o.obj("transcript")
                            val sha1 = if (t.field("audio_sha1") == JsonValue.Null) null else t.str("audio_sha1")
                            if (sha1 != null && !HEX40.matches(sha1)) damaged("an `audio_sha1` is not 40 lower-case hex digits")
                            val sent = t.fields["sent"]?.let { v ->
                                if (d.version < 3) damaged("a turn's `sent` in a file of version ${d.version}")
                                val s = v as? JsonValue.Obj ?: damaged("a turn's `sent` is not an object")
                                SentKey(s.phrase("from"), s.sha256("sha256"))
                            }
                            val stop = TranscriptStop(t.str("recording").ifEmpty { damaged("a turn's `recording` is empty") }, t.int("part"), t.long("ms"), sha1, sent)
                            val limit = o.phrase("limit")
                            if (PhraseIds.part(limit) != stop.part) damaged("a turn's `limit` is not in the part it stopped in")
                            if (sent != null && sent.from > limit) damaged("a turn's `sent` starts after its `limit`")
                            Turn(null, limit, o.str("question"), o.str("answer"), o.long("at"), stop, rules)
                        }
                    }
                }
            }, owner)
        } catch (e: StoreJson.Damaged) {
            Decoded.Refused(StoreReason.DAMAGED, "The stored conversation is damaged: ${e.message}.")
        }
    }
}

internal object StoreJson {
    class Damaged(message: String) : Exception(message)

    fun damaged(message: String): Nothing = throw Damaged(message)

    sealed class Opened {
        class Ok(val items: List<JsonValue>, val version: Int, val root: JsonValue.Obj) : Opened()
        class Refused(val reason: StoreReason, val message: String) : Opened()
    }

    /** Opens a file of [key], reading every version from 1 to [version]. */
    fun open(s: String, key: String, version: Int, list: String): Opened {
        val value = try {
            JsonReader.fromString(s).let { r -> r.readValue().also { r.endDocument() } }
        } catch (e: JsonException) {
            return Opened.Refused(StoreReason.NOT_JSON, "The stored file is not valid JSON (${e.message}).")
        }
        val o = value as? JsonValue.Obj ?: return Opened.Refused(StoreReason.WRONG_KIND, "The stored file is not an object.")
        val v = o[key] ?: return Opened.Refused(StoreReason.WRONG_KIND, "The stored file has no `$key` version.")
        val read = v.intOrNull()?.takeIf { it in 1..version.toLong() }?.toInt()
            ?: return Opened.Refused(StoreReason.UNKNOWN_VERSION, "The stored file is version ${repr(v)}; this app reads versions 1 to $version.")
        val items = (o[list] as? JsonValue.Arr)?.items ?: return Opened.Refused(StoreReason.DAMAGED, "The stored file's `$list` is not a list.")
        return Opened.Ok(items, read, o)
    }

    enum class Source { EDITION, TRANSCRIPT }

    /** What an entry was made from: an edition, or (from version 2) a transcript; exactly one. */
    fun source(o: JsonValue.Obj, version: Int): Source {
        val e = "edition" in o.fields
        val t = "transcript" in o.fields
        if (t && version < 2) damaged("an entry made from a transcript in a file of version $version")
        if (e == t) damaged(if (e) "an entry names both an edition and a transcript" else "an entry names neither an edition nor a transcript")
        return if (e) Source.EDITION else Source.TRANSCRIPT
    }

    private val HEX64 = Regex("[0-9a-f]{64}")
    val SALT = Regex("[0-9a-f]{32}")
    val HEX40 = Regex("[0-9a-f]{40}")

    fun edition(w: JsonWriter, e: EditionVersion) {
        w.beginObject().name("text_sha256").value(e.textSha256).name("importer").value(e.importer).endObject()
    }

    /** A phrase as the files keep it: `{"part":<from 0>,"phrase":<index in the part>}`. */
    fun phrase(w: JsonWriter, id: Int) {
        w.beginObject().name("part").value(PhraseIds.part(id)).name("phrase").value(PhraseIds.phrase(id)).endObject()
    }

    fun JsonValue.Obj.phrase(name: String): Int {
        val p = obj(name)
        val part = p.int("part")
        val phrase = p.int("phrase")
        if (!PhraseIds.fits(part, phrase)) damaged("`$name` is phrase $phrase of part $part, beyond what a transcript can have")
        return PhraseIds.of(part, phrase)
    }

    fun JsonValue.Obj.field(name: String): JsonValue = fields[name] ?: damaged("`$name` is missing")

    fun JsonValue.Obj.obj(name: String): JsonValue.Obj = field(name) as? JsonValue.Obj ?: damaged("`$name` is not an object")

    fun JsonValue.Obj.str(name: String): String = field(name).str() ?: damaged("`$name` is not a string")

    fun JsonValue.Obj.long(name: String): Long = field(name).intOrNull()?.takeIf { it >= 0 } ?: damaged("`$name` is not a whole number of at least 0")

    fun JsonValue.Obj.int(name: String): Int = long(name).also { if (it > Int.MAX_VALUE) damaged("`$name` is too large") }.toInt()

    fun JsonValue.Obj.sha256(name: String): String = str(name).also { if (!HEX64.matches(it)) damaged("a `$name` is not 64 lower-case hex digits") }

    fun edition(o: JsonValue.Obj): EditionVersion {
        val sha = o.str("text_sha256")
        if (!HEX64.matches(sha)) damaged("a `text_sha256` is not 64 lower-case hex digits")
        return EditionVersion(sha, o.str("importer"))
    }
}
