package libretto.importer

import libretto.importer.Fixtures.blockText
import libretto.importer.Fixtures.edition
import libretto.importer.Fixtures.sentenceTexts
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ImporterTest {
    private fun blockOf(e: Edition, text: String): Block =
        e.blocks.firstOrNull { blockText(e, it) == text } ?: error("no block \"$text\" in:\n" + e.blocks.joinToString("\n") { "${it.kind}: ${blockText(e, it)}" })

    private fun blockStartingWith(e: Edition, prefix: String): Block =
        e.blocks.firstOrNull { blockText(e, it).startsWith(prefix) } ?: error("no block starting \"$prefix\"")

    private fun titles(e: Edition) = e.chapters.map { it.level to it.title }

    @Test
    fun everyFixtureKeepsTheStructuralRules() {
        for (name in Fixtures.names) {
            val e = edition(name)
            Fixtures.checkInvariants(e, Fixtures.bytes(name))
            assertTrue("$name has chapters", e.chapters.isNotEmpty())
            assertTrue("$name has words", e.words.size > 50)
        }
    }

    @Test
    fun importingTheSameBytesTwiceGivesTheSameFile() {
        for (name in Fixtures.names) {
            val a = EditionJson.write(Importer.import(Fixtures.bytes(name), "https://example.org/x"))
            val b = EditionJson.write(Importer.import(Fixtures.bytes(name).copyOf(), "https://example.org/x"))
            assertArrayEquals(name, a, b)
        }
    }

    @Test
    fun lineEndingsAndByteOrderMarkDoNotChangeTheText() {
        for (name in Fixtures.names) {
            val unix = edition(name)
            val dos = String(Fixtures.bytes(name), Charsets.UTF_8).replace("\n", "\r\n")
            val withBom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + dos.toByteArray(Charsets.UTF_8)
            val e = Importer.import(withBom, "https://example.org/x")
            Fixtures.checkInvariants(e, withBom)
            assertEquals(name, unix.text, e.text)
            assertEquals(name, unix.notices, e.notices)
            assertEquals(name, unix.sentences, e.sentences)
        }
    }

    @Test
    fun aFileWithoutAStartMarkerIsRefused() {
        val error = runCatching { Importer.import("Just some text.\n".toByteArray(), "u") }.exceptionOrNull()
        assertTrue(error is ImportException)
    }

    @Test
    fun invalidUtf8IsRefused() {
        val bytes = "*** START OF THE PROJECT GUTENBERG EBOOK 1 ***\n\nCaf".toByteArray() + byteArrayOf(0xE9.toByte()) + "\n".toByteArray()
        val error = runCatching { Importer.import(bytes, "u") }.exceptionOrNull()
        assertTrue(error is ImportException)
    }

    // Header and footer.

    @Test
    fun currentMarkersAndTheOldEndLineAreRemovedAndKept() {
        val e = edition("collection.txt")
        assertEquals(
            listOf(
                "*** START OF THE PROJECT GUTENBERG EBOOK 99001 ***",
                "End of the Project Gutenberg EBook of Short Stories, by Fiodor Dostoievski",
                "*** END OF THE PROJECT GUTENBERG EBOOK 99001 ***",
            ),
            e.notices,
        )
        assertTrue(e.text.startsWith("SHORT STORIES\n\nBy FIODOR DOSTOIEVSKI\n\n[Illustration]"))
        assertTrue(e.text.endsWith("THE END"))
        assertFalse(e.text.contains("Gutenberg"))
    }

    @Test
    fun markersWrappedOverTwoLinesAndTheLicenceAfterThem() {
        val e = edition("novel.txt")
        assertEquals(
            listOf(
                "*** START OF THE PROJECT GUTENBERG EBOOK PRIDE AND PREJUDICE ***",
                "*** END OF THE PROJECT GUTENBERG EBOOK PRIDE AND PREJUDICE ***",
            ),
            e.notices,
        )
        assertFalse(e.text.contains("LICENSE"))
        assertFalse(e.text.contains("eBook"))
        assertTrue(e.text.endsWith("\"I hope Mr. Bingley will like it, Lizzy.\""))
    }

    @Test
    fun markersWithoutSpacesAndWithThis() {
        val e = edition("books.txt")
        assertEquals("***START OF THIS PROJECT GUTENBERG EBOOK A TALE OF TWO CITIES***", e.notices.first())
        assertEquals("*** END OF THIS PROJECT GUTENBERG EBOOK A TALE OF TWO CITIES ***", e.notices.last())
        assertTrue(e.text.startsWith("A TALE OF TWO CITIES"))
        assertFalse(e.text.contains("98.txt"))
    }

    @Test
    fun theOldSmallPrintHeaderAndAnEndLineWithoutAsterisks() {
        val e = edition("oldheader.txt")
        assertEquals(
            listOf(
                "*END*THE SMALL PRINT! FOR PUBLIC DOMAIN ETEXTS*Ver.04.29.93*END*",
                "End of Project Gutenberg's Frankenstein, by Mary Wollstonecraft (Godwin) Shelley",
            ),
            e.notices,
        )
        assertTrue(e.text.startsWith("Frankenstein,"))
        assertTrue(e.text.endsWith("disunion or dispute."))
    }

    // Blocks.

    @Test
    fun paragraphsAreUnwrappedToOneLine() {
        val e = edition("collection.txt")
        val b = blockStartingWith(e, "One morning")
        assertEquals("paragraph", b.kind)
        assertEquals(
            "One morning, just as I was about to set off to my office, Agrafena, my cook, washerwoman and housekeeper, came in to me and, to my surprise, entered into conversation.",
            blockText(e, b),
        )
    }

    @Test
    fun indentedShortLinesAreVerseAndKeepTheirLineBreaks() {
        val e = edition("collection.txt")
        assertEquals("verse", blockOf(e, "Ohé Lambert! Où est Lambert?\nAs tu vu Lambert?").kind)
        val n = edition("novel.txt")
        val verse = blockStartingWith(n, "Sweet is the breath")
        assertEquals("verse", verse.kind)
        assertEquals(4, blockText(n, verse).split('\n').size)
    }

    @Test
    fun anIndentedWrappedQuotationIsAParagraph() {
        val e = edition("collection.txt")
        val b = blockStartingWith(e, "A true story")
        assertEquals("paragraph", b.kind)
        assertFalse(blockText(e, b).contains('\n'))
    }

    @Test
    fun separatorsIllustrationsAndContentsAreOther() {
        val e = edition("collection.txt")
        assertEquals("other", blockOf(e, "[Illustration]").kind)
        assertEquals("other", blockOf(e, "* * * * *").kind)
        assertEquals("other", blockOf(e, "CONTENTS").kind)
        assertEquals("other", blockOf(e, "THE CROCODILE 163").kind)
        assertEquals("other", blockOf(e, "THE END").kind)
        val n = edition("novel.txt")
        assertEquals("other", blockOf(n, "Produced by Anonymous Volunteers").kind)
        assertEquals("other", blockOf(n, "CHAPTER I. A Single Man\nCHAPTER II. Mr. Bennet Visits").kind)
    }

    @Test
    fun anIllustrationSpanningBlankLinesIsOneBlock() {
        val n = edition("novel.txt")
        val b = blockOf(n, "[Illustration:\n\"He came down to see the place\"\n[Copyright 1894 by George Allen.]]")
        assertEquals("other", b.kind)
    }

    @Test
    fun emphasisMarkersAreRemovedAndRecorded() {
        val e = edition("collection.txt")
        assertFalse(e.text.contains('_'))
        val quote = "A true story of how a gentleman of a certain age and of respectable appearance was swallowed alive by the crocodile in the Arcade, and of the consequences that followed."
        val start = e.text.indexOf(quote)
        assertTrue(Span(start, start + quote.length) in e.emphasis)
        val by = e.text.indexOf("By FIODOR")
        assertTrue(Span(by, by + 2) in e.emphasis)
        val n = edition("novel.txt")
        val her = n.text.indexOf("giving her the preference") + "giving ".length
        assertTrue(Span(her, her + 3) in n.emphasis)
    }

    @Test
    fun aRunOfUnderscoresIsABlankNotEmphasis() {
        val e = edition("oldheader.txt")
        assertTrue(e.text.contains("Mr. ____ had gone."))
    }

    // Chapters.

    @Test
    fun aCollectionHasStoriesAtLevelOneAndTheirPartsAtLevelTwo() {
        val e = edition("collection.txt")
        assertEquals(
            listOf(
                1 to "AN HONEST THIEF", 1 to "THE CROCODILE", 2 to "I", 2 to "II", 1 to "BOBOK",
                1 to "THE DREAM OF A RIDICULOUS MAN", 2 to "I", 2 to "II",
            ),
            titles(e),
        )
        val crocodile = e.chapters[1]
        val partTwo = e.chapters[3]
        assertEquals(partTwo.end, crocodile.end)
        assertEquals(e.text.indexOf("THE CROCODILE\n\nAN EXTRAORDINARY"), crocodile.start)
        // The story's own heading, subtitle and epigraph belong to the story, not to a part.
        assertEquals(1, blockOf(e, "AN EXTRAORDINARY INCIDENT").chapter)
        assertEquals("heading", blockOf(e, "AN EXTRAORDINARY INCIDENT").kind)
        assertEquals(1, blockOf(e, "Ohé Lambert! Où est Lambert?\nAs tu vu Lambert?").chapter)
        assertEquals(2, blockStartingWith(e, "On the thirteenth").chapter)
        assertEquals("heading", blockOf(e, "I").kind)
        assertEquals("heading", blockOf(e, "FROM SOMEBODY'S DIARY").kind)
        assertEquals(4, blockStartingWith(e, "A strange requirement").chapter)
        assertEquals(7, blockOf(e, "THE END").chapter)
        assertEquals(e.chapters[5].end, e.chapters[7].end)
    }

    @Test
    fun frontMatterHasNoChapter() {
        val e = edition("collection.txt")
        for (text in listOf("SHORT STORIES", "CONTENTS", "AN HONEST THIEF 1", "BOOKS, INC.")) assertNull(text, blockOf(e, text).chapter)
        val t = edition("books.txt")
        assertNull(blockOf(t, "A TALE OF TWO CITIES").chapter)
        assertNull(blockOf(t, "By Charles Dickens").chapter)
    }

    @Test
    fun numberedChaptersTakeTheirSubtitle() {
        val e = edition("novel.txt")
        assertEquals(listOf(1 to "CHAPTER I. A Single Man", 1 to "CHAPTER II. Mr. Bennet Visits"), titles(e))
        assertEquals("heading", blockOf(e, "A Single Man").kind)
        assertEquals(0, blockOf(e, "[Illustration]").chapter)
    }

    @Test
    fun booksContainNumberedChapters() {
        val e = edition("books.txt")
        assertEquals(
            listOf(
                1 to "Book the First--Recalled to Life", 2 to "I. The Period", 2 to "II. The Mail",
                1 to "Book the Second--the Golden Thread", 2 to "I. Five Years Later", 2 to "II. A Sight",
            ),
            titles(e),
        )
    }

    @Test
    fun aSalutationInCapitalsIsNotASubtitle() {
        val source = """
            *** START OF THE PROJECT GUTENBERG EBOOK 1 ***




            A NOVEL IN NINE LETTERS


            I

            (FROM PYOTR IVANITCH TO IVAN PETROVITCH)

            DEAR SIR, PYOTR IVANITCH!

            For the last two days I have been, I may say, in pursuit of you, my friend,
            having to talk over most urgent business with you, and I cannot come across
            you anywhere.

                                                 PAGE

            *** END OF THE PROJECT GUTENBERG EBOOK 1 ***
        """.trimIndent().toByteArray()
        val e = Importer.import(source, "u")
        Fixtures.checkInvariants(e, source)
        // The title holds nothing of its own and contains no other title, so it is not a chapter
        // (importer 0.3.0); the letter's number takes the line under it as its title.
        assertEquals(listOf(1 to "I. (FROM PYOTR IVANITCH TO IVAN PETROVITCH)"), titles(e))
        assertEquals("heading", blockOf(e, "(FROM PYOTR IVANITCH TO IVAN PETROVITCH)").kind)
        assertEquals("paragraph", blockOf(e, "DEAR SIR, PYOTR IVANITCH!").kind)
        assertEquals("other", blockOf(e, "PAGE").kind)
    }

    @Test
    fun lettersAndChaptersAreSiblings() {
        val e = edition("oldheader.txt")
        assertEquals(listOf(1 to "Letter 1", 1 to "Chapter 1", 1 to "Chapter 2"), titles(e))
    }

    // Sentences, as the importer applies them to whole fixtures.

    @Test
    fun dialogueFollowedByASpeechVerbIsOneSentence() {
        val s = sentenceTexts(edition("collection.txt"))
        assertTrue(s.toString(), "\"Ach, mein Gott!\" cried the German." in s)
        assertTrue(s.toString(), "\"Here I have come in to have a word with you, sir,\" she began abruptly; \"you really ought to let the little room.\"" in s)
    }

    @Test
    fun aHeadingIsOneSentence() {
        val e = edition("books.txt")
        assertTrue("Book the First--Recalled to Life" in sentenceTexts(e))
        assertTrue("I. The Period" in sentenceTexts(e))
    }

    @Test
    fun titlesAndInitialsDoNotEndSentences() {
        val s = sentenceTexts(edition("books.txt"))
        assertTrue(s.toString(), "Mr. J. T. Lorry walked up hill in the mire by the side of the mail." in s)
        val n = sentenceTexts(edition("novel.txt"))
        assertTrue(n.toString(), "Mr. Bennet replied that he had not." in n)
        assertTrue(n.toString(), "\"How so? how can it affect them?\"" in n)
    }

    @Test
    fun ellipses() {
        val s = sentenceTexts(edition("oldheader.txt"))
        assertTrue(s.toString(), s.any { it.endsWith("public situations with honour and reputation...") })
        assertTrue(s.toString(), "\"Is he dead? ... I cannot tell.\"" in s)
        assertTrue(s.toString(), "I paused." in s)
        assertTrue(s.toString(), "St. Petersburgh, Dec. 11th, 17--" in s)
    }
}
