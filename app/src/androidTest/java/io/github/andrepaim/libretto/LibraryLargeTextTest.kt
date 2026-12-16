package io.github.andrepaim.libretto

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
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.andrepaim.libretto.fake.FakeCatalog
import io.github.andrepaim.libretto.ui.components.COVER_TAG
import io.github.andrepaim.libretto.fake.FakeLibrary
import io.github.andrepaim.libretto.library.Filters
import io.github.andrepaim.libretto.library.SearchQuery
import io.github.andrepaim.libretto.library.StartAt
import io.github.andrepaim.libretto.ui.Listening
import io.github.andrepaim.libretto.ui.MiniPlayer
import io.github.andrepaim.libretto.ui.Reading
import io.github.andrepaim.libretto.ui.Resume
import io.github.andrepaim.libretto.ui.home.BookCard
import io.github.andrepaim.libretto.ui.home.HomeScreen
import io.github.andrepaim.libretto.ui.home.HomeUiState
import io.github.andrepaim.libretto.ui.library.NavBar
import io.github.andrepaim.libretto.ui.mybooks.MyBooksScreen
import io.github.andrepaim.libretto.ui.mybooks.MyBooksTab
import io.github.andrepaim.libretto.ui.mybooks.MyBooksViewModel
import io.github.andrepaim.libretto.ui.nav.Screen
import io.github.andrepaim.libretto.ui.player.SwitchRecordingViewModel
import io.github.andrepaim.libretto.ui.player.PlayerUiState
import io.github.andrepaim.libretto.data.DownloadState
import io.github.andrepaim.libretto.data.ReadAlong
import io.github.andrepaim.libretto.ui.player.PlayerScreen
import io.github.andrepaim.libretto.ui.player.SwitchRecordingSheet
import io.github.andrepaim.libretto.ui.search.Results
import io.github.andrepaim.libretto.ui.search.SearchScreen
import io.github.andrepaim.libretto.ui.search.SearchViewModel
import io.github.andrepaim.libretto.ui.shelves.HomeLibrary
import io.github.andrepaim.libretto.ui.shelves.ShelvesViewModel
import io.github.andrepaim.libretto.ui.theme.LibrettoTheme
import io.github.andrepaim.libretto.ui.work.WorkActions
import io.github.andrepaim.libretto.ui.work.WorkScreen
import io.github.andrepaim.libretto.ui.work.WorkUiState
import io.github.andrepaim.libretto.ui.work.WorkViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import libretto.core.ResumeButton
import libretto.core.Which
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The screens of the catalog and the shelf in dark theme at twice the font size, as LargeTextTest
 * checks the others: every control fits the screen's width and keeps a 48 dp target, no label is
 * cut, and every control has words for a screen reader. Over the made-up catalog and shelf of
 * fake/, in every state they show.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class LibraryLargeTextTest {
    @get:Rule val compose = createComposeRule()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val catalog = FakeCatalog(scope, searchDelayMs = 50, refreshMs = 200)
    private val library = FakeLibrary(scope, seeded = true, stepMs = 60_000)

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

    /** CompanionLargeTextTest's check, over every window (a sheet is a window of its own), against the screen's width. */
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
            // A cover's type is fixed, whatever the font size, and clips a long title on purpose.
            if (generateSequence(node.parent) { it.parent }.any { it.config.getOrNull(SemanticsProperties.TestTag) == COVER_TAG }) continue
            val name = describe(node)
            val tooWide = (0 until layout.lineCount).any { layout.getLineRight(it) - layout.getLineLeft(it) > layout.size.width + 0.5f }
            if (tooWide || layout.didOverflowHeight) problems += "$name does not fit its box (${layout.size}, ${layout.lineCount} lines)"
            if ((0 until layout.lineCount).any { layout.isLineEllipsized(it) }) problems += "$name is ellipsised"
            val b = node.boundsInRoot
            if (b.width > 0f && (b.left < -0.5f || b.right > width + 0.5f)) problems += "$name is outside the screen: $b"
        }
        assertTrue("$screen:\n" + problems.joinToString("\n"), problems.isEmpty())
    }

    /** Long: on an emulator without acceleration a frame took several seconds. */
    private fun waitUntil(what: () -> Boolean) = compose.waitUntil(30_000) { what() }

    private val bar = @Composable { current: Screen -> NavBar(current, {}) }

    @Test fun searchInEachState() {
        val vm = SearchViewModel(catalog)
        show { SearchScreen(vm.state.collectAsStateWithLifecycle().value, vm.actions, onOpenWork = {}, bottomBar = { bar(Screen.Search) }) }
        check("Search, empty")
        compose.runOnIdle { vm.setText("dostoevsky") }
        waitUntil { vm.state.value.results is Results.Found }
        check("Search, results")
        compose.runOnIdle { vm.toggle(io.github.andrepaim.libretto.ui.search.QuickChip.Short) }
        waitUntil { (vm.state.value.results as? Results.Found)?.works?.size == 2 }
        check("Search, a chip on")
        compose.runOnIdle { vm.setText("espronceda") }
        waitUntil { vm.state.value.results == Results.NoResult }
        check("Search, nothing found")
        compose.runOnIdle { vm.show(SearchQuery(everything = true)); vm.refreshCatalog() }
        check("Search, refreshing")
        // The fake reads its result after a delay. Let the first refresh finish before setting
        // the next one's failure, even on a device that draws this screen in under 200 ms.
        waitUntil { vm.state.value.catalog.refresh is io.github.andrepaim.libretto.library.Refresh.Idle }
        compose.runOnIdle {
            catalog.script.refreshFails = io.github.andrepaim.libretto.library.RefreshProblem.NO_NETWORK
            vm.refreshCatalog()
        }
        waitUntil { vm.state.value.catalog.refresh is io.github.andrepaim.libretto.library.Refresh.Failed }
        check("Search, refresh failed")
        compose.runOnIdle { vm.openSheet(); vm.setPending(Filters(language = "de", readAlongOnly = false)) }
        waitUntil { vm.state.value.sheet?.count != null }
        check("The filter sheet")
    }

    @Test fun homeWithItsShelvesAndTheContinueCardOfAnAudioOnlyRecording() {
        val shelves = ShelvesViewModel(catalog, library)
        val card = BookCard("11117", "The Crocodile", "Fyodor Dostoyevsky", readAlongReady = true)
        val resume = Resume(Listening(1, 101_000), Reading("I", "“‘A capital idea!’ he said…”"), onePlace = true, leader = Which.AUDIO, main = ResumeButton.RESUME, second = null)
        val state = mutableStateOf<HomeUiState>(HomeUiState.Ready(card, "Read by Reader A", resume, MiniPlayer(1, false, 0.1f)))
        show {
            val s = shelves.state.collectAsStateWithLifecycle().value
            HomeScreen(
                state.value, {}, {}, {}, {}, {},
                library = HomeLibrary(s.shelves, {}, {}, { bar(Screen.Home) }),
            )
        }
        check("Home, the build's book and the shelves")
        val audioOnly = Resume(Listening(3, 754_000), null, onePlace = true, leader = Which.AUDIO, main = ResumeButton.RESUME, second = null)
        compose.runOnIdle {
            state.value = HomeUiState.Ready(
                BookCard("95019", "Pride and Prejudice", "Jane Austen", readAlongReady = false), "Read by Reader U", audioOnly, MiniPlayer(3, false, 0.3f),
                offers = io.github.andrepaim.libretto.library.Offers.AUDIO_ONLY,
            )
        }
        // The clickable book row merges the explanatory line into its own semantics.
        waitUntil { compose.onAllNodesWithTag("continue-why", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        check("Home, an audio-only recording to continue")
    }

    @Test fun theWorkPageItsLabelsAndTheChooser() {
        val vm = WorkViewModel(catalog, library)
        show { WorkScreen(vm.state.collectAsStateWithLifecycle().value, WorkActions(onSelect = vm::select, onPrimary = { vm.primary() }, onAction = vm::act, onChoose = vm::choose, onDismissChooser = vm::dismissChooser)) }
        compose.runOnIdle { vm.show("w-frankenstein") }
        waitUntil { vm.state.value is WorkUiState.Ready }
        check("Frankenstein: every label")
        compose.onNodeWithTag("labels-info").performClick()
        compose.waitUntilAtLeastOneExists(hasTestTag("labels-sheet"), 30_000)
        check("What the labels mean")
        compose.runOnIdle { vm.show("w-crocodile") }
        waitUntil { (vm.state.value as? WorkUiState.Ready)?.work?.id == "w-crocodile" }
        compose.runOnIdle { vm.act((vm.state.value as WorkUiState.Ready).rows[1].recording.id, io.github.andrepaim.libretto.ui.work.RecordingAction.DOWNLOAD) }
        waitUntil { (vm.state.value as WorkUiState.Ready).rows[1].entry?.audio is io.github.andrepaim.libretto.library.AudioOnPhone.Downloading }
        check("The Crocodile: downloaded, and downloading")
        compose.runOnIdle { vm.show("w-alice") }
        waitUntil { (vm.state.value as? WorkUiState.Ready)?.work?.id == "w-alice" }
        compose.runOnIdle { vm.select((vm.state.value as WorkUiState.Ready).rows[1].recording.id); vm.primary() }
        waitUntil { (vm.state.value as WorkUiState.Ready).chooser != null }
        check("Where should Reader B start?")
    }

    @Test fun myBooksUnderEachChip() {
        val vm = MyBooksViewModel(library)
        show { MyBooksScreen(vm.state.collectAsStateWithLifecycle().value, vm::select, vm::setFilter, {}, vm::act, bottomBar = { bar(Screen.MyBooks) }) }
        check("My books, in progress")
        compose.runOnIdle { vm.select(MyBooksTab.DOWNLOADED) }
        check("My books, downloaded and the storage")
        compose.runOnIdle { vm.select(MyBooksTab.FINISHED) }
        check("My books, finished")
        compose.runOnIdle { vm.setFilter("nothing like this") }
        check("My books, searched, nothing matches")
    }

    @Test fun thePlayerOfAnAudioOnlyRecordingAndTheSwitch() {
        val vm = SwitchRecordingViewModel(catalog, library)
        val pride = library.shelf.value.first { it.work.title == "Pride and Prejudice" }
        val player = PlayerUiState.Ready(
            book = BookCard(pride.recording.id, pride.work.title, pride.work.author, readAlongReady = false), readBy = "Read by Reader U",
            readAlong = ReadAlong.AUDIO_ONLY, partTitle = "Chapter 3", partNumber = 3, partCount = pride.recording.partCount, positionMs = 754_000,
            partDurationMs = 673_000, bookPositionMs = pride.bookPositionMs, bookDurationMs = pride.recording.durationMs, isPlaying = false, speed = 1f,
            download = DownloadState.NotDownloaded, offers = io.github.andrepaim.libretto.library.Offers.AUDIO_ONLY, streaming = true,
        )
        show {
            val canSwitch = vm.canSwitch.collectAsStateWithLifecycle().value
            PlayerScreen(player.copy(canSwitch = canSwitch), {}, {}, {}, {}, {}, onReadAlong = null, onSwitch = vm::openSwitch)
            vm.switch.collectAsStateWithLifecycle().value?.let { SwitchRecordingSheet(it, vm::switchTo, vm::choose, vm::closeSwitch) }
        }
        compose.runOnIdle { library.open(pride.recording, pride.work) }
        waitUntil { vm.canSwitch.value }
        check("The player, audio only, streaming")
        compose.runOnIdle { vm.openSwitch() }
        waitUntil { vm.switch.value != null }
        check("Switch recording")
        compose.runOnIdle { vm.switchTo(vm.switch.value!!.options[1].recording.id) }
        waitUntil { vm.switch.value?.chooser != null }
        check("Where should it start?")
        compose.runOnIdle { vm.choose(StartAt.Part(2)) }
        waitUntil { vm.switch.value == null }
        check("The player after the switch")
    }
}
