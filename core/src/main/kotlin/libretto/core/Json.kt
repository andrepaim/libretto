package libretto.core

import java.io.InputStream
import java.io.InputStreamReader
import java.io.Reader
import java.io.StringReader
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/** The document is not JSON (RFC 8259), or not readable as UTF-8. */
class JsonException(message: String) : Exception(message)

/**
 * A small JSON value. Used only for the small parts of a document (one row of a table, a
 * section of a few fields); large arrays are read one element at a time with [JsonReader].
 */
sealed class JsonValue {
    data class Obj(val fields: Map<String, JsonValue>) : JsonValue() {
        operator fun get(name: String): JsonValue? = fields[name]
    }

    data class Arr(val items: List<JsonValue>) : JsonValue()

    data class Str(val value: String) : JsonValue()

    /**
     * A number. [isInt] is true for an integer literal (no fraction, no exponent), as Python's
     * `json` gives an `int`. An integer beyond the range of a Long is still an integer, clamped to
     * [Long.MAX_VALUE] or `Long.MIN_VALUE + 1`, which keeps every comparison the validator makes.
     */
    data class Num(val isInt: Boolean, val long: Long, val double: Double) : JsonValue()

    data class Bool(val value: Boolean) : JsonValue()

    object Null : JsonValue() {
        override fun toString() = "null"
    }
}

/**
 * A pull reader of JSON, strict as RFC 8259 and as Python's `json.loads` in its default strict
 * mode, except that `NaN` and `Infinity`, which Python accepts, are refused. It reads from a
 * [Reader] through a fixed buffer, so a document of several megabytes is never held whole
 * besides what the caller keeps. A repeated key in an object keeps its last value, as Python's
 * does. It needs nothing beyond `java.io`, so it runs unchanged on Android.
 */
class JsonReader private constructor(private val input: Reader) {
    enum class Kind { BEGIN_OBJECT, END_OBJECT, BEGIN_ARRAY, END_ARRAY, NAME, STRING, NUMBER, BOOLEAN, NULL, END_DOCUMENT }

    companion object {
        const val MAX_DEPTH = 512

        fun fromString(s: String) = JsonReader(StringReader(s))

        /** UTF-8 only; malformed bytes and a byte-order mark are refused, as Python refuses them. */
        fun fromStream(stream: InputStream): JsonReader {
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            return JsonReader(InputStreamReader(stream, decoder))
        }

        private const val EMPTY_DOCUMENT = 0
        private const val NONEMPTY_DOCUMENT = 1
        private const val EMPTY_ARRAY = 2
        private const val NONEMPTY_ARRAY = 3
        private const val EMPTY_OBJECT = 4
        private const val DANGLING_NAME = 5
        private const val NONEMPTY_OBJECT = 6
    }

    private val buffer = CharArray(8192)
    private var pos = 0
    private var limit = 0
    private var offset = 0L // characters consumed before buffer[0], for messages

    private var stack = IntArray(32).also { it[0] = EMPTY_DOCUMENT }
    private var depth = 1
    private var peeked: Kind? = null

    private fun fail(what: String): Nothing = throw JsonException("$what at character ${offset + pos}")

    private fun fill(): Boolean {
        if (pos < limit) return true
        offset += limit
        pos = 0
        limit = 0
        val n = try {
            input.read(buffer, 0, buffer.size)
        } catch (e: CharacterCodingException) {
            throw JsonException("The bytes are not valid UTF-8 near character $offset")
        }
        if (n <= 0) return false
        limit = n
        return true
    }

    private fun nextNonSpace(): Int {
        while (true) {
            if (!fill()) return -1
            val c = buffer[pos]
            if (c == ' ' || c == '\n' || c == '\r' || c == '\t') pos++ else return c.code
        }
    }

    private fun push(state: Int) {
        if (depth >= MAX_DEPTH) fail("Nesting deeper than $MAX_DEPTH")
        if (depth == stack.size) stack = stack.copyOf(depth * 2)
        stack[depth++] = state
    }

    fun peek(): Kind {
        peeked?.let { return it }
        val k = doPeek()
        peeked = k
        return k
    }

    private fun doPeek(): Kind {
        when (stack[depth - 1]) {
            EMPTY_ARRAY -> {
                stack[depth - 1] = NONEMPTY_ARRAY
                if (nextNonSpace() == ']'.code) return Kind.END_ARRAY
            }
            NONEMPTY_ARRAY -> {
                when (nextNonSpace()) {
                    ']'.code -> return Kind.END_ARRAY
                    ','.code -> pos++
                    else -> fail("Expected ',' or ']'")
                }
            }
            EMPTY_OBJECT, NONEMPTY_OBJECT -> {
                val state = stack[depth - 1]
                stack[depth - 1] = DANGLING_NAME
                val c = nextNonSpace()
                if (state == NONEMPTY_OBJECT) {
                    when (c) {
                        '}'.code -> return Kind.END_OBJECT
                        ','.code -> pos++
                        else -> fail("Expected ',' or '}'")
                    }
                    if (nextNonSpace() != '"'.code) fail("Expected a name")
                    return Kind.NAME
                }
                if (c == '}'.code) return Kind.END_OBJECT
                if (c != '"'.code) fail("Expected a name")
                return Kind.NAME
            }
            DANGLING_NAME -> {
                stack[depth - 1] = NONEMPTY_OBJECT
                if (nextNonSpace() != ':'.code) fail("Expected ':'")
                pos++
            }
            EMPTY_DOCUMENT -> {
                stack[depth - 1] = NONEMPTY_DOCUMENT
            }
            NONEMPTY_DOCUMENT -> {
                if (nextNonSpace() == -1) return Kind.END_DOCUMENT
                fail("Text after the end of the document")
            }
        }
        return when (val c = nextNonSpace()) {
            -1 -> fail("Unexpected end of the document")
            '{'.code -> Kind.BEGIN_OBJECT
            '['.code -> Kind.BEGIN_ARRAY
            '"'.code -> Kind.STRING
            't'.code, 'f'.code -> Kind.BOOLEAN
            'n'.code -> Kind.NULL
            else -> if (c == '-'.code || c in '0'.code..'9'.code) Kind.NUMBER else fail("Unexpected character '${c.toChar()}'")
        }
    }

    private fun expect(kind: Kind) {
        if (peek() != kind) fail("Expected $kind, found ${peek()}")
        peeked = null
    }

    fun beginObject() {
        expect(Kind.BEGIN_OBJECT)
        pos++
        push(EMPTY_OBJECT)
    }

    fun endObject() {
        expect(Kind.END_OBJECT)
        pos++
        depth--
    }

    fun beginArray() {
        expect(Kind.BEGIN_ARRAY)
        pos++
        push(EMPTY_ARRAY)
    }

    fun endArray() {
        expect(Kind.END_ARRAY)
        pos++
        depth--
    }

    fun hasNext(): Boolean {
        val k = peek()
        return k != Kind.END_OBJECT && k != Kind.END_ARRAY && k != Kind.END_DOCUMENT
    }

    fun nextName(): String {
        expect(Kind.NAME)
        pos++
        return readString()
    }

    fun nextString(): String {
        expect(Kind.STRING)
        pos++
        return readString()
    }

    fun nextBoolean(): Boolean {
        expect(Kind.BOOLEAN)
        return if (buffer[pos] == 't') {
            literal("true"); true
        } else {
            literal("false"); false
        }
    }

    fun nextNull() {
        expect(Kind.NULL)
        literal("null")
    }

    fun nextNumber(): JsonValue.Num {
        expect(Kind.NUMBER)
        return readNumber()
    }

    /** The document must end here. */
    fun endDocument() {
        if (peek() != Kind.END_DOCUMENT) fail("Text after the end of the document")
    }

    /** Reads the next value whole. */
    fun readValue(): JsonValue = when (peek()) {
        Kind.BEGIN_OBJECT -> {
            beginObject()
            val fields = LinkedHashMap<String, JsonValue>()
            while (hasNext()) {
                val name = nextName()
                fields[name] = readValue()
            }
            endObject()
            JsonValue.Obj(fields)
        }
        Kind.BEGIN_ARRAY -> {
            beginArray()
            val items = ArrayList<JsonValue>()
            while (hasNext()) items += readValue()
            endArray()
            JsonValue.Arr(items)
        }
        Kind.STRING -> JsonValue.Str(nextString())
        Kind.NUMBER -> nextNumber()
        Kind.BOOLEAN -> JsonValue.Bool(nextBoolean())
        Kind.NULL -> {
            nextNull(); JsonValue.Null
        }
        else -> fail("Expected a value, found ${peek()}")
    }

    /** Skips the next value, keeping nothing of it (strings are still checked). */
    fun skipValue() {
        var level = 0
        do {
            when (peek()) {
                Kind.BEGIN_OBJECT -> { beginObject(); level++ }
                Kind.BEGIN_ARRAY -> { beginArray(); level++ }
                Kind.END_OBJECT -> { endObject(); level-- }
                Kind.END_ARRAY -> { endArray(); level-- }
                Kind.NAME -> { nextName() }
                Kind.STRING -> { expect(Kind.STRING); pos++; skipString() }
                Kind.NUMBER -> nextNumber()
                Kind.BOOLEAN -> nextBoolean()
                Kind.NULL -> nextNull()
                Kind.END_DOCUMENT -> fail("Unexpected end of the document")
            }
        } while (level > 0)
    }

    private fun literal(word: String) {
        for (ch in word) {
            if (!fill() || buffer[pos] != ch) fail("Expected '$word'")
            pos++
        }
        if (fill()) {
            val c = buffer[pos]
            if (c.isLetterOrDigit() || c == '_') fail("Expected '$word'")
        }
    }

    /**
     * Reads a number in place: an integer of up to 18 digits that ends inside the buffer (nearly
     * every number of a catalog) is read without making its text, so it costs one object, its
     * value; anything else takes [readNumberText]. Both give what the literal's text gives. Only
     * whole-number comparisons here, no ranges or boxed characters: this code also runs in Android's
     * interpreter (a debuggable build is not compiled ahead of time), where a desktop JIT's inlining
     * and escape analysis do not remove them.
     */
    private fun readNumber(): JsonValue.Num {
        if (!fill()) fail("A number needs digits")
        var p = pos
        val negative = buffer[p].code == '-'.code
        if (negative) p++
        val first = p
        var value = 0L
        while (p < limit) {
            val d = buffer[p].code - '0'.code
            if (d < 0 || d > 9) break
            value = value * 10 + d
            p++
        }
        val digits = p - first
        if (digits == 0 || digits > 18 || p == limit) return readNumberText()
        val next = buffer[p].code
        if (next == '.'.code || next == 'e'.code || next == 'E'.code) return readNumberText()
        if (digits > 1 && buffer[first].code == '0'.code) { pos = first + 1; fail("Malformed number") }
        pos = p
        if (followsNoNumber(next)) fail("Malformed number")
        return JsonValue.Num(true, if (negative) -value else value, if (negative) -value.toDouble() else value.toDouble())
    }

    /** A letter, a digit or `_`, which may not follow a number. */
    private fun followsNoNumber(c: Int): Boolean =
        (c >= '0'.code && c <= '9'.code) || (c >= 'a'.code && c <= 'z'.code) || (c >= 'A'.code && c <= 'Z'.code) ||
            c == '_'.code || (c >= 0x80 && c.toChar().isLetterOrDigit())

    private fun readNumberText(): JsonValue.Num {
        val text = StringBuilder(24)
        fun at(): Int = if (fill()) buffer[pos].code else -1
        fun isDigit(c: Int) = c >= '0'.code && c <= '9'.code
        fun take() { text.append(buffer[pos]); pos++ }
        fun digits(): Int {
            var n = 0
            while (isDigit(at())) { take(); n++ }
            return n
        }
        if (at() == '-'.code) take()
        val lead = at()
        when {
            lead == '0'.code -> take()
            isDigit(lead) -> digits()
            else -> fail("A number needs digits")
        }
        var isInt = true
        if (at() == '.'.code) {
            take(); isInt = false
            if (digits() == 0) fail("A fraction needs digits")
        }
        if (at() == 'e'.code || at() == 'E'.code) {
            take(); isInt = false
            if (at() == '+'.code || at() == '-'.code) take()
            if (digits() == 0) fail("An exponent needs digits")
        }
        val c = at()
        if (c >= 0 && (followsNoNumber(c) || c == '.'.code)) fail("Malformed number")
        val s = text.toString()
        return if (isInt) {
            val long = s.toLongOrNull() ?: if (s.startsWith('-')) Long.MIN_VALUE + 1 else Long.MAX_VALUE
            val clamped = if (long == Long.MIN_VALUE) Long.MIN_VALUE + 1 else long
            JsonValue.Num(true, clamped, s.toDouble())
        } else {
            JsonValue.Num(false, 0L, s.toDouble())
        }
    }

    private fun skipString() {
        // Reads without keeping: strings to skip can be long.
        readStringInto(null)
    }

    private fun readString(): String {
        val out = StringBuilder()
        readStringInto(out)
        return out.toString()
    }

    private fun readStringInto(out: StringBuilder?) {
        while (true) {
            if (!fill()) fail("A string is not closed")
            // Copy the run up to the next quote, backslash or control character in one step.
            var p = pos
            while (p < limit) {
                val c = buffer[p]
                if (c == '"' || c == '\\' || c.code < 0x20) break
                p++
            }
            out?.appendRange(buffer, pos, p)
            pos = p
            if (p == limit) continue
            val c = buffer[pos++]
            when {
                c == '"' -> return
                c == '\\' -> out.escape()
                else -> { pos--; fail("A control character inside a string") }
            }
        }
    }

    private fun StringBuilder?.escape() {
        if (!fill()) fail("A string is not closed")
        val c = buffer[pos++]
        val ch = when (c) {
            '"' -> '"'
            '\\' -> '\\'
            '/' -> '/'
            'b' -> '\b'
            'f' -> '\u000c'
            'n' -> '\n'
            'r' -> '\r'
            't' -> '\t'
            'u' -> {
                var v = 0
                repeat(4) {
                    if (!fill()) fail("A \\u escape needs four hex digits")
                    val d = Character.digit(buffer[pos], 16)
                    if (d < 0 || buffer[pos].code > 0x7f) fail("A \\u escape needs four hex digits")
                    v = v * 16 + d
                    pos++
                }
                v.toChar()
            }
            else -> fail("Unknown escape '\\$c'")
        }
        this?.append(ch)
    }
}

/** Writes compact JSON: no spaces, non-ASCII text as is, control characters escaped. */
class JsonWriter {
    private val out = StringBuilder()
    private val first = ArrayList<Boolean>()
    private var afterName = false

    private fun separate() {
        if (afterName) { afterName = false; return }
        if (first.isNotEmpty()) {
            if (first.last()) first[first.size - 1] = false else out.append(',')
        }
    }

    fun beginObject(): JsonWriter { separate(); out.append('{'); first += true; return this }
    fun endObject(): JsonWriter { out.append('}'); first.removeAt(first.size - 1); return this }
    fun beginArray(): JsonWriter { separate(); out.append('['); first += true; return this }
    fun endArray(): JsonWriter { out.append(']'); first.removeAt(first.size - 1); return this }

    fun name(name: String): JsonWriter {
        separate(); string(name); out.append(':'); afterName = true; return this
    }

    fun value(s: String?): JsonWriter { if (s == null) return nullValue(); separate(); string(s); return this }
    fun value(n: Long): JsonWriter { separate(); out.append(n); return this }
    fun value(n: Int): JsonWriter = value(n.toLong())
    fun value(b: Boolean): JsonWriter { separate(); out.append(b); return this }
    fun nullValue(): JsonWriter { separate(); out.append("null"); return this }

    private fun string(s: String) {
        out.append('"')
        var i = 0
        while (i < s.length) {
            // A run of characters written as they are, appended in one step, compared as whole numbers.
            val start = i
            while (i < s.length) {
                val k = s[i].code
                if (k < 0x20 || k == '"'.code || k == '\\'.code || (k >= 0xD800 && k <= 0xDFFF)) break
                i++
            }
            if (i > start) out.append(s, start, i)
            if (i == s.length) break
            val c = s[i]
            val paired = Character.isHighSurrogate(c) && i + 1 < s.length && Character.isLowSurrogate(s[i + 1])
            when {
                paired -> { out.append(c).append(s[i + 1]); i++ }
                c == '"' -> out.append("\\\"")
                c == '\\' -> out.append("\\\\")
                c == '\n' -> out.append("\\n")
                c == '\r' -> out.append("\\r")
                c == '\t' -> out.append("\\t")
                c < ' ' || c.isSurrogate() -> out.append("\\u").append(String.format(java.util.Locale.ROOT, "%04x", c.code))
                else -> out.append(c)
            }
            i++
        }
        out.append('"')
    }

    override fun toString() = out.toString()
}
