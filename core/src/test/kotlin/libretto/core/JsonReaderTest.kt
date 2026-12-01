package libretto.core

import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class JsonReaderTest {
    private fun value(s: String): JsonValue = JsonReader.fromString(s).let { r -> r.readValue().also { r.endDocument() } }

    private fun refused(s: String) {
        try {
            value(s)
            fail("accepted: $s")
        } catch (e: JsonException) {
            assertTrue(e.message!!.isNotEmpty())
        }
    }

    private fun refusedBytes(b: ByteArray) {
        try {
            JsonReader.fromStream(ByteArrayInputStream(b)).let { r -> r.readValue(); r.endDocument() }
            fail("accepted bytes")
        } catch (e: JsonException) {
        }
    }

    @Test
    fun scalars() {
        assertEquals(JsonValue.Str("a"), value("\"a\""))
        assertEquals(JsonValue.Bool(true), value("true"))
        assertEquals(JsonValue.Bool(false), value(" false "))
        assertEquals(JsonValue.Null, value("null"))
        val n = value("-12") as JsonValue.Num
        assertTrue(n.isInt)
        assertEquals(-12L, n.long)
        val f = value("1.0") as JsonValue.Num
        assertFalse(f.isInt)
        assertEquals(1.0, f.double, 0.0)
        assertFalse((value("1e2") as JsonValue.Num).isInt)
        assertEquals(100.0, (value("1E+2") as JsonValue.Num).double, 0.0)
        assertEquals(0L, (value("0") as JsonValue.Num).long)
        assertEquals(-0.5, (value("-0.5e0") as JsonValue.Num).double, 0.0)
    }

    @Test
    fun hugeIntegersAreIntegersClampedToLong() {
        val big = value("123456789012345678901234567890") as JsonValue.Num
        assertTrue(big.isInt)
        assertEquals(Long.MAX_VALUE, big.long)
        val small = value("-123456789012345678901234567890") as JsonValue.Num
        assertEquals(Long.MIN_VALUE + 1, small.long)
        assertEquals(Long.MAX_VALUE, (value("9223372036854775807") as JsonValue.Num).long)
    }

    @Test
    fun strings() {
        assertEquals("a\"b\\c/d\b\u000c\n\r\t", (value("\"a\\\"b\\\\c\\/d\\b\\f\\n\\r\\t\"") as JsonValue.Str).value)
        assertEquals("é😀", (value("\"\\u00e9\\ud83d\\ude00\"") as JsonValue.Str).value)
        assertEquals("é😀", (value("\"é😀\"") as JsonValue.Str).value)
        // A lone surrogate escape is accepted, as Python's json module accepts it.
        assertEquals("\ud800", (value("\"\\ud800\"") as JsonValue.Str).value)
    }

    @Test
    fun containers() {
        val v = value("{\"a\": [1, {\"b\": null}], \"c\": {}, \"d\": []}") as JsonValue.Obj
        assertEquals(listOf("a", "c", "d"), v.fields.keys.toList())
        val a = v["a"] as JsonValue.Arr
        assertEquals(2, a.items.size)
        assertEquals(JsonValue.Null, (a.items[1] as JsonValue.Obj)["b"])
    }

    @Test
    fun aRepeatedKeyKeepsTheLastValueAsPythonDoes() {
        val v = value("{\"a\": 1, \"b\": 2, \"a\": 3}") as JsonValue.Obj
        assertEquals(3L, (v["a"] as JsonValue.Num).long)
    }

    @Test
    fun malformedDocumentsAreRefused() {
        for (s in listOf(
            "", " ", "{", "}", "[1,]", "[1 2]", "{\"a\" 1}", "{\"a\":1,}", "{a:1}", "'a'", "01", "1.", ".5", "-", "1e",
            "+1", "tru", "nul", "\"abc", "\"\\x\"", "\"\\u12\"", "\"a\u0001b\"", "[1] 2", "NaN", "Infinity", "-Infinity",
            "[", "[[]", "{\"a\":}", "\ufeff{}",
        )) refused(s)
    }

    @Test
    fun deepNestingIsRefusedNotAStackOverflow() {
        refused("[".repeat(100_000) + "]".repeat(100_000))
    }

    @Test
    fun invalidUtf8IsRefused() {
        refusedBytes(byteArrayOf('"'.code.toByte(), 0xC3.toByte(), '"'.code.toByte()))
        refusedBytes(byteArrayOf('"'.code.toByte(), 0xFF.toByte(), '"'.code.toByte()))
        refusedBytes(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte(), '{'.code.toByte(), '}'.code.toByte()))
    }

    @Test
    fun pullReadingAndSkipping() {
        val r = JsonReader.fromString("{\"skip\": {\"x\": [1, 2, {\"y\": \"z\"}]}, \"rows\": [[1, 2], [3, 4]], \"s\": \"t\"}")
        r.beginObject()
        assertEquals("skip", r.nextName())
        r.skipValue()
        assertEquals("rows", r.nextName())
        r.beginArray()
        val rows = mutableListOf<JsonValue>()
        while (r.hasNext()) rows += r.readValue()
        r.endArray()
        assertEquals(2, rows.size)
        assertEquals("s", r.nextName())
        assertEquals(JsonReader.Kind.STRING, r.peek())
        assertEquals("t", r.nextString())
        assertFalse(r.hasNext())
        r.endObject()
        r.endDocument()
    }

    @Test
    fun aLongStringAcrossBufferBoundariesIsReadWhole() {
        val text = buildString { repeat(50_000) { append("ab\\n😀") } }
        val v = JsonReader.fromStream(ByteArrayInputStream("\"$text\"".toByteArray())).readValue() as JsonValue.Str
        assertEquals(50_000 * 5, v.value.length)
        assertTrue(v.value.startsWith("ab\n😀ab"))
    }

    @Test
    fun writerRoundTrips() {
        val w = JsonWriter()
        w.beginObject()
        w.name("a").value("x\"\n\u0001é😀")
        w.name("n").value(-5L)
        w.name("b").value(true)
        w.name("z").nullValue()
        w.name("l").beginArray().value(1L).value(2L).endArray()
        w.endObject()
        val v = value(w.toString()) as JsonValue.Obj
        assertEquals("x\"\n\u0001é😀", (v["a"] as JsonValue.Str).value)
        assertEquals(-5L, (v["n"] as JsonValue.Num).long)
        assertEquals(JsonValue.Bool(true), v["b"])
        assertEquals(JsonValue.Null, v["z"])
        assertEquals(2, (v["l"] as JsonValue.Arr).items.size)
        assertEquals("{\"a\":\"x\\\"\\n\\u0001é😀\",\"n\":-5,\"b\":true,\"z\":null,\"l\":[1,2]}", w.toString())
    }
}
