package libretto.importer

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The importer's own Unicode data against testdata/n1-unicode.txt, which the generator writes
 * from the same pinned Unicode Character Database and which the Python tests compare with
 * `libretto_tools.norm`. Every code point is checked, so a table that drifted from the generator,
 * or a lookup that fell back to the platform, fails here.
 */
class UnicodeTablesTest {
    private class Expected(val version: String, val classes: Map<Int, Char>, val forms: Map<Int, String>, val hangul: IntRange)

    private fun expected(): Expected {
        val root = System.getProperty("libretto.repoRoot") ?: error("libretto.repoRoot is not set")
        var version = ""
        val classes = HashMap<Int, Char>()
        val forms = HashMap<Int, String>()
        var hangul = IntRange.EMPTY
        for (line in File(root, "testdata/n1-unicode.txt").readText(Charsets.UTF_8).split('\n')) {
            if (line.isEmpty() || line.startsWith("#")) continue
            val f = line.split(' ')
            when (f[0]) {
                "version" -> version = f[1]
                "C" -> for (c in f[1].toInt(16)..f[2].toInt(16)) classes[c] = f[3][0]
                "F" -> forms[f[1].toInt(16)] = f.drop(2).filter { it.isNotEmpty() }.joinToString("") { String(Character.toChars(it.toInt(16))) }
                "H" -> hangul = f[1].toInt(16)..f[2].toInt(16)
            }
        }
        return Expected(version, classes, forms, hangul)
    }

    @Test
    fun theTablesAreThePinnedVersion() = assertEquals(expected().version, UnicodeTables.VERSION)

    @Test
    fun everyCodePointHasThePinnedClass() {
        val e = expected()
        assertTrue(e.classes.size > 100_000)
        for (c in 0 until 0x110000) {
            val k = e.classes[c]
            assertEquals("U+%04X word character".format(c), k != null, Chars.isWordChar(c))
            assertEquals("U+%04X upper".format(c), k == 'U', Chars.isUpper(c))
            assertEquals("U+%04X lower".format(c), k == 'L', Chars.isLower(c))
            assertEquals("U+%04X digit".format(c), k == 'D', Chars.isDigit(c))
            assertEquals("U+%04X letter".format(c), k == 'U' || k == 'L' || k == 'O', Chars.isLetter(c))
        }
    }

    @Test
    fun everyWordCharacterHasThePinnedForm() {
        val e = expected()
        for ((c, _) in e.classes) {
            val s = String(Character.toChars(c))
            val want = e.forms[c] ?: if (c in e.hangul) java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFKD) else s
            assertEquals("U+%04X".format(c), want, Norm.normalizeWord(s))
        }
    }

    @Test
    fun aCharacterThatIsNotAWordCharacterContributesNothing() {
        assertEquals("", Norm.normalizeWord("½"))
        assertEquals("ab", Norm.normalizeWord("áb"))
    }
}
