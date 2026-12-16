package io.github.andrepaim.libretto

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.andrepaim.libretto.data.BookSource
import io.github.andrepaim.libretto.data.BookState
import io.github.andrepaim.libretto.data.ThemeChoice
import io.github.andrepaim.libretto.ui.LibrettoApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibrarySettingsTest {
    @get:Rule val compose = createComposeRule()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    @After fun stop() = scope.cancel()

    @Test fun settingsOpenFromHomeAndControlTheExistingPreferences() {
        val app = DefaultAppContainer(BookSource { BookState.NoBook }, scope)
        compose.setContent { LibrettoApp(app) }
        compose.onNodeWithTag("settings-open").performClick()
        compose.onNodeWithTag("settings").assertIsDisplayed()
        compose.onNodeWithText("Wi-Fi only downloads").performScrollTo().performClick()
        compose.runOnIdle { assertTrue(app.settings.wifiOnly.value) }
        compose.onNodeWithText("Skip LibriVox notices").performScrollTo().performClick()
        compose.runOnIdle { assertFalse(app.settings.skipNotices.value) }
        compose.onNodeWithText("Dark").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(ThemeChoice.DARK, app.settings.theme.value) }
        compose.onNodeWithText("Version ", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Release notes").assertExists()
        compose.onNodeWithText("Manage storage").performScrollTo().performClick()
        compose.onNodeWithTag("my-books").assertIsDisplayed()
    }
}
