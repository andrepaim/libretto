package libretto.core.catalog

import libretto.core.JsonValue
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Search, shelves and lookups over the shared fixture, kept in the phone's own compact file. */
class CompactCatalogTest {
    @get:Rule val tmp = TemporaryFolder()
    private val opened = ArrayList<Catalog>()

    @After fun close() = opened.forEach { it.close() }

    private fun open(source: File = CatalogFixtures.oneFile): Catalog = open(source.readBytes())

    private fun open(bytes: ByteArray): Catalog {
        val file = File(tmp.root, "c${opened.size}.lbcat")
        val result = CompactCatalog.build(bytes.inputStream(), file)
        check(result is CatalogReadResult.Read) { "refused: $result" }
        return CompactCatalog.open(file).also { opened += it }
    }

    private fun Catalog.leads(query: String, filter: CatalogFilter = CatalogFilter.NONE) = search(query, filter).works.map { it.leadRecordingId }

    @Test fun theHeaderIsKept() {
        val c = open()
        assertEquals("2026-11-30", c.header.catalogDate)
        assertEquals(Selection.ALL, c.header.selection)
        assertEquals(8, c.header.recordings)
    }

    @Test fun namesAreFoundWithOrWithoutAccentsAndInAnyCase() {
        val c = open()
        val expected = listOf(2, 3, 4, 5)
        assertEquals(expected, c.leads("ivan"))
        assertEquals(expected, c.leads("Iván"))
        assertEquals(expected, c.leads("IVAN"))
        assertEquals(expected, c.leads("  novelist "))
    }

    @Test fun eachWordMatchesTheBeginningOfAWord() {
        val c = open()
        assertEquals(listOf(2, 3, 4), c.leads("cro"))
        assertEquals(listOf(2, 3, 4), c.leads("Crocodile"))
        assertEquals(listOf(5), c.leads("крок"))
        assertEquals(emptyList<Int>(), c.leads("odile"))
    }

    @Test fun severalWordsMustAllMatchOneRecording() {
        val c = open()
        assertEquals(listOf(2, 3, 4), c.leads("ivan crocodile"))
        assertEquals(listOf(2, 3, 4), c.leads("crocodile, ivan!"))
        assertEquals(emptyList<Int>(), c.leads("ann sea"))
    }

    @Test fun theDescriptionIsSearchedToo() {
        val c = open()
        assertEquals(listOf(9), c.leads("sitting"))
        assertEquals(listOf(1), c.leads("girl key"))
    }

    @Test fun worksMatchedByTitleOrNameComeBeforeThoseMatchedOnlyByTheirDescription() {
        val tree = CatalogFixtures.tree(CatalogFixtures.oneFile).withRecording(5) { it.with("description", str("About a quiet crocodile.")) }
        val c = open(tree.toJson().toByteArray())
        // recording 6 is ranked first in the catalog, but matches only in its description
        assertEquals(listOf(2, 3, 4, 6), c.leads("crocodile"))
        assertEquals(listOf(1, 6), c.leads("quiet"))
    }

    @Test fun aWorkGroupsItsRecordingsInRankOrderAndSummarisesThem() {
        val c = open()
        val r = c.search("quiet garden")
        assertEquals(1, r.works.size)
        val w = r.works[0]
        assertEquals(1, w.leadRecordingId)
        assertEquals("The Quiet Garden", w.title)
        assertEquals(listOf(AuthorName(595734, "Ann", "Author")), w.authors)
        assertEquals("English", w.language)
        assertEquals(listOf(1, 7), w.recordingIds)
        assertEquals(2, w.recordingsInWork)
        assertEquals(6900, w.shortestSeconds)
        assertEquals(7200, w.longestSeconds)
        assertTrue(w.offers.readAlong)
        assertEquals(1, r.totalWorks)
        assertEquals(2, r.totalRecordings)
    }

    @Test fun aWorkIsNamedByItsBestRankedRecordingWhicheverOfItsRecordingsMatched() {
        val c = open()
        // Under two hours only recording 7 of "The Quiet Garden" matches; the work is still named by 1, its best-ranked.
        val short = c.search("", CatalogFilter(lengths = setOf(LengthBand.UNDER_2_HOURS)))
        val garden = short.works.single { 7 in it.recordingIds }
        assertEquals(7, garden.leadRecordingId)
        assertEquals(1, garden.workRecordingId)
        assertEquals(1, c.search("quiet garden").works.single().workRecordingId)
        assertEquals(listOf(6, 2, 1, 3, 4, 9, 5), c.search("").works.map { it.workRecordingId })
    }

    @Test fun anAudioFileStreamsFromTheArchiveOrFromAnotherBaseAddress() {
        val c = open()
        val files = c.recording(9)!!.files!!
        assertEquals("https://archive.org/download/item9_librivox/file_01_64kb.mp3", files[0].address("item9_librivox"))
        assertEquals("http://127.0.0.1:8080/a/item9_librivox/file_01_64kb.mp3", files[0].address("item9_librivox", "http://127.0.0.1:8080/a/"))
        // A full address is used as it is, whatever the base.
        assertEquals(files[1].url, files[1].address("item9_librivox", "http://127.0.0.1:8080/a/"))
    }

    @Test fun anEmptyQueryIsEveryWorkByRank() {
        val c = open()
        val r = c.search("")
        assertEquals(listOf(6, 2, 1, 3, 4, 9, 5), r.works.map { it.leadRecordingId })
        assertEquals(7, r.totalWorks)
        assertEquals(8, r.totalRecordings)
        val two = c.search("", limit = 2)
        assertEquals(listOf(6, 2), two.works.map { it.leadRecordingId })
        assertEquals(7, two.totalWorks)
    }

    @Test fun filtersAreAndAcrossGroupsAndOrWithinOne() {
        val c = open()
        assertEquals(listOf(5), c.leads("", CatalogFilter(languages = setOf("Russian"))))
        val short = c.search("", CatalogFilter(lengths = setOf(LengthBand.UNDER_2_HOURS)))
        assertEquals(listOf(6, 2, 7, 3, 4, 9, 5), short.works.map { it.leadRecordingId })
        assertEquals(listOf(7), short.works[2].recordingIds) // recording 1 is two hours, not under
        assertEquals(listOf(6, 9), c.leads("", CatalogFilter(genres = setOf("Poetry"))))
        assertEquals(listOf(6, 2, 9), c.leads("", CatalogFilter(genres = setOf("Poetry", "Short Stories"))))
        assertEquals(listOf(1), c.leads("", CatalogFilter(offers = setOf(Offer.READ_ALONG))))
        assertEquals(listOf(6, 2, 7, 3, 4, 9, 5), c.leads("", CatalogFilter(offers = setOf(Offer.AUDIO_ONLY))))
        assertEquals(listOf(2, 3, 4, 5), c.leads("", CatalogFilter(authorIds = setOf(799249))))
        assertEquals(listOf(2), c.leads("ivan", CatalogFilter(genres = setOf("Short Stories"), languages = setOf("English"))))
        assertEquals(listOf(2, 3, 4), c.leads("", CatalogFilter(lengths = setOf(LengthBand.UNDER_2_HOURS), languages = setOf("English"), genres = setOf("Satire"), authorIds = setOf(799249))))
        assertEquals(emptyList<Int>(), c.leads("", CatalogFilter(lengths = setOf(LengthBand.OVER_10_HOURS))))
        assertEquals(listOf(1), c.leads("", CatalogFilter(lengths = setOf(LengthBand.FROM_2_TO_5_HOURS))))
    }

    @Test fun theShelvesAreFilters() {
        val c = open()
        assertEquals(listOf(1), c.shelf(HomeShelf.ReadAlongReady).works.map { it.leadRecordingId })
        assertEquals(listOf(6, 2, 7, 3, 4, 9, 5), c.shelf(HomeShelf.ShortReads).works.map { it.leadRecordingId })
        assertEquals(listOf(6, 2, 1), c.shelf(HomeShelf.Popular, limit = 3).works.map { it.leadRecordingId })
        assertEquals(listOf(1), c.shelf(HomeShelf.ByAuthor(595734)).works.map { it.leadRecordingId })
        assertEquals(listOf(6, 9), c.shelf(HomeShelf.ByGenre("Poetry")).works.map { it.leadRecordingId })
        assertEquals(listOf(5), c.shelf(HomeShelf.ByLanguage("Russian")).works.map { it.leadRecordingId })
    }

    @Test fun aWorkAndARecordingAreLookedUpByARecordingsId() {
        val c = open()
        val whole = CatalogFixtures.recordings(CatalogFixtures.oneFile)
        assertEquals(whole.filter { it.id in setOf(1, 7) }.sortedBy { it.rank }, c.work(7))
        assertEquals(whole.first { it.id == 9 }, c.recording(9))
        for (r in whole) assertEquals(r, c.recording(r.id))
        assertNull(c.recording(8))
        assertNull(c.work(8))
        assertFalse(8 in c)
        assertTrue(9 in c)
    }

    @Test fun aCatalogTakenFromTheIndexHasNoFiles() {
        val c = open(CatalogFixtures.index)
        assertEquals(CatalogShape.INDEX, c.header.shape)
        assertNull(c.recording(1)!!.files)
        assertEquals(CatalogFixtures.recordings(CatalogFixtures.index), (1..9).mapNotNull { c.recording(it) })
    }

    @Test fun languagesGenresAndAuthorsAreCounted() {
        val c = open()
        assertEquals(listOf(Facet("English", 7, 6), Facet("Russian", 1, 1)), c.languages())
        assertEquals(
            listOf(Facet("Satire", 4, 4), Facet("Children's Fiction", 2, 1), Facet("Poetry", 2, 2), Facet("Short Stories", 1, 1)),
            c.genres(),
        )
        val authors = c.authors()
        assertEquals(3, authors.size)
        assertEquals(AuthorFacet(799249, AuthorName(799249, "Iván", "Novelist"), 4, 4), authors[0])
        assertEquals(AuthorFacet(595734, AuthorName(595734, "Ann", "Author"), 2, 1), authors[1])
        assertEquals("Poet", authors[2].name.lastName)
        assertTrue(authors.none { it.name.lastName == "Various" })
    }

    @Test fun theSameCatalogGivesTheSameBytes() {
        val a = File(tmp.root, "a.lbcat")
        val b = File(tmp.root, "b.lbcat")
        CompactCatalog.build(CatalogFixtures.oneFile.inputStream(), a)
        CompactCatalog.build(CatalogFixtures.oneFile.inputStream(), b)
        assertTrue(a.readBytes().contentEquals(b.readBytes()))
    }

    @Test fun aRefusedCatalogLeavesNoFile() {
        val file = File(tmp.root, "bad.lbcat")
        val bad = CatalogFixtures.tree(CatalogFixtures.oneFile).withRecording(0) { it.with("work", JsonValue.Num(true, 8, 8.0)) }
        val result = CompactCatalog.build(bad.toJson().byteInputStream(), file)
        assertTrue(result is CatalogReadResult.Refused)
        assertFalse(file.exists())
    }

    @Test fun aDamagedFileIsNotOpened() {
        val file = File(tmp.root, "c.lbcat")
        CompactCatalog.build(CatalogFixtures.oneFile.inputStream(), file)
        val bytes = file.readBytes()
        file.writeBytes(bytes.copyOf(bytes.size - 3))
        assertTrue(runCatching { CompactCatalog.open(file) }.exceptionOrNull() is CompactCatalog.DamagedException)
        file.writeBytes(ByteArray(0))
        assertTrue(runCatching { CompactCatalog.open(file) }.exceptionOrNull() is CompactCatalog.DamagedException)
    }

    // --- Codex review, round 1 (area D) ------------------------------------------------------

    /** The store of the shared fixture, and the offsets its footer gives. */
    private fun storeOfTheFixture(): Pair<File, java.nio.ByteBuffer> {
        val file = File(tmp.root, "damaged.lbcat")
        check(CompactCatalog.build(CatalogFixtures.oneFile.inputStream(), file) is CatalogReadResult.Read)
        return file to java.nio.ByteBuffer.wrap(file.readBytes())
    }

    /** Section [i] of the footer (8 sections of 8 bytes, then the 8-byte end mark). */
    private fun java.nio.ByteBuffer.section(i: Int): Int = getLong(capacity() - (8 * 8 + 8) + i * 8).toInt()

    @Test fun aStoreWithADamagedRecordingCountIsRefusedAsDamaged() {
        val (file, buf) = storeOfTheFixture()
        // The count of recordings, at the start of section 0, damaged on the disk.
        buf.putInt(buf.section(0), Int.MAX_VALUE)
        file.writeBytes(buf.array())
        val thrown = try { CompactCatalog.open(file).close(); null } catch (t: Throwable) { t }
        assertTrue("open threw $thrown", thrown is CompactCatalog.DamagedException)
    }

    @Test fun aStoreDamagedAnywhereIsRefusedOrReadWithoutAnyOtherFailure() {
        val (file, clean) = storeOfTheFixture()
        val bytes = clean.array().copyOf()
        val random = java.util.Random(11)
        repeat(400) {
            val damaged = bytes.copyOf()
            // One to three bytes changed, between the magic number and the end mark.
            repeat(1 + random.nextInt(3)) { damaged[8 + random.nextInt(damaged.size - 16)] = random.nextInt(256).toByte() }
            file.writeBytes(damaged)
            try {
                val c = CompactCatalog.open(file)
                for (q in listOf("", "a", "the", "crocodile", "ivan sea")) c.search(q)
                for (id in 1..9) { c.recording(id); c.work(id) }
                c.languages(); c.genres(); c.authors(50)
            } catch (e: CompactCatalog.DamagedException) {
                // refused: fine
            }
        }
    }

    @Test fun aStoreWithADamagedPostingIsRefusedOrSearchedWithoutCrashing() {
        val (file, buf) = storeOfTheFixture()
        // The first term of the word list, and its list of recordings damaged: one recording,
        // number 126, in a catalog of 8.
        val terms = buf.section(4)
        val termCount = buf.getInt(terms)
        val termBytesAt = terms + 4 + 2 * 4 * (termCount + 1)
        val firstLength = buf.getInt(terms + 8) - buf.getInt(terms + 4)
        val first = String(buf.array(), termBytesAt + buf.getInt(terms + 4), firstLength, Charsets.UTF_8)
        val postings = buf.section(5)
        buf.put(postings, 1.toByte())
        buf.put(postings + 1, 127.toByte())
        file.writeBytes(buf.array())
        val c = try { CompactCatalog.open(file) } catch (e: CompactCatalog.DamagedException) { return } // refused: fine
        opened += c
        try {
            c.search(first)
        } catch (e: CompactCatalog.DamagedException) {
            // refused when read: fine
        }
    }

    @Test fun aWorkMatchedInItsTitleIsOrderedByItsBestRankedMatchingRecording() {
        // Work 9 (Sea Songs): recording 6 (rank 1) matches "zebra" only in its description,
        // recording 9 (rank 7) in its title. Work 2: recording 2 (rank 2) matches in its title.
        // Both works are matched in a title; work 9's best matching recording has rank 1.
        val tree = CatalogFixtures.tree(CatalogFixtures.oneFile)
        val ids = tree.recordings().map { (it.fields["id"] as JsonValue.Num).long.toInt() }
        var changed = tree
        changed = changed.withRecording(ids.indexOf(6)) { it.with("work", int(9)).with("description", str("A zebra in the poems.")) }
        changed = changed.withRecording(ids.indexOf(9)) { it.with("title", str("Zebra Songs")) }
        changed = changed.withRecording(ids.indexOf(2)) { it.with("title", str("The Zebra Tale")) }
        val c = open(changed.toJson().toByteArray())
        assertEquals(listOf(6, 2), c.leads("zebra"))
    }

    // --- Codex review, round 2 (area D) ------------------------------------------------------

    @Test fun aRecordOffsetDamagedToItsNeighboursIsRefusedNotReadAsTheNeighbour() {
        val (file, buf) = storeOfTheFixture()
        // Section 0: n, then n each of ids, ranks, works, seconds, languages, flags, then n + 1
        // record offsets. The second recording's offset damaged to equal the first's.
        val n = buf.getInt(buf.section(0))
        val recordAt = buf.section(0) + 4 + 6 * 4 * n
        buf.putInt(recordAt + 4, buf.getInt(recordAt))
        file.writeBytes(buf.array())
        assertNull("looking up recording 2: ${lookUp(file, 2)}", lookUp(file, 2))
        // An id damaged into another that keeps the ids in order (7 into 8): its record is
        // recording 7's, which is not the one asked for.
        val (file2, buf2) = storeOfTheFixture()
        val idsAt = buf2.section(0) + 4
        assertEquals(7, buf2.getInt(idsAt + 4 * 6))
        buf2.putInt(idsAt + 4 * 6, 8)
        file2.writeBytes(buf2.array())
        assertNull("looking up recording 8: ${lookUp(file2, 8)}", lookUp(file2, 8))
    }

    /** What looking [id] up in the store [file] returned, or null when the store was refused as damaged. */
    private fun lookUp(file: File, id: Int): String? = try {
        val c = CompactCatalog.open(file).also { opened += it }
        "it returned recording ${c.recording(id)?.id}"
    } catch (e: CompactCatalog.DamagedException) {
        null
    }

    /** The fixture with the author of recordings 1 and 7 ("The Quiet Garden") given [id]. */
    private fun withAuthorId(id: Long): ByteArray {
        val tree = CatalogFixtures.tree(CatalogFixtures.oneFile)
        val ids = tree.recordings().map { (it.fields["id"] as JsonValue.Num).long.toInt() }
        var changed = tree
        for (r in listOf(1, 7)) changed = changed.withRecording(ids.indexOf(r)) { rec ->
            val authors = (rec.fields["authors"] as JsonValue.Arr).items.map { (it as JsonValue.Obj).with("id", int(id)) }
            rec.with("authors", JsonValue.Arr(authors))
        }
        return changed.toJson().toByteArray()
    }

    @Test fun authorIdsFrom1To2147483646AreKeptAndOthersRefused() {
        // The largest id a catalog may give: kept, and found again by Search.
        val c = open(withAuthorId(2_147_483_646))
        assertEquals(listOf(2_147_483_646), c.search("quiet").works.single().authors.map { it.id })
        // Outside 1 to 2147483646 the catalog is refused when read (the store keeps id + 1, and 0 for none).
        for (id in listOf(Int.MAX_VALUE.toLong(), 0L, -1L, -5L)) {
            val (result, _) = CatalogFixtures.read(withAuthorId(id))
            assertEquals("author id $id", listOf("field"), (result as? CatalogReadResult.Refused)?.problems?.map { it.code }?.distinct())
        }
    }
}
