package libretto.core.companion

import libretto.core.BlockKind
import libretto.core.Blocks
import libretto.core.Chapter
import libretto.core.EditionText
import libretto.core.EditionVersion
import libretto.core.Fixtures
import libretto.core.IncludedText
import libretto.core.Sentences
import libretto.importer.Importer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A chapter heading the importer makes from two blocks ("CHAPTER I." then "A Single Man"): its
 * title joins both, while each block is a sentence of its own. At a place on the first block, the
 * second is after the place, and nothing of it may be sent.
 */
class HeadingTitleTest {
    /** The importer's own fixture, imported, with the included text starting at chapter I (as a pack for a recording of the novel would). */
    private val edition: EditionText by lazy {
        val e = Importer.import(File(Fixtures.repoRoot, "importer/src/test/resources/fixtures/novel.txt").readBytes(), "https://example.org/novel")
        val first = e.chapters.indexOfFirst { it.title.startsWith("CHAPTER I.") }
        val start = e.chapters[first].start
        val blocks = e.blocks.withIndex().filter { it.value.start >= start }
        val sentences = e.sentences.withIndex().filter { it.value.start >= start }
        val end = e.text.length
        val included = IncludedText(
            start, end, "", e.text.substring(start, end),
            Blocks(
                blocks.map { it.index }.toIntArray(), blocks.map { it.value.start - start }.toIntArray(), blocks.map { it.value.end - start }.toIntArray(),
                blocks.map { it.value.chapter ?: -1 }.toIntArray(), blocks.map { BlockKind.valueOf(it.value.kind.uppercase()) }.toTypedArray(),
            ),
            e.chapters.withIndex().filter { it.value.start >= start }.map { (i, c) -> Chapter(i, c.title, c.start - start, c.end - start, c.level) },
            Sentences(
                sentences.map { it.index }.toIntArray(), sentences.map { it.value.start - start }.toIntArray(),
                sentences.map { it.value.end - start }.toIntArray(), sentences.map { it.value.block }.toIntArray(),
            ),
            emptyList(),
        )
        EditionText(EditionVersion(e.textSha256, e.importer), included)
    }

    private fun sentence(text: String): Int {
        val s = edition.included.sentences
        return (0 until s.size).map { s.id(it) }.first { edition.included.sentenceText(it) == text }
    }

    @Test fun theFixtureHasATwoBlockHeadingWithAJoinedTitle() {
        val number = sentence("CHAPTER I.")
        val subtitle = sentence("A Single Man")
        assertEquals("the subtitle is the sentence after the number", edition.included.sentences.indexOf(number) + 1, edition.included.sentences.indexOf(subtitle))
        assertEquals("CHAPTER I. A Single Man", edition.included.chapterOfSentence(number)?.title)
    }

    @Test fun atThePlaceOnTheChapterNumberTheSubtitleIsNotSent() {
        val book = BookSoFar.cut(edition, edition.place(sentence("CHAPTER I.")))!!
        val rec = Recorder(emptyList())
        val d = CompanionDriver(rec, InMemoryRecapStore(), InMemoryConversationStore(), Budget(1200))
        runSync { d.storySoFar(book) }
        runSync { d.ask(book, "What has happened?") }
        runSync { d.explain(book, book.limit) }
        for (c in rec.calls) assertFalse("the subtitle after the place was sent:\n${c.input}", c.input.contains("Single"))
        // The chapter is named by the heading it has so far.
        assertEquals("CHAPTER I.", book.sections().last().title)
        assertTrue(rec.calls.first().input, rec.calls.first().input.contains("== The text of CHAPTER I., from its start up to the reader's place"))
        // The label on the sheet is shown, not sent: it keeps the whole title.
        assertEquals("CHAPTER I. A Single Man", book.label.chapter)
    }

    /**
     * Before issue 62 was fixed, a question asked at "CHAPTER I." sent the subtitle, and the
     * answer could repeat it. That turn is kept in a file of version 2 (no prompt version in it)
     * and is admitted again by edition and limit alone: the next question at the same place sends
     * the subtitle through it.
     */
    @Test fun aTurnKeptBeforeTheSubtitleFixDoesNotBringTheSubtitleBack() {
        val number = sentence("CHAPTER I.")
        val old = Turn(edition.version, number, "What is this chapter called?", "It is called \"A Single Man\".", 1_000)
        val stored = (libretto.core.companion.ConversationJson.decode(
            libretto.core.companion.ConversationJson.encode(listOf(old)).replace("\"libretto_conversation\":4", "\"libretto_conversation\":2").replace(Regex(",\"rules\":\\d+"), ""),
        ) as libretto.core.companion.ConversationJson.Decoded.Ok).turns
        val book = BookSoFar.cut(edition, edition.place(number))!!
        val rec = Recorder(emptyList())
        runSync { CompanionDriver(rec, InMemoryRecapStore(), InMemoryConversationStore(stored), Budget(1200)).ask(book, "What has happened?") }
        for (c in rec.calls) assertFalse("the subtitle after the place was sent through a kept answer:\n${c.input}", c.input.contains("Single"))
        assertFalse(book.mayUse(stored.single()))
        // A turn made under today's rules, kept and read back, is used as before.
        val now = Turn(edition.version, number, "What happened first?", "The chapter began.", 2_000)
        val back = (libretto.core.companion.ConversationJson.decode(libretto.core.companion.ConversationJson.encode(listOf(now))) as libretto.core.companion.ConversationJson.Decoded.Ok).turns
        assertEquals(listOf(now), back)
        assertTrue(book.mayUse(back.single()))
    }

    @Test fun onceTheSubtitleIsReachedTheWholeTitleIsUsed() {
        val book = BookSoFar.cut(edition, edition.place(sentence("A Single Man")))!!
        assertEquals("CHAPTER I. A Single Man", book.sections().last().title)
        val later = BookSoFar.cut(edition, edition.place(edition.included.sentences.id(edition.included.sentences.size - 1)))!!
        assertTrue(later.sections().map { it.title }.contains("CHAPTER I. A Single Man"))
    }
}
