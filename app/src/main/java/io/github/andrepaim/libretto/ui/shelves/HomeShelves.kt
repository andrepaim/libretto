package io.github.andrepaim.libretto.ui.shelves

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.github.andrepaim.libretto.library.HomeShelf
import io.github.andrepaim.libretto.library.WorkSummary
import io.github.andrepaim.libretto.ui.library.LibraryWords
import io.github.andrepaim.libretto.ui.library.ShelfHead
import io.github.andrepaim.libretto.ui.library.WorkLine
import io.github.andrepaim.libretto.ui.library.WorkTile
import io.github.andrepaim.libretto.ui.theme.Libretto

/** What Home shows of the catalog, and what it can ask for. */
class HomeLibrary(
    val shelves: List<HomeShelf>,
    val onOpenWork: (WorkSummary) -> Unit,
    val onSeeAll: (HomeShelf) -> Unit,
    val bottomBar: @Composable () -> Unit,
    val newIds: Set<String> = emptySet(),
    val sync: io.github.andrepaim.libretto.data.SyncStatus? = null,
    val lastSync: Long = 0L,
    val refresh: () -> Unit = {},
    val explore: () -> Unit = {},
    val continuing: List<io.github.andrepaim.libretto.library.ShelfEntry> = emptyList(),
    val onContinue: (io.github.andrepaim.libretto.library.ShelfEntry) -> Unit = {},
    val myBooks: () -> Unit = {},

)

/**
 * A shelf's key in Home's list: its kind and its name, since there are two shelves by author, two
 * by genre and two by language (a key used twice stops the app as soon as the list scrolls).
 */
internal fun shelfKey(shelf: HomeShelf): String = if (shelf.name == null) shelf.kind.name else "${shelf.kind.name}:${shelf.name}"

/** At the largest text a shelf becomes rows, this many before its "See all". */
private const val ROWS_AT_LARGE_TEXT = 4

/**
 * One shelf of Home (home.html: Read-along ready, Short reads under 2 hours, Popular, by author,
 * by genre, by language): a row of tiles, or rows at the largest text. [leading] goes first: the
 * build's own book on the read-along shelf.
 */
fun LazyListScope.catalogShelf(shelf: HomeShelf, library: HomeLibrary, leading: (@Composable () -> Unit)?) {
    val key = shelfKey(shelf)
    item(key = "shelf-head-$key") {
        ShelfHead(LibraryWords.shelfTitle(shelf), { library.onSeeAll(shelf) }, Modifier.testTag("shelf-${shelf.kind.name}"))
    }
    item(key = "shelf-$key") {
        if (Libretto.largeText) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (leading != null) Row(Modifier.padding(horizontal = 16.dp)) { leading() }
                for (w in shelf.works.take(ROWS_AT_LARGE_TEXT)) WorkLine(w, shelf.kind, { library.onOpenWork(w) }, fresh = w.availableIds.any(library.newIds::contains))
            }
        } else {
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (leading != null) item { leading() }
                items(shelf.works, key = { it.id }) { w -> WorkTile(w, shelf.kind, { library.onOpenWork(w) }, fresh = w.availableIds.any(library.newIds::contains)) }
            }
        }
    }
}
