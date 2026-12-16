package io.github.andrepaim.libretto.fake

import io.github.andrepaim.libretto.library.CatalogSource
import io.github.andrepaim.libretto.library.Filters
import io.github.andrepaim.libretto.library.Label
import io.github.andrepaim.libretto.library.LengthBucket
import io.github.andrepaim.libretto.library.Refresh
import io.github.andrepaim.libretto.library.RefreshProblem
import io.github.andrepaim.libretto.library.SearchQuery
import io.github.andrepaim.libretto.library.ShelfKind
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The made-up catalog the screens are built against: every state they must show is in it. */
@OptIn(ExperimentalCoroutinesApi::class)
class FakeCatalogTest {
    @Test fun itHoldsAFewDozenWorksWithEveryLabel() = runTest {
        val catalog = FakeCatalog(backgroundScope, searchDelayMs = 0)
        assertTrue(FakeCatalog.WORKS.size >= 24)
        val labels = FakeCatalog.WORKS.flatMap { w -> w.recordings.flatMap { it.offers.labels } }.toSet()
        assertEquals(Label.entries.toSet(), labels)
        assertTrue("a work with several recordings", FakeCatalog.WORKS.any { it.recordings.size >= 3 })
        assertTrue("a recording with several readers", FakeCatalog.WORKS.any { w -> w.recordings.any { it.readers.size > 1 } })
        assertEquals(FakeCatalog.WORKS.size, catalog.state.value.works)
    }

    @Test fun searchMatchesTitleAuthorAndDescriptionWithoutCaseOrAccents() = runTest {
        val catalog = FakeCatalog(backgroundScope, searchDelayMs = 0)
        val byAuthor = catalog.search(SearchQuery("dostoevsky")).map { it.title }
        assertTrue(byAuthor.containsAll(listOf("The Crocodile", "Notes from Underground", "White Nights")))
        assertEquals(listOf("Dom Casmurro"), catalog.search(SearchQuery("CASMURRO")).map { it.title })
        // Accents count for nothing, either way round.
        assertTrue(catalog.search(SearchQuery("miserables")).any { it.title == "Les Misérables" })
        assertTrue(catalog.search(SearchQuery("brás cubas")).any { it.title.contains("Bras Cubas") || it.title.contains("Brás Cubas") })
        assertTrue(catalog.search(SearchQuery("ESPRONCEDA")).isEmpty())
        assertTrue(catalog.search(SearchQuery("swallowed whole")).any { it.title == "The Crocodile" })
    }

    @Test fun resultsRankByListening() = runTest {
        val catalog = FakeCatalog(backgroundScope, searchDelayMs = 0)
        val results = catalog.search(SearchQuery("dostoevsky"))
        val listened = results.map { r -> FakeCatalog.WORKS.first { it.id == r.id }.downloads }
        assertEquals(listened.sortedDescending(), listened)
    }

    @Test fun filtersNarrowTheResults() = runTest {
        val catalog = FakeCatalog(backgroundScope, searchDelayMs = 0)
        val english = catalog.search(SearchQuery("", Filters(language = "en")))
        assertTrue(english.isNotEmpty() && english.all { it.language == "en" })
        val short = catalog.search(SearchQuery("dostoevsky", Filters(length = LengthBucket.UNDER_2_H)))
        assertTrue(short.isNotEmpty() && short.all { it.shortestMs < 2 * 3_600_000L })
        val ready = catalog.search(SearchQuery("", Filters(readAlongOnly = true)))
        assertTrue(ready.isNotEmpty() && ready.all { it.offers.readAlong })
        val transcripts = catalog.search(SearchQuery("", Filters(transcriptOnly = true)))
        assertTrue(transcripts.isNotEmpty() && transcripts.all { s -> FakeCatalog.WORKS.first { it.id == s.id }.recordings.any { it.offers.transcript } })
        val gothic = catalog.search(SearchQuery("", Filters(genre = "Gothic")))
        assertTrue(gothic.any { it.title == "Frankenstein" })
        assertTrue(catalog.search(SearchQuery("")).isEmpty())
        assertEquals(FakeCatalog.WORKS.size, catalog.search(SearchQuery(everything = true)).size)
    }

    @Test fun theChoicesAreWhatTheCatalogHas() = runTest {
        val catalog = FakeCatalog(backgroundScope, searchDelayMs = 0)
        val choices = catalog.choices.value
        assertEquals("en", choices.languages.first().code)
        assertTrue(choices.languages.map { it.name }.containsAll(listOf("English", "German", "Spanish", "French", "Portuguese")))
        assertTrue(choices.genres.containsAll(listOf("Satire", "Novel", "Short stories", "Gothic", "Children")))
        assertTrue(choices.transcripts)
    }

    @Test fun homeHasTheShelvesOfThePlanInItsOrder() = runTest {
        val catalog = FakeCatalog(backgroundScope, searchDelayMs = 0)
        val kinds = catalog.shelves.value.map { it.kind }.distinct()
        assertEquals(ShelfKind.entries, kinds)
        val available = catalog.shelves.value.single { it.kind == ShelfKind.DOWNLOADABLE }
        assertEquals(listOf("w-frankenstein"), catalog.search(available.seeAll).map { it.id })
        val short = catalog.shelves.value.first { it.kind == ShelfKind.SHORT_READS }
        assertTrue(short.works.all { it.shortestMs < 2 * 3_600_000L })
        val ready = catalog.shelves.value.first { it.kind == ShelfKind.READ_ALONG_READY }
        assertTrue(ready.works.all { it.offers.readAlong })
        assertTrue(catalog.search(ready.seeAll).map { it.id }.containsAll(ready.works.map { it.id }))
    }

    @Test fun aWorkHasItsRecordingsMostListenedFirst() = runTest {
        val catalog = FakeCatalog(backgroundScope, searchDelayMs = 0)
        val frankenstein = catalog.work(catalog.search(SearchQuery("frankenstein")).first().id)
        assertNotNull(frankenstein)
        frankenstein!!
        assertEquals(3, frankenstein.recordings.size)
        assertTrue(frankenstein.recordings.first().mostListened)
        assertEquals(1, frankenstein.recordings.count { it.mostListened })
        assertTrue(frankenstein.recordings.all { it.partTitles.size == it.partCount && it.partDurationsMs.sum() == it.durationMs })
    }

    @Test fun refreshSwitchesToAFullCatalogOrFailsAndChangesNothing() = runTest {
        val catalog = FakeCatalog(backgroundScope, searchDelayMs = 0, refreshMs = 100)
        assertEquals(CatalogSource.Bundled, catalog.state.value.source)
        catalog.script.refreshFails = RefreshProblem.NO_NETWORK
        catalog.refresh()
        assertEquals(Refresh.Refreshing, catalog.state.value.refresh)
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(Refresh.Failed(RefreshProblem.NO_NETWORK), catalog.state.value.refresh)
        assertEquals(CatalogSource.Bundled, catalog.state.value.source)
        catalog.script.refreshFails = null
        catalog.refresh()
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(Refresh.Idle, catalog.state.value.refresh)
        assertFalse(catalog.state.value.source == CatalogSource.Bundled)
    }
}
