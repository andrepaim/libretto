package io.github.andrepaim.libretto.transcripts

import io.github.andrepaim.libretto.data.AudioFile
import io.github.andrepaim.libretto.data.DownloadState
import io.github.andrepaim.libretto.data.Downloads
import io.github.andrepaim.libretto.data.PartDownload
import io.github.andrepaim.libretto.data.PartStatus
import io.github.andrepaim.libretto.data.PlayerState
import io.github.andrepaim.libretto.fake.FakeTranscripts
import io.github.andrepaim.libretto.recordings.PartInfo
import io.github.andrepaim.libretto.recordings.Progress
import io.github.andrepaim.libretto.recordings.RecordingInfo
import io.github.andrepaim.libretto.recordings.ShelfItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import libretto.core.AudioPlace
import libretto.core.LocalFile
import libretto.core.Position
import libretto.core.transcript.AudioIdentity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

/** The library's downloads as the queue sees them, and the queue following the player. */
@OptIn(ExperimentalCoroutinesApi::class)
class LibraryAudioTest {
    private val info = RecordingInfo(
        "90001", "Book", listOf("Author"), emptyList(),
        (0 until 3).map { PartInfo("$it.mp3", null, "https://archive.test/$it.mp3", 10_000) },
    )

    private class StubDownloads : Downloads {
        override val state: StateFlow<DownloadState> = MutableStateFlow(DownloadState.NotDownloaded)
        override val onPhone = MutableStateFlow<List<LocalFile?>>(emptyList())
        override val parts = MutableStateFlow<List<PartDownload>>(emptyList())
        override fun start(files: List<AudioFile>) {}
        override fun pathOf(index: Int): String? = if (onPhone.value.getOrNull(index) != null) "/audio/90001/$index.mp3" else null
    }

    private fun item(place: Position? = null) =
        ShelfItem(info, 0, null, false, DownloadState.NotDownloaded, 0, Progress(0, 0), open = false, place = place)

    @Test fun onlyCheckedPartsAreOffered() = runTest {
        val d = StubDownloads()
        val audio = LibraryAudio(MutableStateFlow(listOf(item())), MutableStateFlow(true)) { id -> if (id == "90001") d else null }
        val a = LocalFile("a".repeat(40), 100)
        val b = LocalFile("b".repeat(40), 200)
        d.onPhone.value = listOf(a, b, null)
        d.parts.value = listOf(
            PartDownload(0, 100, 100, PartStatus.VERIFIED),
            PartDownload(1, 200, 200, PartStatus.CHANGED),
            PartDownload(2, 300, 10, PartStatus.DOWNLOADING),
        )
        assertEquals(
            listOf(AudioOnPhone(File("/audio/90001/0.mp3"), AudioIdentity(100, "a".repeat(40))), null, null),
            audio.onPhone("90001").first(),
        )
        assertEquals(emptyList<AudioOnPhone?>(), audio.onPhone("not on the shelf").first())
        assertEquals(info, audio.recording("90001"))
    }

    @Test fun thePlaceOfARecordingGivesItsPart() = runTest {
        val place = Position(recording = "90001", audio = AudioPlace("90001", 2, "", 5_000))
        val audio = LibraryAudio(MutableStateFlow(listOf(item(place))), MutableStateFlow(true)) { null }
        assertEquals(2, audio.placePart("90001"))
        val none = LibraryAudio(MutableStateFlow(listOf(item())), MutableStateFlow(true)) { null }
        assertNull(none.placePart("90001"))
    }

    @Test fun theQueueFollowsThePlayer() = runTest {
        val t = FakeTranscripts()
        val open = MutableStateFlow<String?>(null)
        val player = MutableStateFlow(PlayerState())
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler))
        val job = followPlayer(t, scope, open, player)
        advanceUntilIdle()
        assertNull(t.listeningAt)
        open.value = "90001"
        player.value = PlayerState(loaded = true, fileIndex = 1)
        advanceUntilIdle()
        assertEquals("90001" to 1, t.listeningAt)
        player.value = PlayerState(loaded = true, fileIndex = 1, positionMs = 9_000)
        player.value = PlayerState(loaded = true, fileIndex = 2, isPlaying = true)
        advanceUntilIdle()
        assertEquals("90001" to 2, t.listeningAt)
        open.value = null
        advanceUntilIdle()
        assertNull(t.listeningAt)
        job.cancel()
        scope.cancel()
    }
}
