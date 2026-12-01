package io.github.andrepaim.libretto

import io.github.andrepaim.libretto.data.AudioPlace
import io.github.andrepaim.libretto.data.BookState
import io.github.andrepaim.libretto.data.DownloadState
import io.github.andrepaim.libretto.data.PackFiles
import io.github.andrepaim.libretto.data.PlaceKind
import io.github.andrepaim.libretto.data.Position
import io.github.andrepaim.libretto.data.SetBy
import io.github.andrepaim.libretto.fake.InMemoryPositionStore
import io.github.andrepaim.libretto.fake.SimulatedDownloads
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The wiring of this build: the bundled pack, the player and the simulated download. */
@OptIn(ExperimentalCoroutinesApi::class)
class AppContainerTest {
    private val folder = File(requireNotNull(javaClass.classLoader!!.getResource("pack")).toURI())
    private val files = object : PackFiles {
        override fun list() = folder.list()!!.toList()
        override fun read(name: String) = File(folder, name).takeIf { it.isFile }?.readText()
    }
    private val dispatcher = StandardTestDispatcher()
    private val scope = TestScope(dispatcher)

    @Test fun theBookIsReadAndThePlayerGetsItsFilesAtTheStoredPlace() = scope.run {
        val place = Position(AudioPlace(1, "x".repeat(40), 42_000), null, PlaceKind.AUDIO, SetBy.LISTENING, 0)
        val container = DefaultAppContainer(files, this, InMemoryPositionStore(place), io = dispatcher)
        assertEquals(BookState.Loading, container.books.book.value)
        advanceUntilIdle()
        assertEquals("The Lantern", (container.books.book.value as BookState.Ready).book.title)
        val player = container.player.state.value
        assertTrue(player.loaded)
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
}
