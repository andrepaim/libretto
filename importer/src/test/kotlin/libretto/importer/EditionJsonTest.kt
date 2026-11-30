package libretto.importer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EditionJsonTest {
    @Test
    fun stringsAreEscapedAndNonAsciiIsWrittenAsUtf8() {
        val out = StringBuilder()
        EditionJson.string(out, "a\"b\\c\nd\te\u0001 Ohé — 𝄞")
        assertEquals("\"a\\\"b\\\\c\\nd\\te\\u0001 Ohé — 𝄞\"", out.toString())
    }

    @Test
    fun fieldsAreWrittenInTheDocumentedOrder() {
        val e = Fixtures.edition("collection.txt")
        val json = String(EditionJson.write(e), Charsets.UTF_8)
        val keys = listOf(
            "\"format\": 1", "\"importer\": \"0.2.0\"", "\"source\"", "\"url\"", "\"sha256\"", "\"kind\": \"gutenberg-txt\"",
            "\"text\"", "\"text_sha256\"", "\"notices\"", "\"blocks\"", "\"chapters\"", "\"sentences\"", "\"words\"", "\"emphasis\"",
        )
        var at = -1
        for (k in keys) {
            val i = json.indexOf(k, at + 1)
            assertTrue("$k after position $at", i > at)
            at = i
        }
        assertTrue(json.endsWith("}\n"))
        assertTrue(json.contains("{\"kind\": \"heading\", \"start\": "))
        assertTrue(json.contains("\"chapter\": null}"))
    }
}
