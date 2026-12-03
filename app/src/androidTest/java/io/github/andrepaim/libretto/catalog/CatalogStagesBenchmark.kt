package io.github.andrepaim.libretto.catalog

import android.content.pm.ApplicationInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import libretto.core.catalog.CatalogJson
import libretto.core.catalog.CatalogKeeper
import libretto.core.catalog.CatalogReader
import libretto.core.catalog.CompactCatalog
import libretto.core.catalog.TakeInResult
import libretto.importer.Norm
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.Deflater

/**
 * Times the stages of taking the bundled catalog of every recording in, one at a time (the
 * desktop twin is core's `CatalogStagesBenchmark`), and logs the benchmark thread's top frames
 * every few seconds (tag `LibrettoSample`). Meant for a build with a cut-down catalog and its JSON
 * beside the store (`LIBRETTO_CATALOG=<folder> LIBRETTO_CATALOG_JSON=true`), so that a stage takes
 * minutes at most; skipped without the JSON. Logcat tag `LibrettoBench`.
 *
 * The stages to run are named by the instrumentation argument `stages` (comma-separated; default
 * all): `read` (the asset whole), `check` (parse and check from memory), `words`, `pack`, `build`
 * (from memory, with the store's SHA-256), `takein` (the keeper's take-in from the asset, as the app
 * does it), `takeinlow` (the same at the lowest thread priority), `store` (the keeper's take-in of
 * the store the build made, with its SHA-256).
 */
@RunWith(AndroidJUnit4::class)
class CatalogStagesBenchmark : CatalogBenchmarkBase() {
    private val stages = InstrumentationRegistry.getArguments().getString("stages")?.split(',')?.map { it.trim() }?.toSet()

    private fun wanted(name: String) = stages == null || name in stages

    @Test fun stages() {
        requireCatalog()
        val debuggable = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        say("app debuggable: $debuggable; stages ${stages ?: "all"}")
        val dir = workDir()
        val sampler = sampler(Thread.currentThread())
        try {
            val bytes by lazy { catalogAsset()!!.use { it.readBytes() } }
            if (wanted("read")) {
                val (b, tRead) = timed { catalogAsset()!!.use { it.readBytes() } }
                say("read the asset whole, ${b.size} bytes: ${ms(tRead)} ms")
            }
            if (wanted("check")) {
                var n = 0
                val (_, t) = timed { CatalogReader.read(ByteArrayInputStream(bytes), { n++ }) }
                say("parse+check from memory, $n recordings: ${ms(t)} ms; ${heapMb()}")
            }
            if (wanted("words")) {
                var words = 0
                val (_, t) = timed {
                    CatalogReader.read(ByteArrayInputStream(bytes), { r ->
                        words += Norm.words(r.title + " " + r.authors.joinToString(" ") { it.firstName + " " + it.lastName }).size
                        words += Norm.words(r.description).size
                    })
                }
                say("parse+check+words ($words words): ${ms(t)} ms")
            }
            if (wanted("pack")) {
                val deflater = Deflater()
                val chunk = ByteArray(16 * 1024)
                var packed = 0L
                val (_, t) = timed {
                    CatalogReader.read(ByteArrayInputStream(bytes), { r ->
                        deflater.reset(); deflater.setInput(CatalogJson.recording(r).toByteArray()); deflater.finish()
                        while (!deflater.finished()) packed += deflater.deflate(chunk)
                    })
                }
                deflater.end()
                say("parse+check+pack ($packed bytes): ${ms(t)} ms")
            }
            if (wanted("build")) {
                val file = File(dir, "c.lbcat")
                val (_, t) = timed { CompactCatalog.build(ByteArrayInputStream(bytes), file) }
                say("build from memory: ${ms(t)} ms, ${file.length()} bytes, SHA-256 ${sha256(file)}; ${heapMb()}")
                val (_, tOpen) = timed { CompactCatalog.open(file) }
                say("open: ${ms(tOpen)} ms")
            }
            for ((stage, priority) in listOf("takein" to Thread.NORM_PRIORITY, "takeinlow" to Thread.MIN_PRIORITY)) {
                if (!wanted(stage)) continue
                val keeper = CatalogKeeper(File(dir, "keeper-$priority"))
                val (r, t) = timed { atPriority(priority) { keeper.takeIn { catalogAsset()!! } } }
                check(r is TakeInResult.Taken) { "$r" }
                say("keeper take-in of the JSON from the asset at thread priority $priority: ${ms(t)} ms")
            }
            if (wanted("store")) {
                val assets = AssetCatalogs(context.assets)
                val has = assets.open(BundledCatalogs.STORE_MANIFEST)?.use { true } == true
                if (!has) say("this build has no store") else {
                    val keeper = CatalogKeeper(File(dir, "keeper-store"))
                    val (r, t) = timed {
                        keeper.takeInStore({ assets.open(BundledCatalogs.STORE_MANIFEST)!! }, { assets.open(BundledCatalogs.STORE)!! })
                    }
                    check(r is TakeInResult.Taken) { "$r" }
                    val file = keeper.dir.listFiles()!!.first { it.name.endsWith(".lbcat") }
                    say("keeper take-in of the store from the asset: ${ms(t)} ms, ${file.length()} bytes, SHA-256 ${sha256(file)}")
                    val (_, tOpen) = timed { keeper.open()!! }
                    say("open the kept store: ${ms(tOpen)} ms")
                }
            }
        } finally {
            sampler.interrupt()
            dir.deleteRecursively()
            save("CatalogStagesBenchmark")
        }
    }

    override fun requireCatalog() {
        val has = catalogAsset()?.use { true } == true
        assumeTrue("this build has no catalog of every recording as JSON (LIBRETTO_CATALOG_JSON=true)", has)
        super.requireCatalog()
    }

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

    private fun sha256(file: File): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
}
