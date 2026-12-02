package io.github.andrepaim.libretto.reader

import libretto.core.BlockKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The book text as the reader lays it out: blocks, their sentences, and the sentence under an offset. */
class ReaderTextTest {
    private val bell = TestPacks.bell
    private val text = ReaderText(bell.edition!!, TestPacks.rules(bell, linked = 2).map)

    @Test fun blocksInTextOrderWithTheirKindsAndText() {
        assertEquals(8, text.blockCount)
        assertEquals(
            listOf(BlockKind.HEADING, BlockKind.OTHER, BlockKind.HEADING, BlockKind.PARAGRAPH, BlockKind.VERSE, BlockKind.PARAGRAPH, BlockKind.HEADING, BlockKind.PARAGRAPH),
            (0 until text.blockCount).map { text.kind(it) },
        )
        assertEquals("The bell had not rung for forty years. Its rope hung slack in the dark. The keeper swept beneath it every morning.", text.text(3))
        assertEquals("Ring once for morning,\nRing twice for night.", text.text(4))
    }

    @Test fun eachBlockKnowsItsSentencesAndTheirOffsetsInIt() {
        assertEquals(listOf(4, 5, 6), text.sentenceIds(3).toList())
        assertEquals(39 until 71, text.sentenceRange(5))
        assertEquals(0 until 8, text.sentenceRange(0))
        assertEquals(4, text.blockOf(7))
        assertEquals(-1, text.blockOf(99))
        assertNull(text.sentenceRange(99))
    }

    @Test fun theSentenceUnderAnOffset() {
        assertEquals(4, text.sentenceAt(3, 0))
        assertEquals(4, text.sentenceAt(3, 37)) // the full stop
        assertEquals(4, text.sentenceAt(3, 38)) // the space after it belongs to the sentence before
        assertEquals(5, text.sentenceAt(3, 39))
        assertEquals(6, text.sentenceAt(3, text.text(3).length)) // the end of the block
        assertEquals(6, text.sentenceAt(3, 10_000))
        assertEquals(4, text.sentenceAt(3, -3))
        assertEquals(3, text.sentenceAt(2, 15)) // the heading's second sentence
        assertNull(text.sentenceAt(42, 0))
    }

    @Test fun sentencesNeverReadAloudAreKnownAndLabelledOncePerRun() {
        assertTrue(text.neverReadAloud(1))
        assertTrue(text.neverReadAloud(9))
        assertFalse(text.neverReadAloud(8))
        assertTrue(text.allNeverReadAloud(1))
        assertFalse(text.allNeverReadAloud(5)) // one of its two sentences was read
        assertEquals(listOf(1), (0 until text.blockCount).filter { text.startsUnreadRun(it) })
        // Without a timing map nothing is "not read aloud": there is no recording to compare with.
        val untimed = ReaderText(bell.edition!!, null)
        assertFalse(untimed.neverReadAloud(1))
        assertEquals(emptyList<Int>(), (0 until untimed.blockCount).filter { untimed.startsUnreadRun(it) })
    }

    @Test fun paragraphsAreIndentedExceptAfterAHeading() {
        assertFalse(text.indentFirstLine(3))
        assertTrue(text.indentFirstLine(5)) // after verse
        assertFalse(text.indentFirstLine(7))
        assertFalse(text.indentFirstLine(4)) // verse is never indented
    }

    @Test fun chaptersAndTheContents() {
        assertEquals("CHAPTER I. The Tower", text.chapterOf(3)?.title)
        assertEquals("THE BELL", text.chapterOf(1)?.title)
        assertEquals(listOf("THE BELL" to 0, "CHAPTER I. The Tower" to 2, "CHAPTER II. The Rope" to 6), text.contents.map { it.chapter.title to it.firstBlock })
    }

    @Test fun aHeadingWithANumberAndATitleIsSetOnTwoLines() {
        val h = text.display(2)
        assertEquals("CHAPTER I\nThe Tower", h.text)
        assertEquals(9, h.numberLength)
        // Sentence 2 is "CHAPTER I." and sentence 3 "The Tower".
        assertEquals(0 until 9, h.toDisplay(text.sentenceRange(2)!!))
        assertEquals(10 until 19, h.toDisplay(text.sentenceRange(3)!!))
        assertEquals(12, h.toSource(10 + 1))
        assertEquals(3, text.sentenceAt(2, h.toSource(12)))
        assertEquals(2, text.sentenceAt(2, h.toSource(9))) // the line break stands for ". "
    }

    @Test fun otherBlocksAreShownAsTheyStand() {
        val title = text.display(0)
        assertEquals("THE BELL", title.text)
        assertEquals(0, title.numberLength)
        assertEquals(0 until 8, title.toDisplay(0 until 8))
        assertEquals(text.text(3), text.display(3).text)
        val lantern = ReaderText(TestPacks.lantern.edition!!, null)
        assertEquals("I", lantern.display(1).text) // a number alone is the heading's title
        assertEquals(0, lantern.display(1).numberLength)
    }
}
