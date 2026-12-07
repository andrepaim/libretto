package libretto.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EditionTextTest {
    private val e = World.textE

    @Test
    fun aQuoteIsTheFirstTwelveWordsWithTwelveEitherSide() {
        assertEquals(Quote("", "Chapter I", "Alice was beginning to get very tired of sitting by her sister"), e.quoteOf(0))
        val q = e.quoteOf(1)
        assertEquals("Chapter I", q.before)
        assertEquals("Alice was beginning to get very tired of sitting by her sister", q.opening)
        assertEquals("on the bank, and of having nothing to do. Once or twice", q.after)
        // A short sentence: its opening is the whole sentence, and the words after run on.
        assertEquals("Good-bye, feet", e.quoteOf(8).opening)
        assertEquals(Quote("", "", ""), e.quoteOf(99))
    }

    @Test
    fun aQuoteIsFoundOnlyWhereItStandsOnce() {
        assertEquals(6, e.find(e.quoteOf(6)))
        assertEquals(7, World.textE2.find(e.quoteOf(6)))
        assertNull(World.textE3.find(e.quoteOf(6)))
        // Case, accents and punctuation do not count (rule N1).
        val q = e.quoteOf(6)
        assertEquals(6, e.find(q.copy(opening = q.opening.uppercase().replace(",", ""))))
        // The words around it count too: with its context, a repeated sentence is still found once...
        val two = World.edition(World.E3, List(2) { Triple(BlockKind.PARAGRAPH, null, listOf("The same words again.")) }, emptyList())
        assertEquals(0, two.find(two.quoteOf(0)))
        // ...unless the context repeats as well.
        val nine = World.edition(World.E3, List(9) { Triple(BlockKind.PARAGRAPH, null, listOf("The same words again.")) }, emptyList())
        assertNull(nine.find(nine.quoteOf(1)))
    }

    @Test
    fun chaptersAndTheFirstHeading() {
        assertEquals(ChapterRef("Chapter II", 1, 1), e.chapterOf(6))
        assertEquals(5, e.chapterStart(ChapterRef("Chapter II", 1)))
        // The level is not part of the match (P27 step 4): only a tie-break between chapters of one title.
        assertEquals(5, e.chapterStart(ChapterRef("Chapter II", 2)))
        assertNull(e.chapterStart(ChapterRef("Chapter IV", 1)))
        assertEquals(0, e.firstHeading())
        assertEquals(1, World.textE2.firstHeading())
    }

    @Test
    fun theEditionOfAPackIsItsIncludedText() {
        val p = Fixtures.validPack()
        val ed = EditionText.of(p)!!
        assertEquals(p.text.edition, ed.version)
        assertEquals(ChapterRef("CHAPTER II. The Pool of Tears", 1, 1), ed.chapterOf(12))
        assertEquals("The letter 𝔄 was painted on the little door", ed.quoteOf(12).opening)
        assertNull(EditionText.of(Fixtures.validPack("valid-without-text")))
    }
}
