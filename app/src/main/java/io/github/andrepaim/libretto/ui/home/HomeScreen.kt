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
import io.github.andrepaim.libretto.library.Offers
import io.github.andrepaim.libretto.ui.library.LibraryWords
import io.github.andrepaim.libretto.ui.library.OfferLabels
import io.github.andrepaim.libretto.ui.shelves.HomeLibrary
import io.github.andrepaim.libretto.ui.shelves.catalogShelf
import io.github.andrepaim.libretto.ui.transcript.TranscriptUi
import io.github.andrepaim.libretto.ui.transcript.statusOf
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import io.github.andrepaim.libretto.data.SyncStatus
import io.github.andrepaim.libretto.library.ShelfKind
import io.github.andrepaim.libretto.ui.library.ShelfHead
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
 * Home (design/mockups/screens/home.html, "Home, with a book in progress"): the Continue card of the
 * recording open in the player (the one played last) when there is a place to resume, the
 * catalog's shelves, the mini player and the bottom bar. Without [library] (a one-book build), the
 * one book on a shelf and no navigation bar. [onOpenBook] opens the open recording's book page.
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
    /** The catalog's shelves and the bottom bar; none in a one-book build. */
    library: HomeLibrary? = null,
    list: LazyListState = rememberLazyListState(),
    /** The open recording's transcript, for the Continue card's label of an audio-only recording; none without transcripts. */
    transcripts: TranscriptUi? = null,
    onSettings: (() -> Unit)? = null,
) {
    val c = Libretto.colors
    val ask = rememberNotificationAsk()
    Column(Modifier.fillMaxSize().background(c.bg).testTag("home")) {
        TopBar(title = null, navigation = {
            Text(stringResource(R.string.app_name), style = ReadingType.wordmark, modifier = Modifier.padding(start = 12.dp))
        }, actions = {
            if (onSettings != null) IconBtn(R.drawable.ic_settings, "Settings", onSettings, Modifier.testTag("settings-open"))
        })
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list) {
            if (library != null && (library.continuing.isNotEmpty() || (state as? HomeUiState.Ready)?.resume != null)) {
                item { ShelfHead("Continue listening", library.myBooks) }
            }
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
                    if (state.resume != null) {
                        item {
                            // An audio-only recording with some of its transcript on the phone is labelled as the player labels it.
                            val status = if (state.offers != null && transcripts != null) transcripts.statusOf(state.book.librivoxId) else null
                            val offers = state.offers?.let { o -> if (status?.hasText == true && !o.readAlong) o.copy(transcript = true) else o }
                            ContinueCard(state.book, state.readBy, state.resume, state.buttons, offers, onOpenBook, { ask(onResume) }, onRead, onPause)
                        }
                    }
                    if (library == null) item { Shelf(state.book, onOpenBook) }
                }
            }
            // The build's own recording is on the catalog's read-along shelf, under its work.
            if (library != null) {
                for (entry in library.continuing.take(3)) item(key = "resume-" + entry.recording.id) {
                    Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { library.onContinue(entry) }.padding(16.dp, 8.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Cover(entry.work.title, entry.work.authorShort, entry.work.coverKey, CoverSize.Small)
                        Column(Modifier.weight(1f)) {
                            Text(entry.work.title, style = MaterialTheme.typography.titleSmall)
                            Text(LibraryWords.placeLines(entry).joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = c.muted)
                        }
                    }
                }
                val ready = library.shelves.firstOrNull { it.kind == ShelfKind.READ_ALONG_READY }
                val available = library.shelves.firstOrNull { it.kind == ShelfKind.DOWNLOADABLE }
                if (ready != null) catalogShelf(ready, library, null)
                if (available != null) catalogShelf(available, library, null)
                if (library.sync != null) {
                    if (available == null) item { ShelfHead("Available for read-along", null) }
                    item {
                        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            val message = when {
                                library.sync == SyncStatus.CHECKING -> "Checking for new books…"
                                library.sync == SyncStatus.FAILED -> "Couldn’t refresh. Saved books are still available."
                                available != null -> "Get audio and synchronized text together."
                                library.lastSync == 0L -> "Check for books with synchronized text."
                                else -> "No more read-alongs to download."
                            }
                            Text(message, style = MaterialTheme.typography.bodySmall, color = c.muted, modifier = Modifier.weight(1f))
                            if (library.sync != SyncStatus.CHECKING) {
                                TextAction("Refresh", library.refresh)
                            }
                        }
                    }
                }
                val explore = library.shelves.firstOrNull { it.kind == ShelfKind.POPULAR }
                if (explore != null) catalogShelf(explore, library, null)
                for (shelf in library.shelves) {
                    if (shelf != ready && shelf != available && shelf != explore) catalogShelf(shelf, library, null)
                }
            }
            item { Spacer(Modifier.height(16.dp)) }
        }
        val mini = (state as? HomeUiState.Ready)?.mini
        when {
            mini != null -> MiniPlayerBar((state as HomeUiState.Ready).book, mini, onOpenPlayer, onTogglePlay, navigationBars = library == null)
            library == null -> Spacer(Modifier.navigationBarsPadding())
        }
        library?.bottomBar?.invoke()
    }
}

@Composable
private fun ContinueCard(
    book: BookCard, readBy: String?, resume: Resume, buttons: List<CardButton>, offers: Offers?,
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
            if (!Libretto.largeText) Cover(book.title, book.author, book.librivoxId, CoverSize.Medium)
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
                // An audio-only recording (walk-through 4, step 9): its label, and a line that says why there is no Read.
                if (offers != null) {
                    OfferLabels(offers.labels, Modifier.padding(top = 6.dp))
                    val why = if (offers.audioOnly) stringResource(R.string.continue_audio_only) else LibraryWords.offerNote(offers)
                    if (why != null) Text(why, style = MaterialTheme.typography.bodySmall, color = c.muted, modifier = Modifier.padding(top = 4.dp).testTag("continue-why"))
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
                Cover(book.title, book.author, book.librivoxId, CoverSize.Small)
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
            Cover(book.title, book.author, book.librivoxId, CoverSize.Shelf, ready = book.readAlongReady)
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
            Cover(book.title, book.author, book.librivoxId, CoverSize.Small)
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
