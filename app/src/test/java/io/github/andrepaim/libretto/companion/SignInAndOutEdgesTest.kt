package io.github.andrepaim.libretto.companion

import io.github.andrepaim.libretto.ai.AccountState as AiAccount
import io.github.andrepaim.libretto.fake.FakeAccount
import io.github.andrepaim.libretto.ui.companion.CompanionPage
import io.github.andrepaim.libretto.ui.companion.CompanionViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import libretto.core.companion.ConversationJson
import libretto.core.companion.Turn
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Ignore
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The edges of a sign-in and a sign-out around the real companion (review round 2, area B): a
 * process killed between a sign-in and its check of whose conversation it is, a question asked
 * while Sign out is under way, a sign-out whose rewrite of the conversation fails, and the Ask
 * page opened again after the place went back while it was closed.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SignInAndOutEdgesTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)

    @After fun tearDown() = Dispatchers.resetMain()

    private fun lastOf(prefix: String) = SaltRoadApp.chapter(SaltRoadApp.firstWithTitle(prefix)).last()

    private val privateQuestion = "Reader A's private question about the ferry?"

    private fun TestScope.rig(account: FakeAccount) = SaltRoadRig(this, dispatcher, tmp.root, account = account)

    // --- finding 1: the check after a sign-in lives in memory only --------------------------------

    /**
     * Reader A's conversation was kept before owners were recorded (a file of version 2). Reader
     * B signs in after A's connection was lost, and the process is killed before the companion
     * has checked the conversations. After the restart B is taken for a connection that was
     * already there, and the conversation with no owner is used as it is.
     */
    @Test fun aKillBeforeTheCheckAfterASignInDoesNotHandAnOwnerlessConversationToTheNewAccount() = runTest(dispatcher) {
        val account = FakeAccount(AiAccount.NeedsReconnecting()).apply { subject = "reader-b" }
        val rig = rig(account)
        val place = lastOf("CHAPTER I.")
        rig.recordingDir.mkdirs()
        val legacy = ConversationJson.encode(listOf(Turn(SaltRoadApp.edition.version, place, privateQuestion, "An answer for reader A.", 1)))
            .replace("\"libretto_conversation\":3", "\"libretto_conversation\":2")
        File(rig.recordingDir, "conversation.json").writeText(legacy)

        val first = rig.process()
        first.markPlace(place)
        first.companion.state.value
        advanceUntilIdle()
        // Reader B signs in; the process is killed the moment the account has taken the new
        // connection up, before the companion hears of it.
        account.signInResult = FakeAccount.SignInResult.Waits
        first.companion.signIn { }
        advanceUntilIdle()
        account.finishSignIn()
        assertTrue(account.state.value is AiAccount.SignedIn)
        first.kill()

        val second = rig.process()
        val shownToB = shown(second.companion)
        second.companion.ask("Who rows the ferry?").states()
        advanceUntilIdle()
        val sent = rig.requests.last().input
        assertFalse("reader A's conversation was sent to reader B's account:\n$sent", sent.contains(privateQuestion))
        assertFalse("reader A's conversation is shown to reader B: $shownToB", shownToB.any { it.question == privateQuestion })
    }

    /**
     * The same with a conversation that records its owner (reader A): nothing of it is sent to B,
     * but until B asks something the Ask page shows it.
     */
    @Test fun aKillBeforeTheCheckAfterASignInDoesNotShowTheOldOwnersConversation() = runTest(dispatcher) {
        val account = FakeAccount(AiAccount.SignedIn(FakeAccount.MODELS)).apply { subject = "reader-a" }
        val rig = rig(account)
        val first = rig.process()
        first.markPlace(lastOf("CHAPTER I."))
        assertTrue(first.companion.ask(privateQuestion).states().last() is Answer.Done)
        advanceUntilIdle()
        account.loseConnection()
        advanceUntilIdle()
        account.subject = "reader-b"
        account.signInResult = FakeAccount.SignInResult.Waits
        first.companion.signIn { }
        advanceUntilIdle()
        account.finishSignIn()
        assertTrue(account.state.value is AiAccount.SignedIn)
        first.kill()

        val second = rig.process()
        val shownToB = shown(second.companion)
        assertFalse("reader A's conversation is shown to reader B: $shownToB", shownToB.any { it.question == privateQuestion })
    }

    /**
     * A conversation kept before owners were recorded, opened with the connection that was there
     * (no sign-in): the account connected takes it up, turns and all, and records itself as its owner.
     */
    @Test fun aConversationWithNoOwnerIsTakenUpByTheAccountConnectedWhenTheAppOpens() = runTest(dispatcher) {
        val account = FakeAccount(AiAccount.SignedIn(FakeAccount.MODELS)).apply { subject = "reader-a" }
        val rig = rig(account)
        val place = lastOf("CHAPTER I.")
        rig.recordingDir.mkdirs()
        File(rig.recordingDir, "conversation.json").writeText(
            ConversationJson.encode(listOf(Turn(SaltRoadApp.edition.version, place, privateQuestion, "An answer for reader A.", 1)))
                .replace("\"libretto_conversation\":3", "\"libretto_conversation\":2"),
        )
        val app = rig.process()
        app.markPlace(place)
        assertTrue("shown once checked", shown(app.companion).any { it.question == privateQuestion })
        app.companion.ask("Who rows the ferry?").states()
        advanceUntilIdle()
        assertTrue("sent to the account that was connected", rig.requests.last().input.contains(privateQuestion))
        val stored = ConversationJson.decode(File(rig.recordingDir, "conversation.json").readText()) as ConversationJson.Decoded.Ok
        assertTrue("the owner is recorded", stored.owner != null)
        assertTrue(stored.turns.any { it.question == privateQuestion })
    }

    /** A conversation is not shown in a process until it has been checked against an account signed in. */
    @Test fun aConversationIsNotShownBeforeItsOwnerIsChecked() = runTest(dispatcher) {
        val account = FakeAccount(AiAccount.SignedIn(FakeAccount.MODELS)).apply { subject = "reader-a" }
        val rig = rig(account)
        val first = rig.process()
        first.markPlace(lastOf("CHAPTER I."))
        assertTrue(first.companion.ask(privateQuestion).states().last() is Answer.Done)
        advanceUntilIdle()
        first.kill()
        // The next start finds the connection lost: nobody can be checked against.
        account.loseConnection()
        val second = rig.process()
        assertTrue("shown with no account to check it against", shown(second.companion).isEmpty())
        // The same account signs in again: its conversation is back.
        account.signInResult = FakeAccount.SignInResult.Succeeds
        second.companion.signIn { }
        advanceUntilIdle()
        assertTrue(shown(second.companion).any { it.question == privateQuestion })
    }

    // --- finding 4: a question asked while Sign out is under way ---------------------------------

    /**
     * Sign out is pressed; while the conversations are being forgotten the account is still
     * signed in and the features are still offered. A question asked then is answered and its turn
     * is kept, on the disk, after the sign-out has finished.
     */
    @Test fun aQuestionAskedWhileSignOutIsUnderWayIsNotKept() = runTest(dispatcher) {
        val rig = rig(FakeAccount(AiAccount.SignedIn(FakeAccount.MODELS)))
        val app = rig.process()
        app.markPlace(lastOf("CHAPTER I."))
        assertTrue(app.companion.ask("Who keeps the inn?").states().last() is Answer.Done)
        advanceUntilIdle()

        app.companion.signOut()
        val late = app.companion.ask(privateQuestion).states().last()
        advanceUntilIdle()
        assertTrue("signed out", rig.account.state.value is AiAccount.SignedOut)
        val file = File(rig.recordingDir, "conversation.json").takeIf { it.exists() }?.readText().orEmpty()
        assertFalse("a question asked as Sign out was pressed ($late) is kept after sign-out:\n$file", file.contains(privateQuestion))
        assertEquals("nothing is asked while Sign out is under way", Answer.Failed(Problem.NeedsReconnecting), late)
        assertFalse("nothing was sent", rig.requests.any { it.input.contains(privateQuestion) })
        // Once signed out, a sign-in brings the companion back.
        app.companion.signIn { }
        advanceUntilIdle()
        assertTrue(app.companion.ask("Who keeps the inn now?").states().last() is Answer.Done)
    }

    // --- finding 5: sign-out leaves conversations on the disk ------------------------------------

    /**
     * Sign-out forgets the conversation, but its rewrite fails (here a folder stands where the
     * temporary file goes; on a phone, an I/O error). Sign-out finishes anyway; after a restart the
     * same account signs in again and the forgotten conversation is back.
     */
    @Test fun aSignOutWhoseRewriteFailsLeavesNoConversationToComeBack() = runTest(dispatcher) {
        val rig = rig(FakeAccount(AiAccount.SignedIn(FakeAccount.MODELS)))
        val first = rig.process()
        first.markPlace(lastOf("CHAPTER I."))
        assertTrue(first.companion.ask(privateQuestion).states().last() is Answer.Done)
        advanceUntilIdle()
        val blocked = File(rig.recordingDir, "conversation.json.tmp").also { assertTrue(it.mkdirs()) }
        first.companion.signOut()
        advanceUntilIdle()
        assertTrue("signed out", rig.account.state.value is AiAccount.SignedOut)
        first.kill()
        blocked.delete()

        val second = rig.process()
        second.companion.state.value
        advanceUntilIdle()
        second.companion.signIn { }
        advanceUntilIdle()
        val shownAgain = shown(second.companion)
        assertFalse("the conversation forgotten at sign-out came back: $shownAgain", shownAgain.any { it.question == privateQuestion })
    }

    /** A conversation the app set aside as `conversation.json.refused` is not touched by sign-out. */
    @Test fun aConversationSetAsideIsNotKeptAfterSignOut() = runTest(dispatcher) {
        val rig = rig(FakeAccount(AiAccount.SignedIn(FakeAccount.MODELS)))
        rig.recordingDir.mkdirs()
        // A conversation this app cannot read (a later version's file): set aside when it is read.
        File(rig.recordingDir, "conversation.json").writeText(
            ConversationJson.encode(listOf(Turn(SaltRoadApp.edition.version, lastOf("CHAPTER I."), privateQuestion, "An answer.", 1)))
                .replace("\"libretto_conversation\":3", "\"libretto_conversation\":4"),
        )
        val app = rig.process()
        app.markPlace(lastOf("CHAPTER I."))
        app.companion.state.value
        advanceUntilIdle()
        val aside = File(rig.recordingDir, "conversation.json.refused")
        assertTrue("set aside", aside.readText().contains(privateQuestion))
        app.companion.signOut()
        advanceUntilIdle()
        assertTrue("signed out", rig.account.state.value is AiAccount.SignedOut)
        assertFalse("the set-aside conversation is kept after sign-out", aside.exists() && aside.readText().contains(privateQuestion))
    }

    // --- finding 15: the Ask page opened again after the place went back ---------------------------

    /**
     * A question asked in chapter V; the Ask page closed; the place goes back to chapter I. When
     * the page opens again, its first state must not hold the chapter V exchange.
     */
    @Ignore("issue pending: reopening Ask after going back shows later answers for a moment")
    @Test fun reopeningAskAfterGoingBackNeverShowsALaterExchange() = runTest(dispatcher) {
        val rig = rig(FakeAccount(AiAccount.SignedIn(FakeAccount.MODELS)))
        val app = rig.process()
        app.markPlace(lastOf("CHAPTER V."))
        assertTrue(app.companion.ask(privateQuestion).states().last() is Answer.Done)
        advanceUntilIdle()
        assertTrue("shown in chapter V", shown(app.companion).any { it.question == privateQuestion })
        // With the page closed, the place goes back.
        app.markPlace(lastOf("CHAPTER I."))

        val vm = CompanionViewModel({ app.companion })
        vm.openAsk()
        val first = (vm.state.value.page as CompanionPage.Ask).turns
        advanceUntilIdle()
        val settled = (vm.state.value.page as CompanionPage.Ask).turns
        assertFalse("settled on a later exchange: $settled", settled.any { it.question == privateQuestion })
        assertFalse("the page first showed the chapter V exchange at the chapter I place: $first", first.any { it.question == privateQuestion })
    }
}
