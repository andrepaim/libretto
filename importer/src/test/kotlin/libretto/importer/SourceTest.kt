package libretto.importer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Survey fault I7: the two imports that failed. */
class SourceTest {
    private fun ascii(s: String): ByteArray = s.toByteArray(Charsets.UTF_8)

    @Test
    fun theSmallPrintEndMarkerWithoutAnAsteriskAfterEnd() {
        // Gutenberg 3555 (2001): `*END THE SMALL PRINT!...`, not `*END*THE SMALL PRINT!...`.
        val source = ascii(
            """
            The Project Gutenberg Etext of Memoirs of Napoleon, by Bourrienne, v5

            ***START**THE SMALL PRINT!**FOR PUBLIC DOMAIN ETEXTS**START***
            Why is this "Small Print!" statement here? You know: lawyers.

            *END THE SMALL PRINT! FOR PUBLIC DOMAIN ETEXTS*Ver.12.12.00*END*




            MEMOIRS OF NAPOLEON BONAPARTE

            By LOUIS ANTOINE FAUVELET DE BOURRIENNE


            CHAPTER I.

            Napoleon had now no rival to fear: the battle of Marengo had made him
            the master of France.
            """.trimIndent() + "\n",
        )
        val e = Importer.import(source, "u")
        Fixtures.checkInvariants(e, source)
        assertEquals("*END THE SMALL PRINT! FOR PUBLIC DOMAIN ETEXTS*Ver.12.12.00*END*", e.notices.first())
        assertTrue(e.text, e.text.startsWith("MEMOIRS OF NAPOLEON BONAPARTE"))
        assertEquals(listOf("CHAPTER I."), e.chapters.map { it.title })
    }

    private fun latin1File(declared: String?): ByteArray {
        val header = "Title: Brazilian Tales\n\nAuthor: Joaquim Maria Machado de Assis, Jos" +
            "\u0001 Medeiros e Albuquerque\n\n" + (declared?.let { "Character set encoding: $it\n\n" } ?: "")
        val body = "*** START OF THE PROJECT GUTENBERG EBOOK BRAZILIAN TALES ***\n\n\n\n\nBRAZILIAN TALES\n\n\n\n\n" +
            "THE ATTENDANT'S CONFESSION\n\nBy Jos\u0001 Medeiros e Albuquerque, \u0002the Brazilian Poe\u0003.\n\n" +
            "*** END OF THE PROJECT GUTENBERG EBOOK BRAZILIAN TALES ***\n"
        // é is 0xE9 in ISO-8859-1 and Windows-1252; the quotation marks 0x93 and 0x94 are Windows-1252.
        val bytes = ascii(header + body)
        for (i in bytes.indices) {
            when (bytes[i].toInt()) {
                1 -> bytes[i] = 0xE9.toByte()
                2 -> bytes[i] = 0x93.toByte()
                3 -> bytes[i] = 0x94.toByte()
            }
        }
        return bytes
    }

    @Test
    fun aFileDeclaredAsciiThatIsNotUtf8IsReadAsWindows1252() {
        // Gutenberg 21040 declares ASCII and holds Latin-1 bytes.
        for (declared in listOf("ASCII", "ISO-646-US (US-ASCII)", "ISO-8859-1", "ISO Latin-1")) {
            val source = latin1File(declared)
            val e = Importer.import(source, "u")
            Fixtures.checkInvariants(e, source)
            assertTrue(declared, e.text.contains("By José Medeiros e Albuquerque, “the Brazilian Poe”."))
            assertTrue(e.checks.toString(), e.checks.any { it.sign == "source_not_utf8" })
        }
    }

    @Test
    fun aDeclarationOnALineEndingInCarriageReturnIsReadAsTheSameName() {
        // Gutenberg 21040 has Windows line endings: its declaration line is "ASCII\r". The name
        // must be read without the line's end, as the other lines of the header are.
        for (declared in listOf("ASCII", "ISO-8859-1", "Windows-1252")) {
            val lf = latin1File(declared)
            val crlf = ByteArray(lf.size + lf.count { it == '\n'.code.toByte() }).also { out ->
                var j = 0
                for (b in lf) { if (b == '\n'.code.toByte()) out[j++] = '\r'.code.toByte(); out[j++] = b }
            }
            val e = Importer.import(crlf, "u")
            Fixtures.checkInvariants(e, crlf)
            assertTrue(declared, e.text.contains("By José Medeiros e Albuquerque, “the Brazilian Poe”."))
        }
    }

    @Test
    fun aFileThatIsNotUtf8IsStillRefusedWhenItDeclaresUtf8OrNothing() {
        for (declared in listOf(null, "UTF-8")) {
            val error = runCatching { Importer.import(latin1File(declared), "u") }.exceptionOrNull()
            assertTrue("$declared: $error", error is ImportException)
        }
    }

    @Test
    fun aFileDeclaringAnotherLatinCharacterSetIsRefused() {
        // ISO-8859-15 (Latin-9) has the euro sign at 0xA4, where Windows-1252 has the currency
        // sign: read as Windows-1252, the book's characters would change without a word.
        for (declared in listOf("ISO-8859-15", "ISO-8859-14", "ISO-8859-13", "ISO-8859-16", "ISO Latin-10", "Windows-12520")) {
            val error = runCatching { Importer.import(latin1File(declared), "u") }.exceptionOrNull()
            assertTrue("$declared: $error", error is ImportException)
        }
        // The names of ISO-8859-1 and its kin still are read, also with a note after them.
        for (declared in listOf("ISO-8859-1 (Latin-1)", "Latin1", "Windows-1252", "US-ASCII", "iso-8859-1")) {
            assertTrue(declared, Importer.import(latin1File(declared), "u").checks.any { it.sign == "source_not_utf8" })
        }
    }

    @Test
    fun windows1252HasNoCharacterForFiveBytes() {
        val bytes = latin1File("ASCII")
        val at = bytes.indexOf(0x93.toByte())
        bytes[at] = 0x81.toByte()
        val error = runCatching { Importer.import(bytes, "u") }.exceptionOrNull()
        assertTrue("$error", error is ImportException)
    }

    // --- Codex review, round 2 (area D) ------------------------------------------------------

    @Test
    fun aFileDeclaringAnotherCharacterSetWithANoteNamingAsciiIsRefused() {
        // The name declared is another character set's; "ASCII" or "Latin-1" is only in a note after it.
        for (declared in listOf("Shift_JIS (ASCII compatible)", "ISO-8859-7 (Greek; ASCII in the lower half)", "Windows-1250 (like Latin-1)")) {
            val error = runCatching { Importer.import(latin1File(declared), "u") }.exceptionOrNull()
            assertTrue("$declared: read as Windows-1252, $error", error is ImportException)
        }
        // The documented names, with a note after them, still are read.
        for (declared in listOf("ISO-8859-1 (Latin-1)", "ISO-646-US (US-ASCII)")) {
            assertTrue(declared, Importer.import(latin1File(declared), "u").checks.any { it.sign == "source_not_utf8" })
        }
    }
}
