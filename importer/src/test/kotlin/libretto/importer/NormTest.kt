package libretto.importer

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NormTest {
    private val vectors: File
        get() {
            val root = System.getProperty("libretto.repoRoot") ?: error("libretto.repoRoot is not set")
            return File(root, "testdata/normalization.tsv")
        }

    @Test
    fun sharedVectors() {
        var cases = 0
        for (line in vectors.readText(Charsets.UTF_8).split('\n')) {
            if (line.isBlank() || line.startsWith("#")) continue
            val tab = line.indexOf('\t')
            val source = if (tab < 0) line else line.substring(0, tab)
            val expected = if (tab < 0) "" else line.substring(tab + 1)
            val expectedWords = expected.split(' ').filter { it.isNotEmpty() }
            assertEquals("vector: $source", expectedWords, Norm.words(source))
            cases++
        }
        assertTrue("no vectors read", cases >= 10)
    }

    @Test
    fun spansIndexTheOriginalText() {
        val text = "Don't stop, Élise."
        assertEquals(listOf("Don't", "stop", "Élise"), Norm.wordSpans(text).map { text.substring(it.start, it.end) })
    }

    @Test
    fun aTrailingApostropheIsNotPartOfTheWord() {
        val text = "dogs' bones"
        assertEquals(listOf("dogs", "bones"), Norm.wordSpans(text).map { text.substring(it.start, it.end) })
    }

    @Test
    fun aLeadingApostropheIsNotPartOfTheWord() {
        val text = "'tis"
        assertEquals(listOf("tis"), Norm.wordSpans(text).map { text.substring(it.start, it.end) })
    }

    @Test
    fun normalizeWordDropsAccentsAndApostrophes() {
        assertEquals("lete", Norm.normalizeWord("L’Été"))
    }

    @Test
    fun offsetsAreUtf16CodeUnitsAndSupplementaryLettersAreWordCharacters() {
        // U+1D400 MATHEMATICAL BOLD CAPITAL A is a letter (Lu) outside the BMP: two code units.
        val text = "a 𝐀b c"
        val spans = Norm.wordSpans(text)
        assertEquals(listOf(Span(0, 1), Span(2, 5), Span(6, 7)), spans)
        assertEquals(listOf("a", "ab", "c"), Norm.words(text))
    }

    @Test
    fun spansCanBeTakenFromARangeOfALargerText() {
        val text = "xx Hello, world yy"
        val spans = Norm.wordSpans(text, 3, 15)
        assertEquals(listOf("Hello", "world"), spans.map { text.substring(it.start, it.end) })
    }
}
