package libretto.importer

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The importer's main code must not call any platform routine whose result depends on the
 * runtime's Unicode data, locale or text libraries, because those differ between a desktop JVM
 * and Android, and between Android releases. Character data comes from [UnicodeTables]; UTF-8 is
 * decoded and encoded by [Utf8]. This test reads the sources and fails if such a call creeps in.
 *
 * Main.kt (the desktop command line: files and printing) is outside the importer proper.
 */
class PlatformIndependenceTest {
    private val forbidden = listOf(
        // Unicode character data of the runtime.
        "Character.", "java.lang.Character", ".isLetter()", ".isDigit()", ".isLetterOrDigit()", ".isUpperCase()",
        ".isLowerCase()", ".isTitleCase()", ".isWhitespace()", ".isDefined()", ".category", ".digitToInt", ".isSurrogate",
        "codePointAt(", "codePointBefore(", "codePoints(", ".appendCodePoint(", "UnicodeBlock", "UnicodeScript",
        // Case mapping, folding and comparison.
        "lowercase", "uppercase", "titlecase", "LowerCase", "UpperCase", "capitalize", "ignoreCase", "Collator",
        // Normalisation, text segmentation and pattern matching.
        "Normalizer", "BreakIterator", "Regex", "toRegex", "java.util.regex",
        // Strings trimmed, split or tested by Unicode white space.
        ".trim()", ".trimStart()", ".trimEnd()", ".isBlank()", ".isNotBlank()", ".lines()", "trimIndent", "trimMargin",
        // Locale and formatting.
        "Locale", ".format(", "String.format", "toInt(16)", "toString(16)", "toIntOrNull", "toDouble", "toFloat",
        // Character sets: UTF-8 is decoded and encoded by Utf8.
        "Charsets", "Charset", "String(bytes", "decodeToString", "encodeToByteArray",
        // Number parsing that accepts any Unicode digit (Character.digit), and the runtime's text package.
        "parseInt", "parseLong", "toBigInteger", "toBigDecimal", "java.text", "CASE_INSENSITIVE_ORDER",
        // The environment, the clock and chance.
        "System.", "java.time", "Random", "Date(",
    )

    private fun sources(): List<File> {
        val root = System.getProperty("libretto.repoRoot") ?: error("libretto.repoRoot is not set")
        val dir = File(root, "importer/src/main/kotlin/libretto/importer")
        return dir.listFiles()!!.filter { it.name.endsWith(".kt") && it.name != "Main.kt" }.sortedBy { it.name }
    }

    /** The code of a source file, without comments and string literals. */
    private fun code(text: String): String {
        val out = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            when {
                text.startsWith("//", i) -> while (i < text.length && text[i] != '\n') i++
                text.startsWith("/*", i) -> {
                    val end = text.indexOf("*/", i + 2)
                    i = if (end < 0) text.length else end + 2
                }
                text[i] == '"' -> {
                    i++
                    while (i < text.length && text[i] != '"') i += if (text[i] == '\\') 2 else 1
                    i++
                    out.append("\"\"")
                }
                text[i] == '\'' -> {
                    i++
                    while (i < text.length && text[i] != '\'') i += if (text[i] == '\\') 2 else 1
                    i++
                    out.append("' '")
                }
                else -> out.append(text[i++])
            }
        }
        return out.toString()
    }

    @Test
    fun theImporterCallsNoPlatformTextRoutine() {
        val files = sources()
        assertTrue(files.map { it.name }.containsAll(listOf("Chars.kt", "Norm.kt", "Sentences.kt", "Layout.kt", "Gutenberg.kt")))
        val found = ArrayList<String>()
        for (f in files) {
            val code = code(f.readText(Charsets.UTF_8))
            for (word in forbidden) if (code.contains(word)) found.add("${f.name}: $word")
        }
        assertEquals("platform text routines in the importer", emptyList<String>(), found)
    }

    /**
     * Calls found by grepping the importer for what else differs between runtimes when it was first
     * run on Android (importer/scripts/android_compare.sh): number parsing that accepts any Unicode
     * digit, the runtime's text package, the environment, the clock and chance.
     */
    @Test
    fun theScanAlsoCoversParsingTheEnvironmentAndTheClock() {
        val calls = listOf(
            "val n = Integer.parseInt(s)", "val n = java.lang.Long.parseLong(s)", "val n = s.toBigInteger()",
            "val n = s.toBigDecimal()", "val f = java.text.DecimalFormat()", "val o = String.CASE_INSENSITIVE_ORDER",
            "val e = System.getenv(name)", "val n = System.lineSeparator()", "val t = java.time.Instant.now()",
            "val r = kotlin.random.Random.nextInt()", "val d = java.util.Date()",
        )
        val missed = calls.filter { call -> forbidden.none { code(call).contains(it) } }
        assertEquals("calls the scan does not forbid", emptyList<String>(), missed)
    }

    @Test
    fun theScanSeesACallInCodeButNotInAComment() {
        assertTrue(code("val x = s.lowercase() // fine").contains("lowercase"))
        assertTrue(!code("// s.lowercase()\nval y = \"lowercase\"").contains("lowercase"))
    }
}
