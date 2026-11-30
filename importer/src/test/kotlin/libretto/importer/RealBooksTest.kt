package libretto.importer

import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * The structural rules and determinism on whatever real books have been downloaded into
 * `data/texts/<id>/source.txt` and `data/survey/<date>/texts/<id>/source.txt` (never committed).
 * Skipped when there are none.
 */
class RealBooksTest {
    private val sources: List<File>
        get() {
            val root = System.getProperty("libretto.repoRoot") ?: return emptyList()
            val data = System.getenv("LIBRETTO_DATA")?.let { File(it) } ?: File(root, "data")
            // The tuning texts, and the screening survey's texts (data/survey/<date>/texts/<id>/).
            val dirs = listOf(File(data, "texts")) + (File(data, "survey").listFiles()?.map { File(it, "texts") } ?: emptyList())
            return dirs.flatMap { d -> d.listFiles()?.map { File(it, "source.txt") }?.filter { it.isFile } ?: emptyList() }.sortedBy { it.path }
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
