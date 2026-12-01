package io.github.andrepaim.libretto.ui.theme

import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * The app's colours are the approved design's: every token of design/mockups/assets/tokens.css,
 * in both themes, has the same value in [LibrettoPalette], so the two cannot drift. The CSS is
 * written by design/mockups/generate.py from its palette, so this reads the file that design work
 * changes, not a copy.
 */
class ThemeTokensTest {
    private val css = File(System.getProperty("libretto.repoRoot"), "design/mockups/assets/tokens.css").readText()

    /** Tokens drawn only around the phones in the mockups; the app has nothing to paint with them. */
    private val mockupOnly = setOf("lock-bg", "lock-text", "desk")

    private fun block(selector: String): Map<String, Int> {
        val start = css.indexOf("$selector {")
        check(start >= 0) { "no block $selector in tokens.css" }
        val body = css.substring(css.indexOf('{', start) + 1, css.indexOf('}', start))
        return Regex("""--([a-z0-9-]+):\s*([^;]+);""").findAll(body).associate { it.groupValues[1] to argb(it.groupValues[2].trim()) }
    }

    private fun argb(value: String): Int {
        Regex("""#([0-9a-fA-F]{6})""").matchEntire(value)?.let { return (0xFF000000.toInt()) or it.groupValues[1].toInt(16) }
        val rgba = Regex("""rgba\((\d+),\s*(\d+),\s*(\d+),\s*([0-9.]+)\)""").matchEntire(value) ?: error("not a colour: $value")
        val (r, g, b) = rgba.groupValues.subList(1, 4).map { it.toInt() }
        val a = Math.round(rgba.groupValues[4].toDouble() * 255).toInt()
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun check(theme: String, css: Map<String, Int>, colors: LibrettoColors) {
        val expected = css.filterKeys { it !in mockupOnly }
        val actual = colors.tokens().mapValues { it.value.toArgb() }
        assertEquals("$theme: token names", expected.keys.sorted(), actual.keys.sorted())
        for ((name, value) in expected) {
            assertEquals("$theme --$name", "%08X".format(value), "%08X".format(actual.getValue(name)))
        }
    }

    @Test fun lightEqualsTheDesignTokens() = check("light", block(""":root, :root[data-theme="light"]"""), LibrettoPalette.Light)

    @Test fun darkEqualsTheDesignTokens() = check("dark", block(""":root[data-theme="dark"]"""), LibrettoPalette.Dark)

    @Test fun theWindowBehindComposeIsThePageColour() {
        // res/values*/colors.xml paints the window before the first frame; it must be bg too.
        val res = File(System.getProperty("libretto.repoRoot"), "app/src/main/res")
        fun page(folder: String) = Regex("""<color name="page">#([0-9A-Fa-f]{8})</color>""")
            .find(File(res, "$folder/colors.xml").readText())!!.groupValues[1].uppercase()
        assertEquals("%08X".format(LibrettoPalette.Light.bg.toArgb()), page("values"))
        assertEquals("%08X".format(LibrettoPalette.Dark.bg.toArgb()), page("values-night"))
    }

    @Test fun theSystemDarkBlockIsTheDarkTheme() {
        // tokens.css repeats the dark values for a page that follows the system; the app does too.
        val system = css.substringAfter("@media (prefers-color-scheme: dark)")
        assertEquals(block(""":root[data-theme="dark"]"""), Regex("""--([a-z0-9-]+):\s*([^;]+);""").findAll(system.substringBefore("}"))
            .associate { it.groupValues[1] to argb(it.groupValues[2].trim()) })
    }
}
