package io.github.andrepaim.libretto.companion

import io.github.andrepaim.libretto.ai.AccountState as AiAccount
import io.github.andrepaim.libretto.ai.AiGateway
import io.github.andrepaim.libretto.ai.AiProblem
import io.github.andrepaim.libretto.ai.AiText
import io.github.andrepaim.libretto.fake.FakeAccount
import io.github.andrepaim.libretto.fake.FakeGateway
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import libretto.core.EditionVersion
import libretto.core.LastSet
import libretto.core.Position
import libretto.core.Quote
import libretto.core.SetBy
import libretto.core.TextPlace
import libretto.core.Which
import libretto.core.companion.BookSoFar
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.concurrent.thread
import kotlin.coroutines.resume

/** The real companion behind the seam: its limit, its answers as flows, the account, the files and reports. */
@OptIn(ExperimentalCoroutinesApi::class)
class AppCompanionTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)

    @After fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.rig(account: FakeAccount = FakeAccount(AiAccount.SignedIn(FakeAccount.MODELS)), gateway: AiGateway? = null) =
        if (gateway == null) SaltRoadRig(this, dispatcher, tmp.root, account = account)
        else SaltRoadRig(this, dispatcher, tmp.root, account = account, gateway = gateway)

    private fun lastOf(prefix: String) = SaltRoadApp.chapter(SaltRoadApp.firstWithTitle(prefix)).last()

    @Test fun theLimitIsCoresCutAtTheStoredPlaceAndFollowsIt() = runTest(dispatcher) {
        val app = rig().process()
        val c = app.companion
        assertNull(c.state.value.limit)
        assertEquals(NoPlace.NOT_STARTED, c.state.value.noPlace)
        assertEquals(SaltRoadApp.installed.info.title, c.state.value.bookTitle)
        assertTrue(c.state.value.bookTitle!!.isNotBlank())
        val two = lastOf("CHAPTER II.")
        app.markPlace(two)
        val label = BookSoFar.cut(SaltRoadApp.edition, SaltRoadApp.edition.place(two))!!.label
        assertEquals(Limit.TextPlace(two, label.chapter, label.opening), c.state.value.limit)
        val four = lastOf("CHAPTER IV.")
        app.markPlace(four)
        assertEquals(four, (c.state.value.limit as Limit.TextPlace).sentence)
        assertEquals("CHAPTER IV. The Ring", (c.state.value.limit as Limit.TextPlace).chapter)
    }

    @Test fun aPlaceInAnotherEditionIsNoPlace() = runTest(dispatcher) {
        val app = rig().process()
        val other = EditionVersion("0".repeat(64), "0.3.0")
        app.container.positions.save(Position(recording = "90003", text = TextPlace(other, 3, Quote("", "It began", ""), null), lastSet = LastSet(Which.TEXT, SetBy.READING, 0)))
        advanceUntilIdle()
        assertNull(app.companion.state.value.limit)
        assertEquals(NoPlace.NOT_IN_THIS_TEXT, app.companion.state.value.noPlace)
        assertEquals(Availability.NO_PLACE, app.companion.state.value.availability)
    }

    @Test fun withNoPlaceAFeatureSendsNothing() = runTest(dispatcher) {
        val rig = rig()
        val app = rig.process()
        assertEquals(Answer.Failed(Problem.Failed), app.companion.storySoFar().toList().last())
        assertEquals(0, rig.requests.size)
    }

    @Test fun anAnswerStopsAtTheLimitOfTheMomentOfTheCall() = runTest(dispatcher) {
        val rig = rig()
        val app = rig.process()
        val one = lastOf("CHAPTER I.")
        app.markPlace(one)
        val answer = app.companion.storySoFar()
        app.markPlace(lastOf("CHAPTER VI."))
        val done = answer.toList().last() as Answer.Done
        SaltRoadApp.assertNothingLater(rig.requests, one, "The story so far called in chapter I")
        SaltRoadApp.assertNoLaterFactIn(done.text, one, "its answer")
        assertTrue(rig.requests.last().input.contains(SaltRoadApp.edition.included.sentenceText(one)!!))
    }

    @Test fun theBookIsNotCutWhileTheCompanionIsClosedAndTheLimitStillFollows() = runTest(dispatcher) {
        val app = rig().process()
        app.markPlace(lastOf("CHAPTER I."))
        app.companion.ask("Kept?").toList()
        advanceUntilIdle()
        val c = app.companion as AppCompanion
        val before = c.cutsMade.get()
        // Listening on with the sheet closed: the place is saved again and again.
        val two = SaltRoadApp.chapter(SaltRoadApp.firstWithTitle("CHAPTER II."))
        for (s in two) app.markPlace(s)
        advanceUntilIdle()
        assertEquals("no cut while closed", before, c.cutsMade.get())
        val label = BookSoFar.cut(SaltRoadApp.edition, SaltRoadApp.edition.place(two.last()))!!.label
        assertEquals(Limit.TextPlace(two.last(), label.chapter, label.opening), c.state.value.limit)
        // The Ask page shows the conversation: now the book is cut for it.
        assertEquals(listOf("Kept?"), shown(c).map { it.question })
        assertTrue(c.cutsMade.get() > before)
    }

    @Test fun aFlowSendsNothingUntilItIsCollected() = runTest(dispatcher) {
        val rig = rig()
        val app = rig.process()
        app.markPlace(lastOf("CHAPTER I."))
        app.companion.storySoFar()
        app.companion.ask("Who?")
        advanceUntilIdle()
        assertEquals(0, rig.requests.size)
    }

    /** A gateway that waits until cancelled, and says so. */
    private class Hanging : AiGateway {
        val started = CompletableDeferred<Unit>()
        var cancelled = false
        override suspend fun complete(instructions: String, input: String, onDelta: (String) -> Unit): AiText {
            started.complete(Unit)
            try {
                awaitCancellation()
            } finally {
                cancelled = true
            }
        }
    }

    @Test fun cancellingTheCollectionCancelsTheRequest() = runTest(dispatcher) {
        val hanging = Hanging()
        val app = rig(gateway = hanging).process()
        app.markPlace(SaltRoadApp.sentenceIds.first())
        val seen = mutableListOf<Answer>()
        val job = launch { app.companion.storySoFar().collect { seen += it } }
        hanging.started.await()
        assertFalse(hanging.cancelled)
        job.cancel()
        advanceUntilIdle()
        assertTrue("the request was cancelled", hanging.cancelled)
        assertEquals(listOf<Answer>(Answer.Waiting), seen)
    }

    /** A gateway whose pieces arrive on a thread of its own, as OkHttp's do, and which resumes from there. */
    private class OtherThread(val text: String) : AiGateway {
        val threads = java.util.Collections.synchronizedSet(mutableSetOf<String>())
        override suspend fun complete(instructions: String, input: String, onDelta: (String) -> Unit): AiText =
            suspendCancellableCoroutine { k ->
                thread(name = "gateway-thread") {
                    for (piece in FakeGateway.pieces(text)) {
                        threads += Thread.currentThread().name
                        onDelta(piece)
                        Thread.sleep(1)
                    }
                    k.resume(AiText(text, "m"))
                }
            }
    }

    @Test fun piecesArrivingOnAnotherThreadReachTheScreenInOrderEndingWithTheAnswer() = runTest(dispatcher) {
        val text = (1..60).joinToString(" ") { "word$it" }
        val gateway = OtherThread(text)
        val app = rig(gateway = gateway).process()
        app.markPlace(SaltRoadApp.sentenceIds.first())
        val seen = app.companion.storySoFar().toList()
        assertEquals(setOf("gateway-thread"), gateway.threads.toSet())
        assertEquals(Answer.Waiting, seen.first())
        val done = seen.last() as Answer.Done
        assertEquals(text, done.text)
        var before = ""
        for (a in seen.filterIsInstance<Answer.Arriving>()) {
            assertTrue("'${a.text}' follows '$before'", a.text.startsWith(before) && text.startsWith(a.text))
            before = a.text
        }
    }

    @Test fun recapsBeingBuiltAreShownAsPreparingAndTheAnswerThenArrives() = runTest(dispatcher) {
        val app = rig().process()
        app.markPlace(lastOf("CHAPTER IV."))
        val seen = app.companion.storySoFar().toList()
        val preparing = seen.filterIsInstance<Answer.Preparing>()
        assertTrue(preparing.isNotEmpty())
        assertTrue(preparing.all { it.done in 1..it.total })
        val firstArriving = seen.indexOfFirst { it is Answer.Arriving }
        assertTrue("every Preparing comes before the answer arrives", seen.withIndex().filter { it.value is Answer.Preparing }.all { it.index < firstArriving })
    }

    @Test fun aWhoIsOnANameTheBookHasNotNamedYetSendsNothing() = runTest(dispatcher) {
        val rig = rig()
        val app = rig.process()
        val one = lastOf("CHAPTER I.")
        app.markPlace(one)
        assertEquals(Answer.NotInBookYet, app.companion.whoIs("Hathermoor", one).toList().last())
        assertEquals(0, rig.requests.size)
    }

    @Test fun explainAsksInTheLanguageChosen() = runTest(dispatcher) {
        val rig = rig()
        val app = rig.process()
        val one = lastOf("CHAPTER I.")
        app.markPlace(one)
        app.companion.explain(one, "pt-BR").toList()
        assertTrue(rig.requests.last().instructions.contains("Write in Portuguese (Brazil)."))
        app.companion.explain(one, "en").toList()
        assertTrue(rig.requests.last().instructions.contains("Write in English."))
    }

    // --- the conversation -----------------------------------------------------------------------

    @Test fun aBookmarkedQuestionCanOnlyQuoteAnExactSentenceFromTheBookSoFar() = runTest(dispatcher) {
        val rig = rig()
        val app = rig.process()
        val one = lastOf("CHAPTER I.")
        val two = lastOf("CHAPTER II.")
        val sentence = SaltRoadApp.edition.included.sentenceText(two)!!
        val mark = BookmarkedPassage(two, sentence)
        app.markPlace(one)
        assertEquals(Answer.PastYourPlace, app.companion.askBookmark("Why?", mark).toList().last())
        app.markPlace(two)
        val mismatch = mark.copy(text = "A sentence from another edition.")
        assertTrue(app.companion.askBookmark("Why?", mismatch).toList().last() is Answer.Failed)
        assertTrue(rig.requests.isEmpty())
        assertTrue(app.companion.askBookmark("Why?", mark).toList().last() is Answer.Done)
        assertTrue(rig.requests.last().input.contains(sentence))
        SaltRoadApp.assertNothingLater(rig.requests, two, "The selected bookmark")
    }

    @Test fun theConversationHoldsTheExchangesForTheCurrentLimitAndNamesThemAsTheirAnswersDid() = runTest(dispatcher) {
        val app = rig().process()
        val c = app.companion
        app.markPlace(lastOf("CHAPTER I."))
        val first = c.ask("Who rows the ferry?").toList().last() as Answer.Done
        app.markPlace(lastOf("CHAPTER III."))
        val second = c.ask("What is on the bridge?").toList().last() as Answer.Done
        advanceUntilIdle()
        assertEquals(listOf(first.ref, second.ref), shown(c).map { it.ref })
        assertEquals(listOf("Who rows the ferry?", "What is on the bridge?"), shown(c).map { it.question })
        app.markPlace(lastOf("CHAPTER II."))
        assertEquals(listOf("Who rows the ferry?"), shown(c).map { it.question })
        app.markPlace(lastOf("CHAPTER VI."))
        assertEquals(2, shown(c).size)
    }

    // --- the account ----------------------------------------------------------------------------

    @Test fun notNowIsRememberedAcrossARestartUntilThePersonAsksForTheCompanionAgain() = runTest(dispatcher) {
        val account = FakeAccount(AiAccount.SignedOut()).apply { signInResult = FakeAccount.SignInResult.Waits }
        val rig = rig(account)
        val first = rig.process()
        first.markPlace(lastOf("CHAPTER I."))
        first.companion.notNow()
        advanceUntilIdle()
        first.kill()
        val again = rig.process()
        advanceUntilIdle()
        assertEquals(Availability.NOT_NOW, again.companion.state.value.availability)
        again.companion.signIn { }
        advanceUntilIdle()
        again.kill()
        val after = rig.process()
        advanceUntilIdle()
        assertFalse("asking for the companion again forgets Not now", after.companion.state.value.declined)
    }

    @Test fun signingInCancellingAndNotNow() = runTest(dispatcher) {
        val account = FakeAccount(AiAccount.SignedOut()).apply { signInResult = FakeAccount.SignInResult.Waits }
        val app = rig(account).process()
        app.markPlace(lastOf("CHAPTER I."))
        val c = app.companion
        c.notNow()
        advanceUntilIdle()
        assertEquals(Availability.NOT_NOW, c.state.value.availability)
        c.signIn { }
        advanceUntilIdle()
        assertEquals(AccountState.SigningIn, c.state.value.account)
        assertFalse("signing in forgets Not now", c.state.value.declined)
        c.cancelSignIn()
        advanceUntilIdle()
        assertEquals("Cancel goes back to the consent, with no problem", AccountState.SignedOut(), c.state.value.account)
        assertEquals(Availability.NOT_SIGNED_IN, c.state.value.availability)
        c.signIn { }
        // The sign-in begins once the check it calls for is marked on the disk.
        advanceUntilIdle()
        account.finishSignIn()
        advanceUntilIdle()
        assertEquals(AccountState.SignedIn(true), c.state.value.account)
        assertEquals(Availability.ON, c.state.value.availability)
    }

    @Test fun aSignInThatCanBeRetriedIsFinishedWithoutTheBrowser() = runTest(dispatcher) {
        val account = FakeAccount(AiAccount.SignedOut(AiProblem.NoNetwork, canRetry = true))
        val app = rig(account).process()
        var opened = 0
        app.companion.signIn { opened++ }
        advanceUntilIdle()
        assertEquals(1, account.retries)
        assertEquals(0, account.signIns)
        assertEquals(AccountState.SignedIn(true), app.companion.state.value.account)
    }

    @Test fun whileTheStoredConnectionIsReadTheAccountIsChecking() = runTest(dispatcher) {
        val account = FakeAccount(AiAccount.Checking)
        val app = rig(account).process()
        assertEquals(AccountState.Checking, app.companion.state.value.account)
        account.state.value = AiAccount.SignedIn()
        advanceUntilIdle()
        assertEquals(AccountState.SignedIn(true), app.companion.state.value.account)
    }

    @Test fun signingOutForgetsTheConversationAndKeepsTheRecaps() = runTest(dispatcher) {
        val rig = rig()
        val app = rig.process()
        app.markPlace(lastOf("CHAPTER III."))
        app.companion.ask("What is on the bridge?").toList()
        advanceUntilIdle()
        assertEquals(1, shown(app.companion).size)
        val recaps = File(rig.recordingDir, CompanionFiles.RECAPS).readText()
        app.companion.signOut()
        advanceUntilIdle()
        assertEquals(1, rig.account.signOuts)
        assertTrue(shown(app.companion).isEmpty())
        // The conversation's file is gone, owner record and all; nothing is left to be forgotten later.
        assertFalse(File(rig.recordingDir, CompanionFiles.CONVERSATION).exists())
        assertFalse(File(rig.recordingDir, CompanionFiles.FORGET).exists())
        assertEquals(recaps, File(rig.recordingDir, CompanionFiles.RECAPS).readText())
    }

    /** A gateway whose answer to Ask waits until the test lets it go; everything else is answered at once. */
    private class HeldAsk : AiGateway {
        val inner = FakeGateway().also { it.respond = SaltRoadApp::echo }
        val reached = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        override suspend fun complete(instructions: String, input: String, onDelta: (String) -> Unit): AiText {
            if ("Answer the reader's question" in instructions) {
                reached.complete(Unit)
                release.await()
            }
            return inner.complete(instructions, input, onDelta)
        }
    }

    @Test fun anAnswerThatFinishesAfterSigningOutIsNotKept() = runTest(dispatcher) {
        val held = HeldAsk()
        val rig = rig(gateway = held)
        val app = rig.process()
        app.markPlace(lastOf("CHAPTER I."))
        val question = "A question asked just before signing out?"
        val asking = launch { app.companion.ask(question).toList() }
        held.reached.await()
        // Signed out while the answer is still arriving (the menu can open over the Ask page).
        app.companion.signOut()
        advanceUntilIdle()
        held.release.complete(Unit)
        asking.join()
        advanceUntilIdle()
        assertFalse("the turn is shown after signing out", shown(app.companion).any { it.question == question })
        val file = File(rig.recordingDir, CompanionFiles.CONVERSATION)
        assertFalse("the turn is kept on the phone after signing out", file.exists() && file.readText().contains(question))
    }

    /**
     * A conversation kept before owners were recorded (version 2, no owner) is taken up by the
     * account connected when the app opens signed in as before; from then on it is that account's,
     * kept when it signs in again and forgotten when another does.
     */
    @Test fun aConversationFromBeforeOwnersIsTakenUpByTheAccountConnectedAtOpening() = runTest(dispatcher) {
        val rig = rig()
        val one = lastOf("CHAPTER I.")
        val e = SaltRoadApp.edition.version
        rig.recordingDir.mkdirs()
        File(rig.recordingDir, CompanionFiles.CONVERSATION).writeText(
            """{"libretto_conversation":4,"turns":[{"edition":{"text_sha256":"${e.textSha256}","importer":"${e.importer}"},"limit":$one,"question":"An old question?","answer":"An old answer.","at":1,"rules":2}]}""",
        )
        val app = rig.process()
        app.markPlace(one)
        app.companion.ask("Still there?").toList()
        advanceUntilIdle()
        assertTrue("opening the app signed in keeps it", rig.requests.last().input.contains("An old question?"))
        assertTrue("and records whose it is", File(rig.recordingDir, CompanionFiles.CONVERSATION).readText().contains("\"owner\":{\"salt\":"))

        // The same account signs in again: kept.
        rig.account.loseConnection()
        advanceUntilIdle()
        app.companion.signIn { }
        advanceUntilIdle()
        assertTrue("the same account keeps it", shown(app.companion).any { it.question == "An old question?" })

        // Another account signs in: forgotten.
        rig.account.loseConnection()
        advanceUntilIdle()
        rig.account.subject = "another-subject"
        app.companion.signIn { }
        advanceUntilIdle()
        assertTrue("another account's sign-in forgets it", shown(app.companion).isEmpty())
        app.companion.ask("And now?").toList()
        advanceUntilIdle()
        assertFalse(rig.requests.last().input.contains("An old question?"))
        val file = File(rig.recordingDir, CompanionFiles.CONVERSATION).readText()
        assertTrue(file, file.contains("\"owner\":{\"salt\":") && file.contains("And now?") && !file.contains("Still there?"))
    }

    /**
     * A conversation with no owner found by a sign-in (nothing tells whether the account that signed
     * in made it) is forgotten, whoever signs in.
     */
    @Test fun aConversationFromBeforeOwnersIsForgottenAtASignIn() = runTest(dispatcher) {
        val rig = rig(FakeAccount(AiAccount.NeedsReconnecting()))
        val one = lastOf("CHAPTER I.")
        val e = SaltRoadApp.edition.version
        rig.recordingDir.mkdirs()
        File(rig.recordingDir, CompanionFiles.CONVERSATION).writeText(
            """{"libretto_conversation":4,"turns":[{"edition":{"text_sha256":"${e.textSha256}","importer":"${e.importer}"},"limit":$one,"question":"An old question?","answer":"An old answer.","at":1,"rules":2}]}""",
        )
        val app = rig.process()
        app.markPlace(one)
        assertTrue("not shown before it is checked", shown(app.companion).isEmpty())
        app.companion.signIn { }
        advanceUntilIdle()
        assertTrue(shown(app.companion).isEmpty())
        app.companion.ask("And now?").toList()
        advanceUntilIdle()
        assertFalse(rig.requests.last().input.contains("An old question?"))
        assertFalse("the mark of the check is gone", File(rig.companionDir, CompanionShelf.OWNERS_DUE).exists())
    }

    @Test fun anotherAccountSigningInAfterALostConnectionForgetsTheConversationAndTheSameOneKeepsIt() = runTest(dispatcher) {
        val rig = rig()
        val app = rig.process()
        app.markPlace(lastOf("CHAPTER I."))
        app.companion.ask("Mine?").toList()
        advanceUntilIdle()
        // The same account again: kept.
        rig.account.loseConnection()
        advanceUntilIdle()
        app.companion.signIn { }
        advanceUntilIdle()
        assertEquals(listOf("Mine?"), shown(app.companion).map { it.question })
        // Another account: forgotten before anything is sent.
        rig.account.loseConnection()
        rig.account.subject = "someone-else"
        advanceUntilIdle()
        app.companion.signIn { }
        app.companion.ask("Theirs?").toList()
        advanceUntilIdle()
        assertFalse(rig.requests.last().input.contains("Mine?"))
        assertEquals(listOf("Theirs?"), shown(app.companion).map { it.question })
    }

    @Test fun aRefusalOrAnEmptyAnswerIsShownAsDeclinedAndNothingOfItIsKept() = runTest(dispatcher) {
        val gateway = FakeGateway().also { g -> g.respond = { r -> if ("Write a recap of the part" in r.instructions) "" else SaltRoadApp.echo(r) } }
        val rig = rig(gateway = gateway)
        val app = rig.process()
        app.markPlace(lastOf("CHAPTER IV."))
        assertEquals(Answer.Failed(Problem.Declined), app.companion.storySoFar().toList().last())
        advanceUntilIdle()
        val recaps = File(rig.recordingDir, CompanionFiles.RECAPS)
        assertFalse("an empty recap is kept", recaps.exists() && recaps.readText().contains("\"text\":\"\""))
        // A refusal reported by the gateway: no turn is kept.
        gateway.respond = SaltRoadApp::echo
        gateway.failure = AiProblem.Declined
        assertEquals(Answer.Failed(Problem.Declined), app.companion.ask("Will you?").toList().last())
        advanceUntilIdle()
        assertTrue(shown(app.companion).isEmpty())
    }

    @Test fun manageUsageOpensOpenAIsPage() = runTest(dispatcher) {
        val app = rig().process()
        val opened = mutableListOf<String>()
        app.companion.manageUsage { opened += it }
        assertEquals(listOf(io.github.andrepaim.libretto.ai.ChatGptWording.MANAGE_USAGE_URL), opened)
        app.companion.manageUsage { error("no browser on this phone") }
    }

    // --- reports and files ----------------------------------------------------------------------

    @Test fun aReportIsKeptOnThePhoneWithTheAnswerAndSendsNothing() = runTest(dispatcher) {
        val rig = rig()
        val app = rig.process()
        val three = lastOf("CHAPTER III.")
        app.markPlace(three)
        val done = app.companion.storySoFar().toList().last() as Answer.Done
        val asked = app.companion.ask("What is on the bridge?").toList().last() as Answer.Done
        val sent = rig.requests.size
        assertTrue(app.companion.report(AnswerReport(done.ref, Feature.STORY_SO_FAR, ReportReason.GIVES_AWAY_LATER, "It names the ring")))
        assertTrue(app.companion.report(AnswerReport(asked.ref, Feature.ASK, ReportReason.WRONG, "")))
        assertEquals("a report sends nothing", sent, rig.requests.size)
        val lines = File(rig.companionDir, CompanionFiles.REPORTS).readLines()
        assertEquals(2, lines.size)
        assertTrue(lines[0], lines[0].contains("\"reason\":\"gives_away_later\"") && lines[0].contains("It names the ring") && lines[0].contains("\"limit\":$three"))
        assertTrue(lines[0].contains(done.text.replace("\"", "\\\"")))
        assertTrue(lines[1], lines[1].contains("\"asked\":\"What is on the bridge?\"") && lines[1].contains("\"feature\":\"ask\""))
        assertNotEquals(done.ref, asked.ref)
    }

    @Test fun anExchangeKeptFromBeforeARestartCanBeReported() = runTest(dispatcher) {
        val rig = rig()
        val first = rig.process()
        first.markPlace(lastOf("CHAPTER I."))
        first.companion.ask("Who rows the ferry?").toList()
        advanceUntilIdle()
        first.kill()
        val second = rig.process()
        second.companion // opened: its files are read now
        advanceUntilIdle()
        val exchange = shown(second.companion).single()
        assertTrue(second.companion.report(AnswerReport(exchange.ref, Feature.ASK, ReportReason.OTHER, "note")))
        assertTrue(File(rig.companionDir, CompanionFiles.REPORTS).readText().contains("Who rows the ferry?"))
    }

    @Test fun storedFilesThatCannotBeReadAreEmptyAndTheCompanionWorks() = runTest(dispatcher) {
        val rig = rig()
        rig.recordingDir.mkdirs()
        File(rig.recordingDir, CompanionFiles.RECAPS).writeText("not json")
        File(rig.recordingDir, CompanionFiles.CONVERSATION).writeText("{\"libretto_conversation\":7}")
        val app = rig.process()
        app.markPlace(lastOf("CHAPTER II."))
        assertTrue(app.companion.storySoFar().toList().last() is Answer.Done)
        assertTrue(shown(app.companion).isEmpty())
    }

    @Test fun takingTheFirstStatesOfAnAnswerStopsIt() = runTest(dispatcher) {
        val rig = rig()
        val app = rig.process()
        app.markPlace(lastOf("CHAPTER IV."))
        val firstTwo: Flow<Answer> = app.companion.storySoFar().take(2)
        assertEquals(2, firstTwo.toList().size)
        runCurrent()
        advanceUntilIdle()
        val requests = rig.requests.size
        advanceUntilIdle()
        assertEquals("nothing more is sent after the collection stopped", requests, rig.requests.size)
    }
}
