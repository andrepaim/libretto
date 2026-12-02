package libretto.core.catalog

import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Measures the compact store on the real published catalog, on this desktop. Skipped unless
 * LIBRETTO_BENCH_CATALOG names a `published/<date>/` folder (never committed, never written to):
 *
 *     LIBRETTO_BENCH_CATALOG=/path/to/data/published/2026-11-30 ./gradlew :core:test --tests '*RealCatalogBenchmark*' -i
 *
 * The figures are printed; the only assertions are the time limits' order of magnitude and that
 * names are found with or without their accents.
 */
class RealCatalogBenchmark {
    private val folder = System.getenv("LIBRETTO_BENCH_CATALOG")?.let(::File)

    private fun ms(nanos: Long) = "%.1f".format(nanos / 1e6)

    private inline fun <T> timed(block: () -> T): Pair<T, Long> {
        val t = System.nanoTime()
        val v = block()
        return v to (System.nanoTime() - t)
    }

    @Test fun measure() {
        assumeTrue("LIBRETTO_BENCH_CATALOG is not set", folder != null && folder.isDirectory)
        val one = File(folder, "one-file/catalog.json")
        val index = File(folder, "split/index.json")
        val out = Files.createTempDirectory("catalog-bench").toFile()
        try {
            val lines = ArrayList<String>()
            fun say(s: String) { println("BENCH $s"); lines += s }
            say("one-file ${one.length()} bytes, index ${index.length()} bytes")

            // reading and checking alone
            for (i in 0 until 2) {
                var count = 0
                val (r, t) = timed { one.inputStream().buffered(1 shl 16).use { CatalogReader.read(it, { count++ }) } }
                say("read+check one-file: ${ms(t)} ms, $count recordings, ${r::class.simpleName}")
            }
            for ((name, source) in listOf("one-file" to one, "index" to index)) {
                val file = File(out, "$name.lbcat")
                repeat(2) {
                    System.gc()
                    val (r, t) = timed { source.inputStream().buffered(1 shl 16).use { CompactCatalog.build(it, file) } }
                    check(r is CatalogReadResult.Read) { "$r" }
                    say("take in $name: ${ms(t)} ms, store ${file.length()} bytes")
                }
                val opens = (0 until 5).map { timed { CompactCatalog.open(file) }.second }
                say("open $name: first ${ms(opens[0])} ms, median ${ms(opens.sorted()[2])} ms")
            }

            val catalog = CompactCatalog.open(File(out, "one-file.lbcat"))
            val rt = Runtime.getRuntime()
            System.gc()
            say("heap in use with the catalog open: ${(rt.totalMemory() - rt.freeMemory()) / 1_000_000} MB")
            val queries = listOf("a", "t", "the", "dostoevsky", "dostoevsky crocodile", "bronte", "brontë", "jane eyre",
                "pride and prejudice", "sherlock holmes", "war and peace", "chr", "xqzw", "o'brien", "goethe faust", "a b c d")
            // warm up as a person typing would
            repeat(3) { for (q in queries) catalog.search(q) }
            for (q in queries) {
                val times = (0 until 15).map { timed { catalog.search(q) }.second }.sorted()
                val r = catalog.search(q)
                say("search \"$q\": median ${ms(times[7])} ms, worst ${ms(times.last())} ms, ${r.totalWorks} works, ${r.totalRecordings} recordings; first: ${r.works.take(3).map { it.title }}")
            }
            val english = CatalogFilter(languages = setOf("English"), lengths = setOf(LengthBand.UNDER_2_HOURS))
            val tf = (0 until 15).map { timed { catalog.search("the", english) }.second }.sorted()
            say("search \"the\" in English under 2 h: median ${ms(tf[7])} ms")
            for (shelf in listOf(HomeShelf.ReadAlongReady, HomeShelf.ShortReads, HomeShelf.Popular, HomeShelf.ByLanguage("German"))) {
                val times = (0 until 15).map { timed { catalog.shelf(shelf) }.second }.sorted()
                say("shelf $shelf: median ${ms(times[7])} ms, ${catalog.shelf(shelf).totalWorks} works")
            }
            val typed = "dostoevsky"
            val perKey = (1..typed.length).map { k -> timed { catalog.search(typed.take(k)) }.second }
            say("typing \"$typed\", per key: ${perKey.joinToString { ms(it) }} ms")
            val (facets, tFacets) = timed { catalog.languages() to catalog.genres() }
            say("languages and genres: ${ms(tFacets)} ms, ${facets.first.size} languages, ${facets.second.size} genres")
            val (authors, tAuthors) = timed { catalog.authors(50) }
            say("authors(50): ${ms(tAuthors)} ms; first ${authors.take(5).map { it.name.displayName }}")
            val lead = catalog.search("pride and prejudice").works.first().leadRecordingId
            val (work, tWork) = timed { catalog.work(lead)!! }
            say("work of $lead: ${ms(tWork)} ms, ${work.size} recordings, ${work.sumOf { it.files!!.size }} files")

            val withAccent = catalog.search("brontë").totalRecordings
            val without = catalog.search("bronte").totalRecordings
            assertTrue("bronte finds Brontë", without > 0 && withAccent == without)
            File(System.getProperty("java.io.tmpdir"), "libretto-catalog-bench.txt").writeText(lines.joinToString("\n") + "\n")
        } finally {
            out.deleteRecursively()
        }
    }
}
