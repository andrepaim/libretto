package io.github.andrepaim.libretto.ui.reader

import org.junit.Assert.assertEquals
import org.junit.Test

/** How TalkBack names a sentence or phrase in its actions (#38): its first words. */
class OpeningWordsTest {
    @Test fun aShortSentenceWhole() {
        assertEquals("Nobody waved.", openingWords("  Nobody   waved. "))
    }

    @Test fun aLongOneByItsFirstSixWords() {
        assertEquals("It was a wonderful night, such…", openingWords("It was a wonderful night, such a night as is only possible when we are young."))
    }
}
