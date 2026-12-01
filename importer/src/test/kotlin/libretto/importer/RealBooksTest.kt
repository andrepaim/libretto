package libretto.importer

import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * The structural rules and determinism on the real books the importer was built on: the seven
 * tuning texts in `data/texts/<id>/source.txt` and the screening survey's texts in
 * `data/survey/<date>/texts/<id>/source.txt` (never committed). Skipped when there are none.
 *
 * The list is explicit on purpose. `data/texts` also receives texts this test must not read:
 * the Phase 0 test works, which nobody opens before the owner releases them, and texts the
 * importer is known to refuse (the exploration set's).
 */
class RealBooksTest {
    private val tuningTexts = listOf("40745", "36034", "11", "84", "98", "1342", "1661")

    private val sources: List<File>
        get() {
            val root = System.getProperty("libretto.repoRoot") ?: return emptyList()
            val data = System.getenv("LIBRETTO_DATA")?.let { File(it) } ?: File(root, "data")
            val tuning = tuningTexts.map { File(File(data, "texts"), it) }
            val survey = File(data, "survey").listFiles()?.flatMap { File(it, "texts").listFiles()?.toList() ?: emptyList() } ?: emptyList()
            return (tuning + survey).map { File(it, "source.txt") }.filter { it.isFile }.sortedBy { it.path }
        }

    @Test
    fun downloadedBooksKeepTheStructuralRules() {
        val books = sources
        assumeTrue("no books in data/texts", books.isNotEmpty())
        for (file in books) {
            val bytes = file.readBytes()
            val e = Importer.import(bytes, file.path)
            Fixtures.checkInvariants(e, bytes)
            assertArrayEquals(file.path, EditionJson.write(e), EditionJson.write(Importer.import(bytes.copyOf(), file.path)))
        }
    }
}
