package io.github.andrepaim.libretto.catalog

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import libretto.core.catalog.BundledStore
import libretto.core.catalog.CatalogFilter
import libretto.core.catalog.CatalogKeeper
import libretto.core.catalog.CatalogReadResult
import libretto.core.catalog.Selection
import libretto.core.catalog.TakeInResult
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/**
 * The catalog on Android itself: the shared fixtures of testdata/catalog/ (assets of the test APK)
 * taken in, searched with and without accents, switched, and a damaged one refused, in the app's
 * own files folder, the memory map and the zlib of the platform.
 */
@RunWith(AndroidJUnit4::class)
class CatalogDeviceTest {
    private val testAssets = InstrumentationRegistry.getInstrumentation().context.assets
    private val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "catalog-device-test").apply { deleteRecursively() }

    @After fun tidy() { dir.deleteRecursively() }

    private fun bytes(path: String) = testAssets.open(path).use { it.readBytes() }
    private val full get() = bytes("one-file/catalog.json")
    private val prepared get() = bytes("prepared/catalog.json")
    private fun newer(b: ByteArray) = String(b).replace("\"catalog_date\":\"2026-11-30\"", "\"catalog_date\":\"2027-01-15\"").toByteArray()

    @Test fun aCatalogIsTakenInAndSearchedWithOrWithoutAccents() {
        val k = CatalogKeeper(dir)
        assertTrue(k.takeIn { full.inputStream() } is TakeInResult.Taken)
        val c = k.open()!!
        assertEquals(listOf(2, 3, 4, 5), c.search("ivan").works.map { it.leadRecordingId })
        assertEquals(listOf(2, 3, 4, 5), c.search("IVÁN").works.map { it.leadRecordingId })
        assertEquals(listOf(5), c.search("крок").works.map { it.leadRecordingId })
        assertEquals(listOf(1, 7), c.search("quiet garden").works.single().recordingIds)
        assertEquals(listOf(5), c.search("", CatalogFilter(languages = setOf("Russian"))).works.map { it.leadRecordingId })
        assertEquals(3, c.recording(1)!!.files!!.size)
        assertFalse(8 in c)
    }

    @Test fun aNewerCatalogIsSwitchedToAndADamagedOneChangesNothing() {
        val k = CatalogKeeper(dir)
        k.takeIn { full.inputStream() }
        val old = k.open()!!
        val damaged = newer(full).let { it.copyOf(it.size / 2) }
        assertTrue(k.takeIn { damaged.inputStream() } is TakeInResult.Refused)
        assertEquals("2026-11-30", k.open()!!.header.catalogDate)
        assertTrue(k.takeIn { newer(full).inputStream() } is TakeInResult.Taken)
        assertEquals("2027-01-15", k.open()!!.header.catalogDate)
        assertEquals(listOf(2, 3, 4, 5), old.search("ivan").works.map { it.leadRecordingId })
        assertEquals(1, dir.list()!!.count { it.endsWith(".lbcat") })
    }

    /**
     * The store Android makes from the shared fixture has the bytes core's
     * `BundledStoreTest.theStoreOfTheSharedFixtureHasFixedBytes` asserts on the desktop: the store the
     * build makes is the file the phone would make (the platform's zlib, text and number handling).
     */
    @Test fun theStoreMadeOnThePhoneIsTheOneTheDesktopMakes() {
        dir.mkdirs()
        val store = File(dir, "made.lbcat")
        val manifest = File(dir, "made.lbcat.json")
        assertTrue(BundledStore.make(full.inputStream(), store, manifest) is CatalogReadResult.Read)
        val sha = MessageDigest.getInstance("SHA-256").digest(store.readBytes()).joinToString("") { "%02x".format(it) }
        assertEquals("b50ae225c75a3a08da877d8413f3fbb9395c86caf720877459701a2a86ae7397", sha)
        val k = CatalogKeeper(File(dir, "kept"))
        val r = k.takeInStore({ manifest.inputStream() }, { store.inputStream() })
        assertTrue("$r", r is TakeInResult.Taken)
        assertEquals(listOf(2, 3, 4, 5), k.open()!!.search("IVÁN").works.map { it.leadRecordingId })
    }

    /**
     * A build carrying a store rebuilt from the same copy with a correction (recording 9 joined to
     * work 6) replaces the store kept from an earlier build: the header is the same, the content
     * is not. Launched again, the same build copies nothing.
     */
    @Test fun aCorrectedStoreOfTheSameCopyReplacesTheKeptOne() {
        dir.mkdirs()
        fun made(catalog: ByteArray, name: String): Pair<File, File> {
            val store = File(dir, "$name.lbcat")
            val manifest = File(dir, "$name.lbcat.json")
            assertTrue(BundledStore.make(catalog.inputStream(), store, manifest) is CatalogReadResult.Read)
            return store to manifest
        }
        val (store, manifest) = made(full, "made")
        val (fixedStore, fixedManifest) = made(String(full).replace("\"work\":9,", "\"work\":6,").toByteArray(), "fixed")
        val k = CatalogKeeper(File(dir, "kept"))
        assertTrue(k.takeInStore({ manifest.inputStream() }, { store.inputStream() }) is TakeInResult.Taken)
        val old = k.dir.list()!!.single { it.endsWith(".lbcat") }
        val r = k.takeInStore({ fixedManifest.inputStream() }, { fixedStore.inputStream() })
        assertTrue("$r", r is TakeInResult.Taken)
        assertEquals(6, k.open()!!.recording(9)!!.work)
        assertFalse(old in k.dir.list()!!)
        var opened = 0
        val again = k.takeInStore({ fixedManifest.inputStream() }, { opened++; fixedStore.inputStream() })
        assertTrue("$again", again is TakeInResult.Unchanged)
        assertEquals(0, opened)
        assertEquals(1, k.dir.list()!!.count { it.endsWith(".lbcat") })
    }

    @Test fun theFirstLaunchTakesInTheSmallCatalogThenTheLargeOne() {
        val bundled = object : BundledCatalogs {
            override fun open(name: String): InputStream? = when (name) {
                BundledCatalogs.PREPARED -> prepared.inputStream()
                BundledCatalogs.ALL -> full.inputStream()
                else -> null
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val app = AppCatalog(CatalogKeeper(dir), bundled, scope)
            runBlocking { app.start().join() }
            assertEquals(Selection.ALL, app.catalog.value!!.header.selection)
            assertEquals(CatalogStatus.Ready, app.status.value)
        } finally {
            scope.cancel()
        }
    }
}
