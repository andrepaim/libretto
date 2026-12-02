package io.github.andrepaim.libretto.catalog

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.andrepaim.libretto.DefaultAppContainer
import io.github.andrepaim.libretto.LibrettoApplication
import io.github.andrepaim.libretto.MainActivity
import io.github.andrepaim.libretto.TestContainers
import io.github.andrepaim.libretto.data.BookSource
import io.github.andrepaim.libretto.download.AudioDownloads
import io.github.andrepaim.libretto.download.AudioStore
import io.github.andrepaim.libretto.download.FileTransfer
import io.github.andrepaim.libretto.download.LibrettoHttp
import io.github.andrepaim.libretto.download.MobileDataAnswers
import io.github.andrepaim.libretto.download.NetworkAccess
import io.github.andrepaim.libretto.playback.LocalArchive
import io.github.andrepaim.libretto.playback.PartPlay
import io.github.andrepaim.libretto.playback.PlaybackHub
import io.github.andrepaim.libretto.playback.ServicePlayer
import io.github.andrepaim.libretto.playback.StreamingPlaybackTest
import io.github.andrepaim.libretto.recordings.InMemoryPositionStores
import io.github.andrepaim.libretto.recordings.InMemoryShelfStore
import io.github.andrepaim.libretto.recordings.PackSource
import io.github.andrepaim.libretto.recordings.RecordingLibrary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import libretto.core.catalog.CatalogKeeper
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.InputStream

/**
 * The real catalog in the whole app: the shared made-up catalog of testdata/catalog/ (assets of
 * the test APK, `test-catalog/`) taken in as the app takes in the catalogs it carries, searched by
 * a name typed without its accent, the work opened, Play, and the audio-only recording streamed by
 * the app's real player from a local server on the device's loopback interface standing in for the
 * Internet Archive (nothing reaches the network; the debug build allows plain HTTP to it, src/debug).
 * The waits are generous: the emulator can be very slow.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class CatalogDeviceTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val wait = 60_000L
    private val app = ApplicationProvider.getApplicationContext<LibrettoApplication>()
    private val dir = File(app.filesDir, "catalog-device-test")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var archive: LocalArchive

    /** The test APK's copies of the shared fixtures, as the app's bundled catalogs. */
    private val bundled = object : BundledCatalogs {
        private val assets = InstrumentationRegistry.getInstrumentation().context.assets
        override fun open(name: String): InputStream? = when (name) {
            BundledCatalogs.PREPARED -> assets.open("test-catalog/prepared/catalog.json")
            BundledCatalogs.ALL -> assets.open("test-catalog/one-file/catalog.json")
            else -> null
        }
    }

    @Before fun setUp() {
        dir.deleteRecursively()
        archive = LocalArchive()
        // Recording 2 of the fixture, "The Crocodile Tale" by Iván Novelist: two parts, audio only.
        archive.put("/download/item2_librivox/file_01_64kb.mp3", StreamingPlaybackTest.mp3(seconds = 60))
        archive.put("/download/item2_librivox/file_02_64kb.mp3", StreamingPlaybackTest.mp3(seconds = 60))
    }

    @After fun tearDown() {
        scope.cancel()
        io.cancel()
        archive.close()
        dir.deleteRecursively()
    }

    private fun install(): DefaultAppContainer {
        val source = BookSource.once(TestContainers.tinyPack, Dispatchers.IO)
        // Wi-Fi, as far as the app's rules are concerned; the server is on the loopback interface anyway.
        val network = MutableStateFlow<NetworkAccess?>(NetworkAccess(blocked = false, metered = false))
        val store = AudioStore(File(dir, "audio"))
        val transfer = FileTransfer(LibrettoHttp.client("test"))
        val answers = MobileDataAnswers(File(dir, "answers.properties"))
        val recordings = RecordingLibrary(
            scope = scope,
            shelfStore = InMemoryShelfStore(),
            places = InMemoryPositionStores(emptyMap()),
            packs = PackSource.bundled { source.load() },
            bundled = { source.load() },
            downloadsFor = { _, s -> AudioDownloads(s, store, transfer, { network.value }, answers, io, networkChanges = network) },
        )
        val container = DefaultAppContainer(
            recordings, scope, ServicePlayer(app),
            catalog = DefaultAppContainer.catalogOnPhone(CatalogKeeper(File(dir, "catalog")), bundled, archive = archive.url("/download/")),
            library = DefaultAppContainer.SHELF,
        )
        app.container = container
        TestContainers.grantNotifications()
        return container
    }

    private fun waitForTag(tag: String) = compose.waitUntilAtLeastOneExists(hasTestTag(tag), wait)

    @Test fun anAudioOnlyRecordingFoundInTheCatalogStreamsWhenPlayIsPressed() {
        val container = install()
        ActivityScenario.launch(MainActivity::class.java).use {
            waitForTag("home")
            compose.onNodeWithTag("nav-Search").performClick()
            waitForTag("search-field")
            // The catalog of every recording is taken in in the background; the search runs again when it is.
            compose.onNodeWithTag("search-field").performTextInput("ivan crocodile")
            waitForTag("result-work:2")
            compose.onNodeWithTag("result-work:2").performClick()
            waitForTag("work")
            compose.waitUntilAtLeastOneExists(hasText("Audio only", substring = true), wait)
            compose.onNodeWithTag("work-primary").performScrollTo().performClick()
            waitForTag("player")
            compose.waitUntilAtLeastOneExists(hasText("Streaming"), wait)
            compose.waitUntil(wait) {
                val s = PlaybackHub.shared.state.value
                s.isPlaying && s.positionMs > 2_000 && s.parts.firstOrNull() == PartPlay.STREAMED
            }
            val asked = archive.requests.map { it.path }
            assertTrue("streamed from the Archive's address the catalog gives: $asked", "/download/item2_librivox/file_01_64kb.mp3" in asked)
            assertTrue(container.recordings.shelf.value.any { it.recording.id == "2" })
            container.player.pause()
        }
    }
}
