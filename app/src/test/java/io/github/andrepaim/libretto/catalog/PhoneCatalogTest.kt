package io.github.andrepaim.libretto.catalog

import io.github.andrepaim.libretto.library.CatalogSource
import io.github.andrepaim.libretto.library.Filters
import io.github.andrepaim.libretto.library.Label
import io.github.andrepaim.libretto.library.LengthBucket
import io.github.andrepaim.libretto.library.Refresh
import io.github.andrepaim.libretto.library.RefreshProblem
import io.github.andrepaim.libretto.library.SearchQuery
import io.github.andrepaim.libretto.library.ShelfKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import libretto.core.catalog.Catalog as CoreCatalog
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The screens' catalog over the phone's own catalog, with the shared made-up catalog of testdata/catalog/. */
class PhoneCatalogTest {
    @get:Rule val tmp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After fun stop() = scope.cancel()

    private val catalogs = MutableStateFlow<CoreCatalog?>(null)
    private val status = MutableStateFlow<CatalogStatus>(CatalogStatus.Ready)

    /** Recording 1 has a prepared edition in the catalog; [onPhone] says which are on this phone. */
    private fun phone(bytes: ByteArray? = CatalogFiles.full, onPhone: Set<String> = setOf("1"), archive: String = "https://archive.org/download/"): PhoneCatalog {
        catalogs.value = bytes?.let { CatalogFiles.open(it, tmp.root) }
        return PhoneCatalog(catalogs, status, scope, prepared = { onPhone }, archive = archive, io = Dispatchers.IO)
    }

    @Test fun aDownloadedEditionJoinsTheBundledOneEvenWhenCatalogSaysAudioOnly() = runBlocking {
        catalogs.value = CatalogFiles.open(CatalogFiles.full, tmp.root)
        val local = MutableStateFlow(emptySet<String>())
        val offers = MutableStateFlow(mapOf("2" to io.github.andrepaim.libretto.data.PackOffer("2", 100, "a".repeat(64))))
        val c = PhoneCatalog(catalogs, status, scope, prepared = { setOf("1") }, downloaded = local, offers = offers)
        val pending = SearchQuery(filters = Filters(downloadable = true))
        assertEquals(listOf("work:2"), c.search(pending).map { it.id })
        assertEquals(listOf("2"), c.search(pending).single().availableIds)
        assertEquals(listOf("2"), c.workOf("2")!!.summary.availableIds)
        assertFalse(c.recording("2")!!.prepared)
        val q = SearchQuery(filters = Filters(readAlongOnly = true))
        assertEquals(1, c.count(q))
        local.value = setOf("2")
        withTimeout(5000) { c.shelves.first { shelves -> shelves.any { it.kind == ShelfKind.READ_ALONG_READY && it.works.size == 2 } } }
        assertEquals(2, c.count(q))
        assertEquals(0, c.count(pending))
        assertTrue(c.recording("2")!!.prepared)
        assertTrue(c.workOf("2")!!.recordings.single().offers.readAlong)
    }

    @Test fun aNameIsFoundWithOrWithoutItsAccentAndResultsAreWorks() = runBlocking {
        val c = phone()
        val found = c.search(SearchQuery("ivan"))
        assertEquals(listOf("work:2", "work:3", "work:4", "work:5"), found.map { it.id })
        assertEquals(found, c.search(SearchQuery("Iván")))
        val w = found.first()
        assertEquals("The Crocodile Tale", w.title)
        assertEquals("Iván Novelist", w.author)
        assertEquals("Novelist", w.authorShort)
        assertEquals("English", w.language)
        assertEquals(listOf(Label.AUDIO_ONLY), w.offers.labels)
        assertEquals(5_400_000L, w.shortestMs)
    }

    @Test fun severalRecordingsOfOneWorkMakeOneResultPlacedByItsBestRankedRecording() = runBlocking {
        val c = phone()
        val garden = c.search(SearchQuery("garden"))
        assertEquals(1, garden.size)
        assertEquals("work:1", garden.single().id)
        assertEquals(2, garden.single().recordingCount)
        // Only recording 7 is short; the work is still the same work, placed by 7's rank.
        val short = c.search(SearchQuery(filters = Filters(length = LengthBucket.UNDER_2_H)))
        assertEquals(listOf("work:6", "work:2", "work:1", "work:3", "work:4", "work:9", "work:5"), short.map { it.id })
        assertEquals(7, c.count(SearchQuery(everything = true)))
        assertEquals(1, c.count(SearchQuery("garden")))
    }

    @Test fun theWorkPageListsItsRecordingsByListeningAndReadAlongOnlyWhereTheEditionIsOnThePhone() = runBlocking {
        val c = phone()
        val w = c.work("work:1")!!
        assertEquals(listOf("1", "7"), w.recordings.map { it.id })
        assertTrue(w.recordings[0].mostListened)
        assertFalse(w.recordings[1].mostListened)
        assertEquals(listOf(Label.READ_ALONG_READY), w.recordings[0].offers.labels)
        assertEquals(listOf(Label.AUDIO_ONLY), w.recordings[1].offers.labels)
        assertEquals(3, w.recordings[0].partCount)
        assertEquals(1_040_000L, w.recordings[0].sizeBytes)
        assertEquals(listOf(2_400_000L, 2_400_000L, 2_400_000L), w.recordings[0].partDurationsMs)
        assertEquals("A girl finds a garden & a key.\n(Summary by a reader)", w.description)
        assertEquals(w, c.workOf("7"))
        assertEquals("Iván Novelist · translated by Tess Translator", c.work("work:2")!!.byLine)
        assertEquals(listOf("Reader 11", "Reader 12"), c.work("work:2")!!.recordings.single().readers)
        assertNull(c.work("work:8"))
        assertNull(c.work("w-crocodile"))
        assertNull(c.workOf("8"))
    }

    @Test fun aRecordingIsDescribedForTheShelfWithItsAddresses() = runBlocking {
        val c = phone()
        val nine = c.recording("9")!!
        assertEquals("Sea Songs", nine.title)
        assertEquals(listOf("Paula Poet"), nine.authors)
        assertEquals(listOf("Reader 19"), nine.readers)
        assertEquals("English", nine.language)
        assertFalse(nine.prepared)
        assertEquals("https://archive.org/download/item9_librivox/file_01_64kb.mp3", nine.parts[0].url)
        // Another item's file: LibriVox's address as it gives it, named on the phone by its last segment.
        assertEquals("https://www.archive.org/download/item9b_librivox/poem, part 2_64kb.mp3", nine.parts[1].url)
        assertEquals("poem, part 2_64kb.mp3", nine.parts[1].name)
        assertEquals(95_000L, nine.parts[0].durationMs)
        assertNull(nine.parts[0].sizeBytes)
        assertNull(nine.parts[0].sha1)

        val one = c.recording("1")!!
        assertTrue(one.prepared)
        assertEquals(480_000L, one.parts[0].sizeBytes)
        assertEquals("1111111111111111111111111111111111111111", one.parts[0].sha1)
        assertNull(c.recording("8"))

        val local = phone(archive = "http://127.0.0.1:5000/dl/").recording("2")!!
        assertEquals("http://127.0.0.1:5000/dl/item2_librivox/file_01_64kb.mp3", local.parts[0].url)
    }

    @Test fun aRecordingPreparedElsewhereButNotOnThisPhoneIsAudioOnly() = runBlocking {
        val c = phone(onPhone = emptySet())
        assertFalse(c.recording("1")!!.prepared)
        assertEquals(listOf(Label.AUDIO_ONLY), c.work("work:1")!!.recordings[0].offers.labels)
        assertEquals(listOf(Label.AUDIO_ONLY), c.search(SearchQuery("garden")).single().offers.labels)
        assertEquals(emptyList<String>(), c.search(SearchQuery(filters = Filters(readAlongOnly = true))).map { it.id })
        val shelves = withTimeout(5_000) { c.shelves.first { it.isNotEmpty() } }
        assertTrue(shelves.none { it.kind == ShelfKind.READ_ALONG_READY })
        assertFalse(withTimeout(5_000) { c.choices.first { it.languages.isNotEmpty() } }.readAlong)
    }

    @Test fun theHomeShelvesFollowTheirRule() = runBlocking {
        val c = phone()
        val shelves = withTimeout(5_000) { c.shelves.first { it.isNotEmpty() } }
        assertEquals(
            listOf(
                ShelfKind.READ_ALONG_READY to null, ShelfKind.SHORT_READS to null, ShelfKind.POPULAR to null,
                // Authors with three works or more, by their best-ranked recording: only one here.
                ShelfKind.AUTHOR to "Iván Novelist",
                // The two genres with the most works.
                ShelfKind.GENRE to "Satire", ShelfKind.GENRE to "Poetry",
                // The languages with the most works after the first, which Popular already shows.
                ShelfKind.LANGUAGE to "Russian",
            ),
            shelves.map { it.kind to it.name },
        )
        assertEquals(listOf("work:1"), shelves[0].works.map { it.id })
        assertEquals(SearchQuery(filters = Filters(readAlongOnly = true)), shelves[0].seeAll)
        assertEquals(listOf("work:6", "work:2", "work:1", "work:3", "work:4", "work:9", "work:5"), shelves[2].works.map { it.id })
        assertEquals(SearchQuery(everything = true), shelves[2].seeAll)
        assertEquals(listOf("work:2", "work:3", "work:4", "work:5"), shelves[3].works.map { it.id })
        assertEquals(SearchQuery(filters = Filters(genre = "Satire")), shelves[4].seeAll)
        assertEquals(SearchQuery(filters = Filters(language = "Russian")), shelves[6].seeAll)
        val choices = c.choices.value
        assertEquals(listOf("English", "Russian"), choices.languages.map { it.code })
        assertTrue(choices.readAlong)
        assertFalse(choices.transcripts)
    }

    @Test fun theStateSaysWhichCatalogItIsAndThatNothingRefreshesIt() = runBlocking {
        val c = phone(CatalogFiles.prepared)
        val small = withTimeout(5_000) { c.state.first { it.works > 0 } }
        assertEquals(CatalogSource.Bundled, small.source)
        assertFalse(small.refreshable)
        assertEquals(Refresh.Idle, small.refresh)

        status.value = CatalogStatus.TakingIn
        assertEquals(Refresh.Refreshing, withTimeout(5_000) { c.state.first { it.refresh != Refresh.Idle } }.refresh)
        catalogs.value = CatalogFiles.open(CatalogFiles.full, tmp.root)
        status.value = CatalogStatus.Ready
        val full = withTimeout(5_000) { c.state.first { it.source is CatalogSource.Full && it.refresh == Refresh.Idle } }
        assertEquals(CatalogSource.Full("2026-11-30"), full.source)
        assertEquals(7, full.works)
        assertEquals(8, full.recordings)

        status.value = CatalogStatus.Failed("The catalog was refused: damaged")
        assertEquals(Refresh.Failed(RefreshProblem.DAMAGED), withTimeout(5_000) { c.state.first { it.refresh is Refresh.Failed } }.refresh)
        assertEquals(CatalogSource.Full("2026-11-30"), c.state.value.source)
    }

    @Test fun aRecordingIsNoLongerListedOnlyWhenTheCatalogOfEveryRecordingLacksIt() = runBlocking {
        val c = phone()
        assertTrue(c.listed("1"))
        assertFalse(c.listed("8"))
        val small = phone(CatalogFiles.prepared)
        // The small catalog lists only the prepared recordings: absence from it says nothing.
        assertTrue(small.listed("8"))
        assertTrue(phone(null).listed("8"))
    }

    @Test fun aWorksCoverIsTheCoverOfItsLeadingRecordingAsHomeAndThePlayerDrawIt() = runBlocking {
        val c = phone()
        // Home's Continue card and the player colour a cover by the recording's LibriVox id.
        assertEquals("2", c.search(SearchQuery("ivan")).first().coverKey)
        assertEquals("2", c.work("work:2")!!.summary.coverKey)
    }

    @Test fun whetherARecordingIsListedIsAnsweredOnlyOnceTheKeptCatalogHasBeenOpened() = runBlocking {
        // The first moments of a launch: the kept catalog is not open yet, so nothing can be told.
        status.value = CatalogStatus.Starting
        val opened = CatalogFiles.open(CatalogFiles.full, tmp.root)
        val c = phone(null)
        val answer = scope.async { c.listed("8") }
        delay(200)
        assertFalse("no answer before the catalog is open", answer.isCompleted)
        catalogs.value = opened
        status.value = CatalogStatus.Ready
        assertFalse(withTimeout(5_000) { answer.await() })
    }

    @Test fun withNoCatalogNothingIsFoundAndNothingWaits() = runBlocking {
        val c = phone(null)
        assertEquals(emptyList<Any>(), c.search(SearchQuery("ivan")))
        assertNull(c.work("work:1"))
        assertNull(c.recording("1"))
        assertEquals(CatalogSource.None, c.state.value.source)
        assertEquals(0, c.state.value.works)
        assertEquals(emptyList<Any>(), c.shelves.value)
    }

    @Test fun aCatalogDamagedOnThePhoneAnswersAsNoCatalogAndSaysSoInsteadOfFailing() = runBlocking {
        // Issue #2 (core): a damaged store throws CompactCatalog.DamagedException as it is read.
        val real = CatalogFiles.open(CatalogFiles.full, tmp.root)
        fun damaged(): Nothing = throw libretto.core.catalog.CompactCatalog.DamagedException("a section points outside the file")
        val broken = object : CoreCatalog by real {
            override fun search(query: String, filter: libretto.core.catalog.CatalogFilter, limit: Int) = damaged()
            override fun work(recordingId: Int) = damaged()
            override fun recording(id: Int) = damaged()
            override fun contains(id: Int) = damaged()
            override fun languages() = damaged()
            override fun genres() = damaged()
            override fun authors(limit: Int) = damaged()
        }
        val told = java.util.Collections.synchronizedList(mutableListOf<CoreCatalog>())
        catalogs.value = broken
        val c = PhoneCatalog(catalogs, status, scope, prepared = { setOf("1") }, io = Dispatchers.IO, damaged = { cat, _ -> told += cat })
        assertEquals(emptyList<Any>(), c.search(SearchQuery("ivan")))
        assertEquals(0, c.count(SearchQuery("ivan")))
        assertNull(c.work("work:2"))
        assertNull(c.recording("2"))
        assertTrue(c.listed("2"))
        withTimeout(5_000) { while (told.size < 6) delay(10) }
        assertTrue(told.all { it === broken })
    }
}
