package io.github.andrepaim.libretto.catalog

import libretto.core.catalog.CatalogKeeper
import libretto.core.catalog.TakeInResult
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** A recording's audio files when the catalog was taken in from shape 2's index: its detail file, fetched once and kept. */
class CatalogDetailsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val server = MockWebServer()
    private val fixtures = File(System.getProperty("libretto.repoRoot") ?: error("libretto.repoRoot is not set"), "testdata/catalog")

    @Before fun start() = server.start()

    @After fun stop() = server.shutdown()

    private fun catalog(file: String) =
        (CatalogKeeper(File(tmp.root, "k-$file".replace('/', '-'))).takeIn { File(fixtures, file).inputStream() } as TakeInResult.Taken).catalog

    private fun details() = CatalogDetails(OkHttpClient(), File(tmp.root, "details"))

    private val base get() = server.url("/published/2026-11-30/split/").toString()

    @Test fun aCatalogWithItsFilesNeedsNoRequest() {
        val whole = catalog("one-file/catalog.json")
        val r = details().files(whole, 1, base)
        assertEquals(3, (r as DetailResult.Files).files.size)
        assertEquals(0, server.requestCount)
    }

    @Test fun anIndexsRecordingFetchesItsDetailFileOnceAndKeepsIt() {
        val index = catalog("split/index.json")
        server.enqueue(MockResponse().setBody(File(fixtures, "split/recordings/1.json").readText()))
        val d = details()
        val first = d.files(index, 1, base)
        assertEquals(catalog("one-file/catalog.json").recording(1)!!.files, (first as DetailResult.Files).files)
        assertEquals("/published/2026-11-30/split/recordings/1.json", server.takeRequest().path)
        val again = d.files(index, 1, base)
        assertEquals(first, again)
        assertEquals(1, server.requestCount)
    }

    @org.junit.Ignore("issue pending: the detail cache uses the catalog's date as a folder name unchecked")
    @Test fun aCatalogDateThatIsAPathDoesNotPutADetailFileOutsideItsFolder() {
        // Review round 1, area A, finding 15. The reader only checks that catalog_date is a string.
        val text = File(fixtures, "split/index.json").readText().replace("\"catalog_date\":\"2026-11-30\"", "\"catalog_date\":\"../escaped\"")
        val index = CatalogFiles.open(text.toByteArray(), tmp.newFolder("open"))
        server.enqueue(MockResponse().setBody(File(fixtures, "split/recordings/1.json").readText()))
        val dir = File(tmp.root, "details").apply { mkdirs() } // as after an earlier detail was kept
        val r = CatalogDetails(OkHttpClient(), dir).files(index, 1, base)
        val outside = tmp.root.walkTopDown().filter { it.isFile && it.name == "1.json" && !it.canonicalPath.startsWith(dir.canonicalPath + File.separator) }.toList()
        assertTrue("written outside its folder: $outside (result $r)", outside.isEmpty())
    }

    @Test fun aWrongOrFailedDetailIsNotKept() {
        val index = catalog("split/index.json")
        val d = details()
        server.enqueue(MockResponse().setBody(File(fixtures, "split/recordings/2.json").readText()))
        assertTrue(d.files(index, 1, base) is DetailResult.Refused)
        server.enqueue(MockResponse().setResponseCode(404))
        assertTrue(d.files(index, 1, base) is DetailResult.Failed)
        assertTrue(d.files(index, 1, null) is DetailResult.Failed)
        assertTrue(d.files(index, 8, base) is DetailResult.NotInCatalog)
        server.enqueue(MockResponse().setBody(File(fixtures, "split/recordings/1.json").readText()))
        assertTrue(d.files(index, 1, base) is DetailResult.Files)
    }
}
