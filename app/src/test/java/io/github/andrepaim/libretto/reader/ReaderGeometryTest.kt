package io.github.andrepaim.libretto.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Follow (P15), the reading line and how far the view is from a place, from the positions of the blocks on screen. */
class ReaderGeometryTest {
    private val h = 900f

    @Test fun followKeepsThePageStillWhileTheSentenceIsInTheUpperTwoThirds() {
        assertNull(Follow.scrollBy(h, top = 100f, bottom = 200f))
        assertNull(Follow.scrollBy(h, top = 0f, bottom = 600f))
    }

    @Test fun whenTheSentencePassesTwoThirdsThePageGlidesItBackToTheTopThird() {
        assertEquals(250f, Follow.scrollBy(h, top = 550f, bottom = 650f)!!, 0.01f)
        // Above the top, after a seek back: down to the top third as well.
        assertEquals(-320f, Follow.scrollBy(h, top = -20f, bottom = 60f)!!, 0.01f)
        // Far off: the same rule.
        assertEquals(4_700f, Follow.scrollBy(h, top = 5_000f, bottom = 5_100f)!!, 0.01f)
    }

    @Test fun aSentenceTallerThanTheBandScrollsThroughAtTheSpeedItIsSpoken() {
        // 1,200 px tall: its spoken point is kept at the top third.
        assertNull(Follow.scrollBy(h, top = 300f, bottom = 1_500f, spoken = 0f))
        assertEquals(600f, Follow.scrollBy(h, top = 300f, bottom = 1_500f, spoken = 0.5f)!!, 0.01f)
        assertEquals(-300f, Follow.scrollBy(h, top = 0f, bottom = 1_500f, spoken = 0f)!!, 0.01f)
    }

    @Test fun theTopThirdIsWhereAJumpPutsTheSentence() {
        assertEquals(300f, Follow.bandTop(h), 0.01f)
    }

    private val bell = ReaderText(TestPacks.bell.edition!!, null)

    @Test fun theReadingLineIsTheFirstSentenceWhoseFirstLineIsWhollyOnScreen() {
        // Block 3 starts 40 px above the top: its first sentence's first line is cut; its second
        // sentence begins on a line 30 px further down, at −10 px; its third begins at +20 px.
        val lineTop = mapOf(4 to 0f, 5 to 30f, 6 to 60f, 7 to 0f)
        val blocks = listOf(VisibleBlock(3, top = -40f, height = 120f), VisibleBlock(4, top = 80f, height = 60f))
        assertEquals(6, ReadingLine.find(blocks, bell) { _, s -> lineTop[s] })
        assertEquals(4, ReadingLine.find(listOf(VisibleBlock(3, top = 0f, height = 120f)), bell) { _, s -> lineTop[s] })
        // A block whose text is not laid out yet is passed over.
        assertEquals(7, ReadingLine.find(blocks, bell) { b, s -> if (b == 3) null else lineTop[s] })
        assertNull(ReadingLine.find(emptyList(), bell) { _, _ -> 0f })
    }

    @Test fun howManyScreensAwayAPlaceIs() {
        val blocks = (10..14).map { VisibleBlock(it, top = (it - 10) * 200f, height = 200f) }
        assertEquals(0.0, ReadingLine.screensAway(12, blocks, 1_000f), 1e-9)
        assertEquals(3.0, ReadingLine.screensAway(30, blocks, 1_000f), 1e-9)
        assertEquals(2.0, ReadingLine.screensAway(0, blocks, 1_000f), 1e-9)
        assertEquals(0.0, ReadingLine.screensAway(12, emptyList(), 1_000f), 1e-9)
    }

    @Test fun aSentenceIsOnScreenWhenAnyOfItIs() {
        assertTrue(ReadingLine.onScreen(top = -10f, bottom = 10f, viewport = h))
        assertFalse(ReadingLine.onScreen(top = -30f, bottom = 0f, viewport = h))
        assertFalse(ReadingLine.onScreen(top = 900f, bottom = 950f, viewport = h))
    }
}
