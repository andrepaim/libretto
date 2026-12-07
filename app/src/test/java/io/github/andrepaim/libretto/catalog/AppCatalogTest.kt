package io.github.andrepaim.libretto.catalog

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import libretto.core.catalog.BundledStore
import libretto.core.catalog.CatalogKeeper
import libretto.core.catalog.CatalogReadResult
import libretto.core.catalog.Selection
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.zip.GZIPOutputStream

/** The app's catalog: the bundled catalogs taken in on first launch, and a refresh from an address. */
@OptIn(ExperimentalCoroutinesApi::class)
class AppCatalogTest {
    @get:Rule val tmp = TemporaryFolder()
    private val server = MockWebServer()

    private val fixtures = File(System.getProperty("libretto.repoRoot") ?: error("libretto.repoRoot is not set"), "testdata/catalog")
    private val full = File(fixtures, "one-file/catalog.json").readBytes()
    private val prepared = File(fixtures, "prepared/catalog.json").readBytes()

    @Before fun start() = server.start()

    @After fun stop() = server.shutdown()

    private class Assets(val files: Map<String, ByteArray>) : BundledCatalogs {
        val opened = ArrayList<String>()
        override fun open(name: String): InputStream? = files[name]?.also { opened += name }?.inputStream()
    }

    private fun keeper() = CatalogKeeper(File(tmp.root, "catalog"))

    private val reported = ArrayList<String>()

    private fun TestScope.app(assets: BundledCatalogs, keeper: CatalogKeeper = keeper()): AppCatalog {
        val d = StandardTestDispatcher(testScheduler)
        return AppCatalog(keeper, assets, this, d, d, report = { reported += it })
    }

    private fun newer(bytes: ByteArray, date: String = "2027-01-15") =
        String(bytes).replace("\"catalog_date\":\"2026-11-30\"", "\"catalog_date\":\"$date\"").toByteArray()

    @Test fun theFirstLaunchTakesInTheSmallCatalogThenTheCatalogOfEveryRecording() = runTest {
        val app = app(Assets(mapOf(BundledCatalogs.PREPARED to prepared, BundledCatalogs.ALL to full)))
        assertNull(app.catalog.value)
        app.start()
        advanceUntilIdle()
        assertEquals(Selection.ALL, app.catalog.value!!.header.selection)
        assertEquals(CatalogStatus.Ready, app.status.value)
    }

    @Test fun withOnlyTheSmallCatalogTheBuildShowsTheBooksItHas() = runTest {
        val app = app(Assets(mapOf(BundledCatalogs.PREPARED to prepared)))
        app.start()
        advanceUntilIdle()
        assertEquals(Selection.PREPARED, app.catalog.value!!.header.selection)
        assertTrue(1 in app.catalog.value!!)
    }

    @Test fun aLaterLaunchOpensTheCatalogItKeptAndDoesNotReadTheBundleAgain() = runTest {
        val keeper = keeper()
        app(Assets(mapOf(BundledCatalogs.PREPARED to prepared, BundledCatalogs.ALL to full)), keeper).apply { start() }
        advanceUntilIdle()
        val assets = Assets(mapOf(BundledCatalogs.PREPARED to prepared, BundledCatalogs.ALL to full))
        val again = app(assets, keeper)
        again.start()
        advanceUntilIdle()
        assertEquals(Selection.ALL, again.catalog.value!!.header.selection)
        // the large catalog is opened once, to peek at its header and hash it; it is not parsed again
        assertEquals(listOf(BundledCatalogs.ALL), assets.opened)
    }

    @Test fun withoutAnyBundledCatalogThereIsNone() = runTest {
        val app = app(Assets(emptyMap()))
        app.start()
        advanceUntilIdle()
        assertNull(app.catalog.value)
        assertEquals(CatalogStatus.Ready, app.status.value)
    }

    @Test fun aDamagedBundledCatalogLeavesTheSmallOneInUse() = runTest {
        val app = app(Assets(mapOf(BundledCatalogs.PREPARED to prepared, BundledCatalogs.ALL to full.copyOf(full.size / 2))))
        app.start()
        advanceUntilIdle()
        assertEquals(Selection.PREPARED, app.catalog.value!!.header.selection)
        assertTrue(app.status.value is CatalogStatus.Failed)
    }

    // --- the store made by the build -----------------------------------------------------------

    /** The store and manifest the build makes from [catalog]. */
    private fun store(catalog: ByteArray): Map<String, ByteArray> {
        val dir = tmp.newFolder()
        val store = File(dir, "all.lbcat")
        val manifest = File(dir, "all.lbcat.json")
        check(BundledStore.make(catalog.inputStream(), store, manifest) is CatalogReadResult.Read)
        return mapOf(BundledCatalogs.STORE to store.readBytes(), BundledCatalogs.STORE_MANIFEST to manifest.readBytes())
    }

    @Test fun theFirstLaunchTakesInTheStoreTheBuildMade() = runTest {
        val assets = Assets(mapOf(BundledCatalogs.PREPARED to prepared) + store(full))
        val app = app(assets)
        app.start()
        advanceUntilIdle()
        assertEquals(Selection.ALL, app.catalog.value!!.header.selection)
        assertEquals(CatalogStatus.Ready, app.status.value)
        assertTrue(4 in app.catalog.value!!)
    }

    @Test fun theStoreIsPreferredToTheJsonWhenTheBuildHasBoth() = runTest {
        val assets = Assets(mapOf(BundledCatalogs.ALL to full) + store(full))
        app(assets).apply { start() }
        advanceUntilIdle()
        assertFalse(BundledCatalogs.ALL in assets.opened)
    }

    @Test fun aLaterLaunchReadsOnlyTheStoresManifest() = runTest {
        val keeper = keeper()
        val files = mapOf(BundledCatalogs.PREPARED to prepared) + store(full)
        app(Assets(files), keeper).apply { start() }
        advanceUntilIdle()
        val assets = Assets(files)
        val again = app(assets, keeper)
        again.start()
        advanceUntilIdle()
        assertEquals(Selection.ALL, again.catalog.value!!.header.selection)
        // the manifest is looked for and read; the store itself is not opened
        assertEquals(listOf(BundledCatalogs.STORE_MANIFEST, BundledCatalogs.STORE_MANIFEST), assets.opened.filter { it != BundledCatalogs.PREPARED })
    }

    @Test fun theEndOfEachTakeInIsReportedWithTheCatalogInUse() = runTest {
        app(Assets(mapOf(BundledCatalogs.PREPARED to prepared) + store(full))).start()
        advanceUntilIdle()
        assertEquals(2, reported.size)
        assertTrue(reported[0], reported[0].startsWith("Catalog: the small catalog taken in"))
        assertTrue(reported[1], reported[1].startsWith("Catalog: the store taken in"))
        assertTrue(reported[1], reported[1].contains("in use: all of 2026-11-30"))
    }

    @Test fun aRefusedStoreIsReported() = runTest {
        val made = store(full)
        val cut = made.getValue(BundledCatalogs.STORE).let { it.copyOf(it.size - 1) }
        app(Assets(mapOf(BundledCatalogs.PREPARED to prepared) + made + (BundledCatalogs.STORE to cut))).start()
        advanceUntilIdle()
        assertTrue(reported.last(), reported.last().startsWith("Catalog: the store refused"))
        assertTrue(reported.last(), reported.last().contains("in use: prepared of 2026-11-30"))
    }

    @Test fun aStoreOfAnotherVersionLeavesTheSmallCatalogInUseAndIsNotCopied() = runTest {
        val made = store(full)
        val manifest = String(made.getValue(BundledCatalogs.STORE_MANIFEST)).replace("\"store_version\":1", "\"store_version\":9")
        val assets = Assets(mapOf(BundledCatalogs.PREPARED to prepared) + made + (BundledCatalogs.STORE_MANIFEST to manifest.toByteArray()))
        val app = app(assets)
        app.start()
        advanceUntilIdle()
        assertEquals(Selection.PREPARED, app.catalog.value!!.header.selection)
        assertTrue(app.status.value is CatalogStatus.Failed)
        assertFalse(BundledCatalogs.STORE in assets.opened)
    }

    @Test fun aDamagedStoreLeavesTheSmallCatalogInUse() = runTest {
        val made = store(full)
        val cut = made.getValue(BundledCatalogs.STORE).let { it.copyOf(it.size - 1) }
        val app = app(Assets(mapOf(BundledCatalogs.PREPARED to prepared) + made + (BundledCatalogs.STORE to cut)))
        app.start()
        advanceUntilIdle()
        assertEquals(Selection.PREPARED, app.catalog.value!!.header.selection)
        assertTrue(app.status.value is CatalogStatus.Failed)
    }

    // --- a build carrying a catalog rebuilt from the same copy, with a correction -------------

    /** [bytes] rebuilt from the same copy with a correction that joins recording 9 to work 6: the header is the same. */
    private fun corrected(bytes: ByteArray): ByteArray =
        String(bytes).replace("\"work\":9,", "\"work\":6,").toByteArray().also { check(!it.contentEquals(bytes)) }

    private fun lbcats(keeper: CatalogKeeper) = keeper.dir.list()!!.filter { it.endsWith(".lbcat") }

    /** A phone that has launched a build carrying the store of [catalog]: its keeper. */
    private fun TestScope.launchedWith(catalog: ByteArray): CatalogKeeper {
        val keeper = keeper()
        app(Assets(mapOf(BundledCatalogs.PREPARED to prepared) + store(catalog)), keeper).start()
        advanceUntilIdle()
        assertEquals(Selection.ALL, keeper.installed()!!.selection)
        return keeper
    }

    @Test fun aBuildCarryingACorrectedStoreOfTheSameCopyReplacesTheKeptCatalog() = runTest {
        val keeper = launchedWith(full)
        val old = lbcats(keeper).single()
        val files = mapOf(BundledCatalogs.PREPARED to prepared) + store(corrected(full))
        val app = app(Assets(files), keeper)
        app.start()
        advanceUntilIdle()
        assertEquals(6, app.catalog.value!!.recording(9)!!.work)
        assertEquals(CatalogStatus.Ready, app.status.value)
        assertTrue(reported.last(), reported.last().startsWith("Catalog: the store taken in"))
        assertEquals(1, lbcats(keeper).size)
        assertFalse("the old file is gone", old in lbcats(keeper))

        // the same build launched again copies nothing
        val assets = Assets(files)
        val again = app(assets, keeper)
        again.start()
        advanceUntilIdle()
        assertEquals(6, again.catalog.value!!.recording(9)!!.work)
        assertFalse(BundledCatalogs.STORE in assets.opened)
        assertTrue(reported.last(), reported.last().contains("unchanged (this catalog is already in use)"))
    }

    @Test fun aBuildCarryingAnOlderCatalogChangesNothing() = runTest {
        val keeper = launchedWith(newer(full))
        val before = keeper.dir.list()!!.sorted()
        val assets = Assets(mapOf(BundledCatalogs.PREPARED to prepared) + store(corrected(full)))
        val app = app(assets, keeper)
        app.start()
        advanceUntilIdle()
        assertEquals("2027-01-15", app.catalog.value!!.header.catalogDate)
        assertFalse(BundledCatalogs.STORE in assets.opened)
        assertEquals(before, keeper.dir.list()!!.sorted())
    }

    @Test fun aBuildCarryingOnlyACorrectedSmallCatalogChangesNothing() = runTest {
        val keeper = launchedWith(full)
        val before = keeper.dir.list()!!.sorted()
        val small = String(prepared).replace("\"rank\":3,", "\"rank\":30,").toByteArray()
        val app = app(Assets(mapOf(BundledCatalogs.PREPARED to small, BundledCatalogs.ALL to small)), keeper)
        app.start()
        advanceUntilIdle()
        assertEquals(Selection.ALL, app.catalog.value!!.header.selection)
        assertEquals(before, keeper.dir.list()!!.sorted())
    }

    @Test fun aDamagedCorrectedStoreLeavesTheKeptCatalogInUse() = runTest {
        val keeper = launchedWith(full)
        val before = keeper.dir.list()!!.sorted()
        val made = store(corrected(full))
        val cut = made.getValue(BundledCatalogs.STORE).let { it.copyOf(it.size - 1) }
        val app = app(Assets(mapOf(BundledCatalogs.PREPARED to prepared) + made + (BundledCatalogs.STORE to cut)), keeper)
        app.start()
        advanceUntilIdle()
        assertEquals(9, app.catalog.value!!.recording(9)!!.work)
        assertTrue(app.status.value is CatalogStatus.Failed)
        assertEquals(before, keeper.dir.list()!!.sorted())
    }

    // --- refreshing from an address ------------------------------------------------------------

    private fun refresher(keeper: CatalogKeeper) = CatalogRefresher(OkHttpClient(), keeper, File(tmp.root, "downloads"))

    private fun body(bytes: ByteArray) = Buffer().write(bytes)

    @Test fun aRefreshDownloadsVerifiesAndSwitches() = runTest {
        val keeper = keeper()
        val app = app(Assets(mapOf(BundledCatalogs.ALL to full)), keeper)
        app.start()
        advanceUntilIdle()
        server.enqueue(MockResponse().setBody(body(newer(full))))
        val result = app.refresh(refresher(keeper), server.url("/catalog.json").toString())
        assertTrue("$result", result is RefreshResult.Switched)
        assertEquals("2027-01-15", app.catalog.value!!.header.catalogDate)
        assertFalse(File(tmp.root, "downloads").listFiles().orEmpty().any())
    }

    @Test fun aRefreshTakesInACorrectedCatalogOfTheSameCopyAndNotTheSameOneTwice() = runTest {
        val keeper = launchedWith(full)
        val r = refresher(keeper)
        val url = server.url("/catalog.json.gz").toString()
        val zipped = ByteArrayOutputStream().also { GZIPOutputStream(it).use { z -> z.write(corrected(full)) } }.toByteArray()
        server.enqueue(MockResponse().setBody(body(zipped)))
        assertTrue(r.refresh(url) is RefreshResult.Switched)
        assertEquals(6, keeper.open()!!.recording(9)!!.work)
        val after = keeper.dir.list()!!.sorted()
        server.enqueue(MockResponse().setBody(body(corrected(full))))
        assertTrue(r.refresh(url) is RefreshResult.Unchanged)
        assertEquals(after, keeper.dir.list()!!.sorted())
    }

    @Test fun aGzippedCatalogIsTakenInToo() = runTest {
        val keeper = keeper()
        val zipped = ByteArrayOutputStream().also { GZIPOutputStream(it).use { z -> z.write(newer(full)) } }.toByteArray()
        server.enqueue(MockResponse().setBody(body(zipped)))
        val result = refresher(keeper).refresh(server.url("/catalog.json.gz").toString())
        assertTrue("$result", result is RefreshResult.Switched)
        assertEquals("2027-01-15", keeper.installed()!!.catalogDate)
    }

    @Test fun aFailedRefreshChangesNothing() = runTest {
        val keeper = keeper()
        val app = app(Assets(mapOf(BundledCatalogs.ALL to full)), keeper)
        app.start()
        advanceUntilIdle()
        val before = app.catalog.value
        val r = refresher(keeper)
        val url = server.url("/catalog.json").toString()

        server.enqueue(MockResponse().setResponseCode(404))
        assertTrue(app.refresh(r, url) is RefreshResult.Failed)
        server.enqueue(MockResponse().setResponseCode(503))
        assertTrue(app.refresh(r, url) is RefreshResult.Failed)
        val damaged = newer(full)
        server.enqueue(MockResponse().setBody(body(damaged.copyOf(damaged.size - 40))))
        assertTrue(app.refresh(r, url) is RefreshResult.Refused)
        server.enqueue(MockResponse().setBody(body(String(newer(full)).replaceFirst("\"format\":1", "\"format\":2").toByteArray())))
        assertTrue(app.refresh(r, url) is RefreshResult.Refused)
        // the body stops half-way: the connection is cut
        server.enqueue(MockResponse().setBody(body(newer(full))).setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
        assertTrue(app.refresh(r, url) is RefreshResult.Failed)
        server.enqueue(MockResponse().setBody(body(full)))
        assertTrue(app.refresh(r, url) is RefreshResult.Unchanged)
        // a corrected catalog of the same copy, cut short
        val fixed = corrected(full)
        server.enqueue(MockResponse().setBody(body(fixed.copyOf(fixed.size - 40))))
        assertTrue(app.refresh(r, url) is RefreshResult.Refused)

        assertTrue(app.catalog.value === before)
        assertEquals("2026-11-30", keeper.installed()!!.catalogDate)
        assertEquals(1, keeper.dir.list()!!.count { it.endsWith(".lbcat") })
        assertFalse(File(tmp.root, "downloads").listFiles().orEmpty().any())
    }

    @Test fun aCatalogFoundDamagedWhileANewOneIsTakenInLeavesTheNewOneInUse() {
        // Issue #127 (review round 2, area A, finding 14). The store of every recording is being
        // taken in (the keeper's lock held) when a search finds the small catalog in use damaged.
        // The damage handler waits for the keeper; once the take-in ends, the new store must be the
        // catalog in use, in memory as on disk, whichever of the two publishes first.
        val release = java.util.concurrent.CountDownLatch(1)
        val copying = java.util.concurrent.CountDownLatch(1)
        val made = store(full)
        val assets = object : BundledCatalogs {
            override fun open(name: String): InputStream? = when (name) {
                BundledCatalogs.PREPARED -> prepared.inputStream()
                BundledCatalogs.STORE_MANIFEST -> made.getValue(name).inputStream()
                BundledCatalogs.STORE -> object : java.io.FilterInputStream(made.getValue(name).inputStream()) {
                    var first = true
                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        if (first) {
                            first = false
                            copying.countDown()
                            release.await()
                        }
                        return super.read(b, off, len)
                    }
                }
                else -> null
            }
        }
        val keeper = keeper()
        // Two threads for the app's IO: the damage handler and the take-in's end can run at once.
        val threads = java.util.Collections.synchronizedList(mutableListOf<Thread>())
        val pool = java.util.concurrent.Executors.newFixedThreadPool(2) { r -> Thread(r, "catalog-io").also { threads += it } } as java.util.concurrent.ThreadPoolExecutor
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob())
        try {
            val io = pool.asCoroutineDispatcher()
            val app = AppCatalog(keeper, assets, scope, io = io, background = kotlinx.coroutines.Dispatchers.IO, report = { synchronized(reported) { reported += it } })
            val started = app.start()
            assertTrue("the store is being copied", copying.await(5, java.util.concurrent.TimeUnit.SECONDS))
            val small = app.catalog.value!!
            assertEquals(Selection.PREPARED, small.header.selection)
            app.damaged(small, libretto.core.catalog.CompactCatalog.DamagedException("a word's list names a recording it does not hold"))
            // The damage handler is waiting for the keeper.
            waitFor { threads.any { it.state == Thread.State.BLOCKED } }
            release.countDown()
            kotlinx.coroutines.runBlocking { kotlinx.coroutines.withTimeout(10_000) { started.join() } }
            waitFor { pool.activeCount == 0 }
            assertEquals(Selection.ALL, keeper.installed()?.selection)
            assertEquals(Selection.ALL, app.catalog.value?.header?.selection)
        } finally {
            release.countDown()
            scope.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
            pool.shutdown()
        }
    }

    /** Waits, at most 5 s, for [done]. */
    private fun waitFor(done: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!done()) {
            check(System.currentTimeMillis() < until) { "not done in 5 s" }
            Thread.sleep(5)
        }
    }

    @Test fun aCatalogInUseFoundDamagedIsReplacedByTheBuildsSmallCatalogAndReported() = runTest {
        // Issue #2 (core): the screens' catalog tells AppCatalog, which stops using it.
        val app = app(Assets(mapOf(BundledCatalogs.PREPARED to prepared, BundledCatalogs.ALL to full)))
        app.start()
        advanceUntilIdle()
        val inUse = app.catalog.value!!
        assertEquals(Selection.ALL, inUse.header.selection)
        app.damaged(inUse, libretto.core.catalog.CompactCatalog.DamagedException("a section points outside the file"))
        advanceUntilIdle()
        assertEquals(Selection.PREPARED, app.catalog.value!!.header.selection)
        assertTrue(app.status.value is CatalogStatus.Failed)
        assertTrue((app.status.value as CatalogStatus.Failed).message.contains("refused"))
        assertTrue(reported.last(), reported.last().contains("damaged"))
        // Told again about the same catalog: nothing more happens.
        val fallback = app.catalog.value
        app.damaged(inUse, libretto.core.catalog.CompactCatalog.DamagedException("again"))
        advanceUntilIdle()
        assertTrue(fallback === app.catalog.value)
    }

    @Test fun afterACatalogFoundDamagedTheNextStartHasTheFullCatalogAgain() = runTest {
        val assets = Assets(mapOf(BundledCatalogs.PREPARED to prepared, BundledCatalogs.ALL to full))
        val keeper = keeper()
        val app = app(assets, keeper)
        app.start()
        advanceUntilIdle()
        val inUse = app.catalog.value!!
        // The kept file is damaged on the phone where only a search reads it: the first word's
        // list of recordings names one the catalog does not hold. It still opens.
        val kept = keeper.dir.listFiles()!!.single { it.name.endsWith(".lbcat") }
        val buf = java.nio.ByteBuffer.wrap(kept.readBytes())
        val postings = buf.getLong(buf.capacity() - 72 + 5 * 8).toInt()
        buf.put(postings, 1.toByte()).put(postings + 1, 127.toByte())
        kept.writeBytes(buf.array())
        app.damaged(inUse, libretto.core.catalog.CompactCatalog.DamagedException("a word's list names a recording it does not hold"))
        advanceUntilIdle()
        // Set aside, not deleted: the next start takes the build's catalogs in again, as a first launch does.
        assertTrue(File(keeper.dir, CatalogKeeper.REFUSED).isFile)
        val next = app(assets, CatalogKeeper(keeper.dir))
        next.start()
        advanceUntilIdle()
        val again = next.catalog.value!!
        assertEquals(Selection.ALL, again.header.selection)
        for (q in listOf("a", "the", "crocodile", "e", "s")) again.search(q) // the damaged file is not the one in use
        assertEquals(CatalogStatus.Ready, next.status.value)
    }
}
