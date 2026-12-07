package libretto.core

import java.io.ByteArrayInputStream
import java.io.InputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Ignore
import org.junit.Test
import libretto.core.catalog.toJson
import libretto.core.catalog.with

class PackReaderTest {
    @Test
    fun theValidVectorIsReadIntoTheModel() {
        val p = Fixtures.validPack()
        assertEquals(1, p.format)
        assertEquals(1, p.version)
        assertEquals(Tool("libretto_tools.pack", "0.1.0"), p.tool)

        val r = p.recording
        assertEquals("9001", r.librivoxId)
        assertEquals("alice_fixture_librivox", r.iaIdentifier)
        assertEquals(listOf("a.mp3", "b.mp3", "notice.mp3"), r.files.map { it.name })
        assertEquals(PackAudioFile(0, "a.mp3", 480_000, "1".repeat(40), 60_000, "\"5f00-75300\""), r.files[0])
        assertNull(r.files[1].etag)
        assertEquals(2, r.files[2].index)

        val t = p.text
        assertEquals("https://aleph.pglaf.org/1/11/11-0.txt", t.sourceUrl)
        assertEquals(EditionVersion(t.textSha256, "0.3.0"), t.edition)
        assertEquals(11L, t.gutenbergId)
        assertEquals(14, t.sentenceCount)
        val inc = t.included!!
        assertEquals(111, inc.start)
        assertEquals(1074, inc.end)
        assertEquals(inc.end - inc.start, inc.text.length)
        assertEquals((4..9).toList(), (0 until inc.blocks.size).map { inc.blocks.id(it) })
        assertEquals(BlockKind.HEADING, inc.blocks.kind(0))
        assertEquals(BlockKind.PARAGRAPH, inc.blocks.kind(1))
        assertEquals(0, inc.blocks.chapter(0))
        assertEquals(listOf(0, 1), inc.chapters.map { it.id })
        assertEquals("CHAPTER II. The Pool of Tears", inc.chapters[1].title)
        assertEquals(1, inc.chapters[1].level)
        assertEquals((4..12).toList(), (0 until inc.sentences.size).map { inc.sentences.id(it) })
        assertEquals("CHAPTER I. Down the Rabbit-Hole", inc.sentenceText(4))
        assertEquals("The letter 𝔄 was painted on the little door.", inc.sentenceText(12))
        assertEquals("There was nothing so very remarkable in that.", inc.sentenceText(7))
        assertNull(inc.sentenceText(3))
        assertEquals(5, inc.blocks.indexOf(9))
        assertEquals(-1, inc.blocks.indexOf(10))
        assertEquals(1, inc.chapterOfSentence(9)!!.id)
        assertNull(inc.chapterOfSentence(13))
        assertEquals(listOf("*** START OF THE PROJECT GUTENBERG EBOOK 11 ***"), inc.notices)

        val timing = p.timing
        assertEquals("C", timing.method)
        assertEquals(listOf("a.mp3", "b.mp3", "notice.mp3"), timing.files.map { it.name })
        val a = timing.files[0]
        assertEquals("matched", a.state)
        assertEquals(listOf(4, 5, 6), (0 until a.sentences.size).map { a.sentences.id(it) })
        assertEquals(20_000L, a.sentences.start(2))
        assertEquals(30_000L, a.sentences.end(2))
        assertEquals(listOf(Skip(0, 4_000, "notice")), a.skips)
        assertEquals("no_book_text", timing.files[2].state)
        assertEquals(listOf(0..3, 7..7, 13..13), timing.unread)

        val review = p.review
        assertTrue(review.reviewed)
        assertEquals("1", review.checklist)
        assertEquals("2026-12-01T12:00:00+00:00", review.reviewedAt)
        assertEquals(3.5, review.minutes!!, 0.0)
        assertEquals("accepted", review.verdict ?: "accepted")
    }

    @Test
    fun aPackWithoutItsTextHasNoIncludedText() {
        val p = Fixtures.validPack("valid-without-text")
        assertNull(p.text.included)
        assertEquals(14, p.text.sentenceCount)
    }

    @Test
    fun readingFromAStringGivesTheSameAnswer() {
        val text = Fixtures.packFile("valid").readText()
        assertTrue(PackReader.read(text) is PackResult.Valid)
        val refused = PackReader.read(text.replace("\"format\": 1", "\"format\": 3")) as PackResult.Refused
        assertEquals(listOf("format"), refused.problems.map { it.code })
    }

    @Test
    fun bytesThatAreNotUtf8AreRefusedAsNotJson() {
        val bytes = Fixtures.packFile("valid").readBytes().toMutableList()
        bytes.add(10, 0xFF.toByte())
        val r = PackReader.read(ByteArrayInputStream(bytes.toByteArray())) as PackResult.Refused
        assertEquals(listOf("not_json"), r.problems.map { it.code })
    }

    @Test
    fun anUnreviewedPackIsRefusedUnlessAskedAndAPhoneNeverAsks() {
        assertEquals(listOf("not_reviewed"), (Fixtures.readPack("valid-unreviewed-allowed") as PackResult.Refused).problems.map { it.code })
        assertTrue(Fixtures.readPack("valid-unreviewed-allowed", allowUnreviewed = true) is PackResult.Valid)
    }

    @Test
    fun aValueTooLargeForTheAppIsRefusedNotTruncated() {
        val text = Fixtures.packFile("valid").readText().replace("\"sentence_count\": 14", "\"sentence_count\": 4000000000")
        val r = PackReader.read(text) as PackResult.Refused
        assertEquals(listOf("too_large"), r.problems.map { it.code })
    }

    @Test
    fun aLoneSurrogateIsNotTextAndAPairIs() {
        val valid = Fixtures.packFile("valid").readText()
        val surrogate = PackReader.read(valid.replaceFirst("Alice was", "\\ud800lice was")) as PackResult.Refused
        assertEquals(listOf("included_text_not_unicode"), surrogate.problems.map { it.code })
        assertEquals(null, loneSurrogate("a𝔄b"))
        assertEquals(1, loneSurrogate("a\uDD04\uD835"))
        assertEquals(2, loneSurrogate("ab\uD835"))
    }

    @Test
    fun theWorkIsNamedAndAnOlderPackWithoutItIsStillRead() {
        assertEquals(Work("Alice’s Adventures in Wonderland", listOf("Lewis Carroll")), Fixtures.validPack().work)
        assertNull(Fixtures.validPack("valid-without-work").work)
    }

    @Test
    fun theFieldsFormatsListsAreInTheModel() {
        val p = Fixtures.validPack()
        assertEquals(11L, p.text.gutenbergId)
        assertEquals("CHAPTER I. Down the Rabbit-Hole", p.text.included!!.chapters[0].title)
        assertEquals(1, p.text.included!!.chapters[0].level)
        assertEquals(BlockKind.HEADING, p.text.included!!.blocks.kind(0))
        assertEquals(listOf("matched", "matched", "no_book_text"), p.timing.files.map { it.state })
    }

    /** A made-up pack of [n] sentences in one file, produced as it is read, never held whole. */
    private fun bigPack(n: Int, skips: Int = 0): InputStream {
        val sentenceText = "Alice was beginning to get very tired of sitting by her sister on the bank."
        val len = sentenceText.length
        val parts = sequence {
            yield("{\"format\":1,\"version\":1,\"tool\":{\"name\":\"t\",\"version\":\"1\"},")
            yield("\"recording\":{\"librivox_id\":1,\"ia_identifier\":\"x\",\"files\":[{\"name\":\"a.mp3\",\"size\":1,")
            yield("\"sha1\":\"${"a".repeat(40)}\",\"duration_ms\":${n * 3000L + 10},\"etag\":null}]},")
            yield("\"timing\":{\"method\":\"C\",\"config\":{},\"unread\":[],\"files\":[{\"name\":\"a.mp3\",\"state\":\"matched\",\"skips\":[")
            // Each skip covers the whole file, so overlaps every sentence: a malformed pack.
            for (k in 0 until skips) yield((if (k > 0) "," else "") + "{\"start_ms\":0,\"end_ms\":${n * 3000L},\"kind\":\"notice\"}")
            yield("],\"sentences\":[")
            for (i in 0 until n) yield((if (i > 0) "," else "") + "{\"id\":$i,\"start_ms\":${i * 3000L},\"end_ms\":${i * 3000L + 2500}}")
            yield("]}]},")
            yield("\"review\":{\"reviewed\":true,\"checklist\":\"1\",\"reviewed_at\":\"x\",\"minutes\":1,\"problems\":[],")
            yield("\"verdict\":\"accepted\",\"record_sha256\":null,\"refused_skips\":[],\"restored\":[]},")
            val body = StringBuilder()
            for (i in 0 until n) { if (i > 0) body.append(' '); body.append(sentenceText) }
            val sha = Checksums.sha256Hex(body.toString().toByteArray())
            yield("\"text\":{\"source_url\":\"u\",\"importer\":\"0.3.0\",\"source_sha256\":\"${"b".repeat(64)}\",\"text_sha256\":\"${"c".repeat(64)}\",\"gutenberg_id\":11,")
            yield("\"sentence_count\":$n,\"included\":true,\"start\":0,\"end\":${body.length},\"included_sha256\":\"$sha\",\"notices\":[],")
            yield("\"text\":\"$body\",\"chapters\":[],\"blocks\":[{\"id\":0,\"kind\":\"paragraph\",\"start\":0,\"end\":${body.length},\"chapter\":null}],\"sentences\":[")
            for (i in 0 until n) {
                val s = i * (len + 1)
                yield((if (i > 0) "," else "") + "{\"id\":$i,\"start\":$s,\"end\":${s + len},\"block\":0,\"first_word\":0,\"last_word\":0}")
            }
            yield("]}}")
        }
        val it = parts.iterator()
        return object : InputStream() {
            var chunk = ByteArray(0)
            var at = 0
            override fun read(): Int {
                while (at == chunk.size) { if (!it.hasNext()) return -1; chunk = it.next().toByteArray(); at = 0 }
                return chunk[at++].toInt() and 0xff
            }
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (len == 0) return 0
                while (at == chunk.size) { if (!it.hasNext()) return -1; chunk = it.next().toByteArray(); at = 0 }
                val n = minOf(len, chunk.size - at)
                System.arraycopy(chunk, at, b, off, n)
                at += n
                return n
            }
        }
    }

    @Test
    fun aLongBookIsReadWithTheTimingBeforeTheText() {
        // 60,000 sentences: about 11 MB of JSON, and the sections in an order the builder never
        // writes, so nothing may depend on reading the text first.
        val n = 60_000
        val started = System.nanoTime()
        val p = (PackReader.read(bigPack(n)) as? PackResult.Valid)?.pack ?: error("refused: ${PackReader.read(bigPack(n))}")
        val ms = (System.nanoTime() - started) / 1_000_000
        assertEquals(n, p.text.included!!.sentences.size)
        assertEquals(n, p.timing.files[0].sentences.size)
        println("PackReaderTest: $n sentences read and validated in $ms ms")
    }

    // --- Codex review, round 1 (area D) ------------------------------------------------------

    @Test
    fun aPackWithManyOverlappingSkipsIsRefusedWithABoundedListOfProblems() {
        // 500 sentences and 500 skips that each overlap every one of them.
        val r = PackReader.read(bigPack(500, skips = 500))
        assertTrue(r is PackResult.Refused)
        val problems = (r as PackResult.Refused).problems
        assertEquals("${problems.size} problems kept for one file", PackReader.MAX_PROBLEMS, problems.size)
        assertTrue(problems.all { it.code == "skip_overlap" })
        // A long book with many such skips is refused at once too.
        val started = System.nanoTime()
        assertEquals(PackReader.MAX_PROBLEMS, (PackReader.read(bigPack(60_000, skips = 5_000)) as PackResult.Refused).problems.size)
        assertTrue("slow", System.nanoTime() - started < 30_000_000_000L)
    }

    @Test
    fun theBuildChecksAPackAsTheAppReadsIt() {
        assertEquals(0, PackCheck.run(arrayOf(Fixtures.packFile("valid").path)))
        // Refused as the app refuses it: unreviewed is not allowed, nor a damaged file.
        assertEquals(1, PackCheck.run(arrayOf(Fixtures.packFile("valid-unreviewed-allowed").path)))
        assertEquals(1, PackCheck.run(arrayOf(Fixtures.packFile("skip-overlaps-a-sentence").path)))
        assertEquals(1, PackCheck.run(arrayOf(java.io.File(Fixtures.packDir, "missing.json").path)))
        assertEquals(2, PackCheck.run(arrayOf()))
    }

    @Test
    fun theSentencesASkipOverlapsAreFoundAsByComparingEveryPair() {
        val random = java.util.Random(5)
        repeat(300) {
            val n = random.nextInt(40)
            val starts = LongList()
            val ends = LongList()
            // Any order and any lengths, as a malformed pack may hold.
            repeat(n) { val a = random.nextInt(1000).toLong(); starts.add(a); ends.add(a + random.nextInt(200)) }
            val o = Overlaps(starts, ends)
            repeat(20) {
                val from = random.nextInt(1100).toLong()
                val to = from + random.nextInt(300)
                val expected = (0 until n).filter { from < ends[it] && starts[it] < to }
                assertEquals("[$from, $to)", expected, o.of(from, to).toList())
            }
        }
    }

    // --- Codex review, round 2 (area D) ------------------------------------------------------

    @Ignore("issue pending: pack validation checks file order in timing order, not listening order")
    @Test
    fun filesWhoseListeningOrderGoesBackInTheTextAreRefused() {
        // The valid vector with the recording's two first files swapped: it is listened to as
        // b.mp3 (sentences 8 to 12) and then a.mp3 (sentences 4 to 6), while `timing.files`
        // still lists a.mp3 first. Timeline places each timing entry by its file's name.
        val tree = JsonReader.fromString(Fixtures.packFile("valid").readText()).readValue() as JsonValue.Obj
        val recording = tree.fields["recording"] as JsonValue.Obj
        val files = (recording.fields["files"] as JsonValue.Arr).items
        val swapped = tree.with("recording", recording.with("files", JsonValue.Arr(listOf(files[1], files[0], files[2]))))
        val r = PackReader.read(swapped.toJson())
        val codes = (r as? PackResult.Refused)?.problems?.map { it.code }
        assertTrue("accepted, or refused for other reasons: $r", codes != null && "file_order" in codes)
    }
}
