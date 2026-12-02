package io.github.andrepaim.libretto.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * The approved palette (design/palette.md), transcribed from design/mockups/assets/tokens.css.
 * ThemeTokensTest checks every value against that file, so a change to the design shows up as a
 * failing test here. What each token is for is in palette.md; the names follow the CSS.
 * The mockup-only tokens (lock screen and desk) are left out.
 */
@Immutable
data class LibrettoColors(
    val bg: Color,
    val s1: Color,
    val s2: Color,
    val s3: Color,
    val s4: Color,
    val text: Color,
    val muted: Color,
    val outline: Color,
    val divider: Color,
    val accent: Color,
    val onAccent: Color,
    val accentContainer: Color,
    val onAccentContainer: Color,
    val readBg: Color,
    val readText: Color,
    val readMuted: Color,
    val litBg: Color,
    val litText: Color,
    val place: Color,
    val error: Color,
    val success: Color,
    val inverse: Color,
    val onInverse: Color,
    val inverseAccent: Color,
    val tiles: List<Color>,
    val tileText: Color,
    val scrim: Color,
    val shadow: Color,
    val isDark: Boolean,
) {
    init {
        require(tiles.size == 6) { "six cover tiles" }
    }

    /** Every token by its name in tokens.css. */
    fun tokens(): Map<String, Color> = buildMap {
        put("bg", bg); put("s1", s1); put("s2", s2); put("s3", s3); put("s4", s4)
        put("text", text); put("muted", muted); put("outline", outline); put("divider", divider)
        put("accent", accent); put("on-accent", onAccent)
        put("accent-container", accentContainer); put("on-accent-container", onAccentContainer)
        put("read-bg", readBg); put("read-text", readText); put("read-muted", readMuted)
        put("lit-bg", litBg); put("lit-text", litText); put("place", place)
        put("error", error); put("success", success)
        put("inverse", inverse); put("on-inverse", onInverse); put("inverse-accent", inverseAccent)
        tiles.forEachIndexed { i, c -> put("tile-${i + 1}", c) }
        put("tile-text", tileText)
        put("scrim", scrim); put("shadow", shadow)
    }

    /** The cover tile of a recording: fixed per recording, so its cover never changes colour. */
    fun tile(librivoxId: String): Color =
        tiles[Math.floorMod(librivoxId.toLongOrNull() ?: librivoxId.hashCode().toLong(), tiles.size.toLong()).toInt()]
}

object LibrettoPalette {
    val Light = LibrettoColors(
        bg = Color(0xFFFAF6EE),
        s1 = Color(0xFFF3EEE4),
        s2 = Color(0xFFEDE6D9),
        s3 = Color(0xFFE4DBCB),
        s4 = Color(0xFFD9CFBD),
        text = Color(0xFF1D1915),
        muted = Color(0xFF665D52),
        outline = Color(0xFF857C70),
        divider = Color(0xFFD8CEBE),
        accent = Color(0xFF2D55A0),
        onAccent = Color(0xFFFFFFFF),
        accentContainer = Color(0xFFDCE5F7),
        onAccentContainer = Color(0xFF0F2650),
        readBg = Color(0xFFFBF7EF),
        readText = Color(0xFF211D18),
        readMuted = Color(0xFF6E6559),
        litBg = Color(0xFF7186AE),
        litText = Color(0xFF120F0B),
        place = Color(0xFF2D55A0),
        error = Color(0xFFA8281F),
        success = Color(0xFF2E6B3A),
        inverse = Color(0xFF2E2A25),
        onInverse = Color(0xFFF3EEE6),
        inverseAccent = Color(0xFFA9C2F5),
        tiles = listOf(
            Color(0xFF34466B), Color(0xFF6B3434), Color(0xFF36543F),
            Color(0xFF5A4628), Color(0xFF463A5C), Color(0xFF2A5055),
        ),
        tileText = Color(0xFFFBF7EF),
        // rgba(29, 25, 21, .42) and rgba(29, 25, 21, .18)
        scrim = Color(0x6B1D1915),
        shadow = Color(0x2E1D1915),
        isDark = false,
    )

    val Dark = LibrettoColors(
        bg = Color(0xFF12110F),
        s1 = Color(0xFF1B1A17),
        s2 = Color(0xFF24221F),
        s3 = Color(0xFF2F2C28),
        s4 = Color(0xFF3B3733),
        text = Color(0xFFF1ECE4),
        muted = Color(0xFFADA597),
        outline = Color(0xFF7F776B),
        divider = Color(0xFF38342F),
        accent = Color(0xFF9DB8F2),
        onAccent = Color(0xFF0D1F44),
        accentContainer = Color(0xFF22324F),
        onAccentContainer = Color(0xFFD7E2FB),
        readBg = Color(0xFF12110F),
        readText = Color(0xFFE4DED3),
        readMuted = Color(0xFFA39B8E),
        litBg = Color(0xFF4F6B9C),
        litText = Color(0xFFFAF6EF),
        place = Color(0xFF9DB8F2),
        error = Color(0xFFFF8A80),
        success = Color(0xFF8FD9A0),
        inverse = Color(0xFFEDE7DD),
        onInverse = Color(0xFF24211D),
        inverseAccent = Color(0xFF2D55A0),
        tiles = listOf(
            Color(0xFF3B4A6B), Color(0xFF6B3B3B), Color(0xFF3E5A4A),
            Color(0xFF5A4A32), Color(0xFF4A3D5E), Color(0xFF2F5458),
        ),
        tileText = Color(0xFFF6F1E7),
        // rgba(0, 0, 0, .6) and rgba(0, 0, 0, .55)
        scrim = Color(0x99000000),
        shadow = Color(0x8C000000),
        isDark = true,
    )
}

val LocalLibrettoColors = staticCompositionLocalOf { LibrettoPalette.Light }
