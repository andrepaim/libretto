package io.github.andrepaim.libretto.ui.search

import io.github.andrepaim.libretto.library.Filters
import org.junit.Assert.assertEquals
import org.junit.Test

/** What "Nothing found" says: it speaks of filters only when some are set. */
class NoResultWordsTest {
    @Test fun wordsWithoutFiltersDoNotBlameFilters() {
        assertEquals(NoResultWords.WORDS, NoResultWords.of("xqzvwk", Filters()))
    }

    @Test fun wordsWithFiltersSayBoth() {
        assertEquals(NoResultWords.WORDS_AND_FILTERS, NoResultWords.of("xqzvwk", Filters(language = "German")))
    }

    @Test fun filtersAloneSaySo() {
        assertEquals(NoResultWords.FILTERS, NoResultWords.of(" ", Filters(language = "German")))
    }
}
