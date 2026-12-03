package io.github.andrepaim.libretto.ui.library

import io.github.andrepaim.libretto.library.HomeShelf
import io.github.andrepaim.libretto.library.SearchQuery
import io.github.andrepaim.libretto.library.ShelfKind
import io.github.andrepaim.libretto.ui.shelves.shelfKey
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Home's list keys its shelves: two shelves of one kind (the catalog of every recording has two by
 * author, two by genre, two by language) must not share a key, or Compose stops the app on scroll.
 */
class ShelfKeysTest {
    private fun shelf(kind: ShelfKind, name: String?) = HomeShelf(kind, name, emptyList(), SearchQuery(name ?: ""))

    @Test fun everyShelfOfTheRealHomeHasItsOwnKey() {
        val shelves = listOf(
            shelf(ShelfKind.READ_ALONG_READY, null), shelf(ShelfKind.SHORT_READS, null), shelf(ShelfKind.POPULAR, null),
            shelf(ShelfKind.AUTHOR, "Lewis Carroll"), shelf(ShelfKind.AUTHOR, "Mark Twain"),
            shelf(ShelfKind.GENRE, "Poetry"), shelf(ShelfKind.GENRE, "Short stories"),
            shelf(ShelfKind.LANGUAGE, "German"), shelf(ShelfKind.LANGUAGE, "Spanish"),
        )
        val keys = shelves.map { shelfKey(it) }
        assertEquals(keys.size, keys.toSet().size)
    }
}
