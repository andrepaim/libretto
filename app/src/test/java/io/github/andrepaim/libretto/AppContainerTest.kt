package io.github.andrepaim.libretto

import io.github.andrepaim.libretto.data.AudioFile
import io.github.andrepaim.libretto.data.BookState
import io.github.andrepaim.libretto.data.DownloadState
import io.github.andrepaim.libretto.data.Downloads
import io.github.andrepaim.libretto.data.FilePositionStore
import io.github.andrepaim.libretto.data.PackFiles
import io.github.andrepaim.libretto.fake.FakePlayer
import io.github.andrepaim.libretto.fake.InMemoryPositionStore
import io.github.andrepaim.libretto.fake.SimulatedDownloads
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import libretto.core.AudioPlace
import libretto.core.LastSet
import libretto.core.LocalFile
import libretto.core.Position
import libretto.core.SaveReason
import libretto.core.SetBy
import libretto.core.Which
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** The wiring of this build: the bundled pack, the player, the stored place and the simulated download. */
@OptIn(ExperimentalCoroutinesApi::class)
class AppContainerTest {
    @get:Rule val tmp = TemporaryFolder()

    private val folder = File(requireNotNull(javaClass.classLoader!!.getResource("pack")).toURI())
    private val files = object : PackFiles {
        override fun list() = folder.list()!!.toList()
        override fun read(name: String) = File(folder, name).takeIf { it.isFile }?.readText()
    }
    private val dispatcher = StandardTestDispatcher()
    private val scope = TestScope(dispatcher)

    private val sha0 = "fe05bcdcdc4928012781a5f1a2a77cbb5398e106"
    private val sha1 = "ad782ecdac770fc6eb9a62e44f90873fb97fb26b"

    @Test fun theBookIsReadAndThePlayerGetsItsFilesAtTheStoredPlace() = scope.run {
        val place = Position(recording = "90001", audio = AudioPlace("90001", 1, sha1, 42_000), lastSet = LastSet(Which.AUDIO, SetBy.LISTENING, 0))
        val container = DefaultAppContainer(files, this, InMemoryPositionStore(place), io = dispatcher)
        assertEquals(BookState.Loading, container.books.book.value)
        advanceUntilIdle()
        assertEquals("The Lantern", (container.books.book.value as BookState.Ready).book.title)
        assertEquals("90001", container.books.installed.value!!.recording)
        val player = container.player.state.value
        assertTrue(player.loaded)
        assertFalse(player.isPlaying) // P16: nothing plays
        assertEquals(1, player.fileIndex)
        assertEquals(42_000L, player.positionMs)
        assertEquals(listOf(150_000L, 95_000L), player.fileDurationsMs)
    }

    @Test fun theSimulatedDownloadEndsWithEveryFileOnThePhone() = scope.run {
        val container = DefaultAppContainer(files, this, downloads = SimulatedDownloads(this, stepMs = 10, chunks = 2), io = dispatcher)
        advanceUntilIdle()
        container.books.startDownload()
        dispatcher.scheduler.advanceTimeBy(5)
        dispatcher.scheduler.runCurrent()
        assertEquals(DownloadState.Downloading(0, 2, 0, 2_000_000), container.books.download.value)
        advanceUntilIdle()
        assertEquals(DownloadState.Downloaded, container.books.download.value)
    }

    @Test fun withoutAPackTheBookIsNoBookAndThePlayerStaysEmpty() = scope.run {
        val none = object : PackFiles {
            override fun list() = emptyList<String>()
            override fun read(name: String): String? = null
        }
        val container = DefaultAppContainer(none, this, io = dispatcher)
        advanceUntilIdle()
        assertEquals(BookState.NoBook, container.books.book.value)
        assertEquals(false, container.player.state.value.loaded)
        container.books.startDownload()
        assertEquals(DownloadState.NotDownloaded, container.books.download.value)
    }

    // ------------------------------------------------------------------ the place survives (P4, P16)

    private val positionFile get() = tmp.root.resolve("position.json")

    private fun TestScope.app(
        scope: CoroutineScope,
        player: FakePlayer = FakePlayer(),
        downloads: Downloads = SimulatedDownloads(scope),
    ): DefaultAppContainer {
        val positions = FilePositionStore(positionFile, dispatcher, scope, report = { error("reported: $it") })
        return DefaultAppContainer(files, scope, positions, player, downloads, dispatcher, clock = { testScheduler.currentTime }).also { advanceUntilIdle() }
    }

    /** A process of its own, ended by cancelling its scope: as a kill, nothing runs after it. */
    private fun TestScope.process() = CoroutineScope(coroutineContext + Job())

    @Test fun afterASeekAndAPauseAreSavedAndTheAppIsKilledItReopensAtTheExactFileAndMillisecond() = scope.run {
        val first = process()
        val app = app(first)
        app.player.play()
        app.player.seekTo(1, 42_000) // a part chosen: saved
        app.player.seekBy(30_000)    // a seek: saved
        advanceUntilIdle()
        assertEquals(AudioPlace("90001", 1, sha1, 72_000), app.positions.position.value?.audio)
        app.player.seekBy(-15_000)
        app.player.pause()           // a pause: saved
        advanceUntilIdle()
        first.cancel()

        val again = app(process())
        val stored = again.positions.position.value!!
        assertEquals(AudioPlace("90001", 1, sha1, 57_000), stored.audio)
        assertEquals(LastSet(Which.AUDIO, SetBy.LISTENING, stored.lastSet!!.at), stored.lastSet)
        val player = again.player.state.value
        assertEquals(1 to 57_000L, player.fileIndex to player.positionMs)
        assertFalse(player.isPlaying)
    }

    @Test fun openingTheAppAndLeavingItInventsNoPlace() = scope.run {
        val app = app(process())
        app.savePoints.save(SaveReason.BACKGROUND)
        app.player.pause() // not playing: nothing to save
        advanceUntilIdle()
        assertNull(app.positions.position.value)
        assertFalse(positionFile.exists())
    }

    @Test fun playbackIsSavedEveryTenSecondsAndAtAChangeOfPart() = scope.run {
        val fake = FakePlayer()
        val app = app(process(), fake)
        app.player.play()
        fake.advance(4_000); runCurrent()
        fake.advance(4_000); runCurrent()
        advanceUntilIdle()
        assertNull(app.positions.position.value) // 8 s of playback: not yet
        fake.advance(2_500); runCurrent()
        advanceUntilIdle()
        assertEquals(AudioPlace("90001", 0, sha0, 10_500), app.positions.position.value?.audio)
        fake.advance(140_000); runCurrent() // past the end of part 1, into part 2
        advanceUntilIdle()
        assertEquals(AudioPlace("90001", 1, sha1, 500), app.positions.position.value?.audio)
    }

    @Test fun goingToTheBackgroundWhilePlayingSavesWhereThePlayerIs() = scope.run {
        val fake = FakePlayer()
        val app = app(process(), fake)
        app.player.play()
        fake.advance(3_000); runCurrent()
        app.savePoints.save(SaveReason.BACKGROUND)
        advanceUntilIdle()
        assertEquals(AudioPlace("90001", 0, sha0, 3_000), app.positions.position.value?.audio)
        assertTrue(positionFile.exists())
    }

    @Test fun inALinkedFileTheSavedTextPlaceFollowsTheAudio() = scope.run {
        // P4, through core's rules: with both files on the phone with the pack's checksums, the
        // text place saved on pause is text(a), the sentence spoken there.
        val onPhone = object : Downloads {
            override val state: StateFlow<DownloadState> = MutableStateFlow(DownloadState.Downloaded)
            override val onPhone: StateFlow<List<LocalFile?>> = MutableStateFlow(listOf(LocalFile(sha0, 1_200_000), LocalFile(sha1, 800_000)))
            override fun start(files: List<AudioFile>) = Unit
        }
        val app = app(process(), downloads = onPhone)
        app.player.play()
        app.player.seekTo(0, 45_000)
        app.player.pause()
        advanceUntilIdle()
        val saved = app.positions.position.value!!
        assertEquals(4, saved.text?.sentence) // "Each evening it burned a little brighter."
        assertEquals("I", saved.text?.chapter?.title)
    }
}
