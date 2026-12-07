@file:OptIn(ExperimentalLayoutApi::class)

package io.github.andrepaim.libretto.ui.mybooks

import io.github.andrepaim.libretto.ui.transcript.statusOf
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.andrepaim.libretto.R
import io.github.andrepaim.libretto.library.AudioOnPhone
import io.github.andrepaim.libretto.ui.Format
import io.github.andrepaim.libretto.ui.components.CoverSize
import io.github.andrepaim.libretto.ui.components.IconBtn
import io.github.andrepaim.libretto.ui.components.NoticeCard
import io.github.andrepaim.libretto.ui.components.ProgressLine
import io.github.andrepaim.libretto.ui.components.SpriteIcon
import io.github.andrepaim.libretto.ui.components.TopBar
import io.github.andrepaim.libretto.ui.library.LibraryWords
import io.github.andrepaim.libretto.ui.library.OfferLabels
import io.github.andrepaim.libretto.ui.library.WorkCover
import io.github.andrepaim.libretto.ui.search.FilterChip
import io.github.andrepaim.libretto.ui.theme.Libretto
import io.github.andrepaim.libretto.ui.work.RecordingAction
import io.github.andrepaim.libretto.ui.work.RecordingActions

/**
 * My books (design/mockups/screens/home.html, "My books"): the person's recordings under three
 * chips, each with its place (or both places, P2), its audio on the phone, its labels and the whole
 * book's progress. Downloaded is where storage is managed: the total Libretto holds, what each
 * recording holds, its download and Delete audio. [miniPlayer] and [bottomBar] sit under the list.
 */
/** The speech model and the transcripts, for the storage line (ui/transcript). */
class SpeechStorage(
    val models: List<io.github.andrepaim.libretto.transcripts.ModelOnPhone>,
    val transcriptBytes: Long?,
    val delete: (io.github.andrepaim.libretto.speech.SpeechModel) -> Unit,
    val refresh: () -> Unit,
)

@Composable
fun MyBooksScreen(
    state: MyBooksUiState,
    onTab: (MyBooksTab) -> Unit,
    onFilter: (String?) -> Unit,
    onOpen: (ShelfRow) -> Unit,
    onAction: (String, RecordingAction) -> Unit,
    list: LazyListState = rememberLazyListState(),
    miniPlayer: @Composable () -> Unit = {},
    bottomBar: @Composable () -> Unit = {},
    /** Each recording's transcript (ui/transcript); none without it. */
    transcripts: io.github.andrepaim.libretto.ui.transcript.TranscriptUi? = null,
    /** The speech model and the transcripts on the storage line; none without it. */
    speech: SpeechStorage? = null,
) {
    val c = Libretto.colors
    Column(Modifier.fillMaxSize().background(c.bg).testTag("my-books")) {
        if (state.filter == null) {
            TopBar(title = stringResource(R.string.nav_my_books), actions = {
                IconBtn(R.drawable.ic_search, stringResource(R.string.search_my_books), { onFilter("") })
            })
        } else {
            FilterBar(state.filter, onFilter)
        }
        FlowRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (t in MyBooksTab.entries) {
                FilterChip(
                    stringResource(
                        when (t) {
                            MyBooksTab.IN_PROGRESS -> R.string.tab_in_progress
                            MyBooksTab.DOWNLOADED -> R.string.tab_downloaded
                            MyBooksTab.FINISHED -> R.string.tab_finished
                        },
                    ),
                    on = state.tab == t, onClick = { onTab(t) }, modifier = Modifier.testTag("tab-${t.name}"),
                )
            }
        }
        // Another tab starts at its top (Downloaded with its storage line), not at the row the list
        // keeps in view by its key from the tab before. Asked in the composition that brings the
        // new tab's rows, so it wins over that; coming back to the screen keeps the place.
        val shown = remember { TabShown(state.tab) }
        if (shown.tab != state.tab) {
            shown.tab = state.tab
            list.requestScrollToItem(0)
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list) {
            if (state.tab == MyBooksTab.DOWNLOADED) item { StorageHead(state, speech) }
            when {
                state.shelfEmpty -> item {
                    NoticeCard(stringResource(R.string.my_books_empty_title), stringResource(R.string.my_books_empty_body), Modifier.padding(16.dp, 8.dp).testTag("my-books-empty"))
                }
                state.rows.isEmpty() -> item {
                    Text(
                        if (!state.filter.isNullOrBlank()) stringResource(R.string.no_shelf_match, state.filter.trim())
                        else stringResource(
                            when (state.tab) {
                                MyBooksTab.IN_PROGRESS -> R.string.empty_in_progress
                                MyBooksTab.DOWNLOADED -> R.string.empty_downloaded
                                MyBooksTab.FINISHED -> R.string.empty_finished
                            },
                        ),
                        style = MaterialTheme.typography.bodyMedium, color = c.muted,
                        modifier = Modifier.padding(16.dp).testTag("tab-empty"),
                    )
                }
                else -> items(state.rows, key = { it.entry.recording.id }) { row ->
                    ShelfRowView(row, state.tab == MyBooksTab.DOWNLOADED, { onOpen(row) }, transcripts) { onAction(row.entry.recording.id, it) }
                }
            }
            item { Spacer(Modifier.height(16.dp)) }
        }
        miniPlayer()
        bottomBar()
    }
}

@Composable
private fun FilterBar(text: String, onFilter: (String?) -> Unit) {
    val c = Libretto.colors
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val label = stringResource(R.string.search_my_books)
    // The top bar's place: Back closes the search, the field takes the rest of the row.
    Row(
        Modifier.fillMaxWidth().statusBarsPadding().heightIn(min = 64.dp).padding(4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        IconBtn(R.drawable.ic_back, stringResource(R.string.close_search), { onFilter(null) })
        Box(Modifier.weight(1f).clip(RoundedCornerShape(24.dp)).background(c.s2).padding(horizontal = 16.dp)) {
            BasicTextField(
                value = text, onValueChange = { onFilter(it) }, singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = c.text), cursorBrush = SolidColor(c.accent),
                modifier = Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = label }.testTag("my-books-filter"),
                decorationBox = { inner ->
                    Box(Modifier.fillMaxWidth().heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) {
                        if (text.isEmpty()) Text(label, style = MaterialTheme.typography.bodyLarge, color = c.muted)
                        inner()
                    }
                },
            )
        }
        if (text.isNotEmpty()) IconBtn(R.drawable.ic_close, stringResource(R.string.clear), { onFilter("") })
    }
}

/** The tab the list was last drawn for; not state: nothing is drawn again when it changes. */
private class TabShown(var tab: MyBooksTab)

/** "Downloaded audio: 312 MB on this phone", the catalog's size on its own line, and what is free. */
@Composable
private fun StorageHead(state: MyBooksUiState, speech: SpeechStorage?) {
    val c = Libretto.colors
    LaunchedEffect(Unit) { speech?.refresh?.invoke() }
    Column(
        Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 4.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.s1).padding(14.dp)
            .testTag("storage"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(stringResource(R.string.storage_total, Format.megabytes(state.storage.totalBytes)), style = MaterialTheme.typography.titleSmall)
        state.storage.catalogBytes?.takeIf { it > 0 }?.let { Text(stringResource(R.string.storage_catalog, Format.megabytes(it)), style = MaterialTheme.typography.bodySmall, color = c.muted) }
        if (speech != null) io.github.andrepaim.libretto.ui.transcript.ModelStorage(speech.models, speech.transcriptBytes, speech.delete)
        state.storage.freeBytes?.let {
            Text(stringResource(if (state.someCannotComeBack) R.string.storage_free_some_gone else R.string.storage_free, gigabytes(it)), style = MaterialTheme.typography.bodySmall, color = c.muted)
        }
    }
}

private fun gigabytes(bytes: Long): String = if (bytes >= 1_000_000_000) "%.1f GB".format(java.util.Locale.ROOT, bytes / 1e9) else Format.megabytes(bytes)

@Composable
private fun ShelfRowView(row: ShelfRow, storage: Boolean, onOpen: () -> Unit, transcripts: io.github.andrepaim.libretto.ui.transcript.TranscriptUi?, onAction: (RecordingAction) -> Unit) {
    val c = Libretto.colors
    val e = row.entry
    val transcript = transcripts?.takeIf { !e.recording.offers.readAlong }?.statusOf(e.recording.id)
    val percent = stringResource(R.string.progress_percent, (row.progress * 100).toInt())
    Column(Modifier.fillMaxWidth().testTag("shelf-row-${e.recording.id}")) {
        Row(
            Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onOpen).padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            WorkCover(e.work, CoverSize.Small)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(e.work.title, style = MaterialTheme.typography.titleSmall)
                for (line in row.placeLines) Text(line, style = MaterialTheme.typography.bodySmall, color = c.muted)
                val audioColor = when (e.audio) {
                    AudioOnPhone.Downloaded -> c.success
                    is AudioOnPhone.Failed -> c.error
                    else -> c.muted
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (e.audio == AudioOnPhone.Downloaded) SpriteIcon(R.drawable.ic_check, null, size = 14.dp, tint = audioColor)
                    Text(row.audioLine, style = MaterialTheme.typography.bodySmall, color = audioColor)
                }
                OfferLabels(transcript?.labels(e.recording.offers) ?: e.recording.offers.labels, Modifier.padding(top = 4.dp))
                ProgressLine(row.progress, Modifier.padding(top = 8.dp).semantics { contentDescription = percent })
                // The transcript's line where there is one or one is asked for; on Downloaded, with what can be done.
                if (transcript != null && transcripts != null && (storage || transcript.line != io.github.andrepaim.libretto.ui.transcript.StatusLine.NotMade)) {
                    io.github.andrepaim.libretto.ui.transcript.TranscriptLine(
                        transcript, { a -> transcripts.act(e.recording.id, a, io.github.andrepaim.libretto.ui.transcript.TranscriptStatus.audioReady(e)) },
                        Modifier.padding(top = 4.dp).testTag("transcript-${e.recording.id}"), actions = storage, detailed = false,
                        canMakeAgain = io.github.andrepaim.libretto.ui.transcript.TranscriptStatus.canMakeAgain(e),
                    )
                }
            }
        }
        if (storage) RecordingActions(row.actions, LibraryWords.readersName(e.recording), e.bytesOnPhone, onAction, Modifier.padding(start = 16.dp), canDownloadAgain = e.canStream)
    }
}
