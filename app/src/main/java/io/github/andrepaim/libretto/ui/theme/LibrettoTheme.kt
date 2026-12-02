// Adapted from DistillPod app/src/main/java/dev/distillpod/android/ui/theme/ (DistillTheme.kt,
// DistillColors.kt, DistillType.kt) at commit 8b204f715d3d175b49089420c0f31e17b79effee.
// GPL-3.0-only. Kept: every Material 3 colour role set explicitly, the shape and spacing scale, the
// Inter and Newsreader pair. New: light mode, Libretto's palette and the reader's typography.
package io.github.andrepaim.libretto.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import io.github.andrepaim.libretto.R

/** Bundled, Latin-subset static instances from DistillPod (OFL 1.1; see THIRD_PARTY_NOTICES.md). */
object LibrettoFonts {
    val Inter = FontFamily(
        Font(R.font.inter_regular, FontWeight.Normal),
        Font(R.font.inter_medium, FontWeight.Medium),
        Font(R.font.inter_semibold, FontWeight.SemiBold),
        Font(R.font.inter_bold, FontWeight.Bold),
    )
    val Newsreader = FontFamily(
        Font(R.font.newsreader_regular, FontWeight.Normal),
        Font(R.font.newsreader_medium, FontWeight.Medium),
        Font(R.font.newsreader_medium, FontWeight.SemiBold),
        Font(R.font.newsreader_italic, FontWeight.Normal, FontStyle.Italic),
    )
}

private fun inter(size: Double, line: Double, weight: FontWeight, tracking: TextUnit = 0.sp) = TextStyle(
    fontFamily = LibrettoFonts.Inter, fontWeight = weight, fontSize = size.sp, lineHeight = (size * line).sp, letterSpacing = tracking,
)

/**
 * The interface scale, in the sizes of design/mockups/assets/libretto.css (px there stand for sp):
 * 20 for top bars and the player's title, 22 for the book page's title, 16 for the Continue card's
 * title, 15 for rows, 14 for body and buttons, 12.5 for secondary lines, 11 for small labels.
 */
val LibrettoTypography = Typography(
    headlineSmall = inter(22.0, 1.2, FontWeight.Bold),
    titleLarge = inter(20.0, 1.25, FontWeight.Bold),
    titleMedium = inter(16.0, 1.25, FontWeight.Bold),
    titleSmall = inter(15.0, 1.3, FontWeight.SemiBold),
    bodyLarge = inter(16.0, 1.45, FontWeight.Normal),
    bodyMedium = inter(14.0, 1.45, FontWeight.Normal),
    bodySmall = inter(12.5, 1.35, FontWeight.Normal),
    labelLarge = inter(14.0, 1.2, FontWeight.SemiBold),
    labelMedium = inter(12.5, 1.2, FontWeight.SemiBold),
    labelSmall = inter(11.0, 1.3, FontWeight.Normal).copy(fontFeatureSettings = "tnum"),
)

/** Type for text people read rather than scan. */
object ReadingType {
    /**
     * Book text: 18 sp serif at a line height of 1.6 (design/README.md, "Reader"). The leading is
     * kept above the first line and below the last, as CSS keeps it, so one paragraph follows
     * another at the line height (each paragraph is its own Text).
     */
    val book = TextStyle(
        fontFamily = LibrettoFonts.Newsreader, fontWeight = FontWeight.Normal, fontSize = 18.sp, lineHeight = 28.8.sp,
        lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
    )
    val chapterTitle = TextStyle(fontFamily = LibrettoFonts.Newsreader, fontWeight = FontWeight.SemiBold, fontSize = 24.sp, lineHeight = 30.sp)
    /** "CHAPTER" over a chapter's title: interface type, small capitals, wide tracking. */
    val chapterNumber = inter(11.0, 1.3, FontWeight.Bold, 0.14.em)
    val sectionLabel = inter(11.0, 1.3, FontWeight.Bold, 0.08.em)
    val quote = TextStyle(fontFamily = LibrettoFonts.Newsreader, fontStyle = FontStyle.Italic, fontSize = 14.sp, lineHeight = 19.sp)
    val wordmark = TextStyle(fontFamily = LibrettoFonts.Newsreader, fontWeight = FontWeight.SemiBold, fontSize = 24.sp, lineHeight = 30.sp, letterSpacing = 0.01.em)
}

/** Corner radii: 8, 12, 16, 24, 28 dp, as DistillPod's. */
val LibrettoShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

/** Every Material 3 role from the palette, so none falls back to the baseline purple. */
fun LibrettoColors.toColorScheme(): ColorScheme {
    val roles: ColorScheme = if (isDark) darkColorScheme() else lightColorScheme()
    return roles.copy(
        primary = accent,
        onPrimary = onAccent,
        primaryContainer = accentContainer,
        onPrimaryContainer = onAccentContainer,
        inversePrimary = inverseAccent,
        secondary = accent,
        onSecondary = onAccent,
        secondaryContainer = accentContainer,
        onSecondaryContainer = onAccentContainer,
        tertiary = accent,
        onTertiary = onAccent,
        tertiaryContainer = accentContainer,
        onTertiaryContainer = onAccentContainer,
        background = bg,
        onBackground = text,
        surface = bg,
        onSurface = text,
        surfaceVariant = s3,
        onSurfaceVariant = muted,
        surfaceTint = accent,
        inverseSurface = inverse,
        inverseOnSurface = onInverse,
        error = error,
        onError = bg,
        errorContainer = s3,
        onErrorContainer = error,
        outline = outline,
        outlineVariant = divider,
        scrim = scrim,
        surfaceBright = s1,
        surfaceDim = bg,
        surfaceContainerLowest = bg,
        surfaceContainerLow = s1,
        surfaceContainer = s2,
        surfaceContainerHigh = s3,
        surfaceContainerHighest = s4,
    )
}

/** Light and dark follow the phone's setting; Material You colours are not used (palette.md). */
@Composable
fun LibrettoTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val colors = if (dark) LibrettoPalette.Dark else LibrettoPalette.Light
    CompositionLocalProvider(LocalLibrettoColors provides colors) {
        MaterialTheme(colorScheme = colors.toColorScheme(), typography = LibrettoTypography, shapes = LibrettoShapes) {
            // Text given no colour of its own takes the theme's, not Compose's black (no Surface is
            // drawn under the screens): in dark theme it was black on the dark page.
            CompositionLocalProvider(LocalContentColor provides colors.text, content = content)
        }
    }
}

object Libretto {
    val colors: LibrettoColors
        @Composable @ReadOnlyComposable get() = LocalLibrettoColors.current

    /**
     * Android's largest font sizes: the layouts change as design/README.md "Large text" says (two
     * lines for top bars, buttons stacked, no cover on the Continue card).
     */
    val largeText: Boolean
        @Composable @ReadOnlyComposable get() = LocalDensity.current.fontScale >= 1.5f
}
