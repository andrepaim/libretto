package io.github.andrepaim.libretto.ui.companion

import io.github.andrepaim.libretto.companion.Answer
import io.github.andrepaim.libretto.companion.Feature
import io.github.andrepaim.libretto.companion.Limit
import io.github.andrepaim.libretto.companion.NoPlace
import io.github.andrepaim.libretto.companion.Problem
import io.github.andrepaim.libretto.companion.ReadingCompanion
import io.github.andrepaim.libretto.companion.ReportReason
import io.github.andrepaim.libretto.data.AudioFile
import io.github.andrepaim.libretto.data.Player
import io.github.andrepaim.libretto.fake.FakeCompanion
import io.github.andrepaim.libretto.fake.FakePlayer
import io.github.andrepaim.libretto.playback.SaveReason
import io.github.andrepaim.libretto.ui.reader.SentenceAction
import io.github.andrepaim.libretto.ui.reader.SentenceMenu
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import libretto.core.companion.BookCharacter
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The audio while the companion answers (the owner's decision of 3 December 2026): a request that
 * starts while the book plays pauses it first; leaving the answer plays it again, only if the
 * companion paused it and the person has not pressed Play or Pause since.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CompanionPauseTest {
    private val place = Limit.TextPlace(sentence = 40, chapter = "Chapter II", opening = "Curiouser and curiouser!")

    /** The player the screens use, counting the companion's Play and Pause. */
    private class Counting(val inner: FakePlayer) : Player by inner {
        var plays = 0
        var pauses = 0
        override fun play() {
            plays++
            inner.play()
        }

        override fun pause() {
            pauses++
            inner.pause()
        }
    }

    private class Rig(scope: CoroutineScope, signedIn: Boolean) {
        val limits = MutableStateFlow<Limit?>(Limit.TextPlace(40, "Chapter II", "Curiouser and curiouser!"))
        val fake = FakeCompanion(scope, limits, noPlace = NoPlace.NOT_STARTED, signedIn = signedIn, bookTitle = "Alice’s Adventures in Wonderland")
        val audio = FakePlayer().apply { load(listOf(AudioFile("01.mp3", "Chapter One", 1, "sha", 600_000), AudioFile("02.mp3", null, 1, "sha2", 600_000)), null) }
        val player = Counting(audio)

        /** Whether the book was playing at the moment each feature was called. */
        val playingAtCall = mutableListOf<Boolean>()
        private fun <T> called(f: () -> T): T {
            playingAtCall += audio.state.value.isPlaying
            return f()
        }

        val companion = object : ReadingCompanion by fake {
            override fun storySoFar(): Flow<Answer> = called { fake.storySoFar() }
            override fun ask(question: String): Flow<Answer> = called { fake.ask(question) }
            override fun whoIs(name: String, sentence: Int): Flow<Answer> = called { fake.whoIs(name, sentence) }
            override fun explain(sentence: Int, language: String): Flow<Answer> = called { fake.explain(sentence, language) }
        }
        var playerAsked = 0
        val vm = CompanionViewModel({ companion }, languages = { listOf("en", "pt-BR") }, player = { playerAsked++; player })
        val ui get() = vm.state.value
        val playing get() = audio.state.value.isPlaying
        val saves = mutableListOf<SaveReason>()
    }

    private fun TestScope.rig(signedIn: Boolean = true, playing: Boolean = true): Rig {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val r = Rig(backgroundScope, signedIn)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { r.audio.saves.collect { r.saves += it.reason } }
        if (playing) r.audio.play()
        return r
    }

    private fun TestScope.settle(ms: Long = 60_000) {
        advanceTimeBy(ms)
        runCurrent()
    }

    @After fun tearDown() = Dispatchers.resetMain()

    /** The four features, each asked and then left as the screen leaves it. */
    private enum class Way { STORY, ASK, WHO, EXPLAIN }

    private fun ask(r: Rig, way: Way) = when (way) {
        Way.STORY -> { r.vm.open(Origin.READER); r.vm.openStorySoFar() }
        Way.ASK -> { r.vm.open(Origin.READER); r.vm.openAsk(); r.vm.setDraft("Why does Alice keep changing size?"); r.vm.send() }
        Way.WHO -> r.vm.whoIs(sentence = 3, name = "White Rabbit", move = {})
        Way.EXPLAIN -> r.vm.explain(sentence = 30, passage = "“Curiouser and curiouser!” cried Alice", move = {})
    }

    /** Back on a page; on a sheet, back or a swipe: the sheet's dismissal (closeReport, then closeSheet). */
    private fun leave(r: Rig, way: Way) = when (way) {
        Way.STORY, Way.ASK -> r.vm.closePage()
        Way.WHO, Way.EXPLAIN -> { r.vm.closeReport(); r.vm.closeSheet() }
    }

    @Test fun tappingACharacterPausesAndShowsLocalContextEvenWithoutAnAccount() = runTest {
        val person = BookCharacter("White Rabbit", listOf("Rabbit"), 3, 4, "The White Rabbit spoke.")
        for (signedIn in listOf(false, true)) {
            val r = rig(signedIn = signedIn)
            settle()
            r.vm.character(person, 8, null) { error("a name tap must never change the place") }
            settle()
            val sheet = r.ui.sheet as CompanionSheet.WhoIs
            assertEquals(person, sheet.character)
            assertEquals(!signedIn, sheet.localOnly)
            assertFalse(r.playing)
            assertEquals(if (signedIn) listOf(false) else emptyList<Boolean>(), r.playingAtCall)
            r.vm.closeSheet()
            settle()
            assertTrue(r.playing)
            assertEquals(1, r.player.plays)
        }
    }

    @Test fun eachFeatureAskedWhilePlayingPausesFirstAndLeavingTheAnswerPlaysAgain() = runTest {
        for (way in Way.entries) {
            val r = rig()
            settle()
            assertTrue(r.playing)
            ask(r, way)
            assertFalse("$way: paused at once", r.playing)
            assertEquals("$way: paused before the feature was called", listOf(false), r.playingAtCall)
            assertTrue("$way: says so", r.ui.heldAudio)
            settle(250)
            assertFalse("$way: paused while it arrives", r.playing)
            settle()
            assertFalse("$way: paused while the answer is shown", r.playing)
            leave(r, way)
            runCurrent()
            assertTrue("$way: plays again when the answer is left", r.playing)
            assertEquals("$way: through Play, once", 1, r.player.plays)
            assertEquals("$way: an ordinary pause, a save point", listOf(SaveReason.PAUSE), r.saves)
            assertFalse(r.ui.heldAudio)
        }
    }

    @Test fun eachFeatureAskedWhilePausedLeavesTheAudioAlone() = runTest {
        for (way in Way.entries) {
            val r = rig(playing = false)
            ask(r, way)
            settle()
            assertFalse(r.ui.heldAudio)
            leave(r, way)
            runCurrent()
            assertFalse("$way: nothing starts", r.playing)
            assertEquals(0, r.player.plays)
            assertEquals(0, r.player.pauses)
        }
    }

    @Test fun playPressedDuringTheAnswerStands() = runTest {
        val r = rig()
        r.vm.whoIs(sentence = 3, name = "White Rabbit", move = {})
        settle(250)
        r.audio.play() // the person: the lock screen, a headset, the screen
        runCurrent()
        assertFalse("no longer the companion's to resume", r.ui.heldAudio)
        settle()
        assertTrue("the answer does not pause it again", r.playing)
        r.vm.closeSheet()
        runCurrent()
        assertTrue(r.playing)
        assertEquals("the companion does not press Play", 0, r.player.plays)
    }

    @Test fun playThenPausePressedDuringTheAnswerStands() = runTest {
        val r = rig()
        r.vm.open(Origin.READER)
        r.vm.openStorySoFar()
        settle(250)
        r.audio.play()
        runCurrent()
        r.audio.externalPause()
        runCurrent()
        settle()
        r.vm.closePage()
        runCurrent()
        assertFalse("their pause stands", r.playing)
        assertEquals(0, r.player.plays)
    }

    @Test fun playPressedDuringAnAnswerAskedWhilePausedStandsToo() = runTest {
        val r = rig(playing = false)
        r.vm.explain(sentence = 30, passage = "“Curiouser and curiouser!” cried Alice", move = {})
        settle()
        r.audio.play()
        runCurrent()
        r.vm.closeSheet()
        runCurrent()
        assertTrue(r.playing)
        assertEquals(0, r.player.pauses)
    }

    @Test fun oneAnswerLeadingToAnotherKeepsTheAudioPausedAndResumesOnce() = runTest {
        val r = rig()
        r.vm.whoIs(sentence = 3, name = "White Rabbit", move = {})
        settle()
        // A report over the answer, and back to it.
        val done = (r.ui.sheet as CompanionSheet.WhoIs).answer as Answer.Done
        r.vm.report(done.ref, Feature.WHO_IS)
        r.vm.chooseReason(ReportReason.WRONG)
        r.vm.saveReport()
        settle()
        r.vm.closeReport()
        assertFalse(r.playing)
        // Ask more: from the sheet to the conversation.
        r.vm.askMore()
        runCurrent()
        assertFalse("still paused on the Ask page", r.playing)
        r.vm.send()
        settle()
        r.vm.setDraft("And the key?")
        r.vm.send()
        settle()
        assertFalse(r.playing)
        assertTrue(r.ui.heldAudio)
        r.vm.closePage()
        runCurrent()
        assertTrue(r.playing)
        assertEquals(1, r.player.plays)
        assertEquals(1, r.player.pauses)
    }

    @Test fun anotherLanguageAndAReportOverAPageKeepItPaused() = runTest {
        val r = rig()
        r.vm.explain(sentence = 30, passage = "“Curiouser and curiouser!” cried Alice", move = {})
        settle()
        r.vm.chooseLanguage("pt-BR")
        settle()
        assertFalse(r.playing)
        r.vm.closeSheet()
        runCurrent()
        assertTrue(r.playing)
        assertEquals(1, r.player.plays)

        // A report over a page, swiped away: the screen closes the report and the sheet; the page stays.
        r.vm.open(Origin.READER)
        r.vm.openStorySoFar()
        settle()
        val done = (r.ui.page as CompanionPage.StorySoFar).answer as Answer.Done
        r.vm.report(done.ref, Feature.STORY_SO_FAR)
        r.vm.closeReport()
        r.vm.closeSheet()
        runCurrent()
        assertFalse("the page is still up", r.playing)
        r.vm.closePage()
        runCurrent()
        assertTrue(r.playing)
        assertEquals(2, r.player.plays)
    }

    @Test fun aFailedAnswerAndTryAgainStayPausedUntilLeft() = runTest {
        val r = rig()
        r.fake.script.problem = Problem.ServiceBusy
        r.vm.open(Origin.READER)
        r.vm.openStorySoFar()
        settle()
        assertEquals(Answer.Failed(Problem.ServiceBusy), (r.ui.page as CompanionPage.StorySoFar).answer)
        assertFalse(r.playing)
        r.fake.script.problem = null
        r.vm.tryAgain()
        settle()
        assertTrue((r.ui.page as CompanionPage.StorySoFar).answer is Answer.Done)
        assertFalse(r.playing)
        r.vm.closePage()
        runCurrent()
        assertTrue(r.playing)
        assertEquals(1, r.player.plays)
    }

    @Test fun tryAgainAfterThePersonPressedPlayPausesAgain() = runTest {
        val r = rig()
        r.fake.script.problem = Problem.NoNetwork
        r.vm.whoIs(sentence = 3, name = "White Rabbit", move = {})
        settle()
        r.audio.play()
        runCurrent()
        r.fake.script.problem = null
        r.vm.tryAgain()
        assertFalse("a request started while playing", r.playing)
        settle()
        r.vm.closeSheet()
        runCurrent()
        assertTrue(r.playing)
    }

    @Test fun aPassagePastThePlacePausesAndClosingItPlaysAgain() = runTest {
        val r = rig()
        r.vm.explain(sentence = 52, passage = "And she went on planning to herself how she would manage it.", move = {})
        settle()
        assertEquals(Answer.PastYourPlace, (r.ui.sheet as CompanionSheet.Explain).answer)
        assertTrue("nothing was sent", r.fake.requests.isEmpty())
        assertFalse("an answer on the screen, the audio paused", r.playing)
        r.vm.closeSheet()
        runCurrent()
        assertTrue(r.playing)
    }

    @Test fun movingThePlaceHereResumesFromTheNewPlace() = runTest {
        val r = rig()
        r.audio.advance(5_000)
        r.vm.explain(sentence = 52, passage = "And she went on planning to herself how she would manage it.", move = {
            // As "Mark my place here" does: the place moves, the paused player waits there.
            r.audio.seekTo(1, 30_000)
            r.limits.value = Limit.TextPlace(52, "Chapter II", "And she went on planning")
        })
        settle()
        r.vm.movePlaceHere()
        runCurrent()
        assertFalse("the move does not start the audio", r.playing)
        settle()
        assertTrue((r.ui.sheet as CompanionSheet.Explain).answer is Answer.Done)
        assertFalse(r.playing)
        r.vm.closeSheet()
        runCurrent()
        assertTrue(r.playing)
        assertEquals("from the new place, not the old", 1 to 30_000L, r.audio.state.value.fileIndex to r.audio.state.value.positionMs)
        assertEquals(1, r.player.plays)
    }

    @Test fun movingThePlaceWhilePausedStartsNothing() = runTest {
        val r = rig(playing = false)
        r.vm.whoIs(sentence = 52, name = "Alice", move = {
            r.audio.seekTo(1, 30_000)
            r.limits.value = Limit.TextPlace(52, "Chapter II", "And she went on planning")
        })
        settle()
        assertEquals(Answer.PastYourPlace, (r.ui.sheet as CompanionSheet.WhoIs).answer)
        r.vm.movePlaceHere()
        settle()
        assertTrue((r.ui.sheet as CompanionSheet.WhoIs).answer is Answer.Done)
        r.vm.closeSheet()
        runCurrent()
        assertFalse(r.playing)
        assertEquals(0, r.player.plays)
    }

    @Test fun theMenuAndTheSignInDoNotPause() = runTest {
        val r = rig(signedIn = false)
        r.vm.open(Origin.READER)
        runCurrent()
        assertTrue("the menu (here the consent) is not a request", r.playing)
        r.vm.notNow()
        runCurrent()
        assertTrue("the companion is off", r.playing)
        r.vm.closeSheet()

        // A passage asked before sign-in waits on the consent: nothing is asked yet.
        r.vm.whoIs(sentence = 3, name = "White Rabbit", move = {})
        runCurrent()
        assertTrue(r.ui.sheet is CompanionSheet.Menu)
        assertTrue(r.playing)
        r.vm.signInAgain()
        r.vm.continueWithChatGpt {}
        runCurrent()
        assertTrue("signing in", r.playing)
        settle()
        // Signed in: the passage is asked, and the audio pauses then.
        assertTrue((r.ui.sheet as CompanionSheet.WhoIs).answer is Answer.Done)
        assertFalse(r.playing)
        r.vm.closeSheet()
        runCurrent()
        assertTrue(r.playing)
    }

    @Test fun aPassageLeftOnTheConsentLeavesTheAudioAlone() = runTest {
        val r = rig(signedIn = false)
        r.vm.explain(sentence = 30, passage = "“Curiouser and curiouser!” cried Alice", move = {})
        runCurrent()
        r.vm.closeSheet()
        settle()
        assertTrue(r.playing)
        assertEquals(0, r.player.pauses)
        assertEquals(0, r.player.plays)
    }

    @Test fun theAskPageOpenedWithoutAQuestionDoesNotPause() = runTest {
        val r = rig()
        r.vm.open(Origin.READER)
        r.vm.openAsk()
        runCurrent()
        assertTrue(r.playing)
        r.vm.closePage()
        runCurrent()
        assertTrue(r.playing)
        assertEquals(0, r.player.pauses)
        assertEquals(0, r.player.plays)
    }

    @Test fun nothingRunsForSomeoneWhoNeverAsks() = runTest {
        val r = rig()
        settle()
        assertEquals(0, r.playerAsked)
        r.vm.open(Origin.READER)
        settle()
        r.vm.closeSheet()
        settle()
        assertEquals("the menu alone does not look at the player", 0, r.playerAsked)
    }

    @Test fun theLongPressMoveMarksThePlaceWhileTheCompanionHasPausedTheAudio() {
        val playingMenu = SentenceMenu(52, "And she went on planning", listOf(SentenceAction.PLAY_FROM_HERE))
        val pausedMenu = SentenceMenu(52, "And she went on planning", listOf(SentenceAction.PLAY_FROM_HERE, SentenceAction.MARK_MY_PLACE))
        assertEquals("paused now: marked, so that Play goes on from there", SentenceAction.MARK_MY_PLACE, moveAction(playingMenu, playingNow = false))
        assertEquals("still playing: the menu's own move", SentenceAction.PLAY_FROM_HERE, moveAction(playingMenu, playingNow = true))
        assertEquals(SentenceAction.MARK_MY_PLACE, moveAction(pausedMenu, playingNow = false))
        assertEquals(SentenceAction.MARK_MY_PLACE, moveAction(pausedMenu, playingNow = true))
    }

    /**
     * "Move my place here" waits in the view model's scope for the place to be stored, then asks
     * again with the request it captured. Closing the sheet meanwhile does not stop that wait.
     */
    @Test fun aSheetClosedWhileThePlaceIsStoredAsksNothingAfterwards() = runTest {
        val r = rig()
        r.vm.explain(sentence = 52, passage = "And she went on planning to herself how she would manage it.", move = {
            // The place is stored a moment later, as a save to the phone's storage is.
            backgroundScope.launch {
                delay(1_000)
                r.limits.value = Limit.TextPlace(52, "Chapter II", "And she went on planning")
            }
        })
        settle()
        assertEquals(Answer.PastYourPlace, (r.ui.sheet as CompanionSheet.Explain).answer)
        r.vm.movePlaceHere()
        runCurrent()
        r.vm.closeSheet()
        runCurrent()
        assertTrue("left: the book plays again", r.playing)
        settle()
        assertEquals("the sheet stays closed", null, r.ui.sheet)
        assertTrue("nothing was sent after the sheet was closed", r.fake.requests.isEmpty())
        assertTrue("the book was not paused again", r.playing)
    }

    /**
     * "Continue with ChatGPT" under an answer that needs the sign-in renewed keeps the request to
     * ask once signed in ([CompanionViewModel.reconnect]); leaving the page does not drop it.
     */
    @Test fun aPageLeftBeforeTheSignInIsRenewedAsksNothingAfterwards() = runTest {
        val r = rig()
        r.fake.script.problem = Problem.NeedsReconnecting
        r.vm.open(Origin.READER)
        r.vm.openStorySoFar()
        settle()
        assertEquals(Answer.Failed(Problem.NeedsReconnecting), (r.ui.page as CompanionPage.StorySoFar).answer)
        r.fake.script.problem = null
        r.vm.reconnect {}
        runCurrent()
        // Back in Libretto before the sign-in has ended: the page is left, the book plays again.
        r.vm.closePage()
        runCurrent()
        assertTrue(r.playing)
        settle()
        assertEquals("only the first request", listOf("storySoFar"), r.fake.requests)
        assertTrue("the book was not paused again", r.playing)
    }

    /**
     * #160: the real player's pause is a command the playback service carries out a moment later
     * (ServicePlayer queues it), and the place it stopped at is stored only when its save point
     * comes back (SavingPlayer). The companion takes its limit from the place stored when its
     * feature is called (AppCompanion.answer), so the feature waits for that pause to be stored:
     * the limit is where the book stopped, not the last periodic save up to 10 s before.
     */
    @Test fun theFeatureIsAskedAtThePlaceWhereThePauseStopped() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val fake = FakeCompanion(backgroundScope, MutableStateFlow<Limit?>(place), noPlace = NoPlace.NOT_STARTED, signedIn = true, bookTitle = "Alice’s Adventures in Wonderland")
        val r = ServiceRig(this)
        val atCall = mutableListOf<Long?>()
        val companion = object : ReadingCompanion by fake {
            override fun whoIs(name: String, sentence: Int): Flow<Answer> = fake.whoIs(name, sentence).also { atCall += r.stored.position.value?.audio?.ms }
        }
        val vm = CompanionViewModel({ companion }, languages = { listOf("en") }, player = { r.player })
        vm.whoIs(sentence = 3, name = "White Rabbit", move = {})
        assertTrue("the sheet waits", vm.state.value.sheet is CompanionSheet.WhoIs)
        settle()
        assertFalse("paused", r.audio.state.value.isPlaying)
        assertEquals("the pause's save point stored where it stopped", 25_000L, r.stored.position.value?.audio?.ms)
        assertEquals("SavingPlayer reports the one pause it stored", 1, r.player.pausesKept.value)
        assertEquals("the feature was asked at the place where the pause stopped", listOf<Long?>(25_000L), atCall)
        assertTrue((vm.state.value.sheet as CompanionSheet.WhoIs).answer is Answer.Done)
    }

    /** #160: a pause whose save point never comes holds the feature back only for a moment. */
    @Test fun aPauseNeverReportedHoldsTheFeatureOnlyAMoment() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val fake = FakeCompanion(backgroundScope, MutableStateFlow<Limit?>(place), noPlace = NoPlace.NOT_STARTED, signedIn = true, bookTitle = "Alice’s Adventures in Wonderland")
        val r = ServiceRig(this, pauseCarriedOut = false)
        val calls = mutableListOf<Long>()
        val companion = object : ReadingCompanion by fake {
            override fun whoIs(name: String, sentence: Int): Flow<Answer> = fake.whoIs(name, sentence).also { calls += testScheduler.currentTime }
        }
        val start = testScheduler.currentTime
        val vm = CompanionViewModel({ companion }, languages = { listOf("en") }, player = { r.player })
        vm.whoIs(sentence = 3, name = "White Rabbit", move = {})
        settle()
        assertEquals("asked once, after the wait", 1, calls.size)
        assertTrue("within the time limit", calls.single() - start <= CompanionViewModel.STOP_WAIT_MS)
        assertTrue((vm.state.value.sheet as CompanionSheet.WhoIs).answer is Answer.Done)
    }

    /** #160: the sheet closed while the pause is still being stored asks nothing. */
    @Test fun aSheetClosedWhileThePauseIsStoredAsksNothing() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val fake = FakeCompanion(backgroundScope, MutableStateFlow<Limit?>(place), noPlace = NoPlace.NOT_STARTED, signedIn = true, bookTitle = "Alice’s Adventures in Wonderland")
        val r = ServiceRig(this)
        val vm = CompanionViewModel({ fake }, languages = { listOf("en") }, player = { r.player })
        vm.whoIs(sentence = 3, name = "White Rabbit", move = {})
        runCurrent()
        vm.closeSheet()
        settle()
        assertTrue("nothing was sent", fake.requests.isEmpty())
    }

    /**
     * The screens' player as the app has it: [io.github.andrepaim.libretto.data.SavingPlayer] over
     * a player whose pause the playback service carries out 30 ms after it is asked (or never,
     * without [pauseCarriedOut]), and the stored place. The book has played to 25 s, its last
     * save at 20 s.
     */
    private class ServiceRig(test: TestScope, pauseCarriedOut: Boolean = true) {
        val audio = FakePlayer()
        val stored = io.github.andrepaim.libretto.fake.InMemoryPositionStore()
        private val info = io.github.andrepaim.libretto.data.BookInfo(
            librivoxId = "90200", title = "Alice", author = "Lewis Carroll", readers = listOf("Reader Q"),
            files = listOf(AudioFile("01.mp3", "Chapter One", 1, "a".repeat(40), 600_000)),
            readAlong = io.github.andrepaim.libretto.data.ReadAlong.AUDIO_ONLY, chapters = emptyList(),
        )
        private val books = object : io.github.andrepaim.libretto.data.BookRepository {
            override val book = MutableStateFlow<io.github.andrepaim.libretto.data.BookState>(io.github.andrepaim.libretto.data.BookState.Ready(info))
            override val download = MutableStateFlow<io.github.andrepaim.libretto.data.DownloadState>(io.github.andrepaim.libretto.data.DownloadState.Downloaded)
            override val rulesBook = MutableStateFlow<io.github.andrepaim.libretto.data.RulesBook?>(info.withoutTimings())
            override fun startDownload() {}
        }
        private val main = CoroutineScope(test.backgroundScope.coroutineContext + UnconfinedTestDispatcher(test.testScheduler))
        private val service = object : io.github.andrepaim.libretto.playback.AudiobookPlayer by audio {
            override fun pause() {
                if (pauseCarriedOut) main.launch { delay(30); audio.pause() }
            }
        }
        val player = io.github.andrepaim.libretto.data.SavingPlayer(service, stored, books, main, io.github.andrepaim.libretto.fake.InMemorySettings(), clock = { test.testScheduler.currentTime })

        init {
            audio.load(info.files, libretto.core.AudioPlace("90200", 0, "a".repeat(40), 0))
            audio.play()
            audio.advance(10_000)
            audio.advance(10_000) // saved at 20 s
            audio.advance(5_000) // heard up to 25 s
            check(stored.position.value?.audio?.ms == 20_000L) { "saved at ${stored.position.value}" }
        }
    }
}
