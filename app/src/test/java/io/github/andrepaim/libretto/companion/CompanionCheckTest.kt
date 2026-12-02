package io.github.andrepaim.libretto.companion

import io.github.andrepaim.libretto.ai.AccountState as AiAccount
import io.github.andrepaim.libretto.ai.AiProblem
import io.github.andrepaim.libretto.data.FilePositionStore
import io.github.andrepaim.libretto.fake.FakeAccount
import io.github.andrepaim.libretto.fake.FakeGateway
import io.github.andrepaim.libretto.ui.reader.ReaderUiState
import io.github.andrepaim.libretto.ui.reader.ReaderViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import libretto.core.companion.Budget
import libretto.core.companion.ConversationJson
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The Phase 3 check (proposal section 11) at the app's level: the planted-facts book installed as
 * the app's book, the real [AppCompanion] in the app's container, a signed-in [FakeAccount] and a
 * [FakeGateway] that records every request and answers with the invented words it was shown.
 *
 * - Nothing the app adds to any request holds a later fact: every feature, at every place in
 *   every chapter, going forward and back; with recaps and conversation stored on disk at a later
 *   place and read back after a restart; after going back to an earlier chapter with an older
 *   conversation. What the person typed or chose (a question, a name) is taken out first.
 * - What the screen is given while an answer arrives ([Answer.Arriving]) comes only from the final
 *   request's stream, never from a recap being built, and holds no later fact.
 * - A passage past the place sends nothing.
 * - Declined sign-in, the allowance used up and no network each end as the right state or problem,
 *   and listening, reading and saving the place go on.
 * - Making the container and playing the book never touches the account, the gateway or the
 *   companion's files.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CompanionCheckTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)

    @After fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.rig(
        budget: Budget = Budget(1200),
        account: FakeAccount = FakeAccount(AiAccount.SignedIn(FakeAccount.MODELS)),
        root: File = tmp.root,
    ) = SaltRoadRig(this, dispatcher, root, budget, account)

    private val ids get() = SaltRoadApp.sentenceIds
    private fun lastOf(prefix: String) = SaltRoadApp.chapter(SaltRoadApp.firstWithTitle(prefix)).last()

    private companion object {
        const val QUESTION = "What has happened so far, and who has been named?"
    }

    private class Seen {
        var arriving = 0
        var preparing = 0
    }

    /**
     * The answers of one feature and the requests it sent: nothing added holds a later fact, the
     * screen was given only the final request's stream, and the answer is that request's answer.
     */
    private fun check(rig: SaltRoadRig, from: Int, limit: Int, what: String, answers: List<Answer>, seen: Seen, vararg userText: String) {
        val sent = rig.requests.drop(from)
        SaltRoadApp.assertNothingLater(sent, limit, what, userText.toList())
        val end = answers.last()
        // The test model repeats what it was shown, the question included: a later fact the person typed may come back.
        val typed = userText.joinToString(" ").lowercase()
        assertTrue("$what ends as $end", end is Answer.Done || end is Answer.NotInBookYet || end is Answer.PastYourPlace)
        if (end is Answer.Done) {
            assertEquals("$what: the answer is the final request's", SaltRoadApp.echo(sent.last()), end.text)
            SaltRoadApp.assertNoLaterFactIn(end.text, limit, "$what's answer", typed)
        } else {
            assertTrue("$what sent nothing", sent.isEmpty())
        }
        for (a in answers) {
            when (a) {
                is Answer.Arriving -> {
                    seen.arriving++
                    assertFalse("$what: the screen was given a recap being built: ${a.text}", a.text.contains(SaltRoadApp.RECAP))
                    assertTrue("$what: '${a.text}' is not the start of the final answer", end is Answer.Done && end.text.startsWith(a.text))
                    SaltRoadApp.assertNoLaterFactIn(a.text, limit, "$what, while arriving", typed)
                }
                is Answer.Preparing -> seen.preparing++
                else -> Unit
            }
        }
    }

    /** Every feature at [limit], marked in the reader; then a passage and a name after it. */
    private suspend fun TestScope.everyFeature(rig: SaltRoadRig, app: SaltRoadRig.App, limit: Int, seen: Seen) {
        app.markPlace(limit)
        val c = app.companion
        assertEquals(limit, (c.state.value.limit as Limit.TextPlace).sentence)
        assertEquals(Availability.ON, c.state.value.availability)

        var mark = rig.requests.size
        check(rig, mark, limit, "The story so far", c.storySoFar().states(), seen)

        // A question naming no planted word: what comes back holds only what the app sent. (A
        // question naming a later one would be sent as typed, and its answer kept with it.)
        val question = QUESTION
        mark = rig.requests.size
        check(rig, mark, limit, "Ask about the book", c.ask(question).states(), seen, question)

        // A name known from chapter I on, and one first named in chapter V, each pressed at the place.
        mark = rig.requests.size
        check(rig, mark, limit, "Who is this? (Quenneth)", c.whoIs("Quenneth", limit).states(), seen, "Quenneth")
        mark = rig.requests.size
        val cormuldine = c.whoIs("Cormuldine", limit).states()
        check(rig, mark, limit, "Who is this? (Cormuldine)", cormuldine, seen, "Cormuldine")
        if (limit < SaltRoadApp.firstAppearance.getValue("cormuldine")) assertEquals(Answer.NotInBookYet, cormuldine.last())

        mark = rig.requests.size
        check(rig, mark, limit, "Explain this passage", c.explain(limit, "pt-BR").states(), seen)

        val next = ids.firstOrNull { it > limit } ?: return
        val before = rig.requests.size
        assertEquals(Answer.PastYourPlace, c.explain(next, "en").states().last())
        assertEquals(Answer.PastYourPlace, c.whoIs("Quenneth", next).states().last())
        assertEquals("a passage after the place sends nothing", before, rig.requests.size)
    }

    @Test fun nothingAddedHoldsALaterFactForAnyFeatureAtAnyPlaceForwardAndBack() = runTest(dispatcher) {
        for (budget in listOf(Budget(1200), Budget())) {
            val root = tmp.newFolder()
            val rig = rig(budget, root = root)
            val app = rig.process()
            val seen = Seen()
            for (limit in ids) everyFeature(rig, app, limit, seen)
            // Going back through the book with every recap and turn stored from the later places.
            for (limit in ids.reversed()) everyFeature(rig, app, limit, seen)
            assertTrue("answers were seen arriving", seen.arriving > 100)
            if (budget.chars == 1200) assertTrue("recaps were built before answers", seen.preparing > 10)
            app.kill()
        }
    }

    @Test fun recapsAndConversationStoredOnDiskAtALaterPlaceAreReadBackAfterARestartAndAddNothingLater() = runTest(dispatcher) {
        val rig = rig()
        val first = rig.process()
        val early = "What did Quenneth find on the bench?"
        first.markPlace(lastOf("CHAPTER I."))
        first.companion.ask(early).states()
        val five = lastOf("CHAPTER V.")
        first.markPlace(five)
        first.companion.storySoFar().states()
        val late = "What did the harbour master say?"
        val lateAnswer = first.companion.ask(late).states().last() as Answer.Done
        assertTrue("the later answer holds a later fact", lateAnswer.text.contains("cormuldine"))
        advanceUntilIdle()
        first.kill()

        // On disk: recaps holding chapter IV's facts, and a turn holding chapter V's.
        assertTrue(File(rig.companionDir, "recaps.json").readText().contains("draventhol"))
        assertTrue(File(rig.companionDir, "conversation.json").readText().contains(late))

        // A restart: a new container and companion over the same files.
        val second = rig.process()
        assertEquals("the place was kept", five, (second.companion.state.value.limit as Limit.TextPlace).sentence)
        advanceUntilIdle()
        assertEquals(listOf(early, late), second.companion.conversation.value.map { it.question })
        var mark = rig.requests.size
        second.companion.storySoFar().states()
        assertEquals("the stored recaps are found again: only the final request is sent", mark + 1, rig.requests.size)

        // Back to chapter II, with the older conversation and the later recaps and turn on disk.
        val two = lastOf("CHAPTER II.")
        second.markPlace(two)
        assertEquals(listOf(early), second.companion.conversation.value.map { it.question })
        val seen = Seen()
        mark = rig.requests.size
        val again = "Who keeps the inn?"
        check(rig, mark, two, "Ask, after a restart and going back", second.companion.ask(again).states(), seen, again)
        val final = rig.requests.last().input
        assertTrue("the turn made in chapter I is used", final.contains(early))
        assertFalse("the turn made in chapter V is not", final.contains(late))
        everyFeature(rig, second, two, seen)
        // Every turn stays stored, each with its limit.
        advanceUntilIdle()
        val stored = ConversationJson.decode(File(rig.companionDir, "conversation.json").readText()) as ConversationJson.Decoded.Ok
        assertEquals(listOf(early, late, again, QUESTION), stored.turns.map { it.question })
        assertEquals(listOf(lastOf("CHAPTER I."), five, two, two), stored.turns.map { it.limit })
    }

    @Test fun aPassagePastThePlaceSendsNothing() = runTest(dispatcher) {
        val rig = rig()
        val app = rig.process()
        val place = lastOf("CHAPTER III.")
        app.markPlace(place)
        for (s in ids.filter { it > place }) {
            assertEquals(Answer.PastYourPlace, app.companion.explain(s, "en").states().last())
            assertEquals(Answer.PastYourPlace, app.companion.whoIs("Cormuldine", s).states().last())
        }
        assertEquals(0, rig.requests.size)
    }

    // --- problems: each ends as the right state, and listening and reading go on -----------------

    /** The player plays, the reader opens on the text, and a seek is saved in the position file. */
    private fun TestScope.listeningAndReadingWork(rig: SaltRoadRig, app: SaltRoadRig.App) {
        val player = app.container.player
        player.play()
        advanceUntilIdle()
        assertTrue("the player plays", player.state.value.isPlaying)
        player.seekTo(2, 12_000)
        advanceUntilIdle()
        player.pause()
        advanceUntilIdle()
        val reader = ReaderViewModel(app.container.books, player, app.container.positions, wallClock = { testScheduler.currentTime }, ticks = { testScheduler.currentTime })
        advanceUntilIdle()
        val shown = reader.state.value
        assertTrue("the reader opens on the text: $shown", shown is ReaderUiState.Ready && shown.text != null)
        // The place is saved: a new store reads it from the file.
        val scope = CoroutineScope(coroutineContext + Job())
        val stored = FilePositionStore(rig.positionFile, dispatcher, scope, report = { error(it) })
        advanceUntilIdle()
        assertEquals(2, stored.position.value?.audio?.file)
        assertEquals(12_000L, stored.position.value?.audio?.ms)
        scope.cancel()
    }

    @Test fun aDeclinedSignInLeavesTheCompanionOffAndListeningAndReadingWorking() = runTest(dispatcher) {
        val account = FakeAccount(AiAccount.SignedOut()).apply { signInResult = FakeAccount.SignInResult.Fails(AiProblem.SignInDeclined) }
        val rig = rig(account = account)
        val app = rig.process()
        app.markPlace(lastOf("CHAPTER II."))
        assertEquals(Availability.NOT_SIGNED_IN, app.companion.state.value.availability)
        app.companion.signIn { }
        advanceUntilIdle()
        assertEquals(AccountState.SignedOut(SignInProblem.DECLINED), app.companion.state.value.account)
        assertEquals(Availability.SIGN_IN_DECLINED, app.companion.state.value.availability)
        // Nothing is sent without an account, even if a screen asked.
        assertEquals(Answer.Failed(Problem.NeedsReconnecting), app.companion.storySoFar().states().last())
        assertEquals(0, rig.requests.size)
        listeningAndReadingWork(rig, app)
    }

    @Test fun anAllowanceUsedUpIsTheAnswersProblemAndListeningAndReadingWork() = runTest(dispatcher) {
        val rig = rig()
        val app = rig.process()
        app.markPlace(lastOf("CHAPTER IV."))
        (rig.gateway as FakeGateway).failure = AiProblem.AllowanceUsedUp
        assertEquals(Answer.Failed(Problem.AllowanceUsedUp(null)), app.companion.storySoFar().states().last())
        assertEquals(Answer.Failed(Problem.AllowanceUsedUp(null)), app.companion.ask("Who is Draventhol?").states().last())
        assertTrue("no turn is kept for an answer that did not come", app.companion.conversation.value.isEmpty())
        assertEquals(Availability.ON, app.companion.state.value.availability)
        listeningAndReadingWork(rig, app)
    }

    @Test fun noNetworkPartWayIsTheAnswersProblemAndListeningAndReadingWork() = runTest(dispatcher) {
        val rig = rig()
        val app = rig.process()
        val place = lastOf("CHAPTER II.")
        app.markPlace(place)
        val g = rig.gateway as FakeGateway
        g.failure = AiProblem.NoNetwork
        // At once, while a recap is built.
        assertEquals(Answer.Failed(Problem.NoNetwork), app.companion.storySoFar().states().last())
        g.failure = null
        assertTrue(app.companion.storySoFar().states().last() is Answer.Done)
        // Part-way through the answer itself (the recaps are stored now).
        g.failure = AiProblem.NoNetwork
        g.failAfterPieces = 2
        val answers = app.companion.ask("Who is Vellisandre?").states()
        assertEquals(Answer.Failed(Problem.NoNetwork), answers.last())
        assertTrue("part of it had arrived", answers.any { it is Answer.Arriving })
        assertTrue(app.companion.conversation.value.isEmpty())
        // And once the network is back, the next answer comes.
        g.failure = null
        assertTrue(app.companion.ask("Who is Vellisandre?").states().last() is Answer.Done)
        listeningAndReadingWork(rig, app)
    }

    @Test fun aConnectionThatNeedsRenewingIsSaid() = runTest(dispatcher) {
        val rig = rig()
        val app = rig.process()
        app.markPlace(lastOf("CHAPTER I."))
        (rig.gateway as FakeGateway).failure = AiProblem.NeedsReconnecting
        assertEquals(Answer.Failed(Problem.NeedsReconnecting), app.companion.storySoFar().states().last())
        rig.account.loseConnection()
        advanceUntilIdle()
        assertEquals(AccountState.NeedsReconnecting, app.companion.state.value.account)
        listeningAndReadingWork(rig, app)
    }

    // --- nothing at app start ----------------------------------------------------------------

    @Test fun makingTheContainerAndPlayingTheBookNeverTouchesTheAccountTheGatewayOrTheCompanionsFiles() = runTest(dispatcher) {
        val rig = rig()
        val app = rig.process()
        listeningAndReadingWork(rig, app)
        app.kill()
        rig.process().also { listeningAndReadingWork(rig, it) }
        assertEquals(0, rig.accountsMade)
        assertEquals(0, rig.gatewaysMade)
        assertEquals(0, rig.companionsMade)
        assertFalse(rig.companionDir.exists())
        assertEquals(0, rig.requests.size)
    }

    @Test fun thePlaybackServiceNamesNothingOfTheCompanionOrTheAccount() {
        val playback = File(System.getProperty("libretto.repoRoot"), "app/src/main/java/io/github/andrepaim/libretto/playback")
        val sources = playback.listFiles { f -> f.name.endsWith(".kt") }!!
        assertTrue(sources.isNotEmpty())
        for (f in sources) {
            val text = f.readText()
            for (word in listOf(".companion", ".account", ".ai.", "AiGateway", "ReadingCompanion", "CompanionFiles")) {
                assertFalse("${f.name} names $word", text.contains(word))
            }
        }
    }

    @Test fun openingTheCompanionMakesItOnceAndSendsNothing() = runTest(dispatcher) {
        val rig = rig()
        val app = rig.process()
        app.markPlace(lastOf("CHAPTER I."))
        app.companion.state.value
        app.companion.conversation.value
        advanceUntilIdle()
        assertEquals(1, rig.companionsMade)
        assertEquals(1, rig.accountsMade)
        assertEquals(0, rig.requests.size)
    }
}
