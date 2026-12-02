package io.github.andrepaim.libretto.catalog

import libretto.core.catalog.Catalog
import libretto.core.catalog.CatalogReadResult
import libretto.core.catalog.CompactCatalog
import java.io.File

/** The shared made-up catalogs of testdata/catalog/, and catalogs made from them for one test. */
object CatalogFiles {
    private val fixtures = File(System.getProperty("libretto.repoRoot") ?: error("libretto.repoRoot is not set"), "testdata/catalog")
    val full: ByteArray get() = File(fixtures, "one-file/catalog.json").readBytes()
    val prepared: ByteArray get() = File(fixtures, "prepared/catalog.json").readBytes()

    /** [bytes] as the phone keeps it, opened. */
    fun open(bytes: ByteArray, dir: File): Catalog {
        val file = File(dir, "c-${System.nanoTime()}.lbcat")
        val r = CompactCatalog.build(bytes.inputStream(), file)
        check(r is CatalogReadResult.Read) { "refused: $r" }
        return CompactCatalog.open(file)
    }

    /** [bytes] of a later date. */
    fun dated(bytes: ByteArray, date: String): ByteArray =
        String(bytes, Charsets.UTF_8).replace("\"catalog_date\":\"2026-11-30\"", "\"catalog_date\":\"$date\"").toByteArray(Charsets.UTF_8)

    /**
     * [bytes] without recording [id], as a later catalog that no longer lists it would be: the
     * builder writes compact JSON, one object per recording in `recordings`.
     */
    fun without(bytes: ByteArray, id: Int): ByteArray {
        val s = String(bytes, Charsets.UTF_8)
        val start = s.indexOf("{\"id\":$id,")
        check(start > 0) { "no recording $id" }
        var depth = 0
        var inString = false
        var i = start
        while (true) {
            val c = s[i]
            if (inString) {
                if (c == '\\') i++ else if (c == '"') inString = false
            } else when (c) {
                '"' -> inString = true
                '{', '[' -> depth++
                '}', ']' -> { depth--; if (depth == 0) break }
            }
            i++
        }
        var end = i + 1
        var from = start
        // The comma that separates it from its neighbour goes with it.
        if (s[end] == ',') end++ else if (s[from - 1] == ',') from--
        return (s.substring(0, from) + s.substring(end)).toByteArray(Charsets.UTF_8)
    }
}
