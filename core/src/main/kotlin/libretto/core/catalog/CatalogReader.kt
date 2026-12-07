package libretto.core.catalog

import libretto.core.JsonException
import libretto.core.JsonReader
import libretto.core.JsonValue
import java.io.InputStream

/** Receives the recordings of a catalog file one at a time, in the file's order. */
fun interface CatalogSink {
    fun recording(recording: CatalogRecording)
}

sealed class CatalogReadResult {
    data class Read(val header: CatalogHeader) : CatalogReadResult()
    data class Refused(val problems: List<CatalogProblem>) : CatalogReadResult()
}

sealed class DetailReadResult {
    data class Read(val files: List<AudioFile>) : DetailReadResult()
    data class Refused(val problems: List<CatalogProblem>) : DetailReadResult()
}

/**
 * Reads and checks a published catalog (docs/formats.md section 15): shape 1's `catalog.json`,
 * shape 2's `index.json`, or one of shape 2's detail files.
 *
 * It refuses what `libretto_tools.catalog_build.validate` refuses, check for check, each with a
 * stable code: `not_json`, `not_object`, `format`, `kind`, `field` (a field missing or of the
 * wrong kind), `ids`, `rank`, `work`, `file_count`, `file`, `file_reader`, `one_reader`. Beyond
 * them it refuses only what the app cannot hold: a whole number above 2^31 - 1 where the app keeps
 * an Int (`too_large`).
 *
 * Memory: the file is read through a fixed buffer and each recording is handed to the
 * [CatalogSink] as soon as it is read and checked; only one recording is held as a tree at a time,
 * and what is kept across recordings is two whole numbers per recording (its id and work, for the
 * checks that span the file) and the set of ranks. A recording reaches the sink only while the file
 * has shown no problem, but the file may still be refused after the last recording (an unknown
 * `work`, a missing header field): a sink keeps what it receives aside until [read] returns [CatalogReadResult.Read].
 */
object CatalogReader {
    const val FORMAT = 1
    const val DETAIL_KIND = "libretto-catalog-detail"

    /** The largest author or translator id a catalog may give (2^31 - 2); the least is 1. */
    const val MAX_PERSON_ID = Int.MAX_VALUE - 1L

    fun read(stream: InputStream, sink: CatalogSink, maxProblems: Int = 20): CatalogReadResult {
        val problems = Problems(maxProblems)
        val state = FileState()
        try {
            readFile(JsonReader.fromStream(stream), sink, problems, state)
        } catch (e: JsonException) {
            return CatalogReadResult.Refused(listOf(CatalogProblem("not_json", "The file is not valid JSON (${e.message}): it is damaged or not a catalog.")))
        } catch (e: Full) {
            // enough problems to refuse the file; the rest is not read
        }
        if (problems.list.isNotEmpty()) return CatalogReadResult.Refused(problems.list)
        return CatalogReadResult.Read(state.header!!)
    }

    /**
     * What a catalog file says about itself, read from the fields before its recordings (the
     * builder writes them first) without reading any recording; null when they are not there. Only a
     * hint, to skip a catalog that is already in use: [read] still decides.
     */
    fun peek(stream: InputStream): CatalogIdentity? = try {
        val r = JsonReader.fromStream(stream)
        if (r.peek() != JsonReader.Kind.BEGIN_OBJECT) null else {
            r.beginObject()
            val seen = HashMap<String, JsonValue>()
            while (r.hasNext()) {
                val name = r.nextName()
                if (name == "recordings") break
                seen[name] = r.readValue()
            }
            val format = (seen["format"] as? JsonValue.Num)?.takeIf { it.isInt }?.long
            val shape = shapeOf(seen["kind"])
            val date = seen["catalog_date"].str()?.takeIf(::isDate)
            val sha = seen["copy_sha256"].str()
            val selection = Selection.entries.firstOrNull { it.value == seen["selection"].str() }
            if (format == null || format > Int.MAX_VALUE || shape == null || date == null || sha == null || selection == null) null
            else CatalogIdentity(format.toInt(), shape, date, sha, selection)
        }
    } catch (e: JsonException) {
        null
    }

    /** A detail file of shape 2, checked against the recording the index gives. */
    fun readDetail(stream: InputStream, recording: CatalogRecording): DetailReadResult {
        val value = try {
            JsonReader.fromStream(stream).let { r -> r.readValue().also { r.endDocument() } }
        } catch (e: JsonException) {
            return DetailReadResult.Refused(listOf(CatalogProblem("not_json", "The detail file is not valid JSON (${e.message}).")))
        }
        val p = Problems(20)
        try {
            val o = value as? JsonValue.Obj ?: return DetailReadResult.Refused(listOf(CatalogProblem("not_object", "The detail file is not a JSON object.")))
            if (!isExactly(o["format"], FORMAT.toLong())) p.add("format", "The detail file's format is not $FORMAT.")
            else if (o["kind"].str() != DETAIL_KIND) p.add("kind", "The file is not a detail file (kind ${repr(o["kind"])}).")
            else if (!isExactly(o["id"], recording.id.toLong())) p.add("field", "The detail file names recording ${repr(o["id"])}, not ${recording.id}.")
            else {
                val files = files(o["files"], recording.readers.map { it.id }.toSet(), "recording ${recording.id} detail", p)
                if (files != null) checkFilesAgainst(recording.id, recording.fileCount, recording.oneReader, files, p)
                if (p.list.isEmpty()) return DetailReadResult.Read(files!!)
            }
        } catch (e: Full) {
        }
        return DetailReadResult.Refused(p.list)
    }

    /**
     * A recording held as a tree, checked as one recording of a file of [shape] (null: either), or
     * null with the reasons in [problems]. Used by the reader, and by a store that keeps a
     * recording as JSON.
     */
    internal fun recording(value: JsonValue, shape: CatalogShape?, problems: Problems): CatalogRecording? =
        RecordingCheck(problems).run(value, shape)

    // --- the main file -------------------------------------------------------------------------

    private class FileState {
        var format: JsonValue? = null
        var kind: JsonValue? = null
        var formatSeen = false
        var kindSeen = false
        val fields = HashMap<String, JsonValue>()
        var count = 0
        var lastId = 0L
        val ids = IntList()
        val works = IntList()
        val ranks = HashSet<Int>()
        var withFiles = 0
        var withoutFiles = 0
        var header: CatalogHeader? = null
    }

    private fun shapeOf(kind: JsonValue?): CatalogShape? = CatalogShape.entries.firstOrNull { it.kind == kind.str() }

    private fun checkFormatAndKind(state: FileState, p: Problems): Boolean {
        if (!isExactly(state.format, FORMAT.toLong())) {
            p.add("format", "The catalog's format is ${repr(state.format)}, not $FORMAT: this app cannot read it.")
            throw Full()
        }
        if (shapeOf(state.kind) == null) {
            p.add("kind", "The file's kind ${repr(state.kind)} is not a catalog.")
            throw Full()
        }
        return true
    }

    private fun readFile(r: JsonReader, sink: CatalogSink, p: Problems, s: FileState) {
        if (r.peek() != JsonReader.Kind.BEGIN_OBJECT) {
            r.skipValue(); r.endDocument()
            p.add("not_object", "The file is not a JSON object, so it is not a catalog.")
            return
        }
        r.beginObject()
        var recordingsSeen = false
        while (r.hasNext()) {
            when (val name = r.nextName()) {
                "format" -> { s.format = r.readValue(); s.formatSeen = true }
                "kind" -> { s.kind = r.readValue(); s.kindSeen = true }
                "recordings" -> {
                    // The builder writes the header first; a file that does not is still read, its
                    // format and kind checked at the end.
                    if (s.formatSeen && s.kindSeen) checkFormatAndKind(s, p)
                    if (r.peek() != JsonReader.Kind.BEGIN_ARRAY) {
                        r.skipValue()
                        p.add("field", "recordings: not a list")
                    } else {
                        recordingsSeen = true
                        r.beginArray()
                        while (r.hasNext()) oneRecording(r.readValue(), sink, p, s)
                        r.endArray()
                    }
                }
                else -> s.fields[name] = r.readValue()
            }
        }
        r.endObject()
        r.endDocument()
        checkFormatAndKind(s, p)
        val shape = shapeOf(s.kind)!!
        if (!recordingsSeen && p.list.none { it.message.startsWith("recordings") }) p.add("field", "recordings: not a list")
        if (shape == CatalogShape.ONE_FILE && s.withoutFiles > 0) p.add("field", "${s.withoutFiles} recordings have no files, which shape 1 holds")
        if (shape == CatalogShape.INDEX && s.withFiles > 0) p.add("field", "${s.withFiles} recordings hold files: an index holds no files")
        val header = header(shape, s, p)
        if (header?.selection == Selection.ALL) {
            val ids = s.ids.toArray()
            for (i in 0 until s.works.size) {
                val w = s.works[i]
                if (java.util.Arrays.binarySearch(ids, w) < 0) p.add("work", "recording ${ids.getOrNull(i)}: work $w is not a recording of the catalog")
            }
        }
        if (p.list.isEmpty()) s.header = header
    }

    private fun oneRecording(value: JsonValue, sink: CatalogSink, p: Problems, s: FileState) {
        val o = value as? JsonValue.Obj
        val rid = o?.get("id")
        val before = p.list.size
        if (!isCount(rid, 1) || (rid as JsonValue.Num).long <= s.lastId) {
            p.add("ids", "recording ids are not whole numbers in increasing order at ${repr(rid)}")
        } else {
            s.lastId = rid.long
        }
        val shape = if (s.kindSeen) shapeOf(s.kind) else null
        val rec = RecordingCheck(p).run(value, shape)
        if (o != null) {
            if ("files" in o.fields) s.withFiles++ else s.withoutFiles++
        }
        if (rec != null) {
            if (!s.ranks.add(rec.rank)) p.add("rank", "recording ${rec.id}: rank ${rec.rank} is repeated")
            s.ids.add(rec.id)
            s.works.add(rec.work)
        }
        s.count++
        if (rec != null && p.list.size == before && p.list.isEmpty()) sink.recording(rec)
    }

    private fun header(shape: CatalogShape, s: FileState, p: Problems): CatalogHeader? {
        val h = s.fields
        val c = Fields(p, "")
        val date = c.string(h["catalog_date"], "catalog_date")
        if (date != null && !isDate(date)) p.add("field", "catalog_date: ${repr(h["catalog_date"])} is not a date YYYY-MM-DD")
        val readAt = c.string(h["downloads_read_at"], "downloads_read_at")
        val sha = h["copy_sha256"].str()
        if (sha == null || !HEX64.matches(sha)) p.add("field", "copy_sha256")
        val tool = h["tool"] as? JsonValue.Obj
        val toolName = tool?.get("name").str()
        val toolVersion = tool?.get("version").str()
        if (toolName == null || toolVersion == null) p.add("field", "tool")
        val selection = Selection.entries.firstOrNull { it.value == h["selection"].str() }
        if (selection == null) p.add("field", "selection")
        val rights = (h["rights"] as? JsonValue.Obj)?.let { o ->
            when (o["rule"].str()) {
                "none" -> RightsRule("none")
                "death-year" -> if (isCount(o["term_years"]) && isInt(o["year"])) {
                    RightsRule("death-year", c.int(o["term_years"], "rights.term_years"), c.int(o["year"], "rights.year"))
                } else null
                else -> null
            }
        }
        if (rights == null) p.add("field", "rights")
        val left = h["left_out"] as? JsonValue.Obj
        if (left == null || !isCount(left["no_audio"]) || !isCount(left["rights"])) p.add("field", "left_out")
        if (p.list.isNotEmpty()) return null
        return CatalogHeader(
            shape, date!!, sha!!, readAt!!, toolName!!, toolVersion!!, selection!!, rights!!,
            c.int(left!!["no_audio"], "left_out.no_audio"), c.int(left["rights"], "left_out.rights"), s.count,
        )
    }

    // --- one recording -------------------------------------------------------------------------

    private class RecordingCheck(val p: Problems) {
        fun run(value: JsonValue, shape: CatalogShape?): CatalogRecording? {
            val o = value as? JsonValue.Obj
            val where = "recording ${o?.get("id")?.let { repr(it) } ?: "?"}"
            if (o == null) { p.add("field", "$where: not an object"); return null }
            val before = p.list.size
            val f = Fields(p, "$where.")
            val title = f.string(o["title"], "title")
            val sortTitle = f.string(o["sort_title"], "sort_title")
            val language = f.string(o["language"], "language")
            val description = f.string(o["description"], "description")
            val ia = f.string(o["ia_identifier"], "ia_identifier")
            val librivox = f.string(o["librivox_url"], "librivox_url")
            val authors = people(o["authors"], "$where.authors")
            val translators = people(o["translators"], "$where.translators")
            val readersV = o["readers"]
            val readers = (readersV as? JsonValue.Arr)?.items?.map { x ->
                val xo = x as? JsonValue.Obj
                if (xo == null || !isInt(xo["id"]) || xo["name"].str() == null) null
                else Reader(f.int(xo["id"], "readers.id"), xo["name"].str()!!)
            }
            if (readers == null || readers.any { it == null }) p.add("field", "$where.readers")
            val oneReader = (o["one_reader"] as? JsonValue.Bool)?.value
            if (oneReader == null) p.add("field", "$where.one_reader")
            val seconds = f.count(o["seconds"], "seconds")
            val fileCount = f.count(o["file_count"], "file_count")
            val missing = f.count(o["missing_files"], "missing_files")
            val downloads = f.nullableCount(o, "downloads")
            val month = f.nullableCount(o, "downloads_month")
            val rank = f.count(o["rank"], "rank", least = 1)
            val work = f.count(o["work"], "work", least = 1)
            val id = if (isCount(o["id"], 1)) f.int(o["id"], "id") else null
            val genres = (o["genres"] as? JsonValue.Arr)?.items?.map { it.str() }
            if (genres == null || genres.any { it == null }) p.add("field", "$where.genres")
            val textSource = textSource(o, where)
            val offersO = o["offers"] as? JsonValue.Obj
            val offers = offersO?.let {
                val a = (it["read_along"] as? JsonValue.Bool)?.value
                val t = (it["transcript"] as? JsonValue.Bool)?.value
                val x = (it["text"] as? JsonValue.Bool)?.value
                if (a == null || t == null || x == null) null else Offers(a, t, x)
            }
            if (offers == null) p.add("field", "$where.offers")
            val readerIds = readers?.filterNotNull()?.map { it.id }?.toSet() ?: emptySet()
            var files: List<AudioFile>? = null
            if ("files" in o.fields) {
                if (shape == CatalogShape.INDEX) p.add("field", "$where: an index holds no files")
                else files = files(o["files"], readerIds, where, p)
            } else if (shape == CatalogShape.ONE_FILE) {
                p.add("field", "$where.files: not a list")
            }
            if (files != null && fileCount != null && oneReader != null && id != null) checkFilesAgainst(id, fileCount, oneReader, files, p)
            if (p.list.size > before || id == null) return null
            return CatalogRecording(
                id, title!!, sortTitle!!, authors!!, translators!!, language!!, readers!!.map { it!! }, oneReader!!,
                seconds!!, fileCount!!, missing!!, files, genres!!.map { it!! }, description!!, ia!!, downloads.value,
                month.value, rank!!, work!!, textSource.value, offers!!, librivox!!,
            )
        }

        private fun people(v: JsonValue?, where: String): List<Person>? {
            val list = (v as? JsonValue.Arr)?.items
            if (list == null) { p.add("field", "$where: not a list"); return null }
            val before = p.list.size
            val out = list.mapIndexed { n, x -> person(x, "$where[$n]") }
            return if (p.list.size > before) null else out.map { it!! }
        }

        private fun person(v: JsonValue, where: String): Person? {
            val o = v as? JsonValue.Obj ?: run { p.add("field", "$where: not an object"); return null }
            val before = p.list.size
            val f = Fields(p, "$where.")
            val idV = o["id"]
            // LibriVox's ids are small; 1 to 2147483646 is what the store keeps (as id + 1, 0 for none).
            if ("id" !in o.fields || !(idV == JsonValue.Null || (isCount(idV, 1) && (idV as JsonValue.Num).long <= MAX_PERSON_ID))) p.add("field", "$where.id")
            val first = f.string(o["first_name"], "first_name")
            val last = f.string(o["last_name"], "last_name")
            val born = f.nullableString(o, "born")
            val died = f.nullableString(o, "died")
            val dy = o["death_year"]
            if ("death_year" !in o.fields || !(dy == JsonValue.Null || isInt(dy))) p.add("field", "$where.death_year")
            if (p.list.size > before) return null
            return Person(
                if (idV == JsonValue.Null) null else f.int(idV, "id"), first!!, last!!, born.value, died.value,
                if (dy == JsonValue.Null) null else f.int(dy, "death_year"),
            ).takeIf { p.list.size == before }
        }

        private fun textSource(o: JsonValue.Obj, where: String): Holder<TextSource?> {
            if ("text_source" !in o.fields) { p.add("field", "$where.text_source"); return Holder(null) }
            val v = o["text_source"]
            if (v == JsonValue.Null) return Holder(null)
            val t = v as? JsonValue.Obj
            val url = t?.get("url").str()
            val kind = TextSourceKind.entries.firstOrNull { it.value == t?.get("kind").str() }
            val g = t?.get("gutenberg_id")
            val gOk = t != null && "gutenberg_id" in t.fields && (g == JsonValue.Null || isCount(g, 1))
            if (url == null || kind == null || !gOk) { p.add("field", "$where.text_source"); return Holder(null) }
            return Holder(TextSource(url, kind, if (g == JsonValue.Null) null else Fields(p, "$where.").int(g, "text_source.gutenberg_id")))
        }
    }

    private fun files(v: JsonValue?, readerIds: Set<Int>, where: String, p: Problems): List<AudioFile>? {
        val list = (v as? JsonValue.Arr)?.items ?: run { p.add("field", "$where.files: not a list"); return null }
        val before = p.list.size
        val out = ArrayList<AudioFile>(list.size)
        // A recording can have hundreds of files: nothing here makes a message, a pattern match or
        // a helper object unless there is a problem to report (this runs in Android's interpreter in
        // a debuggable build, where each of them costs in full).
        for (n in list.indices) {
            val x = list[n]
            val o = x as? JsonValue.Obj ?: run { p.add("file", "$where.files[$n]: not an object"); null } ?: continue
            val b = p.list.size
            val title = o["title"].str() ?: run { p.add("file", "$where.files[$n].title"); null }
            val secondsV = o["seconds"]
            val seconds = if (isCount(secondsV)) fileInt(secondsV, p, where, n, "seconds") else { p.add("file", "$where.files[$n].seconds"); null }
            val readers = (o["readers"] as? JsonValue.Arr)?.items
            var readerList: List<Int>? = null
            if (readers == null || !readers.all { isInt(it) }) p.add("file", "$where.files[$n].readers")
            else {
                val ids = ArrayList<Int>(readers.size)
                for (r in readers) ids += fileInt(r, p, where, n, "readers")
                readerList = ids
                for (id in ids) if (id !in readerIds) { p.add("file_reader", "$where.files[$n].readers: a reader not among the recording's readers"); break }
            }
            val hasName = "name" in o.fields
            val hasUrl = "url" in o.fields
            val address = if (hasName) o["name"].str() else o["url"].str()
            if (hasName == hasUrl) p.add("file", "$where.files[$n]: needs exactly one of name and url")
            else if (address.isNullOrEmpty()) p.add("file", "$where.files[$n]: an empty address")
            val sizeV = o["size"]
            if ("size" !in o.fields || !(sizeV == JsonValue.Null || isCount(sizeV))) p.add("file", "$where.files[$n].size")
            val shaV = o["sha1"]
            if ("sha1" !in o.fields || !(shaV == JsonValue.Null || isHex(shaV.str(), 40))) p.add("file", "$where.files[$n].sha1")
            if (p.list.size == b) {
                out += AudioFile(
                    title!!, seconds!!, readerList!!, if (hasName) address else null, if (hasUrl) address else null,
                    (sizeV as? JsonValue.Num)?.long, shaV.str(),
                )
            }
        }
        return if (p.list.size > before) null else out
    }

    private fun checkFilesAgainst(id: Int, fileCount: Int, oneReader: Boolean, files: List<AudioFile>, p: Problems) {
        if (fileCount != files.size) p.add("file_count", "recording $id.file_count is not the number of files")
        if (oneReader) {
            val first = files.firstOrNull()?.readers
            if (first == null || first.size != 1 || files.any { it.readers != first }) {
                p.add("one_reader", "recording $id.one_reader is true but the files do not all name one reader")
            }
        }
    }

    // --- small helpers -------------------------------------------------------------------------

    private val HEX64 = Regex("[0-9a-f]{64}")

    /**
     * A catalog's date: `YYYY-MM-DD` in ASCII digits (docs/formats.md section 15). The phone names
     * its catalog files by it, so nothing else may pass.
     */
    internal fun isDate(s: String): Boolean = DATE.matches(s)

    private val DATE = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")

    /** [s] is [length] lower-case hexadecimal digits: `[0-9a-f]{length}`, without a pattern match. */
    private fun isHex(s: String?, length: Int): Boolean {
        if (s == null || s.length != length) return false
        for (i in 0 until length) {
            val c = s[i].code
            if (!((c >= '0'.code && c <= '9'.code) || (c >= 'a'.code && c <= 'f'.code))) return false
        }
        return true
    }

    /** As [Fields.int], for field [name] of file [n] of [where]. */
    private fun fileInt(v: JsonValue?, p: Problems, where: String, n: Int, name: String): Int {
        val x = (v as JsonValue.Num).long
        if (x > Int.MAX_VALUE || x < Int.MIN_VALUE) { p.add("too_large", "$where.files[$n].$name: $x is larger than this app can hold"); return 0 }
        return x.toInt()
    }

    private class Holder<T>(val value: T)

    private class Fields(val p: Problems, val where: String) {
        fun string(v: JsonValue?, name: String): String? = v.str() ?: run { p.add("field", "$where$name"); null }

        fun nullableString(o: JsonValue.Obj, name: String): Holder<String?> {
            val v = o[name]
            if (name !in o.fields || !(v == JsonValue.Null || v is JsonValue.Str)) { p.add("field", "$where$name"); return Holder(null) }
            return Holder(v.str())
        }

        fun count(v: JsonValue?, name: String, least: Long = 0): Int? =
            if (isCount(v, least)) int(v, name) else { p.add("field", "$where$name"); null }

        fun nullableCount(o: JsonValue.Obj, name: String): Holder<Long?> {
            val v = o[name]
            if (name !in o.fields || !(v == JsonValue.Null || isCount(v))) { p.add("field", "$where$name"); return Holder(null) }
            return Holder((v as? JsonValue.Num)?.long)
        }

        /** A whole number the app keeps as an Int. */
        fun int(v: JsonValue?, name: String): Int {
            val n = (v as JsonValue.Num).long
            if (n > Int.MAX_VALUE || n < Int.MIN_VALUE) { p.add("too_large", "$where$name: $n is larger than this app can hold"); return 0 }
            return n.toInt()
        }
    }
}

/** Problems found so far; [Full] is thrown once there are enough to refuse the file. */
internal class Problems(private val max: Int) {
    val list = ArrayList<CatalogProblem>()
    fun add(code: String, message: String) {
        list += CatalogProblem(code, message)
        if (list.size >= max) throw Full()
    }
}

internal class Full : RuntimeException(null, null, false, false)

internal class IntList(capacity: Int = 1024) {
    private var a = IntArray(capacity)
    var size = 0
        private set
    fun add(v: Int) {
        if (size == a.size) a = a.copyOf(size * 2)
        a[size++] = v
    }
    operator fun get(i: Int) = a[i]
    fun clear() { size = 0 }
    fun toArray(): IntArray = a.copyOf(size)
}

private fun JsonValue?.str(): String? = (this as? JsonValue.Str)?.value
private fun isInt(v: JsonValue?) = v is JsonValue.Num && v.isInt
private fun isCount(v: JsonValue?, least: Long = 0) = v is JsonValue.Num && v.isInt && v.long >= least
private fun isExactly(v: JsonValue?, n: Long) = v is JsonValue.Num && v.isInt && v.long == n

private fun repr(v: JsonValue?): String = when (v) {
    null -> "missing"
    JsonValue.Null -> "null"
    is JsonValue.Str -> "\"" + v.value + "\""
    is JsonValue.Num -> if (v.isInt) v.long.toString() else v.double.toString()
    is JsonValue.Bool -> v.value.toString()
    is JsonValue.Arr -> "[...]"
    is JsonValue.Obj -> "{...}"
}
