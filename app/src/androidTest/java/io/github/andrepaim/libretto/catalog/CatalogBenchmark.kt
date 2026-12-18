package io.github.andrepaim.libretto.catalog

import android.os.Build
import android.os.Debug
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import libretto.core.catalog.CatalogFilter
import libretto.core.catalog.CatalogReadResult
import libretto.core.catalog.CatalogReader
import libretto.core.catalog.CompactCatalog
import libretto.core.catalog.HomeShelf
import libretto.core.catalog.LengthBand
import libretto.core.catalog.SearchResult
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.InputStream

/**
 * Measures the two ways of keeping the catalog of every recording on this device, and prints the
 * figures (logcat tag `LibrettoBench`, and `files/bench/<class>.txt` in the app's external files).
 * It needs a build with the catalog in it (`LIBRETTO_CATALOG=data/published/<date>`); without one
 * it is skipped. Run one class at a time, on an idle device:
 *
 *     adb -s <device> shell am instrument -w -e class io.github.andrepaim.libretto.catalog.CompactCatalogBenchmark \
 *         io.github.andrepaim.libretto.debug.test/androidx.test.runner.AndroidJUnitRunner
 *     (and SqliteCatalogBenchmark, ReadOnlyCatalogBenchmark)
 *
 * It writes only under the app's own cache and external files folders, and removes the stores it built.
 */
abstract class CatalogBenchmarkBase {
    protected val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val lines = ArrayList<String>()

    protected fun say(s: String) {
        Log.i("LibrettoBench", s)
        lines += s
        val status = android.os.Bundle().apply { putString(android.app.Instrumentation.REPORT_KEY_STREAMRESULT, "BENCH $s\n") }
        InstrumentationRegistry.getInstrumentation().sendStatus(0, status)
    }

    protected fun save(name: String) {
        val dir = File(context.getExternalFilesDir(null), "bench").apply { mkdirs() }
        File(dir, "$name.txt").writeText(lines.joinToString("\n") + "\n")
    }

    protected fun catalogAsset(): InputStream? = AssetCatalogs(context.assets).open(BundledCatalogs.ALL)

    protected open fun requireCatalog() {
        val has = catalogAsset()?.use { true } == true
        assumeTrue("this build has no catalog of every recording (LIBRETTO_CATALOG)", has)
        say("device ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${Runtime.getRuntime().availableProcessors()} cores")
    }

    protected fun workDir(): File = File(context.cacheDir, "bench").apply { deleteRecursively(); mkdirs() }

    protected fun ms(nanos: Long) = "%.1f".format(nanos / 1e6)

    protected inline fun <T> timed(block: () -> T): Pair<T, Long> {
        val t = System.nanoTime()
        val v = block()
        return v to (System.nanoTime() - t)
    }

    protected fun heapMb(): String {
        val rt = Runtime.getRuntime()
        System.gc()
        return "java heap ${(rt.totalMemory() - rt.freeMemory()) / 1_000_000} MB, native ${Debug.getNativeHeapAllocatedSize() / 1_000_000} MB"
    }

    protected fun searches(search: (String, CatalogFilter) -> SearchResult) {
        repeat(2) { for (q in QUERIES) search(q, CatalogFilter.NONE) }
        for (q in QUERIES) {
            val times = (0 until RUNS).map { timed { search(q, CatalogFilter.NONE) }.second }.sorted()
            val r = search(q, CatalogFilter.NONE)
            say("search \"$q\": median ${ms(times[RUNS / 2])} ms, worst ${ms(times.last())} ms, ${r.totalWorks} works; first ${r.works.take(3).map { it.title }}")
        }
        val english = CatalogFilter(languages = setOf("English"))
        val tf = (0 until RUNS).map { timed { search("the", english) }.second }.sorted()
        say("search \"the\" in English: median ${ms(tf[RUNS / 2])} ms, worst ${ms(tf.last())} ms")
        for (typed in listOf("dostoevsky", "brontë", "pride and prejudice")) {
            val perKey = (1..typed.length).map { k -> timed { search(typed.take(k), CatalogFilter.NONE) }.second }
            say("typing \"$typed\", ms per key: ${perKey.joinToString(" ") { ms(it) }}; worst ${ms(perKey.max())}")
        }
        val accented = search("brontë", CatalogFilter.NONE).totalWorks
        val plain = search("bronte", CatalogFilter.NONE).totalWorks
        say("bronte: $plain works, brontë: $accented works")
        assertTrue("bronte finds Brontë", plain > 0 && plain == accented)
    }

    companion object {
        const val RUNS = 7
        val QUERIES = listOf(
            "a", "t", "the", "dostoevsky", "bronte", "brontë", "jane eyre", "pride and prejudice", "sherlock holmes",
            "war and peace", "chr", "xqzw", "goethe faust", "a b c d",
        )
    }
}

/** Reading and checking the catalog alone, without keeping it: the floor under both candidates. */
@RunWith(AndroidJUnit4::class)
class ReadOnlyCatalogBenchmark : CatalogBenchmarkBase() {
    @Test fun readAndCheck() {
        requireCatalog()
        repeat(2) {
            var n = 0
            val (r, t) = timed { catalogAsset()!!.buffered(1 shl 16).use { CatalogReader.read(it, { n++ }) } }
            say("read+check from the APK's asset: ${ms(t)} ms, $n recordings, ${r::class.simpleName}")
        }
        save("ReadOnlyCatalogBenchmark")
    }
}

/** The chosen store: Libretto's own compact file, searched in Kotlin. */
@RunWith(AndroidJUnit4::class)
class CompactCatalogBenchmark : CatalogBenchmarkBase() {
    @Test fun measure() {
        requireCatalog()
        val dir = workDir()
        try {
            val file = File(dir, "all.lbcat")
            val (r, t) = timed { catalogAsset()!!.buffered(1 shl 16).use { CompactCatalog.build(it, file) } }
            check(r is CatalogReadResult.Read) { "$r" }
            say("compact: take in ${ms(t)} ms, store ${file.length()} bytes; ${heapMb()}")
            val opens = (0 until 5).map { timed { CompactCatalog.open(file) }.second }
            say("compact: open first ${ms(opens[0])} ms, median ${ms(opens.sorted()[2])} ms")
            val c = CompactCatalog.open(file)
            val (firstSearch, tFirst) = timed { c.search("dostoevsky") }
            say("compact: first search after opening ${ms(tFirst)} ms (${firstSearch.totalWorks} works); ${heapMb()}")
            searches { q, f -> c.search(q, f) }
            for (shelf in listOf(HomeShelf.ReadAlongReady, HomeShelf.ShortReads, HomeShelf.Popular, HomeShelf.ByLanguage("German"))) {
                val times = (0 until RUNS).map { timed { c.shelf(shelf) }.second }.sorted()
                say("compact: shelf ${shelf::class.simpleName}: median ${ms(times[RUNS / 2])} ms")
            }
            val short = CatalogFilter(lengths = setOf(LengthBand.UNDER_2_HOURS), languages = setOf("English"))
            val ts = (0 until RUNS).map { timed { c.search("", short) }.second }.sorted()
            say("compact: English under 2 h, no words: median ${ms(ts[RUNS / 2])} ms")
            val (_, tFacets) = timed { c.languages(); c.genres() }
            say("compact: languages and genres ${ms(tFacets)} ms")
            val lead = c.search("pride and prejudice").works.first().leadRecordingId
            val (work, tWork) = timed { c.work(lead)!! }
            say("compact: a work of ${work.size} recordings with ${work.sumOf { it.files!!.size }} files: ${ms(tWork)} ms")
        } finally {
            dir.deleteRecursively()
            save("CompactCatalogBenchmark")
        }
    }
}

/** The other candidate: Android's SQLite with a full-text index. */
@RunWith(AndroidJUnit4::class)
class SqliteCatalogBenchmark : CatalogBenchmarkBase() {
    @Test fun measure() {
        requireCatalog()
        val dir = workDir()
        try {
            val file = File(dir, "all.db")
            val (r, t) = timed { catalogAsset()!!.buffered(1 shl 16).use { SqliteCandidate.build(it, file) } }
            check(r is CatalogReadResult.Read) { "$r" }
            say("sqlite: take in ${ms(t)} ms, store ${file.length()} bytes; ${heapMb()}")
            val opens = (0 until 5).map { timed { SqliteCandidate.open(file).close() }.second }
            say("sqlite: open first ${ms(opens[0])} ms, median ${ms(opens.sorted()[2])} ms")
            SqliteCandidate.open(file).use { c ->
                val (firstSearch, tFirst) = timed { c.search("dostoevsky") }
                say("sqlite: first search after opening ${ms(tFirst)} ms (${firstSearch.totalWorks} works)")
                searches { q, f -> c.search(q, f) }
            }
        } finally {
            dir.deleteRecursively()
            save("SqliteCatalogBenchmark")
        }
    }
}
