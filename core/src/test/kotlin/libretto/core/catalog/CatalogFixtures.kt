package libretto.core.catalog

import libretto.core.JsonReader
import libretto.core.JsonValue
import java.io.File

/** The shared catalog fixtures in testdata/catalog/, written by the Python builder, read in place. */
object CatalogFixtures {
    private val repoRoot = File(System.getProperty("libretto.repoRoot") ?: error("libretto.repoRoot is not set"))
    val dir = File(repoRoot, "testdata/catalog")
    val oneFile = File(dir, "one-file/catalog.json")
    val index = File(dir, "split/index.json")
    val prepared = File(dir, "prepared/catalog.json")
    fun detail(id: Int) = File(dir, "split/recordings/$id.json")

    /** A fixture as a tree, to change one thing in a test. */
    fun tree(file: File): JsonValue.Obj = JsonReader.fromString(file.readText()).readValue() as JsonValue.Obj

    fun read(file: File): Pair<CatalogReadResult, List<CatalogRecording>> = read(file.readBytes())

    fun read(bytes: ByteArray): Pair<CatalogReadResult, List<CatalogRecording>> {
        val got = ArrayList<CatalogRecording>()
        val result = CatalogReader.read(bytes.inputStream(), object : CatalogSink {
            override fun recording(recording: CatalogRecording) { got += recording }
        })
        return result to got
    }

    fun recordings(file: File): List<CatalogRecording> {
        val (result, got) = read(file)
        check(result is CatalogReadResult.Read) { "$file refused: $result" }
        return got
    }
}

/** Compact JSON of a tree, as the builder writes it. */
fun JsonValue.toJson(): String = StringBuilder().also { write(it, this) }.toString()

private fun write(out: StringBuilder, v: JsonValue) {
    when (v) {
        is JsonValue.Obj -> {
            out.append('{')
            v.fields.entries.forEachIndexed { i, (k, x) ->
                if (i > 0) out.append(',')
                str(out, k); out.append(':'); write(out, x)
            }
            out.append('}')
        }
        is JsonValue.Arr -> {
            out.append('[')
            v.items.forEachIndexed { i, x -> if (i > 0) out.append(','); write(out, x) }
            out.append(']')
        }
        is JsonValue.Str -> str(out, v.value)
        is JsonValue.Num -> out.append(if (v.isInt) v.long.toString() else v.double.toString())
        is JsonValue.Bool -> out.append(v.value)
        JsonValue.Null -> out.append("null")
    }
}

private fun str(out: StringBuilder, s: String) {
    out.append('"')
    for (c in s) when {
        c == '"' -> out.append("\\\"")
        c == '\\' -> out.append("\\\\")
        c == '\n' -> out.append("\\n")
        c < ' ' -> out.append(String.format("\\u%04x", c.code))
        else -> out.append(c)
    }
    out.append('"')
}

/** Helpers to change a tree. */
fun JsonValue.Obj.with(name: String, value: JsonValue?): JsonValue.Obj =
    JsonValue.Obj(LinkedHashMap(fields).apply { if (value == null) remove(name) else put(name, value) })

fun JsonValue.Obj.recordings(): List<JsonValue.Obj> = (fields["recordings"] as JsonValue.Arr).items.map { it as JsonValue.Obj }

fun JsonValue.Obj.withRecording(index: Int, change: (JsonValue.Obj) -> JsonValue.Obj): JsonValue.Obj {
    val list = recordings().toMutableList()
    list[index] = change(list[index])
    return with("recordings", JsonValue.Arr(list))
}

fun JsonValue.Obj.files(): List<JsonValue.Obj> = (fields["files"] as JsonValue.Arr).items.map { it as JsonValue.Obj }

fun JsonValue.Obj.withFile(index: Int, change: (JsonValue.Obj) -> JsonValue.Obj): JsonValue.Obj {
    val list = files().toMutableList()
    list[index] = change(list[index])
    return with("files", JsonValue.Arr(list))
}

fun int(n: Long) = JsonValue.Num(true, n, n.toDouble())
fun str(s: String) = JsonValue.Str(s)
fun bool(b: Boolean) = JsonValue.Bool(b)
