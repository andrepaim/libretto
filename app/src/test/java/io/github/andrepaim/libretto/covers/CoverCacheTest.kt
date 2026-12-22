package io.github.andrepaim.libretto.covers

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

class CoverCacheTest {
    @get:Rule val temp = TemporaryFolder()
    private val requests = AtomicInteger()
    private fun cache(
        path: String = "a/one.jpg",
        limit: Long = 1024,
        fetch: (String) -> ByteArray? = { requests.incrementAndGet(); "art:$it".toByteArray() },
    ) = CoverCache(temp.root, { mapOf("1" to path, "2" to "b/two.jpg") }, fetch,
        { bytes -> bytes.decodeToString().takeIf { it.startsWith("art:") } }, limit)

    @Test fun missingAndOfflineNeverConnectAndCanRecover() = runBlocking {
        val store = cache()
        assertNull(store.load("../1", true))
        assertNull(store.load("3", true))
        assertNull(store.load("1", false))
        assertEquals(0, requests.get())
        assertEquals("art:a/one.jpg", store.load("1", true))
        assertEquals("art:a/one.jpg", cache().load("1", false))
        assertNull(cache("a/new.jpg").load("1", false))
        assertEquals(1, requests.get())
    }

    @Test fun concurrentViewsFetchOnceAndUseMemoryAfterwards() = runBlocking {
        val store = cache()
        val results = List(24) { async { store.load("1", true) } }.awaitAll()
        assertEquals(setOf("art:a/one.jpg"), results.toSet())
        assertEquals(1, requests.get())
        temp.root.listFiles()!!.single().delete()
        assertEquals("art:a/one.jpg", store.load("1", false))
    }

    @Test fun brokenFilesAndBadResponsesDoNotPoisonCache() = runBlocking {
        cache().load("1", true)
        temp.root.listFiles()!!.single().writeText("broken")
        assertNull(cache().load("1", false))
        assertNull(cache { throw IOException("offline") }.load("1", true))
        assertNull(cache { "<html>".toByteArray() }.load("1", true))
        assertEquals("art:a/one.jpg", cache().load("1", true))
        assertEquals("art:a/one.jpg", cache().load("1", false))
    }

    @Test fun boundedDiskCacheEvictsOlderArtwork() = runBlocking {
        val store = cache(limit = 13)
        store.load("1", true)
        store.load("2", true)
        assertNull(cache().load("1", false))
        assertEquals("art:b/two.jpg", cache().load("2", false))
        assertTrue(temp.root.walk().filter(File::isFile).sumOf(File::length) <= 13L)
    }

    @Test fun unavailableStorageStillDisplaysTheFetchedCover() = runBlocking {
        val blocked = temp.newFile()
        val store = CoverCache(blocked, { mapOf("1" to "art") }, { it.toByteArray() }, { it.decodeToString() })
        assertEquals("art", store.load("1", true))
        assertEquals("art", store.load("1", false))
    }

    @Test fun missingIndexFallsBackWithoutNetwork() = runBlocking {
        val store = CoverCache<String>(temp.root, { throw IOException("missing") },
            { error("unexpected request") }, { error("unexpected image") })
        assertNull(store.load("1", true))
    }

    @Test fun twoRecordingsCanUseTheSameCachedArtwork() = runBlocking {
        val store = cache(path = "b/two.jpg")
        assertEquals("art:b/two.jpg", store.load("1", true))
        assertEquals("art:b/two.jpg", store.load("2", false))
        assertEquals(1, requests.get())
    }

    @Test fun httpRejectsErrorsAndBoundsChunkedAndFixedLengthBodies() {
        MockWebServer().use { server ->
            val client = OkHttpClient()
            val url = server.url("/a.jpg")
            fun get(response: MockResponse): String? {
                server.enqueue(response)
                return fetchCover(client, url, 4)?.decodeToString()
            }
            assertNull(get(MockResponse().setResponseCode(404).setBody("no")))
            assertNull(get(MockResponse().setBody("large")))
            assertNull(get(MockResponse().setChunkedBody("large", 2)))
            assertEquals("okay", get(MockResponse().setBody("okay")))
        }
    }
}
