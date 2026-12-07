package io.github.andrepaim.libretto

import io.github.andrepaim.libretto.data.AudioFile
import io.github.andrepaim.libretto.data.BookSource
import io.github.andrepaim.libretto.data.BookState
import io.github.andrepaim.libretto.data.DownloadState
import io.github.andrepaim.libretto.data.Downloads
import io.github.andrepaim.libretto.data.FilePositionStore
import io.github.andrepaim.libretto.data.PackFiles
import io.github.andrepaim.libretto.fake.FakePlayer
import io.github.andrepaim.libretto.fake.InMemoryPositionStore
import io.github.andrepaim.libretto.fake.InMemorySettings
import io.github.andrepaim.libretto.fake.SimulatedDownloads
import io.github.andrepaim.libretto.playback.PlaybackIssue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import libretto.core.AudioPlace
import libretto.core.LastSet
import libretto.core.LocalFile
import libretto.core.Notice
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

/**
 * The wiring of the app: the bundled pack read once, the player given its recording, the place
 * saved through one path, Play through the rules. The real classes are replaced only at the edges:
 * the player at the [io.github.andrepaim.libretto.playback.AudiobookPlayer] level ([FakePlayer]),
 * the download by [SimulatedDownloads] or by the real one against a local server (ContainerDownloadTest).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AppContainerTest {
    @get:Rule val tmp = TemporaryFolder()

    private val folder = File(requireNotNull(javaClass.classLoader!!.getResource("pack")).toURI())
    private var reads = 0
    private val files = object : PackFiles {
        override fun list() = folder.list()!!.toList()
        override fun read(name: String) = File(folder, name).takeIf { it.isFile }?.readText().also { reads++ }
    }
    private val dispatcher = StandardTestDispatcher()
    private val scope = TestScope(dispatcher)

    private val sha0 = "fe05bcdcdc4928012781a5f1a2a77cbb5398e106"
    private val sha1 = "ad782ecdac770fc6eb9a62e44f90873fb97fb26b"
    private val bothOnPhone = listOf(LocalFile(sha0, 1_200_000), LocalFile(sha1, 800_000))

    private fun source(f: PackFiles = files) = BookSource.once(f, dispatcher)

    @Test fun theTranscriptsFollowTheRecordingAndPartThePlayerHas() = scope.run {
        val place = Position(recording = "90001", audio = AudioPlace("90001", 1, sha1, 42_000), lastSet = LastSet(Which.AUDIO, SetBy.LISTENING, 0))
        val fake = FakePlayer()
        val container = DefaultAppContainer(source(), this, InMemoryPositionStore(place), fake, io = dispatcher)
        advanceUntilIdle()
        val transcripts = container.transcripts as io.github.andrepaim.libretto.fake.FakeTranscripts
        assertEquals("90001" to 1, transcripts.listeningAt)
        container.player.skipToFile(0)
        advanceUntilIdle()
        assertEquals("90001" to 0, transcripts.listeningAt)
        // A container made without them has the stand-ins.
        assertTrue(container.speech is io.github.andrepaim.libretto.fake.FakeSpeechSetup)
    }

    @Test fun theBookIsReadAndThePlayerGetsItsRecordingAtTheStoredPlace() = scope.run {
        val place = Position(recording = "90001", audio = AudioPlace("90001", 1, sha1, 42_000), lastSet = LastSet(Which.AUDIO, SetBy.LISTENING, 0))
        val fake = FakePlayer()
        val container = DefaultAppContainer(source(), this, InMemoryPositionStore(place), fake, io = dispatcher)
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
        val recording = fake.recording!!
        assertEquals("90001", recording.id)
        assertEquals(listOf(null, null), recording.files.map { it.path }) // nothing is on the phone
    }

    @Test fun theBundledFilesAreReadOnceForTheScreensAndTheDownloadAlike() = scope.run {
        val once = source()
        DefaultAppContainer(once, this, io = dispatcher)
        advanceUntilIdle()
        val afterScreens = reads
        assertEquals(BookState.Ready::class, kotlinx.coroutines.runBlocking { once.load() }::class)
        assertEquals("a second reader of the same source reads nothing again", afterScreens, reads)
    }

    @Test fun withoutAPackTheBookIsNoBookAndThePlayerStaysEmpty() = scope.run {
        val none = object : PackFiles {
            override fun list() = emptyList<String>()
            override fun read(name: String): String? = null
        }
        val fake = FakePlayer()
        val container = DefaultAppContainer(source(none), this, player = fake, io = dispatcher)
        advanceUntilIdle()
        assertEquals(BookState.NoBook, container.books.book.value)
        assertEquals(false, container.player.state.value.loaded)
        assertNull(fake.recording)
        container.books.startDownload()
        assertEquals(DownloadState.NotDownloaded, container.books.download.value)
    }

    // ------------------------------------------------------------------ one path for saving the place (P4, P16)

    private val positionFile get() = tmp.root.resolve("position.json")

    private fun TestScope.app(
        scope: CoroutineScope,
        player: FakePlayer = FakePlayer(),
        downloads: Downloads = SimulatedDownloads(scope),
        positions: InMemoryPositionStore? = null,
    ): DefaultAppContainer {
        val store = positions ?: FilePositionStore(positionFile, dispatcher, scope, report = { error("reported: $it") })
        return DefaultAppContainer(source(), scope, store, player, downloads, dispatcher, clock = { testScheduler.currentTime }, settings = InMemorySettings())
            .also { advanceUntilIdle() }
    }

    /** A process of its own, ended by cancelling its scope: as a kill, nothing runs after it. */
    private fun TestScope.process() = CoroutineScope(coroutineContext + Job())

    private fun linked() = object : Downloads {
        override val state: StateFlow<DownloadState> = MutableStateFlow(DownloadState.Downloaded)
        override val onPhone: StateFlow<List<LocalFile?>> = MutableStateFlow(bothOnPhone)
        override fun start(files: List<AudioFile>) = Unit
        override fun pathOf(index: Int) = "/audio/$index.mp3"
    }

    @Test fun eachOfTheAppsCommandsIsSavedOnceThroughTheRules() = scope.run {
        val store = InMemoryPositionStore()
        val fake = FakePlayer()
        val app = app(process(), fake, positions = store)
        app.player.play()
        app.player.seekTo(1, 42_000) // a seek: saved
        advanceUntilIdle()
        assertEquals(1, store.saves)
        assertEquals(AudioPlace("90001", 1, sha1, 42_000), store.position.value?.audio)
        app.player.seekBy(30_000)
        advanceUntilIdle()
        assertEquals(2, store.saves)
        app.player.skipToFile(0) // a part chosen
        advanceUntilIdle()
        assertEquals(3, store.saves)
        app.player.pause() // a pause
        advanceUntilIdle()
        assertEquals(3, store.saves) // the pause is where the part was chosen: nothing changed, nothing written
        app.player.play()
        fake.advance(3_000)
        app.player.pause()
        advanceUntilIdle()
        assertEquals(4, store.saves)
        assertEquals(AudioPlace("90001", 0, sha0, 3_000), store.position.value?.audio)
        // Going to the background just after a pause adds nothing: the pause saved it.
        app.savePoints.save(SaveReason.BACKGROUND)
        advanceUntilIdle()
        assertEquals(4, store.saves)
    }

    @Test fun thePlayersOwnSavePointsAreSavedTooLockScreenSkipPeriodicAndServiceStopped() = scope.run {
        val store = InMemoryPositionStore()
        val fake = FakePlayer()
        val app = app(process(), fake, linked(), store)
        app.player.play()
        // P20: the player jumped the checked notice of part 1 (0 to 18 s); the place is its end, the text place the next sentence.
        fake.skipNotice(0, 18_000)
        advanceUntilIdle()
        assertEquals(AudioPlace("90001", 0, sha0, 18_000), store.position.value?.audio)
        assertEquals(0, store.position.value?.text?.sentence)
        // 10 s of playback: a periodic save.
        fake.advance(10_000)
        advanceUntilIdle()
        assertEquals(28_000L, store.position.value?.audio?.ms)
        assertEquals(1, store.position.value?.text?.sentence)
        // A pause from the lock screen, which the app's commands never see.
        fake.advance(4_000)
        fake.externalPause()
        advanceUntilIdle()
        assertEquals(32_000L, store.position.value?.audio?.ms)
        assertEquals(2, store.position.value?.text?.sentence)
        // The service stopped while playing.
        fake.play()
        fake.advance(2_000)
        fake.serviceStopped()
        advanceUntilIdle()
        assertEquals(34_000L, store.position.value?.audio?.ms)
        assertEquals(4, store.saves)
    }

    @Test fun afterASeekAndAPauseAreSavedAndTheAppIsKilledItReopensAtTheExactFileAndMillisecond() = scope.run {
        val first = process()
        val app = app(first)
        app.player.play()
        app.player.seekTo(1, 42_000)
        app.player.seekBy(30_000)
        advanceUntilIdle()
        assertEquals(AudioPlace("90001", 1, sha1, 72_000), app.positions.position.value?.audio)
        app.player.seekBy(-15_000)
        app.player.pause()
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

    @Test fun afterAKillDuringPlaybackItReopensAtTheLastSaveAtMostTenSecondsBack() = scope.run {
        val first = process()
        val fake = FakePlayer()
        val app = app(first, fake)
        app.player.play()
        repeat(29) { fake.advance(1_000) } // 29 s of playing: periodic saves at 10 and 20 s
        advanceUntilIdle()
        first.cancel() // killed: no pause, no background, no service stop

        val again = app(process())
        val stored = again.positions.position.value!!.audio!!
        assertEquals(AudioPlace("90001", 0, sha0, 20_000), stored)
        assertTrue(29_000 - stored.ms <= 10_000)
        assertEquals(20_000L, again.player.state.value.positionMs)
    }

    @Test fun openingTheAppAndLeavingItInventsNoPlace() = scope.run {
        val app = app(process())
        app.savePoints.save(SaveReason.BACKGROUND)
        app.player.pause() // not playing: nothing to save
        advanceUntilIdle()
        assertNull(app.positions.position.value)
        assertFalse(positionFile.exists())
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

    @Test fun aPlaceSetOutsideThePlayerIsNotOverwrittenByAPassiveSave() = scope.run {
        // The reader marks a place (P13) while paused; going to the background then must not put
        // back the player's paused place.
        val store = InMemoryPositionStore()
        val fake = FakePlayer()
        val app = app(process(), fake, linked(), store)
        app.player.play()
        fake.advance(25_000)
        app.player.pause()
        advanceUntilIdle()
        val marked = store.position.value!!.copy(audio = AudioPlace("90001", 1, sha1, 21_000), lastSet = LastSet(Which.TEXT, SetBy.READING, 1))
        launch { store.save(marked) }
        advanceUntilIdle()
        app.savePoints.save(SaveReason.BACKGROUND)
        fake.serviceStopped()
        advanceUntilIdle()
        assertEquals(marked, store.position.value)
    }

    @Test fun aPlaceMarkedInTheReaderIsNotPutBackWhenAnotherRecordingIsOpened() = scope.run {
        // Review round 1, area A, finding 3. Paused in a linked part, the person marks a place in
        // the reader whose sentence is not in a linked part (P13: the audio place stays, the text
        // place moves). Opening another recording must not put the paused place's sentence back.
        val store = InMemoryPositionStore()
        val fake = FakePlayer()
        val app = app(process(), fake, linked(), store)
        app.player.play()
        fake.advance(25_000)
        app.player.pause()
        advanceUntilIdle()
        val paused = store.position.value!!
        val edition = app.books.rulesBook.value!!.edition!!
        val other = if (paused.text?.sentence == 7) 8 else 7
        val marked = paused.copy(text = edition.place(other), lastSet = LastSet(Which.TEXT, SetBy.READING, 1), changedAt = 1)
        launch { store.save(marked) }
        advanceUntilIdle()
        app.recordings.beforeSwitch("90001") // what the library calls just before it opens another recording
        advanceUntilIdle()
        assertEquals(marked, store.position.value)
    }

    @Test fun aReadingPlaceInAnEarlierEditionIsCarriedIntoTheInstalledOne() = scope.run {
        // Review round 1, area A, finding 9. P27 step 2: the text place of an edition this build
        // replaced is found by its quote in the installed one; the reader opens there.
        val probe = app(process(), FakePlayer(), linked(), InMemoryPositionStore())
        val book = probe.books.rulesBook.value!!
        val edition = book.edition!!
        val now = edition.place(7)
        val older = now.copy(edition = libretto.core.EditionVersion("0".repeat(64), "0.0.1"))
        val store = InMemoryPositionStore(Position(recording = "90001", text = older, lastSet = LastSet(Which.TEXT, SetBy.READING, 1), changedAt = 1))
        val app = app(process(), FakePlayer(), linked(), store)
        val place = app.positions.position.value!!
        assertEquals(7, libretto.core.PositionRules.readerOpens(place, app.books.rulesBook.value!!, playing = false, lit = null).sentence)
        assertEquals(edition.version, place.text?.edition)
        assertNull("P27 cases 1 to 3 announce nothing", app.player.notice.value)
    }

    @Test fun reopeningTheSameBuildChangesNeitherPlaceTheEditionUpdateLeft() = scope.run {
        // Issue #125 (review round 2, area A, finding 12; cured in core by #103). P27 carries a text place set last into the installed
        // edition and leaves the audio place where it is. At the next opening the text place is of
        // the installed edition, so P26 is applied (every time, whether the map changed or not) and
        // moves the audio place to the text place's sentence: the second opening of the same build
        // changes what the first left, with nothing read or played in between.
        val probe = app(process(), FakePlayer(), linked(), InMemoryPositionStore())
        val book = probe.books.rulesBook.value!!
        val edition = book.edition!!
        val audioOf7 = libretto.core.PositionRules.markPlace(Position(recording = "90001"), book, 7, 5, playing = false).position.audio!!
        val listening = AudioPlace("90001", audioOf7.file, audioOf7.sha1, audioOf7.ms + 1_234)
        val older = edition.place(7).copy(edition = libretto.core.EditionVersion("0".repeat(64), "0.0.1"))
        val store = InMemoryPositionStore(Position(recording = "90001", audio = listening, text = older, lastSet = LastSet(Which.TEXT, SetBy.READING, 1), changedAt = 1))
        val first = process()
        app(first, FakePlayer(), linked(), store)
        val afterFirst = store.position.value
        first.cancel()
        app(process(), FakePlayer(), linked(), store)
        assertEquals(afterFirst, store.position.value)
    }

    @Test fun aPlayFromOutsideTheAppOnALoadedPlayerGoesThroughTheRules() = scope.run {
        // Issue #123: the lock screen's, the notification's or a headset's Play on a player that has
        // the recording. The place was saved 42 s into part 2 with other bytes than the pack's (P24):
        // it starts again at 0 of part 2, the place is stored so, and the notice says why.
        val saved = Position(recording = "90001", audio = AudioPlace("90001", 1, "0".repeat(40), 42_000), lastSet = LastSet(Which.AUDIO, SetBy.LISTENING, 0), changedAt = 0)
        val store = InMemoryPositionStore(saved)
        val fake = FakePlayer()
        val app = app(process(), fake, linked(), store)
        assertEquals(42_000L, fake.state.value.positionMs)
        assertEquals(io.github.andrepaim.libretto.data.PlayDecision.From(io.github.andrepaim.libretto.playback.FilePoint(1, 0)), app.outsidePlay())
        advanceUntilIdle()
        assertEquals(AudioPlace("90001", 1, sha1, 0), store.position.value?.audio)
        assertEquals(Notice.FileChanged(fromText = false), app.player.notice.value)
        // The player is not touched: the media session moves it.
        assertEquals(42_000L, fake.state.value.positionMs)
        assertFalse(fake.state.value.isPlaying)
    }

    @Test fun aDownloadCheckedUnderAPlaceSetInOtherBytesMovesThePlayerWhereTheRulesSay() = scope.run {
        // Issue #104 (core's downloadChecked now applies P24): the place was saved 42 s into part 2
        // while it streamed with another listed checksum; the download that is then checked has the
        // pack's bytes. The rules start the part again (paused here: Load), and the player must go
        // there: left at 42 s, its next save would put the old millisecond back over the rules' place.
        val saved = Position(recording = "90001", audio = AudioPlace("90001", 1, "0".repeat(40), 42_000), lastSet = LastSet(Which.AUDIO, SetBy.LISTENING, 0), changedAt = 0)
        val store = InMemoryPositionStore(saved)
        val onPhone = MutableStateFlow<List<LocalFile?>>(listOf(bothOnPhone[0], null))
        val downloads = object : Downloads {
            override val state: StateFlow<DownloadState> = MutableStateFlow(DownloadState.Downloaded)
            override val onPhone: StateFlow<List<LocalFile?>> = onPhone
            override fun start(files: List<AudioFile>) = Unit
            override fun pathOf(index: Int) = "/audio/$index.mp3"
        }
        val fake = FakePlayer()
        val app = app(process(), fake, downloads, store)
        assertEquals(1, fake.state.value.fileIndex)
        assertEquals(42_000L, fake.state.value.positionMs)
        onPhone.value = bothOnPhone
        advanceUntilIdle()
        assertEquals(AudioPlace("90001", 1, sha1, 0), store.position.value?.audio)
        assertEquals(1, fake.state.value.fileIndex)
        assertEquals(0L, fake.state.value.positionMs)
        assertEquals(Notice.FileChanged(fromText = false), app.player.notice.value)
    }

    @Test fun aReadingPlaceWhoseQuoteIsGoneFromTheInstalledEditionGoesToItsChapterAndSaysSo() = scope.run {
        // P27 case 4, issue #51: the notice reaches the player's seam, where the screens read it.
        val probe = app(process(), FakePlayer(), linked(), InMemoryPositionStore())
        val edition = probe.books.rulesBook.value!!.edition!!
        val now = edition.place(7)
        val older = now.copy(edition = libretto.core.EditionVersion("0".repeat(64), "0.0.1"), quote = libretto.core.Quote("", "words this edition does not have", ""))
        val store = InMemoryPositionStore(Position(recording = "90001", text = older, lastSet = LastSet(Which.TEXT, SetBy.READING, 1), changedAt = 1))
        val app = app(process(), FakePlayer(), linked(), store)
        assertEquals(Notice.EditionUpdatedToChapter(now.chapter!!), app.player.notice.value)
        assertEquals(edition.version, store.position.value?.text?.edition)
        assertEquals(edition.chapterStart(now.chapter!!), store.position.value?.text?.sentence)
    }

    @Test fun aReadingPlaceUnderACorrectedTimingMapGetsTheAudioPlaceTheNewMapGivesWithoutANotice() = scope.run {
        // P26, issue #51: the text place was set last; the audio place it was given came from an
        // earlier map (here: a place the new map gives another sentence of the same file; one
        // inside sentence 7 itself would already agree with it and stay, issue #103).
        val probe = app(process(), FakePlayer(), linked(), InMemoryPositionStore())
        val book = probe.books.rulesBook.value!!
        val expected = libretto.core.PositionRules.markPlace(Position(recording = "90001"), book, 7, 5, playing = false).position.audio!!
        val map = book.map!!
        val elsewhere = (0 until 1_000).first { it != 7 && map.isTimed(it) && map.timeOf(it)!!.file == expected.file }
        val old = AudioPlace("90001", expected.file, expected.sha1, map.timeOf(elsewhere)!!.startMs)
        val store = InMemoryPositionStore(Position(recording = "90001", audio = old, text = book.edition!!.place(7), lastSet = LastSet(Which.TEXT, SetBy.READING, 1), changedAt = 1))
        val app = app(process(), FakePlayer(), linked(), store)
        assertEquals(expected, store.position.value?.audio)
        assertEquals(7, store.position.value?.text?.sentence)
        assertNull(app.player.notice.value)
        // Issue #103: an audio place inside sentence 7 (P28 keeps one) survives the next opening.
        val seven = map.timeOf(7)!!
        val inside = AudioPlace("90001", seven.file, expected.sha1, (seven.startMs + seven.endMs) / 2)
        val kept = InMemoryPositionStore(Position(recording = "90001", audio = inside, text = book.edition!!.place(7), lastSet = LastSet(Which.TEXT, SetBy.READING, 1), changedAt = 1))
        app(process(), FakePlayer(), linked(), kept)
        assertEquals(inside, kept.position.value?.audio)
    }

    @Test fun aReadingPlaceThatCannotBeFoundInTheInstalledEditionIsKeptForTheScreenAndSaysSo() = scope.run {
        // P27 case 5, issue #51.
        val probe = app(process(), FakePlayer(), linked(), InMemoryPositionStore())
        val edition = probe.books.rulesBook.value!!.edition!!
        val older = edition.place(7).copy(
            edition = libretto.core.EditionVersion("0".repeat(64), "0.0.1"),
            quote = libretto.core.Quote("", "words this edition does not have", ""),
            chapter = libretto.core.ChapterRef("A chapter this edition does not have", 1),
        )
        val store = InMemoryPositionStore(Position(recording = "90001", text = older, lastSet = LastSet(Which.TEXT, SetBy.READING, 1), changedAt = 1))
        val app = app(process(), FakePlayer(), linked(), store)
        assertEquals(Notice.EditionUpdatedPlaceLost(older), app.player.notice.value)
        assertNull(store.position.value?.text)
        assertEquals(older, store.position.value?.lostText)
    }

    @Test fun aMoveTheRulesDecidedIsStoredAsTheRuleSaidAndItsSeekStoresNothingOverIt() = scope.run {
        // P10 from the reader: a tap on a sentence. The reader stores the rule's Position (last set
        // is text, by reading); the seek it asks of the player stores nothing over it, in whatever
        // order the two arrive.
        val store = InMemoryPositionStore()
        val fake = FakePlayer()
        val app = app(process(), fake, linked(), store)
        val book = app.books.rulesBook.value!!
        val o = libretto.core.PositionRules.tapSentence(libretto.core.Position(), book, 7, 5, playing = false)
        val target = (o.play as libretto.core.PlayCommand.PlayFrom).place
        app.player.willMoveTo(target)
        app.player.seekTo(target.file, target.ms)
        app.player.play()
        advanceUntilIdle() // the seek's save point arrives first
        launch { store.save(o.position) }
        advanceUntilIdle()
        assertEquals(o.position, store.position.value)
        assertEquals(1, store.saves)
        assertEquals(LastSet(Which.TEXT, SetBy.READING, 5), store.position.value?.lastSet)
        // Playback then saves as usual.
        fake.advance(10_000)
        advanceUntilIdle()
        assertEquals(target.ms + 10_000, store.position.value?.audio?.ms)
    }

    @Test fun thePlayersStateSaysWhenItsPositionWasTrue() = scope.run {
        val fake = FakePlayer(clock = { 777 })
        val app = app(process(), fake)
        app.player.play()
        fake.advance(1_000)
        assertEquals(777L, app.player.state.value.positionAtMs)
    }

    @Test fun inALinkedFileTheSavedTextPlaceFollowsTheAudio() = scope.run {
        val app = app(process(), downloads = linked())
        app.player.play()
        app.player.seekTo(0, 45_000)
        app.player.pause()
        advanceUntilIdle()
        val saved = app.positions.position.value!!
        assertEquals(4, saved.text?.sentence) // "Each evening it burned a little brighter."
        assertEquals("I", saved.text?.chapter?.title)
    }

    // ------------------------------------------------------------------ Play and Resume through the rules (P17, P18, P20, P24)

    @Test fun resumePlaysFromWhereThePlayerIsWhenTheRulesAgree() = scope.run {
        val place = Position(recording = "90001", audio = AudioPlace("90001", 0, sha0, 30_000), lastSet = LastSet(Which.AUDIO, SetBy.LISTENING, 0))
        val store = InMemoryPositionStore(place)
        val fake = FakePlayer()
        val app = app(process(), fake, linked(), store)
        val before = store.saves
        app.player.play()
        advanceUntilIdle()
        assertTrue(fake.state.value.isPlaying)
        assertEquals(30_000L, fake.state.value.positionMs)
        assertEquals("no seek, nothing stored", before, store.saves)
        assertNull(app.player.notice.value)
    }

    @Test fun resumeInAPartThatChangedOnThePhoneStartsItAgainFromItsBeginning() = scope.run {
        // P24: the place was saved in part 2 with the pack's bytes; the file there now has others.
        val place = Position(recording = "90001", audio = AudioPlace("90001", 1, sha1, 42_000), lastSet = LastSet(Which.AUDIO, SetBy.LISTENING, 0))
        val store = InMemoryPositionStore(place)
        val changed = object : Downloads {
            override val state: StateFlow<DownloadState> = MutableStateFlow(DownloadState.Downloaded)
            override val onPhone: StateFlow<List<LocalFile?>> = MutableStateFlow(listOf(bothOnPhone[0], LocalFile("0".repeat(40), 800_000)))
            override fun start(files: List<AudioFile>) = Unit
            override fun pathOf(index: Int) = "/audio/$index.mp3"
        }
        val fake = FakePlayer()
        val app = app(process(), fake, changed, store)
        app.player.play()
        advanceUntilIdle()
        assertEquals(1 to 0L, fake.state.value.fileIndex to fake.state.value.positionMs)
        assertTrue(fake.state.value.isPlaying)
        assertEquals(Notice.FileChanged(fromText = false), app.player.notice.value)
        assertEquals(AudioPlace("90001", 1, "0".repeat(40), 0), store.position.value?.audio)
        assertEquals(SetBy.UPDATE, store.position.value?.lastSet?.by)
    }

    @Test fun playOnAPartWhoseBytesAreNotTheTimingMapsSaysSoOnThePlayer() = scope.run {
        // P23 through Play (core issue #7): the place in the text is in part 2, whose file on the
        // phone has other bytes than the timing map's; it starts at 0 and the notice reaches the player.
        val changed = object : Downloads {
            override val state: StateFlow<DownloadState> = MutableStateFlow(DownloadState.Downloaded)
            override val onPhone: StateFlow<List<LocalFile?>> = MutableStateFlow(listOf(bothOnPhone[0], LocalFile("0".repeat(40), 800_000)))
            override fun start(files: List<AudioFile>) = Unit
            override fun pathOf(index: Int) = "/audio/$index.mp3"
        }
        val probe = app(process(), FakePlayer(), changed, InMemoryPositionStore())
        val book = probe.books.rulesBook.value!!
        val sentence = book.map!!.firstSentenceOf(1)!!
        val store = InMemoryPositionStore(Position(recording = "90001", text = book.edition!!.place(sentence), lastSet = LastSet(Which.TEXT, SetBy.READING, 1), changedAt = 1))
        val fake = FakePlayer()
        val app = app(process(), fake, changed, store)
        app.player.play()
        advanceUntilIdle()
        assertEquals(Notice.PartChanged(1), app.player.notice.value)
        assertEquals(1 to 0L, fake.state.value.fileIndex to fake.state.value.positionMs)
    }

    @Test fun aHeadsetsPlayAfterTheAppWasClosedStartsWhereTheAppsPlayWould() = scope.run {
        // Issue #53, P24: the place was saved in part 2 with the pack's bytes; the file there now has
        // others. The media session's resumption asks the container, which applies the rules.
        val place = Position(recording = "90001", audio = AudioPlace("90001", 1, sha1, 42_000), lastSet = LastSet(Which.AUDIO, SetBy.LISTENING, 0))
        val store = InMemoryPositionStore(place)
        val changed = object : Downloads {
            override val state: StateFlow<DownloadState> = MutableStateFlow(DownloadState.Downloaded)
            override val onPhone: StateFlow<List<LocalFile?>> = MutableStateFlow(listOf(bothOnPhone[0], LocalFile("0".repeat(40), 800_000)))
            override fun start(files: List<AudioFile>) = Unit
            override fun pathOf(index: Int) = "/audio/$index.mp3"
        }
        val app = app(process(), FakePlayer(), changed, store)
        assertEquals(io.github.andrepaim.libretto.playback.FilePoint(1, 0), app.resumePlace())
        advanceUntilIdle()
        assertEquals(AudioPlace("90001", 1, "0".repeat(40), 0), store.position.value?.audio)
        assertEquals(Notice.FileChanged(fromText = false), app.player.notice.value)
    }

    @Test fun aHeadsetsPlayAfterTheAppWasClosedGoesOnFromTheStoredPlaceWhenTheRulesKeepIt() = scope.run {
        val place = Position(recording = "90001", audio = AudioPlace("90001", 0, sha0, 30_000), lastSet = LastSet(Which.AUDIO, SetBy.LISTENING, 0))
        val store = InMemoryPositionStore(place)
        val app = app(process(), FakePlayer(), linked(), store)
        assertEquals(io.github.andrepaim.libretto.playback.FilePoint(0, 30_000), app.resumePlace())
        advanceUntilIdle()
        assertEquals(30_000L, store.position.value?.audio?.ms)
        assertNull(app.player.notice.value)
    }

    @Test fun playWithNoPlaceStartsAtTheBeginning() = scope.run {
        val fake = FakePlayer()
        val app = app(process(), fake, linked(), InMemoryPositionStore())
        app.player.play()
        advanceUntilIdle()
        assertTrue(fake.state.value.isPlaying)
        assertEquals(0 to 0L, fake.state.value.fileIndex to fake.state.value.positionMs)
    }

    @Test fun playAtTheEndOfTheBookStartsItAgainFromTheBeginning() = scope.run {
        val place = Position(recording = "90001", audio = AudioPlace("90001", 1, sha1, 95_000), lastSet = LastSet(Which.AUDIO, SetBy.LISTENING, 0))
        val fake = FakePlayer()
        val app = app(process(), fake, linked(), InMemoryPositionStore(place))
        app.player.play()
        advanceUntilIdle()
        assertEquals(0 to 0L, fake.state.value.fileIndex to fake.state.value.positionMs)
        assertTrue(fake.state.value.isPlaying)
    }

    @Test fun playItStoresTheSkipsStartThroughTheRules() = scope.run {
        val store = InMemoryPositionStore()
        val fake = FakePlayer()
        val app = app(process(), fake, linked(), store)
        app.player.play()
        fake.skipNotice(0, 18_000)
        advanceUntilIdle()
        assertEquals(18_000L, store.position.value?.audio?.ms)
        app.player.playSkipped()
        advanceUntilIdle()
        assertEquals(AudioPlace("90001", 0, sha0, 0), store.position.value?.audio)
        assertEquals(0 to 0L, fake.state.value.fileIndex to fake.state.value.positionMs)
        assertTrue(fake.state.value.isPlaying)
    }

    @Test fun theSkipSettingIsStoredAndGivenToThePlayer() = scope.run {
        val settings = InMemorySettings(skipNotices = false)
        val fake = FakePlayer()
        val app = DefaultAppContainer(source(), process(), InMemoryPositionStore(), fake, io = dispatcher, settings = settings)
        advanceUntilIdle()
        assertFalse(fake.skipNotices.value)
        assertFalse(app.player.skipNotices.value)
        app.player.setSkipNotices(true)
        advanceUntilIdle()
        assertTrue(settings.skipNotices.value)
        assertTrue(fake.skipNotices.value)
    }

    @Test fun aPartNotOnThePhoneDoesNotPlayAndSaysSo() = scope.run {
        val fake = FakePlayer(requireFiles = true)
        val app = app(process(), fake)
        app.player.play()
        advanceUntilIdle()
        assertFalse(fake.state.value.isPlaying)
        assertEquals(PlaybackIssue.FileMissing(0, playsWhenDownloaded = true), app.player.issue.value)
    }

    @Test fun deletingTheAudioWhilePlayingStopsPlaybackFirst() = scope.run {
        val downloads = SimulatedDownloads(this, onPhone = bothOnPhone)
        val fake = FakePlayer()
        val app = app(process(), fake, downloads)
        app.player.play()
        fake.advance(5_000)
        app.books.deleteAudio()
        assertFalse("paused before anything is deleted", fake.state.value.isPlaying)
        advanceUntilIdle()
        assertEquals(1, downloads.deleted)
        assertEquals(listOf(null, null), fake.recording!!.files.map { it.path })
        assertEquals(5_000L, app.positions.position.value?.audio?.ms) // the place stays
    }
}
