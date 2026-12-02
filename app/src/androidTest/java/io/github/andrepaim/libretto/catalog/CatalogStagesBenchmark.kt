package io.github.andrepaim.libretto.catalog

import androidx.test.ext.junit.runners.AndroidJUnit4
import libretto.core.catalog.CatalogJson
import libretto.core.catalog.CatalogKeeper
import libretto.core.catalog.CatalogReader
import libretto.core.catalog.CompactCatalog
import libretto.core.catalog.TakeInResult
import libretto.importer.Norm
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.Deflater

/**
 * Times the stages of taking the bundled catalog of every recording in, one at a time (the
 * desktop twin is core's `CatalogStagesBenchmark`): reading the asset, parsing and checking, the
 * words of the index, each recording's packed JSON, the whole build from memory, the build from the
 * asset, opening, and the keeper's whole take-in as the app runs it, at normal and at the lowest
 * thread priority. Meant for a build with a cut-down catalog (`LIBRETTO_CATALOG`), so that a round
 * takes minutes; skipped without one. Logcat tag `LibrettoBench`.
 */
@RunWith(AndroidJUnit4::class)
class CatalogStagesBenchmark : CatalogBenchmarkBase() {
    @Test fun stages() {
        requireCatalog()
        val dir = workDir()
        val sampler = sampler(Thread.currentThread())
        try {
            val (bytes, tRead) = timed { catalogAsset()!!.use { it.readBytes() } }
            say("read the asset whole, ${bytes.size} bytes: ${ms(tRead)} ms")
            var n = 0
            val (_, tCheck) = timed { CatalogReader.read(ByteArrayInputStream(bytes), { n++ }) }
            say("parse+check from memory, $n recordings: ${ms(tCheck)} ms; ${heapMb()}")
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
            val file = File(dir, "c.lbcat")
            val (_, tBuild) = timed { CompactCatalog.build(ByteArrayInputStream(bytes), file) }
            say("build from memory: ${ms(tBuild)} ms, ${file.length()} bytes, SHA-256 ${sha256(file)}; ${heapMb()}")
            val (_, tAsset) = timed { catalogAsset()!!.use { CompactCatalog.build(it, file) } }
            say("build from the asset, unbuffered: ${ms(tAsset)} ms")
            val (_, tOpen) = timed { CompactCatalog.open(file) }
            say("open: ${ms(tOpen)} ms")
            for (priority in listOf(Thread.NORM_PRIORITY, Thread.MIN_PRIORITY)) {
                val keeper = CatalogKeeper(File(dir, "keeper-$priority"))
                val (r, t) = timed { atPriority(priority) { keeper.takeIn { catalogAsset()!! } } }
                check(r is TakeInResult.Taken) { "$r" }
                say("keeper take-in from the asset at thread priority $priority: ${ms(t)} ms")
            }
        } finally {
            sampler.interrupt()
            dir.deleteRecursively()
            save("CatalogStagesBenchmark")
        }
    }

    /** Logs the top frames of [target] every few seconds (tag `LibrettoSample`): a poor man's profiler. */
    private fun sampler(target: Thread): Thread = Thread {
        try {
            while (true) {
                Thread.sleep(3000)
                val frames = target.stackTrace.take(8).joinToString(" < ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }
                android.util.Log.i("LibrettoSample", frames)
            }
        } catch (e: InterruptedException) {
        }
    }.apply { isDaemon = true; start() }

    private fun <T> atPriority(priority: Int, block: () -> T): T {
        val thread = Thread.currentThread()
        val before = thread.priority
        thread.priority = priority
        try {
            return block()
        } finally {
            thread.priority = before
        }
    }

    private fun sha256(file: File): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
}
