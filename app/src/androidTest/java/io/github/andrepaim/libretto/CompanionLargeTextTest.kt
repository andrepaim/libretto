package io.github.andrepaim.libretto

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.andrepaim.libretto.companion.Answer
import io.github.andrepaim.libretto.companion.Feature
import io.github.andrepaim.libretto.companion.Limit
import io.github.andrepaim.libretto.companion.NoPlace
import io.github.andrepaim.libretto.companion.Problem
import io.github.andrepaim.libretto.companion.ReportReason
import io.github.andrepaim.libretto.companion.SignInProblem
import io.github.andrepaim.libretto.data.DownloadState
import io.github.andrepaim.libretto.data.ReadAlong
import io.github.andrepaim.libretto.fake.FakeCompanion
import io.github.andrepaim.libretto.ui.companion.CompanionHost
import io.github.andrepaim.libretto.ui.companion.CompanionPage
import io.github.andrepaim.libretto.ui.companion.CompanionSheet
import io.github.andrepaim.libretto.ui.companion.CompanionViewModel
import io.github.andrepaim.libretto.ui.companion.Origin
import io.github.andrepaim.libretto.ui.companion.ReaderCompanion
import io.github.andrepaim.libretto.ui.companion.ReportSaved
import io.github.andrepaim.libretto.ui.home.BookCard
import io.github.andrepaim.libretto.ui.player.PlayerScreen
import io.github.andrepaim.libretto.ui.player.PlayerUiState
import io.github.andrepaim.libretto.ui.reader.ReaderScreen
import io.github.andrepaim.libretto.ui.reader.ReaderUiState
import io.github.andrepaim.libretto.ui.reader.SentenceAction
import io.github.andrepaim.libretto.ui.reader.SentenceMenu
import io.github.andrepaim.libretto.ui.theme.LibrettoTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Every state of the companion's sheets and pages in dark theme at twice the font size, as
 * LargeTextTest checks the other screens: every control fits the screen's width and keeps a 48 dp
 * target, no label is cut, and every control has words for a screen reader.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class CompanionLargeTextTest {
    @get:Rule val compose = createComposeRule()

    private val place = Limit.TextPlace(40, "Chapter II", "Curiouser and curiouser!")
    private val long = "So far, because of what she drinks and eats: the bottle labelled “DRINK ME” shrank her to ten inches, and the cake marked “EAT ME” is making her grow. Up to your place the book has not explained more than that."

    private inner class Rig(limit: Limit? = place, signedIn: Boolean = true) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val fake = FakeCompanion(scope, MutableStateFlow(limit), noPlace = NoPlace.NO_TEXT, signedIn = signedIn, bookTitle = "Alice’s Adventures in Wonderland", stepMs = 5).also {
            it.script.storySoFar = long
            it.script.ask = { long }
            it.script.whoIs = { long }
            it.script.explain = { long }
        }
        val vm = CompanionViewModel({ fake }, languages = { listOf("en", "pt-BR") })
    }

    /** What is shown. The rule takes content once per test; a second screen replaces the first here. */
    private val shown = mutableStateOf<(@Composable () -> Unit)?>(null)

    private fun show(content: @Composable () -> Unit) {
        val first = shown.value == null
        shown.value = content
        if (first) {
            compose.setContent {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                    LibrettoTheme(dark = true) { shown.value?.invoke() }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun host(r: Rig) = show { CompanionHost(r.vm, onOpenReader = {}) { Box { } } }

    private fun layoutOf(node: SemanticsNode): TextLayoutResult? {
        val action = node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action ?: return null
        val results = mutableListOf<TextLayoutResult>()
        action(results)
        return results.firstOrNull()
    }

    private fun describe(node: SemanticsNode): String {
        val text = node.config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text }
        val description = node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString()
        return "‘" + (text ?: description ?: "node ${node.id}") + "’"
    }

    /** LargeTextTest's check, over every window (a sheet is a window of its own), against the screen's width. */
    private fun check(screen: String) {
        compose.waitForIdle()
        val width = InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics.widthPixels.toFloat()
        val root = Rect(0f, 0f, width, Float.MAX_VALUE)
        val minTarget = with(compose.density) { 47.5f * density }
        val problems = mutableListOf<String>()
        for (node in compose.onAllNodes(hasClickAction()).fetchSemanticsNodes()) {
            val b = node.boundsInRoot
            val name = describe(node)
            if (b.width <= 0f || b.height <= 0f) continue // scrolled out of a sheet
            // Material's own sheet handle: its semantics sit on the 32 × 4 dp bar inside its 48 dp padding.
            if (node.config.getOrNull(SemanticsProperties.ContentDescription)?.any { it.startsWith("Drag handle") } == true) continue
            if (b.left < root.left - 0.5f || b.right > root.right + 0.5f) problems += "$name sticks out of the screen: $b"
            val target = node.touchBoundsInRoot
            if (target.height < minTarget || target.width < minTarget) problems += "$name is smaller than 48 dp: $target"
            val words = node.config.getOrNull(SemanticsProperties.Text) ?: node.config.getOrNull(SemanticsProperties.ContentDescription)
            if (words.isNullOrEmpty() && node.config.getOrNull(SemanticsProperties.EditableText) == null) problems += "$name has no words for a screen reader"
        }
        val labels = SemanticsMatcher.keyIsDefined(SemanticsProperties.Text)
        for (node in compose.onAllNodes(labels, useUnmergedTree = true).fetchSemanticsNodes()) {
            val layout = layoutOf(node) ?: continue
            val name = describe(node)
            val tooWide = (0 until layout.lineCount).any { layout.getLineRight(it) - layout.getLineLeft(it) > layout.size.width + 0.5f }
            if (tooWide || layout.didOverflowHeight) problems += "$name does not fit its box (${layout.size}, ${layout.lineCount} lines)"
            if ((0 until layout.lineCount).any { layout.isLineEllipsized(it) }) problems += "$name is ellipsised"
            val b = node.boundsInRoot
            if (b.width > 0f && (b.left < -0.5f || b.right > width + 0.5f)) problems += "$name is outside the screen: $b"
        }
        assertTrue("$screen:\n" + problems.joinToString("\n"), problems.isEmpty())
    }

    /** Long: on an emulator without acceleration a frame of these sheets took up to 7 s. */
    private fun waitUntil(what: () -> Boolean) = compose.waitUntil(30_000) { what() }

    @Test fun theSheetInEachState() {
        val r = Rig(signedIn = false)
        host(r)
        compose.runOnIdle { r.vm.open(Origin.READER) }
        check("Consent")
        r.fake.script.holdSignIn = true
        compose.runOnIdle { r.vm.continueWithChatGpt {} }
        check("Signing in")
        r.fake.script.signIn = SignInProblem.DECLINED
        compose.runOnIdle { r.fake.finishSignIn() }
        check("Off, declined")
        r.fake.script.holdSignIn = false
        r.fake.script.signIn = null
        compose.runOnIdle { r.vm.signInAgain(); r.vm.continueWithChatGpt {} }
        waitUntil { (r.vm.state.value.sheet as? CompanionSheet.Menu)?.content is io.github.andrepaim.libretto.ui.companion.MenuContent.Features }
        check("The four features")
        r.fake.script.problem = Problem.NeedsReconnecting
        compose.runOnIdle { r.vm.openStorySoFar() }
        waitUntil { (r.vm.state.value.page as? CompanionPage.StorySoFar)?.answer is Answer.Failed }
        check("The story so far, reconnect")
        compose.runOnIdle { r.vm.closePage(); r.vm.open(Origin.PLAYER) }
        check("Reconnect")
    }

    @Test fun theSheetWithNoPlaceAndAfterNotNow() {
        val r = Rig(limit = null)
        host(r)
        compose.runOnIdle { r.vm.open(Origin.PLAYER) }
        check("No place")
        val s = Rig(signedIn = false)
        host(s)
        compose.runOnIdle { s.vm.open(Origin.READER); s.vm.notNow() }
        check("Off, not now")
    }

    @Test fun theAnswerPages() {
        val r = Rig()
        host(r)
        compose.runOnIdle { r.vm.open(Origin.READER); r.vm.openStorySoFar() }
        waitUntil { (r.vm.state.value.page as? CompanionPage.StorySoFar)?.answer is Answer.Done }
        check("The story so far")
        val done = (r.vm.state.value.page as CompanionPage.StorySoFar).answer as Answer.Done
        compose.runOnIdle { r.vm.report(done.ref, Feature.STORY_SO_FAR); r.vm.chooseReason(ReportReason.WRONG) }
        check("Report")
        compose.runOnIdle { r.vm.saveReport() }
        waitUntil { r.vm.state.value.report?.saved == ReportSaved.KEPT }
        check("Report saved")
        compose.runOnIdle { r.vm.closeReport(); r.vm.openAsk(); r.vm.setDraft("Why does Alice keep changing size?"); r.vm.send() }
        waitUntil { (r.vm.state.value.page as? CompanionPage.Ask)?.turns?.lastOrNull()?.answer is Answer.Done }
        compose.runOnIdle { r.vm.setDraft("And the key?") }
        check("Ask about the book")
        for (problem in listOf(Problem.NoNetwork, Problem.ServiceBusy, Problem.AllowanceUsedUp(null), Problem.NoAccess)) {
            r.fake.script.problem = problem
            compose.runOnIdle { r.vm.closePage(); r.vm.openStorySoFar() }
            waitUntil { (r.vm.state.value.page as? CompanionPage.StorySoFar)?.answer is Answer.Failed }
            check("The story so far, $problem")
        }
    }

    @Test fun whoIsThisAndExplain() {
        val r = Rig()
        host(r)
        compose.runOnIdle { r.vm.whoIs(3, "White Rabbit") {} }
        waitUntil { (r.vm.state.value.sheet as? CompanionSheet.WhoIs)?.answer is Answer.Done }
        check("Who is this?")
        compose.runOnIdle { r.vm.closeSheet(); r.vm.explain(40, "“Curiouser and curiouser!” cried Alice (she was so much surprised, that for the moment she quite forgot how to speak good English)") {} }
        waitUntil { (r.vm.state.value.sheet as? CompanionSheet.Explain)?.answer is Answer.Done }
        check("Explain this passage")
        compose.runOnIdle { r.vm.closeSheet(); r.vm.explain(41, "And she went on planning to herself how she would manage it.") {} }
        waitUntil { (r.vm.state.value.sheet as? CompanionSheet.Explain)?.answer == Answer.PastYourPlace }
        check("Explain, past the place")
        r.fake.script.notYetNamed = setOf("Mock Turtle")
        compose.runOnIdle { r.vm.closeSheet(); r.vm.whoIs(3, "Mock Turtle") {} }
        waitUntil { (r.vm.state.value.sheet as? CompanionSheet.WhoIs)?.answer == Answer.NotInBookYet }
        check("Who is this?, not named yet")
        r.fake.script.preparing = 1_000
        compose.runOnIdle { r.vm.closeSheet(); r.vm.openStorySoFar() }
        waitUntil { (r.vm.state.value.page as? CompanionPage.StorySoFar)?.answer is Answer.Preparing }
        // Its progress turns for as long as recaps are built; with the clock held the page is still,
        // so that waiting for idle does not wait on the turning (on this emulator a frame took seconds).
        compose.mainClock.autoAdvance = false
        compose.mainClock.advanceTimeBy(500)
        check("The story so far, recaps being built")
    }

    @Test fun theSparkInThePlayerAndTheReader() {
        val card = BookCard("11117", "The Crocodile", "Fyodor Dostoyevsky", readAlongReady = true)
        show {
            PlayerScreen(
                PlayerUiState.Ready(
                    book = card, readBy = "Read by Reader A", readAlong = ReadAlong.READY, partTitle = "Chapter One",
                    partNumber = 1, partCount = 4, positionMs = 101_000, partDurationMs = 1_947_000, bookPositionMs = 101_000,
                    bookDurationMs = 5_460_000, bookTimeLeftMs = 5_359_000, isPlaying = true, speed = 1f, download = DownloadState.Downloaded,
                ),
                onBack = {}, onTogglePlay = {}, onBack15 = {}, onForward30 = {}, onSeek = {}, onReadAlong = {}, onCompanion = {},
            )
        }
        check("Player with ✦")

        val installed = (io.github.andrepaim.libretto.data.BundledPack.load(TestContainers.tinyPack) as io.github.andrepaim.libretto.data.BookState.Ready).installed!!
        val text = io.github.andrepaim.libretto.reader.ReaderText(installed.edition!!, installed.rules(TestContainers.tinyOnPhone).map)
        val lit = mutableStateOf(io.github.andrepaim.libretto.reader.LitView(sentence = 4, linked = true))
        val r = Rig()
        show {
            ReaderScreen(
                ReaderUiState.Ready(
                    "The Lantern", text, io.github.andrepaim.libretto.ui.reader.ReadAlongMode.LINKED, DownloadState.Downloaded,
                    partNumber = 1, partCount = 2, positionMs = 44_000, partDurationMs = 150_000, bookTimeLeftMs = 201_000, isPlaying = false, offerMoveHere = true,
                    menu = SentenceMenu(5, "The children said it was listening.", listOf(SentenceAction.PLAY_FROM_HERE, SentenceAction.MARK_MY_PLACE)),
                ),
                lit, NoReaderActions, onBack = {}, companion = ReaderCompanion.of(r.vm),
            )
        }
        check("Reader with ✦ and the long-press menu")
    }
}
