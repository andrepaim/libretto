package io.github.andrepaim.libretto.ui.search

import io.github.andrepaim.libretto.fake.FakeCatalog
import io.github.andrepaim.libretto.library.Filters
import io.github.andrepaim.libretto.library.LengthBucket
import io.github.andrepaim.libretto.library.Refresh
import io.github.andrepaim.libretto.library.RefreshProblem
import io.github.andrepaim.libretto.library.SearchQuery
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Search as its view model sees it: a field, chips and a sheet; results that arrive without blocking; the empty and no-result states. */
@OptIn(ExperimentalCoroutinesApi::class)
class SearchViewModelTest {
    @After fun tearDown() = Dispatchers.resetMain()

    private class Rig(scope: TestScope) {
        val catalog = FakeCatalog(scope.backgroundScope, searchDelayMs = 500, refreshMs = 1_000)
        val vm = SearchViewModel(catalog)
        val ui get() = vm.state.value
    }

    private fun TestScope.rig(): Rig {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        return Rig(this)
    }

    private fun TestScope.settle(ms: Long = 10_000) {
        advanceTimeBy(ms)
        runCurrent()
    }

    @Test fun beforeAnythingIsTypedTheScreenSaysWhatSearchDoes() = runTest {
        val r = rig()
        settle()
        assertEquals(Results.Empty, r.ui.results)
        assertTrue(r.catalog.searches.isEmpty())
    }

    @Test fun resultsArriveAfterTheSearchAndTheScreenSaysItIsSearching() = runTest {
        val r = rig()
        r.vm.setText("dostoevsky")
        settle(SearchViewModel.DEBOUNCE_MS + 100)
        assertTrue(r.ui.results is Results.Searching)
        assertEquals("dostoevsky", r.ui.text)
        settle()
        val found = r.ui.results as Results.Found
        assertTrue(found.works.any { it.id == "w-karamazov" })
        assertTrue(found.works.size >= 5)
    }

    @Test fun typingOnCancelsTheSearchBeforeIt() = runTest {
        val r = rig()
        r.vm.setText("dos")
        settle(SearchViewModel.DEBOUNCE_MS + 100)
        r.vm.setText("dostoevsky white")
        settle()
        assertEquals(listOf("White Nights"), (r.ui.results as Results.Found).works.map { it.title })
    }

    @Test fun nothingFoundIsItsOwnState() = runTest {
        val r = rig()
        r.vm.setText("espronceda")
        settle()
        assertEquals(Results.NoResult, r.ui.results)
        r.vm.clear()
        settle()
        assertEquals("", r.ui.text)
        assertEquals(Results.Empty, r.ui.results)
    }

    @Test fun theChipsAreAQuickChoiceOfTheFilters() = runTest {
        val r = rig()
        r.vm.setText("dostoevsky")
        settle()
        assertEquals(listOf(QuickChip.Language("en", "English"), QuickChip.ReadAlong, QuickChip.Short), r.ui.chips.map { it.chip })
        r.vm.toggle(QuickChip.Short)
        settle()
        assertEquals(LengthBucket.UNDER_2_H, r.ui.filters.length)
        assertTrue(r.ui.chips.first { it.chip == QuickChip.Short }.on)
        assertEquals(setOf("The Crocodile", "White Nights"), (r.ui.results as Results.Found).works.map { it.title }.toSet())
        r.vm.toggle(QuickChip.Short)
        settle()
        assertEquals(null, r.ui.filters.length)
    }

    @Test fun theSheetCountsWhatItsFiltersWouldShowBeforeTheyAreApplied() = runTest {
        val r = rig()
        r.vm.setText("dostoevsky")
        settle()
        r.vm.openSheet()
        runCurrent()
        assertEquals(Filters(), r.ui.sheet!!.pending)
        r.vm.setPending(Filters(language = "en", length = LengthBucket.UNDER_2_H))
        settle()
        assertEquals(2, r.ui.sheet!!.count)
        assertEquals("not applied yet", Filters(), r.ui.filters)
        r.vm.applySheet()
        settle()
        assertEquals(null, r.ui.sheet)
        assertEquals(Filters(language = "en", length = LengthBucket.UNDER_2_H), r.ui.filters)
        assertEquals(2, (r.ui.results as Results.Found).works.size)
    }

    @Test fun aShelfsSeeAllOpensTheSearchItStandsFor() = runTest {
        val r = rig()
        r.vm.show(SearchQuery(everything = true))
        settle()
        assertEquals(FakeCatalog.WORKS.size, (r.ui.results as Results.Found).works.size)
        r.vm.show(SearchQuery(filters = Filters(readAlongOnly = true)))
        settle()
        assertTrue((r.ui.results as Results.Found).works.all { it.offers.readAlong })
        // Typing starts a new search over everything.
        r.vm.setText("alice")
        settle()
        assertTrue((r.ui.results as Results.Found).works.all { it.offers.readAlong })
    }

    @Test fun theCatalogsStateIsShownAndAFailedRefreshChangesNothing() = runTest {
        val r = rig()
        settle()
        r.catalog.script.refreshFails = RefreshProblem.NO_NETWORK
        r.vm.refreshCatalog()
        settle(100)
        assertEquals(Refresh.Refreshing, r.ui.catalog.refresh)
        settle()
        assertEquals(Refresh.Failed(RefreshProblem.NO_NETWORK), r.ui.catalog.refresh)
    }
}
