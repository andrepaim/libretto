package io.github.andrepaim.libretto

import androidx.compose.material3.LocalContentColor
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.andrepaim.libretto.ui.theme.LibrettoPalette
import io.github.andrepaim.libretto.ui.theme.LibrettoTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Text given no colour of its own is drawn in the theme's text colour. Without it Compose draws it
 * black, and in dark theme the titles of Home, the Continue card, the shelf and the mini player
 * were black on the dark page (seen on the emulator with Crocodile).
 */
@RunWith(AndroidJUnit4::class)
class ThemeContentColorTest {
    @get:Rule val compose = createComposeRule()

    @Test fun textWithoutItsOwnColourTakesTheThemesTextColour() {
        var dark = Color.Unspecified
        var light = Color.Unspecified
        compose.setContent {
            LibrettoTheme(dark = true) { dark = LocalContentColor.current }
            LibrettoTheme(dark = false) { light = LocalContentColor.current }
        }
        compose.waitForIdle()
        assertEquals(LibrettoPalette.Dark.text, dark)
        assertEquals(LibrettoPalette.Light.text, light)
    }
}
