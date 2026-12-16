package io.github.andrepaim.libretto

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.andrepaim.libretto.companion.CompanionPlace
import io.github.andrepaim.libretto.companion.Limit
import io.github.andrepaim.libretto.companion.NoPlace
import io.github.andrepaim.libretto.companion.Problem
import io.github.andrepaim.libretto.data.BookSource
import io.github.andrepaim.libretto.data.AudioFile
import io.github.andrepaim.libretto.data.BundledBookRepository
import io.github.andrepaim.libretto.data.Player
import io.github.andrepaim.libretto.fake.FakeCompanion
import io.github.andrepaim.libretto.fake.FakePlayer
import io.github.andrepaim.libretto.fake.InMemoryPositionStore
import io.github.andrepaim.libretto.fake.SimulatedDownloads
import io.github.andrepaim.libretto.ui.companion.CompanionHost
import io.github.andrepaim.libretto.ui.companion.CompanionSpark
import io.github.andrepaim.libretto.ui.companion.CompanionViewModel
import io.github.andrepaim.libretto.ui.companion.Origin
import io.github.andrepaim.libretto.ui.companion.ReaderCompanion
import io.github.andrepaim.libretto.ui.reader.ReaderScreen
import io.github.andrepaim.libretto.ui.reader.ReaderUiState
import io.github.andrepaim.libretto.ui.reader.ReaderViewModel
import io.github.andrepaim.libretto.ui.theme.LibrettoTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The companion's screens with the stand-in of fake/: the consent before sign-in, the sheet's
 * features under the limit, an answer shown while it arrives, the problems named, a report kept
 * on the phone, and, in the reader on the tiny pack, the long-press menu's Explain this passage
 * with a passage past the place moved to.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class CompanionTest {
    @get:Rule val compose = createComposeRule()

    private val place = Limit.TextPlace(40, "Chapter II", "Curiouser and curiouser!")

    private class Rig(limit: Limit?, signedIn: Boolean, stepMs: Long = 40, player: Player? = null) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val limits = MutableStateFlow(limit)
        val fake = FakeCompanion(scope, limits, noPlace = NoPlace.NO_TEXT, signedIn = signedIn, bookTitle = "Alice’s Adventures in Wonderland", stepMs = stepMs)
        val vm = CompanionViewModel({ fake }, languages = { listOf("en", "pt-BR") }, player = { player })
    }

    private fun rig(limit: Limit? = place, signedIn: Boolean = true, stepMs: Long = 40, player: Player? = null): Rig {
        val r = Rig(limit, signedIn, stepMs, player)
        compose.setContent {
            LibrettoTheme {
                CompanionHost(r.vm, onOpenReader = {}) {
                    Box { CompanionSpark({ r.vm.open(Origin.READER) }) }
                }
            }
        }
        compose.onNodeWithTag("companion-spark").performClick()
        compose.waitForIdle()
        return r
    }

    private fun waitFor(text: String, ms: Long = 5_000) = compose.waitUntilAtLeastOneExists(hasText(text, substring = true), ms)

    @Test fun theConsentComesBeforeSignInAndThenTheFeaturesUnderTheLimit() {
        val r = rig(signedIn = false)
        compose.onNodeWithText("Use the companion with your ChatGPT account").assertIsDisplayed()
        compose.onNodeWithText("The book’s text up to your place").assertIsDisplayed()
        // The sign-in stays under way until the test ends it: a slow device can miss a short one.
        r.fake.script.holdSignIn = true
        compose.onNodeWithText("Continue with ChatGPT").performClick()
        waitFor("Signing in with ChatGPT")
        compose.runOnIdle { r.fake.finishSignIn() }
        waitFor("The story so far")
        compose.onNodeWithText("Up to your place: Chapter II, “Curiouser and curiouser!”").assertIsDisplayed()
        compose.onNodeWithText("Using ChatGPT plan").assertExists()
        compose.onNodeWithText("Manage usage").performScrollTo().performClick()
        assertEquals(1, r.fake.manageUsageOpened)
        assertTrue("nothing was asked", r.fake.requests.isEmpty())
    }

    @Test fun notNowLeavesTheCompanionOffAndCalm() {
        rig(signedIn = false)
        compose.onNodeWithText("Not now").performScrollTo().performClick()
        waitFor("The companion is off.")
        compose.onNodeWithText("Listening, reading and read-along work as before. You can sign in at any time.").assertIsDisplayed()
        compose.onNodeWithText("Sign in").performClick()
        waitFor("Use the companion with your ChatGPT account")
    }

    @Test fun aDeclinedSignInSaysSo() {
        val r = Rig(place, signedIn = false).also { it.fake.script.signIn = io.github.andrepaim.libretto.companion.SignInProblem.DECLINED }
        compose.setContent { LibrettoTheme { CompanionHost(r.vm, onOpenReader = {}) { Box { CompanionSpark({ r.vm.open(Origin.READER) }) } } } }
        compose.onNodeWithTag("companion-spark").performClick()
        compose.onNodeWithText("Continue with ChatGPT").performClick()
        waitFor("The sign-in to ChatGPT was declined, so nothing was sent.")
        compose.onNodeWithText("The companion is off.").assertIsDisplayed()
    }

    @Test fun withNoPlaceTheSheetSaysWhy() {
        rig(limit = null)
        compose.onNodeWithText("The companion needs a place in the text.").assertIsDisplayed()
    }

    @Test fun theStorySoFarIsShownWhileItArrivesAndCanBeReported() {
        // Pieces 0.4 s apart, so that a slow device sees the answer while it arrives (about 4 s).
        val r = rig(stepMs = 400)
        r.fake.script.storySoFar = "Alice, bored on a riverbank, sees a White Rabbit with a waistcoat and a watch, and follows it down a rabbit-hole."
        r.fake.script.wordsPerPiece = 2
        compose.onNodeWithText("The story so far").performClick()
        compose.waitUntilAtLeastOneExists(hasTestTag("answer-arriving"), 5_000)
        compose.onNodeWithText("Up to your place: Chapter II, “Curiouser and curiouser!”").assertIsDisplayed()
        waitFor("follows it down a rabbit-hole.", 20_000)
        // The last piece is shown a step before the answer is done and can be reported.
        waitFor("Report this answer", 5_000)
        compose.onNodeWithText("Report this answer").performScrollTo().performClick()
        waitFor("What is wrong with it?")
        compose.onNodeWithText("This build keeps the report on this phone. It does not send it anywhere yet.").assertExists()
        compose.onNodeWithText("It tells what happens later").performClick()
        compose.onNodeWithTag("report-note").performTextInput("It says who wins.")
        compose.onNodeWithText("Save report").performScrollTo().performClick()
        waitFor("Report saved on this phone")
        assertEquals("It says who wins.", r.fake.reports.single().note)
    }

    @Test fun askAboutTheBookAnswersInTheConversation() {
        val r = rig()
        r.fake.script.ask = { "So far, because of what she drinks and eats." }
        compose.onNodeWithText("Ask about the book").performClick()
        compose.onNodeWithTag("composer").performTextInput("Why does Alice keep changing size?")
        compose.onNodeWithTag("send").performClick()
        waitFor("Why does Alice keep changing size?")
        waitFor("So far, because of what she drinks and eats.")
        // The last streamed word appears before the exchange is saved and Answer.Done is emitted.
        compose.waitUntil(5_000) { r.fake.conversation.value.isNotEmpty() }
        val exchange = r.fake.conversation.value.single()
        assertEquals("Why does Alice keep changing size?", exchange.question)
        assertEquals("So far, because of what she drinks and eats.", exchange.answer)
    }

    @Test fun eachProblemIsNamedWithWhatCanBeDone() {
        val r = rig()
        for ((problem, words) in listOf(
            Problem.NoNetwork to "No connection.",
            Problem.ServiceBusy to "ChatGPT is busy.",
            Problem.AllowanceUsedUp(null) to "Your ChatGPT allowance is used up.",
            Problem.NoAccess to "This ChatGPT account cannot be used with the companion.",
            Problem.Failed to "Something went wrong.",
        )) {
            r.fake.script.problem = problem
            compose.runOnIdle { r.vm.openStorySoFar() }
            waitFor(words)
            compose.runOnIdle { r.vm.closePage() }
        }
        r.fake.script.problem = Problem.NoNetwork
        compose.runOnIdle { r.vm.openStorySoFar() }
        waitFor("No connection.")
        r.fake.script.problem = null
        compose.onNodeWithText("Try again").performClick()
        waitFor(io.github.andrepaim.libretto.fake.FakeCompanion.STAND_IN.take(30))
    }

    @Test fun askingPausesTheBookAndLeavingTheAnswerPlaysItAgain() {
        val player = FakePlayer().apply { load(listOf(AudioFile("01.mp3", "Chapter One", 1, "sha", 600_000)), null) }
        player.play()
        // Pieces 0.4 s apart: the answer is still arriving when a slow device first looks.
        val r = rig(stepMs = 400, player = player)
        assertTrue("the menu does not pause", player.state.value.isPlaying)
        compose.onNodeWithText("The story so far").performClick()
        compose.waitUntilAtLeastOneExists(hasTestTag("held-audio"), 10_000)
        compose.onNodeWithText("The book is paused, and goes on when you close this.").assertIsDisplayed()
        assertFalse("paused while the answer comes", player.state.value.isPlaying)
        waitFor("Report this answer", 30_000)
        assertFalse("paused while the answer is shown", player.state.value.isPlaying)
        compose.onNodeWithContentDescription("Back").performClick()
        compose.waitUntil(10_000) { player.state.value.isPlaying }
        assertEquals(listOf("storySoFar"), r.fake.requests.toList())
    }

    // --- in the reader -------------------------------------------------------------------------------

    private fun layoutOf(node: SemanticsNode): TextLayoutResult? {
        val action = node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action ?: return null
        val results = mutableListOf<TextLayoutResult>()
        action(results)
        return results.firstOrNull()
    }

    @Test fun explainingAPassagePastThePlaceMovesThePlaceThenAnswers() {
        // The tiny pack, paused, the place at sentence 4; sentence 5 starts at offset 42 of block 3.
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val positions = InMemoryPositionStore(TestContainers.place())
        val books = BundledBookRepository(BookSource.once(TestContainers.tinyPack, Dispatchers.IO), SimulatedDownloads(scope, onPhone = TestContainers.tinyOnPhone), scope)
        val reader = ReaderViewModel(books, ReaderTest.RecordingPlayer(), positions)
        var made: FakeCompanion? = null
        val companion = CompanionViewModel({ (CompanionPlace.standIn(books, positions, scope) as FakeCompanion).also { made = it } })
        compose.waitUntil(10_000) { (reader.state.value as? ReaderUiState.Ready)?.text != null }
        compose.setContent {
            LibrettoTheme {
                CompanionHost(companion, onOpenReader = {}) {
                    ReaderScreen(reader.state.collectAsState().value, reader.lit.collectAsState(), reader, onBack = {}, companion = ReaderCompanion.of(companion))
                }
            }
        }
        compose.waitForIdle()
        assertEquals("nothing of the companion before it is opened", null, made)
        val node = compose.onNodeWithTag("block-3")
        val box = layoutOf(node.fetchSemanticsNode())!!.getBoundingBox(46)
        node.performTouchInput { longClick(box.center) }
        compose.onNodeWithTag("menu-explain").performClick()
        // Signed out: Libretto's consent first, then the passage is asked.
        compose.onNodeWithText("Continue with ChatGPT").performClick()
        waitFor("This passage is past your place.")
        assertTrue("nothing was sent", made!!.requests.isEmpty())
        compose.onNodeWithText("Move my place here").performScrollTo().performClick()
        waitFor(io.github.andrepaim.libretto.fake.FakeCompanion.STAND_IN.take(30))
        assertEquals(5, positions.position.value?.text?.sentence)
        assertEquals(listOf("explain 5 en"), made!!.requests.toList())
    }
}
