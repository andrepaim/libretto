package io.github.andrepaim.libretto.catalog

import android.database.sqlite.SQLiteDatabase
import libretto.core.catalog.AuthorName
import libretto.core.catalog.CatalogFilter
import libretto.core.catalog.CatalogJson
import libretto.core.catalog.CatalogReadResult
import libretto.core.catalog.CatalogReader
import libretto.core.catalog.CatalogRecording
import libretto.core.catalog.Offers
import libretto.core.catalog.SearchResult
import libretto.core.catalog.WorkResult
import libretto.importer.Norm
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.zip.Deflater

/**
 * The other candidate for keeping the catalog, measured against [libretto.core.catalog.CompactCatalog]:
 * Android's own SQLite with a full-text index (FTS4, no new dependency). It lives in the device
 * tests only, because it was not chosen. Words are put in N1's form before SQLite sees them, so
 * accents and case behave as in the compact store; a word of the query matches the beginning of a
 * word (`word*`), and works matched in a title or name come first, as there. It answers searches with
 * a query and a language filter, which is what the benchmark measures.
 */
class SqliteCandidate private constructor(private val db: SQLiteDatabase) : AutoCloseable {
    companion object {
        fun build(stream: InputStream, file: File): CatalogReadResult {
            file.delete()
            val db = SQLiteDatabase.openOrCreateDatabase(file, null)
            var ok = false
            try {
                db.execSQL("PRAGMA journal_mode=OFF")
                db.execSQL("PRAGMA synchronous=OFF")
                db.execSQL(
                    "CREATE TABLE recordings(seq INTEGER PRIMARY KEY, id INTEGER UNIQUE, rank INTEGER, work INTEGER, seconds INTEGER, " +
                        "language TEXT, flags INTEGER, title TEXT, authors TEXT, detail BLOB)",
                )
                db.execSQL("CREATE TABLE genres(seq INTEGER, genre TEXT)")
                db.execSQL("CREATE VIRTUAL TABLE search USING fts4(names, description, prefix=\"1,2,3\")")
                val insert = db.compileStatement("INSERT INTO recordings VALUES(?,?,?,?,?,?,?,?,?,?)")
                val genre = db.compileStatement("INSERT INTO genres VALUES(?,?)")
                val text = db.compileStatement("INSERT INTO search(docid, names, description) VALUES(?,?,?)")
                val deflater = Deflater()
                val chunk = ByteArray(16 * 1024)
                var seq = 0L
                db.beginTransaction()
                val result = CatalogReader.read(stream, { r: CatalogRecording ->
                    insert.clearBindings()
                    insert.bindLong(1, seq); insert.bindLong(2, r.id.toLong()); insert.bindLong(3, r.rank.toLong())
                    insert.bindLong(4, r.work.toLong()); insert.bindLong(5, r.seconds.toLong()); insert.bindString(6, r.language)
                    insert.bindLong(7, (if (r.offers.readAlong) 1L else 0L) or (if (r.offers.transcript) 2L else 0L) or (if (r.offers.text) 4L else 0L))
                    insert.bindString(8, r.title)
                    insert.bindString(9, r.authors.joinToString("\u001f") { "${it.id ?: ""}\u001e${it.firstName}\u001e${it.lastName}" })
                    deflater.reset()
                    deflater.setInput(CatalogJson.recording(r).toByteArray())
                    deflater.finish()
                    val out = ByteArrayOutputStream()
                    while (!deflater.finished()) out.write(chunk, 0, deflater.deflate(chunk))
                    insert.bindBlob(10, out.toByteArray())
                    insert.executeInsert()
                    for (g in r.genres) { genre.bindLong(1, seq); genre.bindString(2, g); genre.executeInsert() }
                    val names = StringBuilder(r.title)
                    for (p in r.authors + r.translators) names.append(' ').append(p.firstName).append(' ').append(p.lastName)
                    text.bindLong(1, seq)
                    text.bindString(2, Norm.words(names.toString()).joinToString(" "))
                    text.bindString(3, Norm.words(r.description).joinToString(" "))
                    text.executeInsert()
                    seq++
                })
                deflater.end()
                if (result is CatalogReadResult.Read) {
                    db.execSQL("CREATE INDEX genres_seq ON genres(seq)")
                    db.execSQL("INSERT INTO search(search) VALUES('optimize')")
                    db.setTransactionSuccessful()
                    ok = true
                }
                db.endTransaction()
                return result
            } finally {
                db.close()
                if (!ok) file.delete()
            }
        }

        fun open(file: File): SqliteCandidate {
            val db = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY)
            db.rawQuery("SELECT count(*) FROM recordings", null).use { it.moveToFirst() }
            return SqliteCandidate(db)
        }
    }

    override fun close() = db.close()

    fun search(query: String, filter: CatalogFilter = CatalogFilter.NONE, limit: Int = 50): SearchResult {
        val words = Norm.words(query).distinct()
        val language = if (filter.languages.isEmpty()) "" else
            " AND r.language IN (" + filter.languages.joinToString(",") { "'" + it.replace("'", "''") + "'" } + ")"
        fun grouped(match: String?): List<Array<Any?>> {
            val where = if (match == null) "1" else "r.seq IN (SELECT docid FROM search WHERE search MATCH ?)"
            val sql = "SELECT r.work, MIN(r.rank), r.id, r.title, r.authors, r.language, COUNT(*), MIN(r.seconds), MAX(r.seconds), " +
                "MAX(r.flags & 1), MAX(r.flags & 2), MAX(r.flags & 4), group_concat(r.id) FROM recordings r WHERE $where$language " +
                "GROUP BY r.work ORDER BY MIN(r.rank)"
            val rows = ArrayList<Array<Any?>>()
            db.rawQuery(sql, if (match == null) null else arrayOf(match)).use { c ->
                while (c.moveToNext()) {
                    rows += if (rows.size < limit * 2) arrayOf(c.getInt(0), c.getInt(1), c.getInt(2), c.getString(3), c.getString(4),
                        c.getString(5), c.getInt(6), c.getInt(7), c.getInt(8), c.getInt(9), c.getInt(10), c.getInt(11), c.getString(12))
                    else arrayOf(c.getInt(0), null, null, null, null, null, c.getInt(6))
                }
            }
            return rows
        }
        val all = grouped(if (words.isEmpty()) null else words.joinToString(" ") { "$it*" })
        val inNames = if (words.isEmpty()) all else grouped(words.joinToString(" ") { "names:$it*" })
        val first = inNames.map { it[0] as Int }.toHashSet()
        val ordered = inNames + all.filter { it[0] as Int !in first }
        val works = ordered.take(limit).mapNotNull { row ->
            if (row[2] == null) return@mapNotNull null
            WorkResult(
                row[2] as Int, row[3] as String,
                (row[4] as String).split('\u001f').filter { it.isNotEmpty() }.map { p ->
                    val (id, f, l) = p.split('\u001e'); AuthorName(id.toIntOrNull(), f, l)
                },
                row[5] as String, (row[12] as String).split(',').map { it.toInt() }, row[6] as Int, row[7] as Int, row[8] as Int,
                Offers(row[9] != 0, row[10] != 0, row[11] != 0),
            )
        }
        return SearchResult(works, ordered.size, all.sumOf { it[6] as Int })
    }
}
