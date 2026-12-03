package io.github.andrepaim.libretto.ui.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The filter sheet's long lists (49 languages, every genre): the most common few, and More for the rest. */
class SheetChipsTest {
    private val languages = listOf("English", "German", "Spanish", "French", "Italian", "Dutch", "Portuguese", "Latin")

    @Test fun aLongListShowsTheFirstFewAndOffersTheRest() {
        val s = SheetChips.of(languages, chosen = null, expanded = false)
        assertEquals(languages.take(SheetChips.FEW), s.shown)
        assertTrue(s.more)
    }

    @Test fun theChosenOneIsShownEvenWhenItIsFurtherDown() {
        val s = SheetChips.of(languages, chosen = "Latin", expanded = false)
        assertEquals(languages.take(SheetChips.FEW) + "Latin", s.shown)
        assertTrue(s.more)
    }

    @Test fun moreShowsEveryChoice() {
        val s = SheetChips.of(languages, chosen = "Latin", expanded = true)
        assertEquals(languages, s.shown)
        assertFalse(s.more)
    }

    @Test fun aShortListIsShownWholeWithoutMore() {
        val s = SheetChips.of(languages.take(3), chosen = null, expanded = false)
        assertEquals(languages.take(3), s.shown)
        assertFalse(s.more)
        // One more than the few is not worth a More chip: it would take the same room.
        assertFalse(SheetChips.of(languages.take(SheetChips.FEW + 1), chosen = null, expanded = false).more)
    }
}
