package io.github.andrepaim.libretto.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import io.github.andrepaim.libretto.library.ShelfKind
import io.github.andrepaim.libretto.ui.shelves.HomeLibrary
import io.github.andrepaim.libretto.ui.shelves.OpenedContinueCard
import io.github.andrepaim.libretto.ui.shelves.OpenedMiniPlayer
import io.github.andrepaim.libretto.ui.shelves.catalogShelf
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.andrepaim.libretto.R
import io.github.andrepaim.libretto.data.PlaceTrouble
import io.github.andrepaim.libretto.ui.components.TextAction
import io.github.andrepaim.libretto.ui.Format
import io.github.andrepaim.libretto.ui.MiniPlayer
import io.github.andrepaim.libretto.ui.Resume
import io.github.andrepaim.libretto.ui.listeningText
import io.github.andrepaim.libretto.ui.placeLines
import io.github.andrepaim.libretto.ui.rememberNotificationAsk
import io.github.andrepaim.libretto.ui.components.ActionButton
import io.github.andrepaim.libretto.ui.components.ActionKind
import io.github.andrepaim.libretto.ui.components.ActionRow
import io.github.andrepaim.libretto.ui.components.Cover
import io.github.andrepaim.libretto.ui.components.CoverSize
import io.github.andrepaim.libretto.ui.components.IconBtn
import io.github.andrepaim.libretto.ui.components.NoticeCard
import io.github.andrepaim.libretto.ui.components.SectionHeading
import io.github.andrepaim.libretto.ui.components.TopBar
import io.github.andrepaim.libretto.ui.theme.Libretto
import io.github.andrepaim.libretto.ui.theme.ReadingType

/**
 * Home (design/mockups/screens/home.html, "Home, with a book in progress"): the Continue card when
 * there is a place to resume, the one book on a shelf, and the mini player. No navigation bar:
 * this build has no search and no library of books.
 */
@Composable
fun HomeScreen(
    state: HomeUiState,
    onOpenBook: () -> Unit,
    onResume: () -> Unit,
    onRead: () -> Unit,
    onOpenPlayer: () -> Unit,
    onTogglePlay: () -> Unit,
    onDismissTrouble: () -> Unit = {},
    onPause: () -> Unit = onTogglePlay,
    /** The catalog's shelves, the library's recording open in the player, and the bottom bar; none in a one-book build. */
    library: HomeLibrary? = null,
    list: LazyListState = rememberLazyListState(),
) {
    val c = Libretto.colors
    val ask = rememberNotificationAsk()
    val opened = library?.opened
    Column(Modifier.fillMaxSize().background(c.bg).testTag("home")) {
        TopBar(title = null, navigation = {
            Text(stringResource(R.string.app_name), style = ReadingType.wordmark, modifier = Modifier.padding(start = 12.dp))
        })
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list) {
            // A recording of the library opened after the build's book: Continue is that one (one place to resume).
            if (opened != null) item { OpenedContinueCard(opened, library) }
            when (state) {
                HomeUiState.Loading -> Unit
                HomeUiState.NoBook -> item {
                    NoticeCard(stringResource(R.string.no_book_title), stringResource(R.string.no_book_body), Modifier.padding(16.dp, 4.dp))
                }
                is HomeUiState.Unreadable -> item {
                    NoticeCard(stringResource(R.string.unreadable_title), state.reason, Modifier.padding(16.dp, 4.dp))
                }
                is HomeUiState.Ready -> {
                    // A stored place that could not be read is said once, plainly.
                    state.trouble?.let { trouble -> item { TroubleCard(trouble, onDismissTrouble) } }
                    if (state.resume != null && opened == null) {
                        item { ContinueCard(state.book, state.readBy, state.resume, state.buttons, onOpenBook, { ask(onResume) }, onRead, onPause) }
                    }
                    if (library == null || library.shelves.none { it.kind == ShelfKind.READ_ALONG_READY }) item { Shelf(state.book, onOpenBook) }
                }
            }
            if (library != null) {
                val book = (state as? HomeUiState.Ready)?.book
                for (shelf in library.shelves) {
                    // The build's own book leads the read-along shelf.
                    val leading: (@Composable () -> Unit)? = if (shelf.kind == ShelfKind.READ_ALONG_READY && book != null) ({ BookTile(book, onOpenBook) }) else null
                    catalogShelf(shelf, library, leading)
                }
            }
            item { Spacer(Modifier.height(16.dp)) }
        }
        val mini = (state as? HomeUiState.Ready)?.mini
        when {
            opened != null -> OpenedMiniPlayer(opened, library.onOpenPlayer, library.onToggleOpened)
            mini != null -> MiniPlayerBar((state as HomeUiState.Ready).book, mini, onOpenPlayer, onTogglePlay, navigationBars = library == null)
            library == null -> Spacer(Modifier.navigationBarsPadding())
        }
        library?.bottomBar?.invoke()
    }
}

@Composable
private fun ContinueCard(
    book: BookCard, readBy: String?, resume: Resume, buttons: List<CardButton>,
    onOpenBook: () -> Unit, onResume: () -> Unit, onRead: () -> Unit, onPause: () -> Unit,
) {
    val c = Libretto.colors
    Column(
        Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.s1).padding(14.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onOpenBook),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (!Libretto.largeText) Cover(book.title, book.author, c.tile(book.librivoxId), CoverSize.Medium)
            Column(Modifier.weight(1f)) {
                Text(book.title, style = MaterialTheme.typography.titleMedium)
                if (readBy != null) Text(readBy, style = MaterialTheme.typography.bodySmall, color = c.muted, modifier = Modifier.padding(top = 3.dp))
                val bold = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold)
                if (resume.onePlace) {
                    // P1: one place, the part and time with the sentence's opening words.
                    resume.listening?.let { Text(listeningText(it), style = bold, modifier = Modifier.padding(top = 3.dp)) }
                    resume.reading?.quote?.let { Text(it, style = ReadingType.quote, modifier = Modifier.padding(top = 4.dp)) }
                } else {
                    // P2, P3: the leading place first.
                    placeLines(resume).forEachIndexed { i, line ->
                        Text(line, style = if (i == 0) bold else MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 3.dp))
                    }
                }
            }
        }
        ActionRow(Modifier.padding(top = 12.dp)) { m ->
            buttons.forEachIndexed { i, b ->
                val (label, icon, action) = when (b) {
                    CardButton.RESUME -> Triple(R.string.resume, R.drawable.ic_play, onResume)
                    CardButton.CONTINUE_LISTENING -> Triple(R.string.continue_listening, R.drawable.ic_play, onResume)
                    CardButton.CONTINUE_READING -> Triple(R.string.continue_reading, R.drawable.ic_book, onRead)
                    CardButton.READ -> Triple(R.string.read, R.drawable.ic_book, onRead)
                    CardButton.PAUSE -> Triple(R.string.pause, R.drawable.ic_pause, onPause)
                }
                ActionButton(stringResource(label), icon, if (i == 0) ActionKind.Filled else ActionKind.Neutral, action, m)
            }
        }
    }
}

@Composable
private fun TroubleCard(trouble: PlaceTrouble, onDismiss: () -> Unit) {
    val c = Libretto.colors
    Column(
        Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 8.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.s1)
            .padding(start = 14.dp, end = 6.dp, top = 14.dp, bottom = 4.dp).testTag("place-trouble"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val notSaved = trouble == PlaceTrouble.NOT_SAVED
        Text(stringResource(if (notSaved) R.string.trouble_not_saved_title else R.string.trouble_title), style = MaterialTheme.typography.titleMedium)
        Text(
            stringResource(
                when (trouble) {
                    PlaceTrouble.REFUSED -> R.string.trouble_refused
                    PlaceTrouble.UNREADABLE -> R.string.trouble_unreadable
                    PlaceTrouble.NOT_SAVED -> R.string.trouble_not_saved
                },
            ),
            style = MaterialTheme.typography.bodyMedium, color = c.muted, modifier = Modifier.padding(end = 8.dp),
        )
        TextAction(stringResource(R.string.ok), onDismiss, Modifier.align(Alignment.End))
    }
}

@Composable
private fun Shelf(book: BookCard, onOpenBook: () -> Unit) {
    Column {
        Text(
            stringResource(if (book.readAlongReady) R.string.shelf_read_along_ready else R.string.shelf_your_book),
            style = SectionHeading,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 6.dp).padding(vertical = 13.dp),
        )
        Box(Modifier.padding(horizontal = 16.dp)) { BookTile(book, onOpenBook) }
    }
}

/** The build's book as a tile of 104 dp, or as a row at the largest text. */
@Composable
private fun BookTile(book: BookCard, onOpenBook: () -> Unit) {
    val c = Libretto.colors
    Column {
        if (Libretto.largeText) {
            // At the largest text a 104 dp tile cannot hold a word of the title; the book becomes a row.
            Row(
                Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onOpenBook).testTag("shelf-book"),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Cover(book.title, book.author, c.tile(book.librivoxId), CoverSize.Small)
                Column(Modifier.weight(1f)) {
                    Text(book.title, style = MaterialTheme.typography.labelLarge)
                    if (book.author != null) Text(book.author, style = MaterialTheme.typography.bodySmall, color = c.muted)
                }
            }
            return@Column
        }
        Column(
            Modifier.width(CoverSize.Shelf.width).clickable(role = Role.Button, onClick = onOpenBook).testTag("shelf-book"),
        ) {
            Cover(book.title, book.author, c.tile(book.librivoxId), CoverSize.Shelf, ready = book.readAlongReady)
            Text(book.title, style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
            if (book.author != null) {
                // Whole, on as many lines as it needs: one line of a 104 dp tile cuts "Fyodor Dostoyevsky".
                Text(book.author, style = MaterialTheme.typography.bodySmall, color = c.muted)
            }
        }
    }
}

@Composable
fun MiniPlayerBar(book: BookCard, mini: MiniPlayer, onOpenPlayer: () -> Unit, onTogglePlay: () -> Unit, navigationBars: Boolean = true) {
    val c = Libretto.colors
    Box(
        Modifier.then(if (navigationBars) Modifier.navigationBarsPadding() else Modifier).padding(start = 8.dp, end = 8.dp, bottom = 8.dp).fillMaxWidth()
            .clip(RoundedCornerShape(16.dp)).background(c.s3).testTag("mini-player"),
    ) {
        Box(Modifier.fillMaxWidth(mini.progress.coerceIn(0f, 1f)).height(2.dp).background(c.accent))
        Row(
            Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onOpenPlayer).padding(start = 8.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Cover(book.title, book.author, c.tile(book.librivoxId), CoverSize.Small)
            Column(Modifier.weight(1f)) {
                Text(book.title, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    stringResource(if (mini.isPlaying) R.string.mini_playing else R.string.mini_paused, mini.partNumber),
                    style = MaterialTheme.typography.bodySmall, color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            IconBtn(
                if (mini.isPlaying) R.drawable.ic_pause else R.drawable.ic_play,
                stringResource(if (mini.isPlaying) R.string.pause else R.string.play),
                onTogglePlay,
            )
        }
    }
}
