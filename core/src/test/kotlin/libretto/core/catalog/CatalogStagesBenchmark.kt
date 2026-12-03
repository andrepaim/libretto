package libretto.core.catalog

import libretto.importer.Norm
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.Deflater

/**
 * Times the stages of taking a catalog in, one at a time, on this desktop: reading the bytes,
 * parsing and checking, the words of the index, each recording's packed JSON, the whole build,
 * opening. The device twin is `CatalogStagesBenchmark` in the app's device tests. Skipped unless
 * LIBRETTO_BENCH_CATALOG_FILE names a catalog file in shape 1 (never committed):
 *
 *     LIBRETTO_BENCH_CATALOG_FILE=/path/to/catalog.json ./gradlew :core:test --tests '*CatalogStagesBenchmark*' -i
 */
class CatalogStagesBenchmark {
    private val source = System.getenv("LIBRETTO_BENCH_CATALOG_FILE")?.let(::File)

    private fun ms(nanos: Long) = "%.1f".format(nanos / 1e6)

    private inline fun <T> timed(block: () -> T): Pair<T, Long> {
        val t = System.nanoTime()
        val v = block()
        return v to (System.nanoTime() - t)
    }

    @Test fun stages() {
        assumeTrue("LIBRETTO_BENCH_CATALOG_FILE is not set", source != null && source.isFile)
        val out = Files.createTempDirectory("catalog-stages").toFile()
        try {
            repeat(2) { round ->
                fun say(s: String) = println("BENCH [$round] $s")
                val (bytes, tRead) = timed { source!!.readBytes() }
                say("read ${bytes.size} bytes: ${ms(tRead)} ms")
                var n = 0
                val (_, tCheck) = timed { CatalogReader.read(ByteArrayInputStream(bytes), { n++ }) }
                say("parse+check, $n recordings: ${ms(tCheck)} ms")
                var words = 0
                val (_, tWords) = timed {
                    CatalogReader.read(ByteArrayInputStream(bytes), { r ->
                        words += Norm.words(r.title + " " + r.authors.joinToString(" ") { it.firstName + " " + it.lastName }).size
                        words += Norm.words(r.description).size
                    })
                }
                say("parse+check+words ($words words): ${ms(tWords)} ms")
                val deflater = Deflater()
                val chunk = ByteArray(16 * 1024)
                var packed = 0L
                val (_, tPack) = timed {
                    CatalogReader.read(ByteArrayInputStream(bytes), { r ->
                        deflater.reset(); deflater.setInput(CatalogJson.recording(r).toByteArray()); deflater.finish()
                        while (!deflater.finished()) packed += deflater.deflate(chunk)
                    })
                }
                deflater.end()
                say("parse+check+pack ($packed bytes): ${ms(tPack)} ms")
                val file = File(out, "c.lbcat")
                val (_, tBuild) = timed { CompactCatalog.build(ByteArrayInputStream(bytes), file) }
                say("build from memory: ${ms(tBuild)} ms, ${file.length()} bytes, SHA-256 ${sha256(file)}")
                val (_, tOpen) = timed { CompactCatalog.open(file).close() }
                say("open: ${ms(tOpen)} ms")
                val manifest = File(out, "c.lbcat.json")
                BundledStore.make(ByteArrayInputStream(bytes), file, manifest)
                val keeper = CatalogKeeper(File(out, "keeper-$round"))
                val (r, tStore) = timed { keeper.takeInStore({ manifest.inputStream() }, { file.inputStream().buffered(1 shl 16) }) }
                check(r is TakeInResult.Taken) { "$r" }
                r.catalog.close()
                say("keeper take-in of the store (copy, SHA-256, header, switch): ${ms(tStore)} ms")
            }
        } finally {
            out.deleteRecursively()
        }
    }

    private fun sha256(file: File): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
}
