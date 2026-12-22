package io.github.andrepaim.libretto.covers

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import io.github.andrepaim.libretto.ui.components.COVER_TAG
import io.github.andrepaim.libretto.ui.components.Cover
import io.github.andrepaim.libretto.ui.components.CoverSize
import io.github.andrepaim.libretto.ui.components.LocalCovers
import io.github.andrepaim.libretto.ui.theme.LibrettoTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream

class CoverArtTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val temp = TemporaryFolder()

    private fun square(size: Int) = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).apply {
        eraseColor(Color.GREEN)
    }

    @Test fun visibleCoverRecoversOnReconnectAndIsClearedWhenTheRecordingChanges() {
        val id = mutableStateOf("1")
        val covers = object : CoverArt {
            override val connected = MutableStateFlow(false)
            override suspend fun load(id: String, online: Boolean) = if (online && id == "1") square(100) else null
        }
        compose.setContent {
            LibrettoTheme {
                CompositionLocalProvider(LocalCovers provides covers) {
                    Cover("The Crocodile", "Dostoyevsky", id.value, CoverSize.Shelf, ready = true)
                }
            }
        }
        val art = compose.onNodeWithTag("cover-art", useUnmergedTree = true)
        compose.onNodeWithTag(COVER_TAG, useUnmergedTree = true).assertExists()
        art.assertDoesNotExist()
        compose.runOnIdle { covers.connected.value = true }
        art.assertExists()
        compose.runOnIdle { id.value = "2" }
        art.assertDoesNotExist()
    }

    @Test fun decodesBoundedJpegAndRereadsItOffline() = runBlocking {
        val jpeg = ByteArrayOutputStream().apply { square(1200).compress(Bitmap.CompressFormat.JPEG, 90, this) }.toByteArray()
        fun cache() = CoverCache(temp.root, { mapOf("1" to "book/cover.jpg") }, { jpeg }, ::decodeCover)
        assertNull(decodeCover("no image".toByteArray()))
        assertNull(cache().load("1", false))
        assertEquals(300, cache().load("1", true)?.width)
        assertEquals(300, cache().load("1", false)?.height)
    }
}
