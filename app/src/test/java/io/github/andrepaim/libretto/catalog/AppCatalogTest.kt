package io.github.andrepaim.libretto.catalog

import kotlinx.coroutines.ExperimentalCoroutinesApi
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
        // the large catalog's header is peeked once; it is not read whole again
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

        assertTrue(app.catalog.value === before)
        assertEquals("2026-11-30", keeper.installed()!!.catalogDate)
        assertEquals(1, keeper.dir.list()!!.count { it.endsWith(".lbcat") })
        assertFalse(File(tmp.root, "downloads").listFiles().orEmpty().any())
    }
}
