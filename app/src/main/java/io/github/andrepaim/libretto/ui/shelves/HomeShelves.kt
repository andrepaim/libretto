package io.github.andrepaim.libretto.ui.shelves

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.andrepaim.libretto.R
import io.github.andrepaim.libretto.library.HomeShelf
import io.github.andrepaim.libretto.library.WorkSummary
import io.github.andrepaim.libretto.ui.MiniPlayer
import io.github.andrepaim.libretto.ui.components.ActionButton
import io.github.andrepaim.libretto.ui.components.ActionKind
import io.github.andrepaim.libretto.ui.components.ActionRow
import io.github.andrepaim.libretto.ui.components.CoverSize
import io.github.andrepaim.libretto.ui.home.BookCard
import io.github.andrepaim.libretto.ui.home.MiniPlayerBar
import io.github.andrepaim.libretto.ui.library.LibraryWords
import io.github.andrepaim.libretto.ui.library.OfferLabels
import io.github.andrepaim.libretto.ui.library.ShelfHead
import io.github.andrepaim.libretto.ui.library.WorkCover
import io.github.andrepaim.libretto.ui.library.WorkLine
import io.github.andrepaim.libretto.ui.library.WorkTile
import io.github.andrepaim.libretto.ui.theme.Libretto

/** What Home shows of the catalog and the library, and what it can ask for. */
class HomeLibrary(
    val shelves: List<HomeShelf>,
    val opened: OpenedOnShelf?,
    val onOpenWork: (WorkSummary) -> Unit,
    val onSeeAll: (HomeShelf) -> Unit,
    /** The opened recording's Resume: plays it and opens the player. */
    val onResumeOpened: () -> Unit,
    val onPauseOpened: () -> Unit,
    val onOpenPlayer: () -> Unit,
    val onToggleOpened: () -> Unit,
    /** The opened recording's card, tapped: its work page. */
    val onOpenOpenedWork: () -> Unit,
    val bottomBar: @Composable () -> Unit,
)

/** At the largest text a shelf becomes rows, this many before its "See all". */
private const val ROWS_AT_LARGE_TEXT = 4

/**
 * One shelf of Home (home.html: Read-along ready, Short reads under 2 hours, Popular, by author,
 * by genre, by language): a row of tiles, or rows at the largest text. [leading] goes first: the
 * build's own book on the read-along shelf.
 */
fun LazyListScope.catalogShelf(shelf: HomeShelf, library: HomeLibrary, leading: (@Composable () -> Unit)?) {
    item(key = "shelf-head-${shelf.kind}") {
        ShelfHead(LibraryWords.shelfTitle(shelf), { library.onSeeAll(shelf) }, Modifier.testTag("shelf-${shelf.kind.name}"))
    }
    item(key = "shelf-${shelf.kind}") {
        if (Libretto.largeText) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (leading != null) Row(Modifier.padding(horizontal = 16.dp)) { leading() }
                for (w in shelf.works.take(ROWS_AT_LARGE_TEXT)) WorkLine(w, shelf.kind, { library.onOpenWork(w) })
            }
        } else {
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (leading != null) item { leading() }
                items(shelf.works, key = { it.id }) { w -> WorkTile(w, shelf.kind, { library.onOpenWork(w) }) }
            }
        }
    }
}

/**
 * The Continue card for a recording of the library (home.html; walk-through 4, step 9): its place
 * or its two places (P2), and Resume; for a recording without read-along, no Read, and a line
 * that says why.
 */
@Composable
fun OpenedContinueCard(opened: OpenedOnShelf, library: HomeLibrary) {
    val c = Libretto.colors
    val e = opened.entry
    Column(
        Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.s1).padding(14.dp)
            .testTag("continue-opened"),
    ) {
        Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = library.onOpenOpenedWork), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            if (!Libretto.largeText) WorkCover(e.work, CoverSize.Medium)
            Column(Modifier.weight(1f)) {
                Text(e.work.title, style = MaterialTheme.typography.titleMedium)
                Text("Read by " + LibraryWords.readersName(e.recording), style = MaterialTheme.typography.bodySmall, color = c.muted, modifier = Modifier.padding(top = 3.dp))
                val two = e.reading != null && e.listening != null
                val lines = if (two) LibraryWords.placeLines(e) else listOfNotNull(LibraryWords.listening(e))
                lines.forEachIndexed { i, line ->
                    Text(
                        line,
                        style = if (i == 0) MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold) else MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 3.dp),
                    )
                }
                OfferLabels(e.recording.offers.labels, Modifier.padding(top = 6.dp))
                if (e.recording.offers.audioOnly) {
                    Text(stringResource(R.string.continue_audio_only), style = MaterialTheme.typography.bodySmall, color = c.muted, modifier = Modifier.padding(top = 4.dp))
                } else if (!e.recording.offers.readAlong) {
                    LibraryWords.offerNote(e.recording.offers)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = c.muted, modifier = Modifier.padding(top = 4.dp)) }
                }
            }
        }
        ActionRow(Modifier.padding(top = 12.dp)) { m ->
            if (opened.isPlaying) ActionButton(stringResource(R.string.pause), R.drawable.ic_pause, ActionKind.Filled, library.onPauseOpened, m)
            else {
                val label = if (e.reading != null) R.string.continue_listening else R.string.resume
                ActionButton(stringResource(label), R.drawable.ic_play, ActionKind.Filled, library.onResumeOpened, m)
            }
        }
    }
}

/** The mini player for the library's recording open in the player. */
@Composable
fun OpenedMiniPlayer(opened: OpenedOnShelf, onOpenPlayer: () -> Unit, onToggle: () -> Unit) {
    val e = opened.entry
    val place = e.listening
    val partMs = e.recording.partDurationsMs.getOrElse((place?.part ?: 1) - 1) { 0 }
    val mini = MiniPlayer(place?.part ?: 1, opened.isPlaying, if (partMs > 0) (place?.ms ?: 0).toFloat() / partMs else 0f)
    MiniPlayerBar(BookCard(e.work.coverKey, e.work.title, e.work.author, e.work.offers.readAlong), mini, onOpenPlayer, onToggle, navigationBars = false)
}
