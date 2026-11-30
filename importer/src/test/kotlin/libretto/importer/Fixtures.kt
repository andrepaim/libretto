package libretto.importer

import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue

object Fixtures {
    val names = listOf("collection.txt", "novel.txt", "books.txt", "oldheader.txt")

    fun bytes(name: String): ByteArray =
        Fixtures::class.java.getResourceAsStream("/fixtures/$name")?.use { it.readBytes() }
            ?: error("missing fixture $name")

    fun edition(name: String): Edition = Importer.import(bytes(name), "https://example.org/$name")

    fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xff) }

    fun blockText(e: Edition, b: Block): String = e.text.substring(b.start, b.end)
    fun sentenceTexts(e: Edition): List<String> = e.sentences.map { e.text.substring(it.start, it.end) }

    /** The structural rules of docs/formats.md section 1. */
    fun checkInvariants(e: Edition, source: ByteArray) {
        assertEquals(sha256(source), e.source.sha256)
        assertEquals(sha256(e.text.toByteArray(Charsets.UTF_8)), e.textSha256)

        // Blocks: ordered, non-overlapping, inside the text, separated by exactly one blank line.
        var previousEnd = -1
        for ((i, b) in e.blocks.withIndex()) {
            assertTrue("block $i empty", b.start < b.end)
            assertTrue("block $i overlaps the previous one", b.start > previousEnd)
            assertTrue("block $i kind ${b.kind}", b.kind in setOf("heading", "paragraph", "verse", "other"))
            if (i > 0) assertEquals("blocks $i separated by one blank line", "\n\n", e.text.substring(previousEnd, b.start))
            val text = e.text.substring(b.start, b.end)
            assertTrue("block $i has a blank line inside", !text.contains("\n\n"))
            assertTrue("block $i not trimmed", text.first() != ' ' && text.last() != ' ' && text.first() != '\n')
            b.chapter?.let { c -> assertTrue("block $i chapter $c", c in e.chapters.indices) }
            previousEnd = b.end
        }
        if (e.blocks.isNotEmpty()) {
            assertEquals(0, e.blocks.first().start)
            assertEquals(e.text.length, e.blocks.last().end)
        }

        // Chapters: ordered; a block's chapter contains it; levels 1 or 2; a level 2 chapter sits inside a level 1.
        for ((i, c) in e.chapters.withIndex()) {
            assertTrue(c.level == 1 || c.level == 2)
            assertTrue(c.start < c.end)
            if (i > 0) assertTrue("chapter order", c.start > e.chapters[i - 1].start)
            if (c.level == 2) {
                val parent = e.chapters.subList(0, i).lastOrNull { it.level == 1 }
                assertNotNull("level 2 chapter $i without a parent", parent)
                assertTrue(parent!!.start <= c.start && c.end <= parent.end)
            }
        }
        for ((i, b) in e.blocks.withIndex()) {
            val c = b.chapter ?: continue
            val ch = e.chapters[c]
            assertTrue("block $i outside its chapter", ch.start <= b.start && b.end <= ch.end)
            // The innermost chapter: no later chapter that also contains the block.
            for (j in c + 1 until e.chapters.size) {
                val o = e.chapters[j]
                assertTrue("block $i is also inside chapter $j", !(o.start <= b.start && b.end <= o.end))
            }
        }
        // Front matter is only at the start.
        val firstInChapter = e.blocks.indexOfFirst { it.chapter != null }
        if (firstInChapter >= 0) {
            for (i in firstInChapter until e.blocks.size) assertNotNull("block $i null after chapters began", e.blocks[i].chapter)
        }

        // Sentences: ordered, each inside one block; words inside one sentence.
        var previousSentenceEnd = -1
        for ((i, s) in e.sentences.withIndex()) {
            val b = e.blocks[s.block]
            assertTrue("sentence $i outside block", b.start <= s.start && s.end <= b.end && s.start < s.end)
            assertTrue("sentence $i overlaps", s.start >= previousSentenceEnd)
            assertTrue(s.firstWord <= s.lastWord)
            previousSentenceEnd = s.end
            if (i > 0) assertTrue(e.sentences[i - 1].block <= s.block)
        }
        var previousWordEnd = -1
        for ((i, w) in e.words.withIndex()) {
            val s = e.sentences[w.sentence]
            assertTrue("word $i outside sentence", s.start <= w.start && w.end <= s.end && w.start < w.end)
            assertTrue("word $i in sentence ${w.sentence} but not in its range", i in s.firstWord..s.lastWord)
            assertTrue("word $i overlaps", w.start >= previousWordEnd)
            assertEquals("word $i norm", Norm.normalizeWord(e.text.substring(w.start, w.end)), w.norm)
            assertTrue(w.norm.isNotEmpty())
            previousWordEnd = w.end
        }
        // Sentences of a block cover all of its words, and the words are exactly rule N1 on the text.
        val expectedWords = Norm.wordSpans(e.text).filter { Norm.normalizeWord(e.text.substring(it.start, it.end)).isNotEmpty() }
        assertEquals(expectedWords, e.words.map { Span(it.start, it.end) })
        for ((i, s) in e.sentences.withIndex()) {
            if (i > 0) assertEquals("sentences leave no word out", e.sentences[i - 1].lastWord + 1, s.firstWord)
        }
        if (e.sentences.isNotEmpty()) {
            assertEquals(0, e.sentences.first().firstWord)
            assertEquals(e.words.size - 1, e.sentences.last().lastWord)
        }
        // A heading is one sentence.
        for ((i, b) in e.blocks.withIndex()) {
            if (b.kind == "heading") assertTrue("heading $i", e.sentences.count { it.block == i } <= 1)
        }
    }
}
