package libretto.core.catalog

import libretto.core.JsonValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * The catalog reader against the shared fixtures that the Python builder wrote and its validator
 * accepts, and against each refusal docs/formats.md section 15 asks of a reader.
 */
class CatalogReaderTest {
    private fun refusedCodes(json: String): List<String> {
        val (result, _) = CatalogFixtures.read(json.toByteArray())
        if (result !is CatalogReadResult.Refused) fail("accepted: $json".take(300))
        return (result as CatalogReadResult.Refused).problems.map { it.code }
    }

    private fun assertRefused(code: String, tree: JsonValue) {
        val codes = refusedCodes(tree.toJson())
        assertTrue("expected $code, got $codes", code in codes)
    }

    private val one get() = CatalogFixtures.tree(CatalogFixtures.oneFile)

    @Test fun theOneFileFixtureIsReadWhole() {
        val (result, got) = CatalogFixtures.read(CatalogFixtures.oneFile)
        val header = (result as CatalogReadResult.Read).header
        assertEquals(CatalogShape.ONE_FILE, header.shape)
        assertEquals("2026-11-30", header.catalogDate)
        assertEquals("882856fae9ad1534d0df27005293d82df79662459457f27a45c206692f1df773", header.copySha256)
        assertEquals("2026-11-30T19:33:26Z", header.downloadsReadAt)
        assertEquals("libretto_tools.catalog_build", header.toolName)
        assertEquals(Selection.ALL, header.selection)
        assertEquals(RightsRule("none"), header.rights)
        assertEquals(1, header.leftOutNoAudio)
        assertEquals(8, header.recordings)
        assertEquals(listOf(1, 2, 3, 4, 5, 6, 7, 9), got.map { it.id })

        val r = got[0]
        assertEquals("The Quiet Garden", r.title)
        assertEquals("Quiet Garden", r.sortTitle)
        assertEquals(listOf(Person(595734, "Ann", "Author", "1800", "1870", 1870)), r.authors)
        assertEquals("English", r.language)
        assertEquals(listOf(Reader(10, "Reader 10")), r.readers)
        assertTrue(r.oneReader)
        assertEquals(7200, r.seconds)
        assertEquals(3, r.fileCount)
        assertEquals(AudioFile("Chapter 1", 2400, listOf(10), "file_01_64kb.mp3", null, 480000L, "1".repeat(40)), r.files!![0])
        assertEquals(listOf("Children's Fiction"), r.genres)
        assertEquals("A girl finds a garden & a key.\n(Summary by a reader)", r.description)
        assertEquals("item1_librivox", r.iaIdentifier)
        assertEquals(5000L, r.downloads)
        assertEquals(3, r.rank)
        assertEquals(1, r.work)
        assertEquals(TextSource("https://www.gutenberg.org/ebooks/5001", TextSourceKind.GUTENBERG, 5001), r.textSource)
        assertEquals(Offers(readAlong = true, transcript = false, text = false), r.offers)

        val iv = got[1].authors[0]
        assertEquals("Iván", iv.firstName)
        val poems = got.first { it.id == 9 }.files!!
        assertEquals("https://www.archive.org/download/item9b_librivox/poem, part 2_64kb.mp3", poems[1].url)
        assertNull(poems[1].name)
    }

    @Test fun aFileStreamsFromItsArchiveAddressPercentEncoded() {
        val poems = CatalogFixtures.recordings(CatalogFixtures.oneFile).first { it.id == 9 }
        val files = poems.files!!
        assertEquals("https://archive.org/download/${poems.iaIdentifier}/${files[0].name}", files[0].address(poems.iaIdentifier))
        assertEquals(files[1].url, files[1].address(poems.iaIdentifier))
        val odd = files[0].copy(name = "poem, part [2] é.mp3")
        assertEquals("https://archive.org/download/x/poem,%20part%20%5B2%5D%20%C3%A9.mp3", odd.address("x"))
    }

    @Test fun theIndexHasTheSameRecordingsWithoutFiles() {
        val (result, got) = CatalogFixtures.read(CatalogFixtures.index)
        assertEquals(CatalogShape.INDEX, (result as CatalogReadResult.Read).header.shape)
        val whole = CatalogFixtures.recordings(CatalogFixtures.oneFile)
        assertEquals(whole.map { it.copy(files = null) }, got)
    }

    @Test fun eachDetailFileGivesTheFilesOfShapeOne() {
        val whole = CatalogFixtures.recordings(CatalogFixtures.oneFile)
        val index = CatalogFixtures.recordings(CatalogFixtures.index)
        for (r in index) {
            val result = CatalogFixtures.detail(r.id).inputStream().use { CatalogReader.readDetail(it, r) }
            assertEquals(whole.first { it.id == r.id }.files, (result as DetailReadResult.Read).files)
        }
    }

    @Test fun thePreparedCatalogKeepsTheFullCatalogsRanks() {
        val (result, got) = CatalogFixtures.read(CatalogFixtures.prepared)
        assertEquals(Selection.PREPARED, (result as CatalogReadResult.Read).header.selection)
        assertEquals(listOf(1), got.map { it.id })
        assertEquals(3, got[0].rank)
    }

    // --- refusals ------------------------------------------------------------------------------

    @Test fun notJsonIsRefused() {
        assertEquals(listOf("not_json"), refusedCodes("{\"format\":1,"))
        assertEquals(listOf("not_json"), refusedCodes(CatalogFixtures.oneFile.readText().replace("\"downloads\":5000", "\"downloads\":NaN")))
        assertEquals(listOf("not_object"), refusedCodes("[1]"))
        val (bad, _) = CatalogFixtures.read(byteArrayOf('{'.code.toByte(), 0xff.toByte(), '}'.code.toByte()))
        assertEquals("not_json", (bad as CatalogReadResult.Refused).problems[0].code)
    }

    @Test fun anotherFormatOrKindIsRefused() {
        assertEquals(listOf("format"), refusedCodes(one.with("format", int(2)).toJson()))
        assertEquals(listOf("format"), refusedCodes(one.with("format", str("1")).toJson()))
        assertEquals(listOf("format"), refusedCodes(one.with("format", JsonValue.Num(false, 0, 1.0)).toJson()))
        assertEquals(listOf("format"), refusedCodes(one.with("format", null).toJson()))
        assertEquals(listOf("kind"), refusedCodes(one.with("kind", str("libretto-catalog-detail")).toJson()))
    }

    @Test fun aMissingOrWrongHeaderFieldIsRefused() {
        assertRefused("field", one.with("catalog_date", null))
        // A date is YYYY-MM-DD, in ASCII digits: it names the phone's files.
        for (date in listOf("2026-12-01\n", "30 November 2026", "2026-1-30", "2026/11/30", "２０２６-11-30", "../2026-11-30", ""))
            assertRefused("field", one.with("catalog_date", str(date)))
        assertRefused("field", one.with("copy_sha256", str("ABC")))
        assertRefused("field", one.with("selection", str("some")))
        assertRefused("field", one.with("rights", JsonValue.Obj(mapOf("rule" to str("death-year")))))
        assertRefused("field", one.with("left_out", JsonValue.Obj(mapOf("no_audio" to int(-1), "rights" to int(0)))))
        assertRefused("field", one.with("recordings", JsonValue.Obj(emptyMap())))
    }

    @Test fun aMissingOrWrongRecordingFieldIsRefused() {
        for (k in listOf("title", "language", "description", "librivox_url", "one_reader", "seconds", "rank", "work", "offers", "genres", "downloads", "text_source")) {
            assertRefused("field", one.withRecording(0) { it.with(k, null) })
        }
        assertRefused("field", one.withRecording(0) { it.with("rank", JsonValue.Null) })
        assertRefused("field", one.withRecording(0) { it.with("seconds", JsonValue.Num(false, 0, 7200.0)) })
        assertRefused("field", one.withRecording(0) { it.with("seconds", int(-1)) })
        assertRefused("field", one.withRecording(0) { it.with("one_reader", int(1)) })
        assertRefused("field", one.withRecording(0) { it.with("genres", JsonValue.Arr(listOf(int(1)))) })
        assertRefused("field", one.withRecording(0) { it.with("authors", JsonValue.Arr(listOf(JsonValue.Obj(mapOf("id" to int(1)))))) })
        assertRefused("field", one.withRecording(0) { it.with("text_source", JsonValue.Obj(mapOf("url" to str("u"), "kind" to str("ftp"), "gutenberg_id" to JsonValue.Null))) })
        // null where it is allowed
        val ok = one.withRecording(0) { it.with("downloads", JsonValue.Null).with("text_source", JsonValue.Null) }
        assertTrue(CatalogFixtures.read(ok.toJson().toByteArray()).first is CatalogReadResult.Read)
    }

    @Test fun idsMustIncreaseAndRanksBeUniqueFromOne() {
        val list = one.recordings()
        val swapped = one.with("recordings", JsonValue.Arr(listOf(list[1], list[0]) + list.drop(2)))
        assertRefused("ids", swapped)
        assertRefused("rank", one.withRecording(1) { it.with("rank", int(3)) })
        assertRefused("field", one.withRecording(1) { it.with("rank", int(0)) })
    }

    @Test fun theFilesMustAgreeWithTheRecording() {
        assertRefused("file_count", one.withRecording(0) { it.with("file_count", int(2)) })
        assertRefused("file", one.withRecording(0) { r -> r.withFile(0) { it.with("url", str("https://example.org/a.mp3")) } })
        assertRefused("file", one.withRecording(0) { r -> r.withFile(0) { it.with("name", null) } })
        assertRefused("file", one.withRecording(0) { r -> r.withFile(0) { it.with("seconds", int(-5)) } })
        assertRefused("file", one.withRecording(0) { r -> r.withFile(0) { it.with("size", int(-1)) } })
        assertRefused("file", one.withRecording(0) { r -> r.withFile(0) { it.with("sha1", str("ABCDEF")) } })
        assertRefused("file", one.withRecording(0) { r -> r.withFile(0) { it.with("sha1", str("A".repeat(40))) } })
        assertRefused("file_reader", one.withRecording(0) { r -> r.withFile(0) { it.with("readers", JsonValue.Arr(listOf(int(99)))) } })
        assertRefused("one_reader", one.withRecording(1) { it.with("one_reader", bool(true)) })
        assertRefused("field", one.withRecording(0) { it.with("files", null) })
    }

    @Test fun anIndexHoldsNoFiles() {
        val index = CatalogFixtures.tree(CatalogFixtures.index)
        val withFiles = index.withRecording(0) { it.with("files", one.recordings()[0].fields["files"]) }
        assertRefused("field", withFiles)
    }

    @Test fun everyWorkOfTheFullCatalogIsOneOfItsRecordings() {
        assertRefused("work", one.withRecording(0) { it.with("work", int(8)) })
        // The prepared catalog keeps the full catalog's works, which need not be among its own recordings.
        val prepared = CatalogFixtures.tree(CatalogFixtures.prepared).withRecording(0) { it.with("work", int(8)) }
        assertTrue(CatalogFixtures.read(prepared.toJson().toByteArray()).first is CatalogReadResult.Read)
    }

    @Test fun aNumberTheAppCannotHoldIsRefused() {
        assertRefused("too_large", one.withRecording(7) { it.with("id", int(3_000_000_000)) })
    }

    @Test fun aDetailFileForAnotherRecordingOrOfTheWrongSizeIsRefused() {
        val index = CatalogFixtures.recordings(CatalogFixtures.index)
        val first = index[0]
        fun detail(body: String) = CatalogReader.readDetail(body.byteInputStream(), first)
        val good = CatalogFixtures.detail(1).readText()
        assertTrue(detail(good) is DetailReadResult.Read)
        assertTrue(detail(good.replace("\"id\":1,", "\"id\":2,")) is DetailReadResult.Refused)
        assertTrue(detail(good.replace("libretto-catalog-detail", "libretto-catalog")) is DetailReadResult.Refused)
        assertTrue(detail(good.replace("\"format\":1", "\"format\":2")) is DetailReadResult.Refused)
        assertTrue(CatalogFixtures.detail(2).inputStream().use { CatalogReader.readDetail(it, first) } is DetailReadResult.Refused)
        assertTrue(detail(good.replace("\"readers\":[10]", "\"readers\":[11]")) is DetailReadResult.Refused)
    }

    @Test fun readingStopsAtTheFirstProblemsWithoutReadingEverything() {
        val bad = one.withRecording(0) { it.with("rank", int(0)) }.toJson()
        val got = ArrayList<Int>()
        val result = CatalogReader.read(bad.byteInputStream(), object : CatalogSink {
            override fun recording(recording: CatalogRecording) { got += recording.id }
        }, maxProblems = 1)
        assertEquals(1, (result as CatalogReadResult.Refused).problems.size)
        assertEquals(emptyList<Int>(), got)
    }
}
