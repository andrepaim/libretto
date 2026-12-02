package io.github.andrepaim.libretto

import androidx.compose.foundation.layout.Box
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.andrepaim.libretto.companion.Answer
import io.github.andrepaim.libretto.companion.Availability
import io.github.andrepaim.libretto.companion.Limit
import io.github.andrepaim.libretto.fake.FakeGateway
import io.github.andrepaim.libretto.ui.companion.CompanionHost
import io.github.andrepaim.libretto.ui.companion.CompanionSpark
import io.github.andrepaim.libretto.ui.companion.CompanionViewModel
import io.github.andrepaim.libretto.ui.companion.Origin
import io.github.andrepaim.libretto.ui.theme.LibrettoTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * The real companion ([io.github.andrepaim.libretto.companion.AppCompanion]) on the installed book
 * (the tiny pack, place at sentence 4 of chapter I: "Each evening it burned a little brighter."),
 * over a signed-in fake account and the stand-in gateway, which sends nothing anywhere and quotes
 * the last words of the book text it was sent. For a check by eye: the answer on the screen ends
 * with the place's sentence, and the next sentence ("The children said it was listening.") is not
 * in it.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class RealCompanionDeviceTest {
    @get:Rule val compose = createComposeRule()

    private val place = "it burned a little brighter.”"
    private val after = "The children said it was listening"

    @Test fun theStorySoFarOnTheInstalledBookStopsAtThePlace() {
        val gateway = TestContainers.standInGateway(pieceDelayMs = 10)
        val container = TestContainers.install(TestContainers.tinyPack, TestContainers.place(), realCompanion = true, gateway = gateway)
        val vm = CompanionViewModel({ container.companion })
        compose.setContent { LibrettoTheme { CompanionHost(vm, onOpenReader = {}) { Box { CompanionSpark({ vm.open(Origin.READER) }) } } } }
        compose.waitUntil(10_000) { container.books.rulesBook.value != null }

        compose.onNodeWithTag("companion-spark").performClick()
        compose.waitUntilAtLeastOneExists(hasText("The story so far"), 10_000)
        val limit = container.companion.state.value.limit as Limit.TextPlace
        assertEquals(4, limit.sentence)
        assertEquals(Availability.ON, container.companion.state.value.availability)

        compose.onNodeWithText("The story so far").performClick()
        compose.waitUntilAtLeastOneExists(hasText(place, substring = true), 20_000)
        compose.onNodeWithText(FakeGateway.STAND_IN, substring = true).assertExists()
        assertTrue("a request was made", gateway.requests.isNotEmpty())
        for (r in gateway.requests) assertFalse("a request went past the place:\n${r.input}", r.input.contains(after))
    }

    @Test fun everyFeatureThroughTheContainerAndAPassagePastThePlaceSendsNothing() = runBlocking {
        val gateway = TestContainers.standInGateway(pieceDelayMs = 0)
        val container = TestContainers.install(TestContainers.tinyPack, TestContainers.place(), realCompanion = true, gateway = gateway)
        withTimeout(10_000) { container.books.rulesBook.first { it != null } }
        val c = container.companion
        withTimeout(10_000) { c.state.first { it.availability == Availability.ON } }

        val story = c.storySoFar().toList().last() as Answer.Done
        assertTrue(story.text, story.text.endsWith(place))
        val ask = c.ask("What hangs by the door?").toList().last() as Answer.Done
        assertTrue(ask.text, ask.text.endsWith(place))
        val explain = c.explain(4, "en").toList().last() as Answer.Done
        assertTrue(explain.text, explain.text.contains("brighter"))
        assertEquals(Answer.NotInBookYet, c.whoIs("Zebedee", 4).toList().last())

        val sent = gateway.requests.size
        assertEquals(Answer.PastYourPlace, c.explain(5, "en").toList().last())
        assertEquals(Answer.PastYourPlace, c.whoIs("lantern", 6).toList().last())
        assertEquals("a passage past the place sends nothing", sent, gateway.requests.size)
        for (r in gateway.requests) assertFalse("a request went past the place:\n${r.input}", r.input.contains(after))

        withTimeout(10_000) { c.conversation.first { it.isNotEmpty() } }
        assertTrue(c.report(io.github.andrepaim.libretto.companion.AnswerReport(ask.ref, io.github.andrepaim.libretto.companion.Feature.ASK, io.github.andrepaim.libretto.companion.ReportReason.WRONG, "")))
        assertTrue(File(TestContainers.companionDir, "reports.jsonl").readText().contains("What hangs by the door?"))
    }
}
