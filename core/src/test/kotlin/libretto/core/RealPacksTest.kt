package libretto.core

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * The three prepared editions of Phase 0, in `data/recordings/<id>/pack/` (never committed),
 * when they are present; skipped otherwise. The list is explicit on purpose: `data/` also holds
 * recordings this test must not read.
 */
class RealPacksTest {
    private val ids = listOf("11117", "16158", "4139")

    private val packs: List<File>
        get() {
            val data = System.getenv("LIBRETTO_DATA")?.let { File(it) } ?: File(Fixtures.repoRoot, "data")
            return ids.map { File(data, "recordings/$it/pack/$it.edition-pack.json") }.filter { it.isFile }
        }

    @Test
    fun thePhase0PacksAreValidAndEveryLookupAgreesWithTheirTimes() {
        val files = packs
        assumeTrue("no prepared editions in data/", files.isNotEmpty())
        for (file in files) {
            val result = file.inputStream().use { PackReader.read(it) }
            assertTrue("${file.name}: $result", result is PackResult.Valid)
            val pack = (result as PackResult.Valid).pack
            val timeline = Timeline(pack)
            val inc = pack.text.included!!
            var timed = 0
            for (f in pack.timing.files) {
                val fileIndex = pack.recording.files.indexOfFirst { it.name == f.name }
                for (i in 0 until f.sentences.size) {
                    val id = f.sentences.id(i)
                    val start = f.sentences.start(i)
                    timed++
                    assertTrue(inc.sentenceText(id) != null)
                    assertEquals(SentenceTime(fileIndex, start, f.sentences.end(i)), timeline.timeOf(id))
                    if (f.sentences.end(i) > start) assertEquals(id, timeline.litAt(fileIndex, start))
                }
            }
            println("RealPacksTest: ${file.name} valid, ${pack.recording.files.size} files, $timed timed sentences, " +
                "${inc.sentences.size} included sentences, ${pack.timing.files.sumOf { it.skips.size }} checked skips")
        }
    }
}
