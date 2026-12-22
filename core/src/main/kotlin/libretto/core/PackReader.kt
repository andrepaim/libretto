package libretto.core

import java.io.InputStream

/**
 * Reads and validates a prepared edition (docs/formats.md section 5), as the app must before
 * trusting one.
 *
 * The refusals are those of the Python validator, `tools/libretto_tools/pack_validate.py`, check
 * for check, each with a stable code; the shared vectors in `testdata/pack/` hold the two to the
 * same answers, and docs/formats.md section 5 lists every check. Beyond them, this reader refuses
 * only what the app cannot represent: an identifier or count above 2^31 - 1 (code `too_large`).
 *
 * Memory: the document is read through a fixed buffer, one table row at a time, into primitive
 * arrays. What stays is the included text and a few numbers per sentence and block; no tree of the
 * whole document is ever built, so a pack of several megabytes needs about its text's size again.
 */
object PackReader {
    const val FORMAT = 1

    /**
     * A pack with this many problems is refused without checking the rest: the list a malformed
     * pack makes (one problem per pair of a skip and a sentence it overlaps, say) stays bounded.
     * The Python validator stops at the same count; no shared vector comes near it.
     */
    const val MAX_PROBLEMS = 100

    fun read(stream: InputStream, allowUnreviewed: Boolean = false): PackResult =
        read(JsonReader.fromStream(stream), allowUnreviewed)

    fun read(text: String, allowUnreviewed: Boolean = false): PackResult = read(JsonReader.fromString(text), allowUnreviewed)

    private fun read(json: JsonReader, allowUnreviewed: Boolean): PackResult {
        val doc = try {
            Document.parse(json)
        } catch (e: JsonException) {
            return PackResult.Refused(listOf(Problem("not_json", "The file is not valid JSON (${e.message}): it is damaged or not a prepared edition.")))
        } ?: return PackResult.Refused(listOf(Problem("not_object", "The file is not a JSON object, so it is not a prepared edition.")))
        val v = Validator(doc, allowUnreviewed)
        try {
            v.run()
        } catch (e: Validator.Enough) {
            // MAX_PROBLEMS reached: refused with those
        }
        if (v.problems.isNotEmpty()) return PackResult.Refused(v.problems)
        return Builder(doc).build()
    }
}

// --- what the document holds, kept compact while it is read ---------------------------------

internal const val NOT_INT = Long.MIN_VALUE

internal class LongList {
    var a = LongArray(16)
    var size = 0
    fun add(v: Long) {
        if (size == a.size) a = a.copyOf(size * 2)
        a[size++] = v
    }
    operator fun get(i: Int) = a[i]
}

internal class ByteList {
    var a = ByteArray(16)
    var size = 0
    fun add(v: Int) {
        if (size == a.size) a = a.copyOf(size * 2)
        a[size++] = v.toByte()
    }
    operator fun get(i: Int) = a[i].toInt()
}

internal fun JsonValue?.intOrNull(): Long? = (this as? JsonValue.Num)?.takeIf { it.isInt }?.long
internal fun JsonValue?.asInt(): Long = intOrNull() ?: NOT_INT
internal fun JsonValue?.isNumber(): Boolean = this is JsonValue.Num
internal fun JsonValue?.str(): String? = (this as? JsonValue.Str)?.value
internal fun JsonValue?.numberValue(): Double? = (this as? JsonValue.Num)?.let { if (it.isInt) it.long.toDouble() else it.double }

/** Python's repr of a value, for messages. */
internal fun repr(v: JsonValue?): String = when (v) {
    null, JsonValue.Null -> "None"
    is JsonValue.Str -> "'" + v.value.replace("\\", "\\\\").replace("'", "\\'") + "'"
    is JsonValue.Num -> if (v.isInt) v.long.toString() else v.double.toString()
    is JsonValue.Bool -> if (v.value) "True" else "False"
    is JsonValue.Arr -> "[...]"
    is JsonValue.Obj -> "{...}"
}

private fun reprLong(v: Long, raw: Boolean): String = if (raw && v != NOT_INT) v.toString() else "None"

/** Rows of `text.blocks`, `text.chapters` or `text.sentences`. */
internal class TextRows {
    val id = LongList()          // NOT_INT: not a dict, or no whole-number id
    val idRepr = ArrayList<String>()
    val start = LongList()
    val end = LongList()
    val startRepr = ArrayList<String>()
    val endRepr = ArrayList<String>()
    val refKind = ByteList()     // the block's chapter or the sentence's block: 0 None, 1 a whole number, 2 anything else
    val ref = LongList()
    val refRepr = ArrayList<String>()
    val kind = ByteList()        // blocks
    val title = ArrayList<String?>() // chapters; null when missing or not a string
    val level = LongList()       // chapters
    val firstWord = LongList()   // sentences
    val lastWord = LongList()    // sentences
    val titleRepr = ArrayList<String>()
    val kindRepr = ArrayList<String>()
    val levelRepr = ArrayList<String>()
    val wordsRepr = ArrayList<String>()

    fun add(row: JsonValue, refName: String) {
        val o = row as? JsonValue.Obj
        val idv = o?.get("id")
        id.add(idv.asInt().let { if (it != NOT_INT && it < 0) NOT_INT else it })
        idRepr += repr(idv)
        start.add(o?.get("start").asInt()); startRepr += repr(o?.get("start"))
        end.add(o?.get("end").asInt()); endRepr += repr(o?.get("end"))
        val r = o?.get(refName)
        when {
            r == null || r == JsonValue.Null -> { refKind.add(0); ref.add(0) }
            r.intOrNull() != null -> { refKind.add(1); ref.add(r.intOrNull()!!) }
            else -> { refKind.add(2); ref.add(0) }
        }
        refRepr += repr(r)
        kind.add(when (o?.get("kind").str()) { "heading" -> 0; "paragraph" -> 1; "verse" -> 2; "other" -> 3; else -> 4 })
        title += o?.get("title").str()
        level.add(o?.get("level").asInt())
        firstWord.add(o?.get("first_word").asInt())
        lastWord.add(o?.get("last_word").asInt())
        titleRepr += repr(o?.get("title"))
        kindRepr += repr(o?.get("kind"))
        levelRepr += repr(o?.get("level"))
        wordsRepr += repr(o?.get("first_word")) + " and " + repr(o?.get("last_word"))
    }

    val size get() = id.size
}

/** Rows of a timing file's `sentences` or `skips`. */
internal class TimeRows {
    val isDict = ByteList()
    val id = LongList()
    val idRepr = ArrayList<String>()
    val start = LongList()
    val end = LongList()
    val startRepr = ArrayList<String>()
    val endRepr = ArrayList<String>()
    val kind = ArrayList<String?>()
    val kindRepr = ArrayList<String>()

    fun add(row: JsonValue, withId: Boolean) {
        val o = row as? JsonValue.Obj
        isDict.add(if (o != null) 1 else 0)
        if (withId) { id.add(o?.get("id").asInt()); idRepr += repr(o?.get("id")) }
        start.add(o?.get("start_ms").asInt()); startRepr += repr(o?.get("start_ms"))
        end.add(o?.get("end_ms").asInt()); endRepr += repr(o?.get("end_ms"))
        if (!withId) { kind += o?.get("kind").str(); kindRepr += repr(o?.get("kind")) }
    }

    val size get() = start.size
}

internal class TimingEntry {
    var isDict = false
    var name: JsonValue? = null
    var state: JsonValue? = null
    var sentences: TimeRows? = null // null: missing or not a list
    var skips: TimeRows? = null
}

internal class TextSection {
    var isDict = false
    val fields = HashMap<String, JsonValue>()
    var body: JsonValue? = null
    var blocks: TextRows? = null
    var chapters: TextRows? = null
    var sentences: TextRows? = null
    val present = HashSet<String>()  // which of the three tables were present as lists
}

internal class TimingSection {
    var isDict = false
    var method: JsonValue? = null
    var configIsObject = false
    var files: ArrayList<TimingEntry>? = null
    var unread: JsonValue? = null
}

internal class Document {
    val top = HashMap<String, JsonValue>()
    var text: TextSection? = null
    var timing: TimingSection? = null
    var highlights: List<LiteraryHighlight> = emptyList()

    companion object {
        private val TEXT_FIELDS = setOf(
            "source_url", "source_sha256", "importer", "text_sha256", "gutenberg_id", "sentence_count",
            "included", "start", "end", "included_sha256", "notices",
        )

        /** The document, or null when it is valid JSON but not an object. */
        fun parse(r: JsonReader): Document? {
            if (r.peek() != JsonReader.Kind.BEGIN_OBJECT) {
                r.skipValue(); r.endDocument(); return null
            }
            val d = Document()
            r.beginObject()
            while (r.hasNext()) {
                when (val name = r.nextName()) {
                    "format", "version", "tool", "recording", "review", "work" -> d.top[name] = r.readValue()
                    "highlights" -> {
                        if (r.peek() == JsonReader.Kind.BEGIN_ARRAY) {
                            val rows = ArrayList<JsonValue>()
                            r.beginArray()
                            while (r.hasNext()) {
                                if (rows.size <= 50) rows.add(r.readValue()) else r.skipValue()
                            }
                            r.endArray()
                            d.top[name] = JsonValue.Arr(rows)
                        } else {
                            r.skipValue()
                            d.top[name] = JsonValue.Null
                        }
                    }
                    "text" -> d.text = readText(r)
                    "timing" -> d.timing = readTiming(r)
                    else -> r.skipValue()
                }
            }
            r.endObject()
            r.endDocument()
            return d
        }

        private fun rows(r: JsonReader, refName: String): TextRows {
            val t = TextRows()
            r.beginArray()
            while (r.hasNext()) t.add(r.readValue(), refName)
            r.endArray()
            return t
        }

        private fun readText(r: JsonReader): TextSection {
            val s = TextSection()
            if (r.peek() != JsonReader.Kind.BEGIN_OBJECT) { r.skipValue(); return s }
            s.isDict = true
            r.beginObject()
            while (r.hasNext()) {
                val name = r.nextName()
                val isList = r.peek() == JsonReader.Kind.BEGIN_ARRAY
                when (name) {
                    "text" -> s.body = if (r.peek() == JsonReader.Kind.STRING) JsonValue.Str(r.nextString()) else r.readValue()
                    "blocks" -> if (isList) { s.blocks = rows(r, "chapter"); s.present += name } else { r.skipValue(); s.blocks = null; s.present -= name }
                    "chapters" -> if (isList) { s.chapters = rows(r, "none"); s.present += name } else { r.skipValue(); s.chapters = null; s.present -= name }
                    "sentences" -> if (isList) { s.sentences = rows(r, "block"); s.present += name } else { r.skipValue(); s.sentences = null; s.present -= name }
                    in TEXT_FIELDS -> s.fields[name] = r.readValue()
                    else -> r.skipValue()
                }
            }
            r.endObject()
            return s
        }

        private fun timeRows(r: JsonReader, withId: Boolean): TimeRows {
            val t = TimeRows()
            r.beginArray()
            while (r.hasNext()) t.add(r.readValue(), withId)
            r.endArray()
            return t
        }

        private fun readTiming(r: JsonReader): TimingSection {
            val s = TimingSection()
            if (r.peek() != JsonReader.Kind.BEGIN_OBJECT) { r.skipValue(); return s }
            s.isDict = true
            r.beginObject()
            while (r.hasNext()) {
                when (r.nextName()) {
                    "method" -> s.method = r.readValue()
                    "config" -> { s.configIsObject = r.peek() == JsonReader.Kind.BEGIN_OBJECT; r.skipValue() }
                    "unread" -> s.unread = r.readValue()
                    "files" -> if (r.peek() == JsonReader.Kind.BEGIN_ARRAY) {
                        val files = ArrayList<TimingEntry>()
                        r.beginArray()
                        while (r.hasNext()) files += readEntry(r)
                        r.endArray()
                        s.files = files
                    } else { r.skipValue(); s.files = null }
                    else -> r.skipValue()
                }
            }
            r.endObject()
            return s
        }

        private fun readEntry(r: JsonReader): TimingEntry {
            val e = TimingEntry()
            if (r.peek() != JsonReader.Kind.BEGIN_OBJECT) { r.skipValue(); return e }
            e.isDict = true
            r.beginObject()
            while (r.hasNext()) {
                val name = r.nextName()
                val isList = r.peek() == JsonReader.Kind.BEGIN_ARRAY
                when (name) {
                    "name" -> e.name = r.readValue()
                    "state" -> e.state = r.readValue()
                    "sentences" -> e.sentences = if (isList) timeRows(r, true) else { r.skipValue(); null }
                    "skips" -> e.skips = if (isList) timeRows(r, false) else { r.skipValue(); null }
                    else -> r.skipValue()
                }
            }
            r.endObject()
            return e
        }
    }
}

// --- the checks of pack_validate.py ---------------------------------------------------------

private val HEX40 = Regex("[0-9a-f]{40}")
private val HEX64 = Regex("[0-9a-f]{64}")
private const val REBUILD = "Rebuild the pack with `pack build`; do not edit a pack by hand."

// The values formats.md allows; the order is the one the messages list.
private val FILE_STATES = listOf("matched", "partly_matched", "not_matched", "no_book_text")
private val SKIP_KINDS = listOf("notice", "closing", "other")
private val BLOCK_KINDS = listOf("heading", "paragraph", "verse", "other")
private val VERDICTS = listOf("accepted", "rejected")

/** A string with something besides spaces, tabs and line breaks (the same test as the Python validator's). */
private fun named(v: JsonValue?): Boolean = v.str()?.trim { it == ' ' || it == '\t' || it == '\n' || it == '\r' }?.isNotEmpty() == true

/** The code unit of the first surrogate in [s] that is not half of a pair, or null. */
internal fun loneSurrogate(s: String): Int? {
    var i = 0
    while (i < s.length) {
        val c = s[i]
        if (Character.isHighSurrogate(c) && i + 1 < s.length && Character.isLowSurrogate(s[i + 1])) {
            i += 2
            continue
        }
        if (Character.isSurrogate(c)) return i
        i++
    }
    return null
}

/** Sorted, distinct identifiers, for membership in O(log n). */
private class IdSet(values: LongArray, n: Int) {
    private val sorted: LongArray = values.copyOf(n).also { it.sort() }.let { a ->
        if (a.isEmpty()) a else {
            var k = 1
            for (i in 1 until a.size) if (a[i] != a[k - 1]) a[k++] = a[i]
            a.copyOf(k)
        }
    }
    operator fun contains(v: Long) = java.util.Arrays.binarySearch(sorted, v) >= 0
    val min get() = sorted.firstOrNull()
    val max get() = sorted.lastOrNull()
}

internal class Validator(private val d: Document, private val allowUnreviewed: Boolean) {
    val problems = ArrayList<Problem>()

    /** Thrown once [PackReader.MAX_PROBLEMS] problems are kept: enough to refuse the pack. */
    class Enough : RuntimeException(null, null, false, false)

    private fun p(code: String, message: String) {
        problems += Problem(code, message)
        if (problems.size >= PackReader.MAX_PROBLEMS) throw Enough()
    }

    // The text's identifiers as the checks see them: a dict keyed by id, so a repeated id keeps
    // its last row, in the place of its first.
    private class Found(val ids: IdSet, val order: IntArray)

    fun run() {
        val top = d.top
        val format = top["format"]
        // The whole number 1: not 1.0, not true.
        if (format.intOrNull() != 1L) {
            p("format", "Unknown format ${repr(format)}: this validator understands format ${PackReader.FORMAT}. Use a tool that knows this format, or rebuild the pack.")
        }
        val version = top["version"].intOrNull()
        if (version == null || version < 1) p("version", "`version` is ${repr(top["version"])}; it must be a whole number of at least 1. $REBUILD")
        val tool = top["tool"] as? JsonValue.Obj
        if (tool == null || tool["name"] !is JsonValue.Str || tool["version"] !is JsonValue.Str) {
            p("tool", "`tool` must hold the `name` and `version` of the tool that built the pack. $REBUILD")
        }
        if ("work" in top) { // optional: packs built before 2 December 2026 have none
            val work = top["work"] as? JsonValue.Obj
            val authors = (work?.get("authors") as? JsonValue.Arr)?.items
            if (work == null || !named(work["title"]) || authors == null || !authors.all { named(it) }) {
                p("work", "`work` must hold the work's `title` (a string that is not empty) and its `authors` (a list of names). $REBUILD")
            }
        }
        val durations = checkRecording(top["recording"])
        val (count, included) = checkText(d.text)
        checkTiming(d.timing, durations, count, included)
        checkReview(top["review"])
        if (problems.isEmpty()) checkSizes()
        if (problems.isEmpty() && "highlights" in top) {
            val items = d.readHighlights()
            if (items == null) p("highlights", "Invalid literary highlights.") else d.highlights = items
        }
    }

    private fun checkRecording(value: JsonValue?): Map<String, Long?> {
        val durations = LinkedHashMap<String, Long?>()
        val recording = value as? JsonValue.Obj
        if (recording == null) {
            p("recording_missing", "The `recording` section is missing. $REBUILD")
            return durations
        }
        val id = recording["librivox_id"]
        if (id == null || id == JsonValue.Null || id.str() == "") p("librivox_id", "`recording.librivox_id` is missing. $REBUILD")
        if (recording["ia_identifier"] !is JsonValue.Str) p("ia_identifier", "`recording.ia_identifier` is missing. $REBUILD")
        val files = (recording["files"] as? JsonValue.Arr)?.items
        if (files.isNullOrEmpty()) {
            p("files_missing", "`recording.files` must list the audio files. $REBUILD")
            return durations
        }
        for ((index, rowValue) in files.withIndex()) {
            val row = rowValue as? JsonValue.Obj
            val name = row?.get("name").str()
            if (row == null || name == null) {
                p("file_name", "Recording file $index has no `name`. $REBUILD")
                continue
            }
            if (name in durations) p("file_twice", "The recording lists audio file '$name' twice. $REBUILD")
            val sha1 = row["sha1"]
            if (sha1 == null || sha1 == JsonValue.Null) {
                p("sha1_missing", "Audio file '$name': the `sha1` checksum is missing. $REBUILD")
            } else if (sha1.str()?.let { HEX40.matches(it) } != true) {
                p("sha1_malformed", "Audio file '$name': the `sha1` checksum ${repr(sha1)} is malformed; it must be 40 lower-case hex digits. $REBUILD")
            }
            val size = row["size"].intOrNull()
            if (size == null || size <= 0) p("size", "Audio file '$name': `size` is ${repr(row["size"])}; it must be a positive number of bytes.")
            var duration = row["duration_ms"].intOrNull()
            if (duration == null || duration <= 0) {
                p("duration", "Audio file '$name': `duration_ms` is ${repr(row["duration_ms"])}; it must be a positive whole number.")
                duration = null
            }
            if ("etag" !in row.fields) {
                p("etag_missing", "Audio file '$name': `etag` is missing (use null when there was no strong ETag).")
            } else {
                val etag = row["etag"]
                if (etag != JsonValue.Null && etag !is JsonValue.Str) {
                    p("etag_type", "Audio file '$name': `etag` must be a string or null.")
                } else if (etag is JsonValue.Str && etag.value.startsWith("W/")) {
                    p("etag_weak", "Audio file '$name': the ETag ${etag.value} is a weak one, which does not name one version of the file. Store null instead.")
                }
            }
            durations[name] = duration
        }
        return durations
    }

    private fun checkText(t: TextSection?): Pair<Long?, IdSet?> {
        if (t == null || !t.isDict) {
            p("text_missing", "The `text` section is missing. $REBUILD")
            return null to null
        }
        for (field in listOf("source_url", "importer")) {
            val v = t.fields[field].str()
            if (v.isNullOrEmpty()) p("text_field", "`text.$field` is missing. $REBUILD")
        }
        for (field in listOf("source_sha256", "text_sha256")) {
            val v = t.fields[field]
            if (v == null || v == JsonValue.Null) {
                p("checksum_missing", "`text.$field` checksum is missing. $REBUILD")
            } else if (v.str()?.let { HEX64.matches(it) } != true) {
                p("checksum_malformed", "`text.$field` checksum ${repr(v)} is malformed; it must be 64 lower-case hex digits. $REBUILD")
            }
        }
        val gutenbergId = t.fields["gutenberg_id"]
        if ((gutenbergId.intOrNull() ?: 0) < 1) {
            p("gutenberg_id", "`text.gutenberg_id` is ${repr(gutenbergId)}; it must be the book's Project Gutenberg number. $REBUILD")
        }
        var count = t.fields["sentence_count"].intOrNull()
        if (count == null || count < 0) {
            p("sentence_count", "`text.sentence_count` is ${repr(t.fields["sentence_count"])}; it must be a whole number. $REBUILD")
            count = null
        }
        val included = t.fields["included"]
        if (included !is JsonValue.Bool) {
            p("included_flag", "`text.included` must be true or false. $REBUILD")
            return count to null
        }
        if (!included.value) return count to null
        return count to checkIncluded(t, count)
    }

    private fun checkIncluded(t: TextSection, count: Long?): IdSet? {
        val missing = listOf("blocks", "chapters", "sentences", "notices").filter {
            if (it == "notices") t.fields["notices"] !is JsonValue.Arr else it !in t.present
        }
        for (field in missing) p("included_list_missing", "The text is marked as included but `text.$field` is missing. $REBUILD")
        val body = t.body.str()
        if (body == null) {
            p("included_text_missing", "The text is marked as included but `text.text` is missing. $REBUILD")
            return null
        }
        val length = body.length.toLong()
        val lone = loneSurrogate(body)
        if (lone != null) {
            p("included_text_not_unicode", "`text.text` holds a lone surrogate (at code unit $lone), so it is not Unicode text and has no checksum. $REBUILD")
        }
        val digest = t.fields["included_sha256"]
        if (digest.str()?.let { HEX64.matches(it) } != true) {
            p("included_sha256_malformed", "`text.included_sha256` is ${repr(digest)}; it must be the 64-digit checksum of the included text. $REBUILD")
        } else if (lone == null) {
            val actual = Checksums.sha256Hex(Checksums.utf8(body))
            if (actual != digest.str()) {
                p("included_sha256_mismatch", "`text.included_sha256` is ${digest.str()} but the included text has checksum $actual: the text was changed after the pack was built. $REBUILD")
            }
        }
        val start = t.fields["start"].intOrNull()
        val end = t.fields["end"].intOrNull()
        if (start == null || start < 0) {
            p("text_start", "`text.start` is ${repr(t.fields["start"])}; it must be the edition offset of the included text. $REBUILD")
        } else if (end == null || end - start != length) {
            p("text_end", "`text.end` is ${repr(t.fields["end"])}, but the included text starts at $start and is $length code units long, so it must be ${start + length}. $REBUILD")
        }
        (t.fields["notices"] as? JsonValue.Arr)?.items?.forEachIndexed { number, notice ->
            if (notice !is JsonValue.Str) p("notice_type", "`text.notices` item $number is ${repr(notice)}; every notice must be a string. $REBUILD")
        }
        if (missing.isNotEmpty()) return null

        val blocks = rows(t.blocks!!, "blocks", "block", length) { r, i, id ->
            if (r.kind[i] >= BLOCK_KINDS.size) p("block_kind", "Block $id: `kind` is ${r.kindRepr[i]}; it must be one of ${BLOCK_KINDS.joinToString(", ")}. $REBUILD")
        }
        val chapters = rows(t.chapters!!, "chapters", "chapter", length) { r, i, id ->
            if (r.title[i] == null) p("chapter_title", "Chapter $id has no `title` string. $REBUILD")
            if (r.level[i] == NOT_INT || r.level[i] < 1) p("chapter_level", "Chapter $id: `level` is ${r.levelRepr[i]}; it must be a whole number of at least 1. $REBUILD")
        }
        val sentences = rows(t.sentences!!, "sentences", "sentence", length) { r, i, id ->
            val first = r.firstWord[i]
            val last = r.lastWord[i]
            if (first == NOT_INT || last == NOT_INT || !(0 <= first && first <= last)) {
                p("sentence_words", "Sentence $id: `first_word` and `last_word` are ${r.wordsRepr[i]}; they must be the edition's word numbers, whole numbers from 0, the first not after the last. $REBUILD")
            }
        }
        val b = t.blocks!!
        for (i in blocks.order) {
            if (b.refKind[i] != 0 && !(b.refKind[i] == 1 && b.ref[i] in chapters.ids)) {
                p("block_chapter", "Block ${b.id[i]} belongs to chapter ${b.refRepr[i]}, which is not included. $REBUILD")
            }
        }
        val s = t.sentences!!
        for (i in sentences.order) {
            if (!(s.refKind[i] == 1 && s.ref[i] in blocks.ids)) {
                p("sentence_block", "Sentence ${s.id[i]} lies in block ${s.refRepr[i]}, which is not included. $REBUILD")
            }
            if (count != null && s.id[i] >= count) {
                p("sentence_count_low", "Sentence ${s.id[i]} is included, but `text.sentence_count` is $count: the count must be the edition's number of sentences. $REBUILD")
            }
        }
        return sentences.ids
    }

    private fun rows(r: TextRows, field: String, what: String, length: Long, checkRow: (TextRows, Int, Long) -> Unit): Found {
        var previous: Long? = null
        val firstAt = HashMap<Long, Int>()
        val lastRow = HashMap<Long, Int>()
        val firstOrder = ArrayList<Long>()
        var duplicates = false
        val valid = LongArray(r.size)
        var n = 0
        for (i in 0 until r.size) {
            val rid = r.id[i]
            if (rid == NOT_INT) {
                p("row_id", "A row of `text.$field` has no whole-number `id`. $REBUILD")
                continue
            }
            if (previous != null && rid <= previous) {
                p("row_order", "`text.$field` identifiers must increase in text order; $what $rid follows $previous. $REBUILD")
            }
            previous = rid
            val a = r.start[i]
            val b = r.end[i]
            if (a == NOT_INT || b == NOT_INT || !(0 <= a && a <= b && b <= length)) {
                p("row_outside", "${what.replaceFirstChar { it.uppercase() }} $rid runs from ${r.startRepr[i]} to ${r.endRepr[i]}, outside the included text (0 to $length). $REBUILD")
            }
            checkRow(r, i, rid)
            if (rid in firstAt) duplicates = true else { firstAt[rid] = i; firstOrder += rid }
            lastRow[rid] = i
            valid[n++] = rid
        }
        val order = if (!duplicates) IntArray(firstOrder.size) { firstAt[firstOrder[it]]!! } else IntArray(firstOrder.size) { lastRow[firstOrder[it]]!! }
        return Found(IdSet(valid, n), order)
    }

    private fun interval(where: String, rows: TimeRows, i: Int, duration: Long?): String? {
        if (rows.isDict[i] == 0) return "$where is not an object."
        val start = rows.start[i]
        val end = rows.end[i]
        if (start == NOT_INT || end == NOT_INT) {
            return "$where needs whole-number `start_ms` and `end_ms`, has ${rows.startRepr[i]} and ${rows.endRepr[i]}."
        }
        if (end < start) return "$where ends before it starts ($start ms to $end ms). Fix the timing and rebuild."
        if (start < 0 || (duration != null && end > duration)) {
            val limit = if (duration != null) "0 to $duration ms" else "from 0 ms"
            return "$where ($start ms to $end ms) lies outside its audio file, which runs $limit. Check that the timing was made from these audio files, then rebuild."
        }
        return null
    }

    private fun intervalCode(message: String) = when {
        message.endsWith("is not an object.") -> "skip_not_object"
        message.contains("needs whole-number") -> "time_not_whole"
        message.contains("ends before it starts") -> "time_reversed"
        else -> "time_outside"
    }

    private fun checkUnread(unread: JsonValue?, count: Long?) {
        val list = (unread as? JsonValue.Arr)?.items
        if (list == null) {
            p("unread", "`timing.unread` is ${repr(unread)}; it must be a list of `[first, last]` sentence pairs. $REBUILD")
            return
        }
        for ((number, pair) in list.withIndex()) {
            val items = (pair as? JsonValue.Arr)?.items
            val first = items?.getOrNull(0).intOrNull()
            val last = items?.getOrNull(1).intOrNull()
            val ok = items?.size == 2 && first != null && last != null && 0 <= first && first <= last && (count == null || last < count)
            if (!ok) p("unread", "`timing.unread` entry $number is ${repr(pair)}; it must be a pair `[first, last]` of sentence identifiers of the text, the first not after the last. $REBUILD")
        }
    }

    private fun checkTiming(timing: TimingSection?, durations: Map<String, Long?>, count: Long?, included: IdSet?) {
        if (timing == null || !timing.isDict) {
            p("timing_missing", "The `timing` section is missing. $REBUILD")
            return
        }
        if (timing.method !is JsonValue.Str) p("method", "`timing.method` is missing. $REBUILD")
        if (!timing.configIsObject) p("timing_config", "`timing.config` must be an object: the settings the timing was made with. $REBUILD")
        checkUnread(timing.unread, count)
        val files = timing.files
        if (files == null) {
            p("timing_files_missing", "`timing.files` is missing. $REBUILD")
            return
        }
        val seen = HashSet<String>()
        val owner = HashMap<Long, String>()
        val firstOfFile = ArrayList<Pair<String, Long>>()
        for ((index, entry) in files.withIndex()) {
            val name = entry.name.str()
            if (!entry.isDict || name == null) {
                p("timing_file_name", "Timing file $index has no `name`. $REBUILD")
                continue
            }
            if (name in seen) p("timing_file_twice", "The timing names audio file '$name' twice. $REBUILD")
            seen += name
            if (name !in durations) {
                p("timing_file_unlisted", "The timing names audio file '$name', which the recording does not list. The timing belongs to another recording or the file list is wrong.")
            }
            if (entry.state.str() !in FILE_STATES) {
                p("file_state", "Timing file '$name': `state` is ${repr(entry.state)}; it must be one of ${FILE_STATES.joinToString(", ")}. $REBUILD")
            }
            val duration = durations[name]
            val sentences = entry.sentences
            val skips = entry.skips
            if (sentences == null || skips == null) {
                p("timing_file_lists", "Timing file '$name' needs `sentences` and `skips` lists. $REBUILD")
                continue
            }
            val placedStart = LongList()
            val placedEnd = LongList()
            val placedId = LongList()
            var prevId = 0L
            var prevStart = 0L
            var prevEnd = 0L
            var hasPrevious = false
            for (i in 0 until sentences.size) {
                val sid = if (sentences.isDict[i] == 1) sentences.id[i] else NOT_INT
                val where = "In '$name', sentence ${if (sid == NOT_INT) "None" else sid.toString()}"
                if (sid == NOT_INT) {
                    p("sentence_id", "In '$name', a sentence has no whole-number `id`. $REBUILD")
                    continue
                }
                if (count != null && !(0 <= sid && sid < count)) {
                    p("sentence_unknown", "$where does not exist in the text, which has $count sentences (0 to ${count - 1}). The timing was made for another edition or importer version.")
                } else if (included != null && sid !in included) {
                    p("sentence_not_included", "$where is not in the included text, which holds sentences ${included.min} to ${included.max}. $REBUILD")
                }
                val had = owner[sid]
                if (had != null) {
                    if (had == name) p("sentence_twice_file", "$where appears twice in this file. Fix the timing and rebuild.")
                    else p("sentence_two_files", "$where also appears in '$had': a sentence appears in two files. Fix the timing and rebuild.")
                } else {
                    owner[sid] = name
                }
                val problem = interval(where, sentences, i, duration)
                if (problem != null) {
                    p(intervalCode(problem), problem)
                    continue
                }
                val start = sentences.start[i]
                val end = sentences.end[i]
                if (hasPrevious) {
                    if (start < prevStart) {
                        p("out_of_order", "$where starts at $start ms, before sentence $prevId at $prevStart ms: sentences are out of time order. Fix the timing and rebuild.")
                    } else if (start < prevEnd) {
                        p("overlap", "$where starts at $start ms, before sentence $prevId ends at $prevEnd ms: sentence times overlap. Fix the timing and rebuild.")
                    }
                }
                prevId = sid; prevStart = start; prevEnd = end; hasPrevious = true
                placedId.add(sid); placedStart.add(start); placedEnd.add(end)
            }
            val overlaps = Overlaps(placedStart, placedEnd)
            if (placedId.size > 0) {
                var min = placedId[0]
                for (k in 1 until placedId.size) if (placedId[k] < min) min = placedId[k]
                firstOfFile += name to min
            }
            for (number in 0 until skips.size) {
                val where = "In '$name', skip $number"
                if (skips.isDict[number] == 1 && skips.kind[number] !in SKIP_KINDS) {
                    p("skip_kind", "$where: `kind` is ${skips.kindRepr[number]}; it must be one of ${SKIP_KINDS.joinToString(", ")}. $REBUILD")
                }
                val problem = interval(where, skips, number, duration)
                if (problem != null) {
                    p(intervalCode(problem), problem)
                    continue
                }
                val start = skips.start[number]
                val end = skips.end[number]
                // Every sentence the skip overlaps, in file order, as the Python reports them, found
                // without looking at every sentence (Overlaps).
                for (k in overlaps.of(start, end)) {
                    p("skip_overlap", "$where ($start ms to $end ms) overlaps sentence ${placedId[k]} (${placedStart[k]} ms to ${placedEnd[k]} ms): a listener would miss book text. Do not confirm this skip, or fix the timing.")
                }
            }
        }
        // `timing.files` follows the recording's listening order, which is the order playback
        // uses (Timeline places each entry by its file's name).
        val listening = HashMap<String, Int>().also { m -> durations.keys.forEachIndexed { i, n -> m[n] = i } }
        val timed = files.mapNotNull { it.name.str()?.takeIf { n -> n in listening } }.distinct()
        for (k in 0 until timed.size - 1) {
            if (listening[timed[k + 1]]!! < listening[timed[k]]!!) {
                p("timing_file_order", "The timing lists audio file '${timed[k + 1]}' after '${timed[k]}', but the recording plays '${timed[k + 1]}' first: `timing.files` must be in the recording's listening order. $REBUILD")
                break
            }
        }
        // The text of the files, in listening order, must not go back.
        val heard = firstOfFile.filter { it.first in listening }.sortedBy { listening[it.first]!! }
        for (k in 0 until heard.size - 1) {
            val (before, firstBefore) = heard[k]
            val (after, firstAfter) = heard[k + 1]
            if (firstAfter < firstBefore) {
                p("file_order", "The audio files are not in text order: '$after' comes after '$before' but its text (from sentence $firstAfter) comes before (from sentence $firstBefore). Put the files in listening order as the recording lists them, or reject the recording.")
            }
        }
    }

    private fun checkReview(value: JsonValue?) {
        val review = value as? JsonValue.Obj
        if (review == null) {
            p("review_missing", "The `review` section is missing. $REBUILD")
            return
        }
        val reviewed = review["reviewed"]
        if (reviewed !is JsonValue.Bool) p("reviewed_flag", "`review.reviewed` is ${repr(reviewed)}; it must be true or false. $REBUILD")
        val checked = reviewed is JsonValue.Bool && reviewed.value
        val checklist = review["checklist"]
        val checklistGiven = checklist != null && checklist != JsonValue.Null
        if ((checked || checklistGiven) && checklist.str().isNullOrEmpty()) p("checklist", "`review.checklist` must name the checklist version used.")
        val at = review["reviewed_at"]
        if ((checked || (at != null && at != JsonValue.Null)) && at !is JsonValue.Str) p("reviewed_at", "`review.reviewed_at` must be the date and time of the check.")
        val minutes = review["minutes"]
        if ((checked || (minutes != null && minutes != JsonValue.Null)) && (!minutes.isNumber() || !minutes.numberValue()!!.isFinite() || minutes.numberValue()!! < 0)) {
            p("minutes", "`review.minutes` is ${repr(minutes)}; it must be the minutes spent checking.")
        }
        val reviewProblems = (review["problems"] as? JsonValue.Arr)?.items
        if (reviewProblems == null || reviewProblems.any { it !is JsonValue.Str }) {
            p("review_problems", "`review.problems` must be a list of sentences (empty when there is none). $REBUILD")
        }
        val verdict = review["verdict"]
        if (verdict != JsonValue.Null && verdict.str() !in VERDICTS) {
            p("verdict", "`review.verdict` is ${if (verdict == null) "missing" else repr(verdict)}; it must be \"accepted\", \"rejected\" or null. $REBUILD")
        }
        val record = review["record_sha256"]
        if (record != JsonValue.Null && record.str()?.let { HEX64.matches(it) } != true) {
            p("record_sha256", "`review.record_sha256` is ${if (record == null) "missing" else repr(record)}; it must be the 64-digit checksum of the review record, or null. $REBUILD")
        }
        fun times(o: JsonValue.Obj): Boolean {
            val a = o["start_ms"].intOrNull()
            val b = o["end_ms"].intOrNull()
            return a != null && b != null && 0 <= a && a <= b
        }
        val refused = (review["refused_skips"] as? JsonValue.Arr)?.items
        if (refused == null) {
            p("refused_skips", "`review.refused_skips` must be a list of the skips the person refused. $REBUILD")
        } else {
            refused.forEachIndexed { number, row ->
                val o = row as? JsonValue.Obj
                if (o == null || o["file"] !is JsonValue.Str || !times(o) || o["kind"].str() !in SKIP_KINDS) {
                    p("refused_skips", "`review.refused_skips` entry $number must be `{file, start_ms, end_ms, kind}` with whole-number times. $REBUILD")
                }
            }
        }
        val restored = (review["restored"] as? JsonValue.Arr)?.items
        if (restored == null) {
            p("restored", "`review.restored` must be a list of the sentences the check restored. $REBUILD")
        } else {
            restored.forEachIndexed { number, row ->
                val o = row as? JsonValue.Obj
                if (o == null || o["file"] !is JsonValue.Str || (o["id"].intOrNull() ?: -1) < 0 || !times(o)) {
                    p("restored", "`review.restored` entry $number must be `{file, id, start_ms, end_ms}` with whole numbers. $REBUILD")
                }
            }
        }
        if (!checked && !allowUnreviewed) {
            val why = (reviewProblems ?: emptyList()).joinToString("; ") { it.str() ?: repr(it) }.ifEmpty { "no reason recorded" }
            p("not_reviewed", "The pack is marked as not reviewed (built anyway for inspection: $why). It may be previewed but not published or installed.")
        }
    }

    /** What the app cannot represent, though the Python validator would accept it. */
    private fun checkSizes() {
        val max = Int.MAX_VALUE.toLong()
        val t = d.text!!
        val included = (t.fields["included"] as JsonValue.Bool).value
        val tables = if (included) listOf(t.blocks!!, t.chapters!!, t.sentences!!) else emptyList()
        val tooLarge = (t.fields["sentence_count"].intOrNull() ?: 0) > max ||
            (d.top["version"].intOrNull() ?: 0) > max ||
            (included && (t.fields["end"].intOrNull() ?: 0) > max) ||
            tables.any { rows -> (0 until rows.size).any { rows.id[it] > max || (rows.refKind[it] == 1 && rows.ref[it] > max) } }
        if (tooLarge) p("too_large", "An identifier or count of the text is larger than this app can hold (2,147,483,647). The pack is not one the tools build.")
    }
}

// --- the model -------------------------------------------------------------------------------

internal class Builder(private val d: Document) {
    fun build(): PackResult {
        val top = d.top
        val tool = top["tool"] as JsonValue.Obj
        return PackResult.Valid(
            Pack(
                format = PackReader.FORMAT,
                version = top["version"].intOrNull()!!.toInt(),
                tool = Tool(tool["name"].str()!!, tool["version"].str()!!),
                recording = recording(top["recording"] as JsonValue.Obj),
                text = text(d.text!!),
                timing = timing(d.timing!!),
                review = review(top["review"] as JsonValue.Obj),
                work = (top["work"] as? JsonValue.Obj)?.let { w ->
                    Work(w["title"].str()!!, (w["authors"] as JsonValue.Arr).items.map { it.str()!! })
                },
            ),
        )
    }

    private fun idText(v: JsonValue?): String = when (v) {
        is JsonValue.Str -> v.value
        is JsonValue.Num -> if (v.isInt) v.long.toString() else v.double.toString()
        is JsonValue.Bool -> v.value.toString()
        else -> repr(v)
    }

    private fun recording(r: JsonValue.Obj): PackRecording {
        val files = (r["files"] as JsonValue.Arr).items.mapIndexed { i, f ->
            f as JsonValue.Obj
            PackAudioFile(i, f["name"].str()!!, f["size"].intOrNull()!!, f["sha1"].str()!!, f["duration_ms"].intOrNull()!!, f["etag"].str())
        }
        return PackRecording(idText(r["librivox_id"]), r["ia_identifier"].str()!!, files)
    }

    private fun text(t: TextSection): PackText {
        val f = t.fields
        val included = if ((f["included"] as JsonValue.Bool).value) included(t) else null
        return PackText(
            sourceUrl = f["source_url"].str()!!,
            sourceSha256 = f["source_sha256"].str()!!,
            importer = f["importer"].str()!!,
            textSha256 = f["text_sha256"].str()!!,
            gutenbergId = f["gutenberg_id"].intOrNull()!!,
            sentenceCount = f["sentence_count"].intOrNull()!!.toInt(),
            included = included,
        )
    }

    private fun ints(l: LongList, n: Int) = IntArray(n) { l[it].toInt() }

    private fun included(t: TextSection): IncludedText {
        val b = t.blocks!!
        val c = t.chapters!!
        val s = t.sentences!!
        val kinds = BlockKind.values()
        val blocks = Blocks(
            ints(b.id, b.size), ints(b.start, b.size), ints(b.end, b.size),
            IntArray(b.size) { if (b.refKind[it] == 1) b.ref[it].toInt() else -1 },
            Array(b.size) { kinds[b.kind[it]] },
        )
        val chapters = (0 until c.size).map {
            Chapter(c.id[it].toInt(), c.title[it]!!, c.start[it].toInt(), c.end[it].toInt(), minOf(c.level[it], Int.MAX_VALUE.toLong()).toInt())
        }
        val sentences = Sentences(ints(s.id, s.size), ints(s.start, s.size), ints(s.end, s.size), ints(s.ref, s.size))
        val notices = (t.fields["notices"] as JsonValue.Arr).items.map { it.str() ?: repr(it) }
        return IncludedText(
            t.fields["start"].intOrNull()!!.toInt(), t.fields["end"].intOrNull()!!.toInt(),
            t.fields["included_sha256"].str()!!, t.body.str()!!, blocks, chapters, sentences, notices, d.highlights,
        )
    }

    private fun timing(t: TimingSection): Timing {
        val files = t.files!!.map { e ->
            val s = e.sentences!!
            val k = e.skips!!
            FileTiming(
                e.name.str()!!, e.state.str()!!,
                TimedSentences(ints(s.id, s.size), s.start.a.copyOf(s.size), s.end.a.copyOf(s.size)),
                (0 until k.size).map { Skip(k.start[it], k.end[it], k.kind[it]!!) },
            )
        }
        // Validated: pairs of whole numbers below sentence_count, which fits an Int.
        val unread = (t.unread as JsonValue.Arr).items.map { pair ->
            val items = (pair as JsonValue.Arr).items
            items[0].intOrNull()!!.toInt()..items[1].intOrNull()!!.toInt()
        }
        return Timing(t.method.str()!!, files, unread)
    }

    private fun review(r: JsonValue.Obj) = Review(
        reviewed = (r["reviewed"] as JsonValue.Bool).value,
        checklist = r["checklist"].str(),
        reviewedAt = r["reviewed_at"].str(),
        minutes = r["minutes"].numberValue(),
        problems = ((r["problems"] as? JsonValue.Arr)?.items ?: emptyList()).map { it.str() ?: repr(it) },
        verdict = r["verdict"].str(),
        recordSha256 = r["record_sha256"].str(),
        hasReviewEdits = listOf("restored", "refused_skips").any { (r[it] as JsonValue.Arr).items.isNotEmpty() },
    )
}

/**
 * The placed sentences of one file ([starts], [ends], in file order), to find those a skip
 * `[start, end)` overlaps without comparing it with every one. They are sorted by start once,
 * with the greatest end so far: a search walks back from the last sentence starting before the
 * skip's end while that greatest end is past the skip's start. Every sentence it passes on the
 * way to the one that holds that greatest end lies under the skip or before that one, which does
 * overlap it, so a skip costs O(log n) plus the overlaps it reports, or one walk that reports at
 * least one problem; with [PackReader.MAX_PROBLEMS] the whole check stays near linear.
 */
internal class Overlaps(starts: LongList, ends: LongList) {
    private val size = starts.size
    private val order: IntArray = (0 until size).sortedWith(compareBy({ starts[it] }, { it })).toIntArray()
    private val start = LongArray(size) { starts[order[it]] }
    private val end = LongArray(size) { ends[order[it]] }
    private val maxEnd = LongArray(size).also { m -> for (i in 0 until size) m[i] = if (i == 0) end[0] else maxOf(m[i - 1], end[i]) }

    /** The file-order indexes of the sentences that overlap `[from, to)`, ascending. */
    fun of(from: Long, to: Long): IntArray {
        var lo = 0
        var hi = size
        while (lo < hi) { val mid = (lo + hi) ushr 1; if (start[mid] < to) lo = mid + 1 else hi = mid }
        val found = ArrayList<Int>()
        var k = lo - 1
        while (k >= 0 && maxEnd[k] > from) {
            if (end[k] > from) found += order[k]
            k--
        }
        return found.toIntArray().also { it.sort() }
    }
}
