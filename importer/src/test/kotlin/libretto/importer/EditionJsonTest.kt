package libretto.importer

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Ignore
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
            "\"format\": 1", "\"importer\": \"${Importer.VERSION}\"", "\"source\"", "\"url\"", "\"sha256\"", "\"kind\": \"gutenberg-txt\"",
            "\"text\"", "\"text_sha256\"", "\"notices\"", "\"blocks\"", "\"chapters\"", "\"sentences\"", "\"words\"", "\"emphasis\"",
            "\"checks\"",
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

    @Test
    fun writingToAStreamGivesTheSameBytes() {
        for (name in Fixtures.names) {
            val e = Fixtures.edition(name)
            val sink = java.io.ByteArrayOutputStream()
            EditionJson.write(e, sink)
            assertArrayEquals(name, EditionJson.write(e), sink.toByteArray())
        }
    }

    /**
     * On Android an app gets a heap of 192 to 512 MB, and the edition of a 600,000-word book is a
     * 53 MB file: built whole as a string (two bytes a character) it did not fit in 256 MB
     * (importer/scripts/android_compare.sh, Gutenberg 2760 on API 29). So the document goes to
     * the sink as it is written: here most of the text is out before the writer asks for a word.
     */
    @Test
    fun theDocumentReachesTheSinkWhileItIsWritten() {
        val text = "Word and word. ".repeat(20_000) + "Last."
        var received = 0L
        val sink = object : java.io.OutputStream() {
            override fun write(b: Int) { received++ }
            override fun write(b: ByteArray, off: Int, len: Int) { received += len }
        }
        val word = Word(0, 4, "word", 0)
        val words = object : AbstractList<Word>() {
            override val size = 3
            override fun get(index: Int): Word {
                assertTrue("only $received bytes written before the words", received > text.length / 2)
                return word
            }
        }
        val e = Edition("v", Source("u", "s", "k"), text, "t", emptyList(), emptyList(), emptyList(), emptyList(), words, emptyList())
        EditionJson.write(e, sink)
        assertTrue(received > text.length + 3 * 50)
    }

    /** Pieces are cut so that no surrogate pair is split between two of them. */
    @Test
    fun writtenInPiecesSupplementaryCharactersStayWhole() {
        for (lead in 0..3) {
            val text = "a".repeat(lead) + "𝄞".repeat(70_000) + " é"
            val e = Edition("v", Source("u", "s", "k"), text, "t", listOf("𝄞"), emptyList(), emptyList(), emptyList(), emptyList(), emptyList())
            val sink = java.io.ByteArrayOutputStream()
            EditionJson.write(e, sink)
            val json = String(sink.toByteArray(), Charsets.UTF_8)
            assertTrue(json.contains("\"text\": \"$text\",\n"))
            assertArrayEquals(json.toByteArray(Charsets.UTF_8), sink.toByteArray())
        }
    }

    @Test
    fun checksAreWrittenWithTheirPlace() {
        val e = Fixtures.edition("collection.txt").copy(checks = listOf(Check("no_chapters", null, 3, "a \"sign\"")))
        val json = String(EditionJson.write(e), Charsets.UTF_8)
        assertTrue(json, json.endsWith("  \"checks\": [\n    {\"sign\": \"no_chapters\", \"chapter\": null, \"block\": 3, \"detail\": \"a \\\"sign\\\"\"}\n  ]\n}\n"))
    }

    // --- Codex review, round 1 (area D): faults shown, not yet fixed -------------------------

    @Test
    fun aCheckQuotingTextCutInsideASurrogatePairIsWritten() {
        // A paragraph with markup left in it whose 60th UTF-16 unit is the first half of 𝄞: the
        // check `markup_left` quotes the paragraph's first 60 units.
        val paragraph = "a".repeat(59) + "𝄞 had passed [Footnote: The honorific Chan is changed to San.] into girlhood."
        val source = ("Title: A Test\n\n*** START OF THE PROJECT GUTENBERG EBOOK 1 ***\n\n\n\nCHAPTER I\n\n" + paragraph +
            "\n\n*** END OF THE PROJECT GUTENBERG EBOOK 1 ***\n").toByteArray(Charsets.UTF_8)
        val e = Importer.import(source, "u")
        assertTrue(e.checks.toString(), e.checks.any { it.sign == "markup_left" })
        val json = String(EditionJson.write(e), Charsets.UTF_8)
        assertTrue(json.contains("markup_left"))
        // The quote stops before the character it would have cut in two.
        val detail = e.checks.single { it.sign == "markup_left" }.detail
        assertTrue(detail, detail.endsWith("the first \"" + "a".repeat(59) + "\""))
    }

    @Test
    fun anEditionThatCannotBeWrittenLeavesTheFileThereAsItWas() {
        val dir = java.nio.file.Files.createTempDirectory("edition").toFile()
        try {
            val target = java.io.File(dir, "edition.json")
            target.writeText("the edition made before")
            // A lone surrogate cannot be written as UTF-8: the write fails half-way.
            val bad = Fixtures.edition("collection.txt").copy(checks = listOf(Check("markup_left", null, 0, "cut \uD834")))
            val error = runCatching { writeEdition(bad, target) }.exceptionOrNull()
            assertTrue("$error", error != null)
            assertEquals("the edition made before", target.readText())
            assertEquals(listOf("edition.json"), dir.list()!!.toList())
            // A good one replaces it.
            writeEdition(Fixtures.edition("collection.txt"), target)
            assertTrue(target.readText().startsWith("{\n  \"format\": 1"))
            assertEquals(listOf("edition.json"), dir.list()!!.toList())
        } finally {
            dir.deleteRecursively()
        }
    }
}
