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
import io.github.andrepaim.libretto.fake.FakeModelGate
import io.github.andrepaim.libretto.fake.FakePartRecogniser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import libretto.core.transcript.PartTranscript
import libretto.core.transcript.Phrase
import libretto.core.transcript.SpeechModel
import org.junit.Ignore
import org.junit.Rule
import org.junit.rules.TemporaryFolder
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
    @get:Rule val tmp = TemporaryFolder()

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

    @Test fun theFinishedFilesThePlayerPlaysAreOfferedWithTheirOwnBytes() = runTest {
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
            listOf(
                AudioOnPhone(File("/audio/90001/0.mp3"), AudioIdentity(100, "a".repeat(40))),
                // Changed on the phone since it was checked: the player plays these bytes (#72).
                AudioOnPhone(File("/audio/90001/1.mp3"), AudioIdentity(200, "b".repeat(40))),
                null,
            ),
            audio.onPhone("90001").first(),
        )
        assertEquals(emptyList<AudioOnPhone?>(), audio.onPhone("not on the shelf").first())
        assertEquals(info, audio.recording("90001"))
    }

    @Test fun aPartChangedOnThePhoneDoesNotUseTheTranscriptOfItsOldBytes() = runTest {
        // The catalog knows the part's checksum; the transcript was made from those bytes; then
        // the file on the phone changed. The player plays the changed file (as audio only).
        val catalog = "a".repeat(40)
        val changed = "b".repeat(40)
        val known = info.copy(parts = info.parts.mapIndexed { i, p -> if (i == 0) p.copy(sizeBytes = 100, sha1 = catalog) else p })
        val d = StubDownloads()
        d.onPhone.value = listOf(LocalFile(changed, 100), null, null)
        d.parts.value = listOf(PartDownload(0, 100, 100, PartStatus.CHANGED), PartDownload(1, 100, 0, PartStatus.NOT_DOWNLOADED), PartDownload(2, 100, 0, PartStatus.NOT_DOWNLOADED))
        val shelf = ShelfItem(known, 0, null, false, DownloadState.NotDownloaded, 0, Progress(0, 0), open = false)
        val audio = LibraryAudio(MutableStateFlow(listOf(shelf)), MutableStateFlow(true)) { id -> if (id == "90001") d else null }
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val store = TranscriptStore(File(tmp.root, "transcripts"), dispatcher)
        val old = PartTranscript.begin("90001", 0, "0.mp3", AudioIdentity(100, catalog), SpeechModel("tiny", null), "en")
            .withWindow(listOf(Phrase(0, 1_000, "Words of the old bytes.")), 10_000, 10_000).finished(10_000)
        store.write(old)
        val recogniser = FakePartRecogniser({ 10_000 })
        val queue = TranscriptQueue(null, store, audio, recogniser, FakeModelGate(), scope, dispatcher)
        val t = queue.transcript("90001")
        val watching = scope.launch { t.collect {} }
        advanceUntilIdle()
        assertNull("no transcript of other bytes is used for the part", t.value!!.part(0))
        assertEquals(libretto.core.transcript.Coverage.OtherAudio, t.value!!.coverage(0))
        // The part counts as not made: asked for, the recording has it made again, from the bytes on the phone.
        queue.make("90001")
        advanceUntilIdle()
        assertEquals(listOf(0), recogniser.requests.map { it.audio.nameWithoutExtension.toInt() })
        assertEquals(AudioIdentity(100, changed), store.get("90001", 0)!!.audio)
        watching.cancel()
        scope.cancel()
    }

    // Round 2, area C, finding 3: while a changed part's replacement downloads, AudioDownloads
    // marks it DOWNLOADING but keeps the changed file, which still plays; LibraryAudio then drops
    // the part's file, and the queue judges the old transcript against the catalog instead.
    @Test fun whileAChangedPartIsDownloadedAgainTheTranscriptOfOtherBytesStaysHidden() = runTest {
        val catalog = "a".repeat(40)
        val changed = "b".repeat(40)
        val known = info.copy(parts = info.parts.mapIndexed { i, p -> if (i == 0) p.copy(sizeBytes = 100, sha1 = catalog) else p })
        val d = StubDownloads()
        d.onPhone.value = listOf(LocalFile(changed, 100), null, null)
        // The replacement is under way; the changed file stays, and plays, until it is verified.
        d.parts.value = listOf(PartDownload(0, 100, 0, PartStatus.DOWNLOADING), PartDownload(1, 100, 0, PartStatus.NOT_DOWNLOADED), PartDownload(2, 100, 0, PartStatus.NOT_DOWNLOADED))
        val shelf = ShelfItem(known, 0, null, false, DownloadState.NotDownloaded, 0, Progress(0, 0), open = false)
        val audio = LibraryAudio(MutableStateFlow(listOf(shelf)), MutableStateFlow(true)) { id -> if (id == "90001") d else null }
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val store = TranscriptStore(File(tmp.root, "transcripts"), dispatcher)
        store.write(
            PartTranscript.begin("90001", 0, "0.mp3", AudioIdentity(100, catalog), SpeechModel("tiny", null), "en")
                .withWindow(listOf(Phrase(0, 1_000, "Words of the catalog's bytes.")), 10_000, 10_000).finished(10_000),
        )
        val recogniser = FakePartRecogniser({ 10_000 })
        val queue = TranscriptQueue(null, store, audio, recogniser, FakeModelGate(), scope, dispatcher)
        val t = queue.transcript("90001")
        val watching = scope.launch { t.collect {} }
        advanceUntilIdle()
        assertNull("the player plays the changed bytes: no transcript of other bytes is used", t.value!!.part(0))
        // Asked for meanwhile, the part is not recognised from bytes about to be replaced.
        queue.make("90001", focus = 0)
        advanceUntilIdle()
        assertEquals(emptyList<RecognitionRequest>(), recogniser.requests)
        // The replacement is verified: the catalog's bytes are back, and so is their transcript.
        d.onPhone.value = listOf(LocalFile(catalog, 100), null, null)
        d.parts.value = listOf(PartDownload(0, 100, 100, PartStatus.VERIFIED), PartDownload(1, 100, 0, PartStatus.NOT_DOWNLOADED), PartDownload(2, 100, 0, PartStatus.NOT_DOWNLOADED))
        advanceUntilIdle()
        assertEquals("Words of the catalog's bytes.", t.value!!.part(0)!!.phrases.single().text)
        assertEquals(emptyList<RecognitionRequest>(), recogniser.requests)
        watching.cancel()
        scope.cancel()
    }

    // Round 2, area C, finding 4: LibraryAudio reaches a recording's downloads through
    // RecordingLibrary.downloadsOf, which answers null for a recording the catalog no longer lists.
    @Test fun aRecordingTheCatalogNoLongerListsKeepsItsAudioOnThePhoneForTranscripts() = runTest {
        val d = StubDownloads()
        d.onPhone.value = listOf(LocalFile("a".repeat(40), 100), null, null)
        d.parts.value = listOf(PartDownload(0, 100, 100, PartStatus.VERIFIED), PartDownload(1, 100, 0, PartStatus.NOT_DOWNLOADED), PartDownload(2, 100, 0, PartStatus.NOT_DOWNLOADED))
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val library = io.github.andrepaim.libretto.recordings.RecordingLibrary(
            scope = scope,
            shelfStore = io.github.andrepaim.libretto.recordings.InMemoryShelfStore(
                io.github.andrepaim.libretto.recordings.Shelf(listOf(io.github.andrepaim.libretto.recordings.StoredRecording(info, addedAt = 1))),
            ),
            places = io.github.andrepaim.libretto.recordings.InMemoryPositionStores(),
            packs = io.github.andrepaim.libretto.recordings.PackSource { null },
            bundled = { io.github.andrepaim.libretto.data.BookState.NoBook },
            downloadsFor = { _, _ -> d },
        )
        advanceUntilIdle()
        val audio = LibraryAudio.of(library)
        val listed = AudioOnPhone(File("/audio/90001/0.mp3"), AudioIdentity(100, "a".repeat(40)))
        library.listing.value = io.github.andrepaim.libretto.recordings.Listing(setOf("90001"))
        assertEquals(listOf(listed, null, null), audio.onPhone("90001").first())
        // The catalog no longer lists it: what is on the phone still plays, and is still there for its transcript.
        library.listing.value = io.github.andrepaim.libretto.recordings.Listing(setOf("90001"), setOf("90001"))
        assertEquals(listOf(listed, null, null), audio.onPhone("90001").first())
        scope.cancel()
    }

    // Issue #93: the queue makes a transcript from a changed part (#72), but "Make transcript"
    // asked first whether audio was on the phone, from a download state that counts only checked
    // parts; a book whose only file on the phone is changed had none, and the person was asked to
    // download it. The transcript's own status knows the files the player plays.
    @Test fun makeTranscriptOfABookWhoseOnlyFileOnThePhoneIsChangedAsksForNoDownload() = runTest {
        val detail = io.github.andrepaim.libretto.download.BookDownload(
            files = listOf(io.github.andrepaim.libretto.download.FileDownload(0, "0.mp3", 100, 100, PartStatus.CHANGED)),
            checking = false,
            onPhone = listOf(LocalFile("b".repeat(40), 100)),
        )
        val state = detail.toState()
        val one = info.copy(parts = info.parts.take(1))
        val d = StubDownloads()
        d.onPhone.value = listOf(LocalFile("b".repeat(40), 100))
        d.parts.value = listOf(PartDownload(0, 100, 100, PartStatus.CHANGED))
        val shelf = ShelfItem(one, 0, null, false, state, 100, Progress(0, 0), open = false)
        val audio = LibraryAudio(MutableStateFlow(listOf(shelf)), MutableStateFlow(true)) { id -> if (id == "90001") d else null }
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val recogniser = FakePartRecogniser({ 10_000 })
        val queue = TranscriptQueue(null, TranscriptStore(File(tmp.root, "transcripts"), dispatcher), audio, recogniser, FakeModelGate(), scope, dispatcher)
        val downloads = ArrayList<String>()
        val make = io.github.andrepaim.libretto.ui.transcript.MakeTranscriptViewModel(
            queue, io.github.andrepaim.libretto.fake.FakeSpeechSetup(chosen = io.github.andrepaim.libretto.speech.SpeechModel.TINY), { downloads += it },
        )
        // The player's page shows the transcript's status, and offers Make transcript.
        val watching = scope.launch { make.status("90001").collect {} }
        advanceUntilIdle()
        make.make("90001", audioReady = io.github.andrepaim.libretto.ui.transcript.TranscriptStatus.audioReady(state))
        advanceUntilIdle()
        assertNull("no question about downloading", make.ask.value)
        assertEquals(emptyList<String>(), downloads)
        assertEquals(listOf("90001"), queue.queued.value)
        assertEquals("made from the bytes the player plays", listOf(0), recogniser.requests.map { it.audio.nameWithoutExtension.toInt() })
        watching.cancel()
        scope.cancel()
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
