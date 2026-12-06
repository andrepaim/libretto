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

    @Test fun aListCutAtTheSearchLimitIsCountedInFull() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val fake = FakeCatalog(backgroundScope, searchDelayMs = 0)
        // A catalog that lists at most two works of a search, as the phone's lists at most 200.
        val catalog = object : io.github.andrepaim.libretto.library.Catalog by fake {
            override val searchLimit = 2
            override suspend fun search(query: SearchQuery) = fake.search(query).take(2)
            override suspend fun count(query: SearchQuery) = fake.search(query).size
        }
        val vm = SearchViewModel(catalog)
        vm.setText("dostoevsky")
        settle()
        val found = vm.state.value.results as Results.Found
        assertEquals(2, found.works.size)
        assertEquals("the count is of every work found", fake.search(SearchQuery("dostoevsky")).size, found.total)
    }

    @Test fun typingOnCancelsTheSearchBeforeIt() = runTest {
        val r = rig()
        r.vm.setText("dos")
        settle(SearchViewModel.DEBOUNCE_MS + 100)
        r.vm.setText("dostoevsky white")
        settle()
        assertEquals(listOf("White Nights"), (r.ui.results as Results.Found).works.map { it.title })
    }

    @Test fun whenTheCatalogChangesOverTheSearchRunsAgainAndTheQueryStays() = runTest {
        val r = rig()
        r.vm.setText("dostoevsky")
        settle()
        assertTrue(r.ui.results is Results.Found)
        val before = r.catalog.searches.size
        r.catalog.refresh()
        settle()
        assertEquals("dostoevsky", r.ui.text)
        assertEquals("searched again in the new catalog", before + 1, r.catalog.searches.size)
        assertEquals(SearchQuery("dostoevsky"), r.catalog.searches.last())
        assertTrue(r.ui.results is Results.Found)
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

    @Test fun withNoAddressToRefreshFromTheLineOffersNoRefreshAndSaysWhatHappensInstead() {
        fun note(refresh: Refresh, refreshable: Boolean) = catalogNote(io.github.andrepaim.libretto.library.CatalogState(io.github.andrepaim.libretto.library.CatalogSource.Bundled, 3, 3, refresh, refreshable))
        val idle = note(Refresh.Idle, refreshable = false)
        assertEquals(io.github.andrepaim.libretto.R.string.catalog_comes_with_app, idle.text)
        assertEquals(null, idle.action)
        val takingIn = note(Refresh.Refreshing, refreshable = false)
        assertEquals(io.github.andrepaim.libretto.R.string.catalog_taking_in, takingIn.text)
        assertEquals(null, takingIn.action)
        val failed = note(Refresh.Failed(RefreshProblem.SERVICE), refreshable = false)
        assertEquals(io.github.andrepaim.libretto.R.string.catalog_take_in_failed, failed.text)
        assertEquals(null, failed.action)
        assertTrue(failed.error)
        // #2: the catalog kept on the phone was found damaged: the small one that came with the app is in use.
        val damaged = note(Refresh.Failed(RefreshProblem.DAMAGED), refreshable = false)
        assertEquals(io.github.andrepaim.libretto.R.string.catalog_kept_damaged, damaged.text)
        assertEquals(null, damaged.action)
        assertEquals(io.github.andrepaim.libretto.R.string.try_again, note(Refresh.Failed(RefreshProblem.DAMAGED), refreshable = true).action)
        // A full catalog still in use, and a damaged download: the refresh failed and nothing changed.
        val full = catalogNote(io.github.andrepaim.libretto.library.CatalogState(io.github.andrepaim.libretto.library.CatalogSource.Full("2026-11-30"), 3, 3, Refresh.Failed(RefreshProblem.DAMAGED), true))
        assertEquals(io.github.andrepaim.libretto.R.string.catalog_failed, full.text)
        // With an address, Refresh and Try again are offered.
        assertEquals(io.github.andrepaim.libretto.R.string.catalog_refresh, note(Refresh.Idle, refreshable = true).action)
        assertEquals(io.github.andrepaim.libretto.R.string.try_again, note(Refresh.Failed(RefreshProblem.SERVICE), refreshable = true).action)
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
