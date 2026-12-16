@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package io.github.andrepaim.libretto.ui.bookmarks

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.andrepaim.libretto.R
import io.github.andrepaim.libretto.data.BookInfo
import io.github.andrepaim.libretto.data.RulesBook
import io.github.andrepaim.libretto.ui.Format
import io.github.andrepaim.libretto.ui.components.ActionButton
import io.github.andrepaim.libretto.ui.components.ActionKind
import io.github.andrepaim.libretto.ui.components.IconBtn
import io.github.andrepaim.libretto.ui.components.TextAction
import io.github.andrepaim.libretto.ui.theme.Libretto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import libretto.core.AudioPlace
import java.io.File

/** [current] is captured on open, so the passage stays put while listening and writing a note. */
@Composable
fun BookmarksSheet(
    book: BookInfo,
    rules: RulesBook,
    current: BookmarkTarget?,
    onRead: (Int) -> Unit,
    onPlay: (AudioPlace) -> Unit,
    onAsk: (Int) -> Unit,
    onClose: () -> Unit,
) = key(book.librivoxId) {
    val colors = Libretto.colors
    val context = LocalContext.current.applicationContext
    val store = remember { BookmarkStore(File(context.filesDir, "bookmarks"), book.librivoxId) }
    val scope = rememberCoroutineScope()
    val list = rememberLazyListState()
    var marks by remember { mutableStateOf<List<Bookmark>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var removing by rememberSaveable { mutableStateOf<String?>(null) }
    var note by rememberSaveable { mutableStateOf("") }

    fun finish() {
        editing = null
        removing = null
        note = ""
        error = null
    }

    fun start(mark: Bookmark?) {
        error = null
        note = mark?.note.orEmpty()
        editing = mark?.id ?: NEW
    }

    fun applyChanges(operation: () -> List<Bookmark>) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            // Finish a confirmed write even if the sheet closes before disk I/O has returned.
            val result = withContext(Dispatchers.IO + NonCancellable) { runCatching(operation) }
            busy = false
            result.onSuccess { saved ->
                val loaded = marks != null
                val new = editing == NEW
                marks = saved
                if (loaded) {
                    finish()
                    if (new) list.scrollToItem(0)
                }
            }.onFailure {
                error = if (marks == null) "Couldn’t load bookmarks." else "Couldn’t save changes. Check your available storage."
            }
        }
    }
    LaunchedEffect(store) { applyChanges(store::load) }

    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.s2,
        modifier = Modifier.testTag("bookmarks-sheet"),
    ) {
        // Keep the editor in this window. When the keyboard resizes the sheet, the draft
        // stays in the same composition and even the final row of controls can be scrolled into view.
        val creating = editing == NEW
        val deleting = removing != null
        val selected = if (creating) null else marks?.find { it.id == (editing ?: removing) }
        val place = if (creating) current else selected?.target
        if (marks != null && place != null) {
            Column(
                Modifier.fillMaxWidth().navigationBarsPadding().imePadding()
                    .verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val title = when {
                    deleting -> "Remove bookmark?"
                    creating -> "Add bookmark"
                    else -> "Bookmark note"
                }
                Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                Passage(book, rules, place)
                if (deleting) {
                    Text("This also removes its note from this device.", color = colors.muted)
                } else {
                    OutlinedTextField(note, { note = it }, label = { Text("Note (optional)") },
                        modifier = Modifier.fillMaxWidth().testTag("bookmark-note"), minLines = 2, maxLines = 4, enabled = !busy)
                }
                error?.let { Text(it, color = colors.error) }
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(::finish, enabled = !busy) { Text("Cancel") }
                    if (deleting && selected != null) {
                        TextButton({ applyChanges { store.remove(selected.id) } },
                            Modifier.testTag("bookmark-remove-confirm"), enabled = !busy) { Text("Remove", color = colors.error) }
                    } else {
                        ActionButton("Save", R.drawable.ic_check, ActionKind.Filled, {
                            val mark = selected?.copy(note = note.trim()) ?: Bookmark(target = place, note = note.trim())
                            applyChanges { store.save(mark) }
                        }, Modifier.testTag("bookmark-save"), enabled = !busy)
                    }
                }
            }
        } else LazyColumn(
            state = list,
            modifier = Modifier.fillMaxWidth().navigationBarsPadding(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Bookmarks", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                        Text(book.title, style = MaterialTheme.typography.bodyMedium, color = colors.muted,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    IconBtn(R.drawable.ic_close, "Close bookmarks", onClose)
                }
            }
            error?.let { message ->
                item {
                    Text(message, color = colors.error)
                    if (marks == null) TextAction("Retry", { applyChanges(store::load) })
                }
            }
            val rows = marks
            if (rows == null && error == null) item { Text("Loading bookmarks…", color = colors.muted) }
            if (rows != null) {
                if (current?.resolve(rules) != null) {
                    item {
                        ActionButton("Add bookmark", R.drawable.ic_pin, ActionKind.Filled,
                            { start(null) },
                            Modifier.fillMaxWidth().testTag("bookmark-add"), enabled = !busy)
                    }
                }
                if (rows.isEmpty()) item {
                    Text("Save a passage or listening position here. Notes stay on this device.",
                        color = colors.muted, style = MaterialTheme.typography.bodyMedium)
                }
                items(rows, key = { it.id }) { mark ->
                    val target = mark.target.resolve(rules)
                    Column(Modifier.fillMaxWidth().background(colors.s1, RoundedCornerShape(16.dp)).padding(12.dp)) {
                        Passage(book, rules, mark.target)
                        if (mark.note.isNotBlank()) Text(mark.note, Modifier.padding(top = 8.dp),
                            style = MaterialTheme.typography.bodyMedium, color = colors.text)
                        if (target != null) FlowRow {
                            target.audio?.let { audio ->
                                TextAction("Play", { onClose(); onPlay(audio) }, Modifier.testTag("bookmark-play"))
                            }
                            target.sentence?.let { sentence ->
                                TextAction("Read", { onClose(); onRead(sentence) }, Modifier.testTag("bookmark-read"))
                                TextAction("Ask ChatGPT", { onClose(); onAsk(sentence) }, Modifier.testTag("bookmark-ask"))
                            }
                        }
                        HorizontalDivider(color = colors.divider)
                        FlowRow {
                            TextAction(if (mark.note.isBlank()) "Add note" else "Edit note",
                                { start(mark) }, Modifier.testTag("bookmark-edit"))
                            TextAction("Remove", { error = null; removing = mark.id }, Modifier.testTag("bookmark-remove"), danger = true)
                        }
                    }
                }
            }
        }
    }
}

private const val NEW = "new"

@Composable
private fun Passage(book: BookInfo, rules: RulesBook, saved: BookmarkTarget) {
    val target = saved.resolve(rules)
    val audio = target?.audio ?: saved.audio
    val title = target?.sentence?.let { rules.edition?.chapterOf(it)?.title }
        ?: audio?.let { book.files.getOrNull(it.file)?.title?.takeIf(String::isNotBlank) ?: "Part ${it.file + 1}" }
        ?: "Passage"
    Text(title + (audio?.let { " · ${Format.clock(it.ms)}" } ?: ""), color = Libretto.colors.accent,
        style = MaterialTheme.typography.titleSmall)
    target?.sentence?.let { rules.edition?.included?.sentenceText(it) }?.let {
        Text(it, Modifier.padding(top = 4.dp), maxLines = 3, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodyMedium)
    }
    if (target == null) Text("This place is unavailable in this edition.", color = Libretto.colors.muted)
}
