package io.github.andrepaim.libretto.catalog

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.andrepaim.libretto.DefaultAppContainer
import libretto.core.catalog.CatalogKeeper
import libretto.core.catalog.Selection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * The catalog the app itself keeps, after it has been launched once from an alpha 3 build
 * (`LIBRETTO_CATALOG`): it is the catalog of every recording, the folder holds it and nothing else,
 * and a search finds a known title in it. Skipped when the app keeps no such catalog. It only reads.
 */
@RunWith(AndroidJUnit4::class)
class KeptCatalogDeviceTest {
    @Test fun theKeptCatalogOfEveryRecordingFindsAKnownTitle() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val keeper = CatalogKeeper(File(app.filesDir, DefaultAppContainer.CATALOG_DIR))
        val catalog = keeper.open()
        assumeTrue("the app keeps no catalog of every recording", catalog?.header?.selection == Selection.ALL)
        catalog!!.use { c ->
            Log.i("LibrettoKept", "kept: ${c.header.catalogDate}, ${c.header.recordings} recordings; ${keeper.dir.list()!!.sorted()}")
            assertEquals(1, keeper.dir.list()!!.count { it.endsWith(".lbcat") })
            val t = System.nanoTime()
            val found = c.search("count of monte cristo")
            Log.i("LibrettoKept", "search: ${found.works.size} works in ${(System.nanoTime() - t) / 1_000_000} ms")
            // LibriVox recording 47 is The Count of Monte Cristo
            assertTrue(found.works.any { 47 in it.recordingIds })
            assertEquals("The Count of Monte Cristo", c.recording(47)!!.title)
        }
    }
}
