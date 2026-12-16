package io.github.andrepaim.libretto.ui.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.andrepaim.libretto.R
import io.github.andrepaim.libretto.reader.ReaderText
import io.github.andrepaim.libretto.ui.components.IconBtn
import io.github.andrepaim.libretto.ui.components.SpriteIcon
import io.github.andrepaim.libretto.ui.theme.Libretto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * A short chapter can share the screen with its parent heading. Prefer the explicit destination,
 * then the voice or saved place while visible. A manual scroll away follows the reading line.
 */
internal fun ReaderText.chapterBarBlock(
    visible: IntRange,
    browsing: Int?,
    lit: Int?,
    marked: Int?,
    following: Boolean,
): Int {
    browsing?.let(::blockOf)?.takeIf { it >= 0 }?.let { return it }
    lit?.let(::blockOf)?.takeIf { it >= 0 && (following || it in visible) }?.let { return it }
    return marked?.let(::blockOf)?.takeIf { it in visible } ?: visible.first
}

@Composable
internal fun ChapterBar(text: ReaderText, chapterIndex: Int, actions: ReaderActions) {
    val c = Libretto.colors
    val title = text.contents.getOrNull(chapterIndex)?.chapter?.title ?: "Chapters"
    val label = stringResource(R.string.contents)
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(
            onClick = { actions.chooseChapter(chapterIndex - 1) },
            enabled = chapterIndex > 0,
            modifier = Modifier.testTag("reader-prev-chapter"),
        ) { SpriteIcon(R.drawable.ic_back, "Previous chapter") }
        Row(
            Modifier.weight(1f).heightIn(min = 48.dp)
                .clickable(role = Role.Button, onClick = actions::openContents)
                .semantics { contentDescription = label }.testTag("reader-contents")
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            SpriteIcon(R.drawable.ic_contents, null, size = 19.dp, tint = c.accent)
            Text(title, modifier = Modifier.weight(1f, fill = false).padding(horizontal = 8.dp),
                maxLines = 1, overflow = TextOverflow.Ellipsis, color = c.accent, style = MaterialTheme.typography.titleSmall)
            SpriteIcon(R.drawable.ic_down, null, size = 18.dp, tint = c.accent)
        }
        IconButton(
            onClick = { actions.chooseChapter(chapterIndex + 1) },
            enabled = chapterIndex < text.contents.lastIndex,
            modifier = Modifier.testTag("reader-next-chapter"),
        ) { SpriteIcon(R.drawable.ic_back, "Next chapter", Modifier.rotate(180f)) }
    }
}

/** Tapping a row just browses. Its separate Play button explicitly starts the recording. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ContentsSheet(text: ReaderText, state: ReaderUiState.Ready, current: Int, actions: ReaderActions) {
    val c = Libretto.colors
    val placeChapter = state.place?.sentence?.let { text.edition.chapterOf(it)?.number }
    val list = rememberLazyListState((current - 1).coerceAtLeast(0))
    ModalBottomSheet(onDismissRequest = actions::closeContents, containerColor = c.s2,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Text(stringResource(R.string.contents), style = MaterialTheme.typography.titleMedium, color = c.text,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
        Text("Tap a chapter to read. A Play button appears where audio is linked.", style = MaterialTheme.typography.bodySmall, color = c.muted,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
        LazyColumn(Modifier.fillMaxWidth().navigationBarsPadding(), state = list) {
            items(text.contents.size) { i ->
                val entry = text.contents[i]
                val indent = (entry.chapter.level - 1).coerceIn(0, 3) * 12
                val atPlace = entry.chapter.id == placeChapter
                Row(
                    Modifier.fillMaxWidth().background(if (i == current) c.s3 else c.s2).padding(end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SheetRow(
                        if (atPlace) R.drawable.ic_pin else R.drawable.ic_book,
                        entry.chapter.title,
                        if (atPlace) stringResource(R.string.contents_your_place) else null,
                        Modifier.weight(1f).padding(start = indent.dp).testTag("reader-chapter-$i"),
                    ) { actions.chooseChapter(i) }
                    actions.chapterAudio(i)?.let { sentence ->
                        IconBtn(R.drawable.ic_play, "Play from " + entry.chapter.title, { actions.playFrom(sentence) },
                            Modifier.testTag("reader-play-chapter-$i"))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PassageSearchSheet(text: ReaderText, actions: ReaderActions) {
    val c = Libretto.colors
    var query by rememberSaveable(text.version) { mutableStateOf("") }
    var limit by remember(text, query) { mutableIntStateOf(100) }
    var loadedLimit by remember(text, query) { mutableIntStateOf(0) }
    val focus = remember { FocusRequester() }
    // Keep the existing rows and scroll position when paging. A new query clears both.
    var hits by remember(text, query) { mutableStateOf<List<PassageHit>?>(null) }
    LaunchedEffect(text, query, limit) {
        if (query.isBlank()) return@LaunchedEffect
        if (hits == null) delay(150)
        val phrase = query
        val count = limit
        hits = withContext(Dispatchers.Default) { text.findPassages(phrase, count + 1) }
        loadedLimit = count
    }
    ModalBottomSheet(onDismissRequest = actions::closeSearch, containerColor = c.s2,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.9f).imePadding().navigationBarsPadding().padding(horizontal = 16.dp)) {
            OutlinedTextField(
                value = query, onValueChange = { query = it.take(240) }, singleLine = true,
                label = { Text("Search this book") },
                leadingIcon = { SpriteIcon(R.drawable.ic_search, null) },
                trailingIcon = { if (query.isNotEmpty()) IconBtn(R.drawable.ic_close, "Clear search", { query = "" }) },
                modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("reader-query"),
            )
            LaunchedEffect(Unit) { focus.requestFocus() }
            val found = hits
            val loadingMore = loadedLimit < limit
            Text(when {
                query.isBlank() -> "Enter a word or phrase."
                found == null -> "Searching…"
                found.isEmpty() -> "No matches in this book."
                loadingMore -> "Loading more matches…"
                found.size > limit -> "$limit+ matching passages"
                found.size == 1 -> "1 matching passage"
                else -> "${found.size} matching passages"
            }, style = MaterialTheme.typography.bodySmall, color = c.muted, modifier = Modifier.padding(vertical = 12.dp))
            if (found != null) LazyColumn(Modifier.fillMaxWidth()) {
                items(found.take(loadedLimit), key = { it.sentence }) { hit ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(
                            Modifier.weight(1f).heightIn(min = 56.dp)
                                .clickable(role = Role.Button) { actions.browseSentence(hit.sentence) }
                                .testTag("reader-hit-${hit.sentence}").padding(vertical = 10.dp),
                        ) {
                            hit.chapter?.let { Text(it, style = MaterialTheme.typography.labelLarge, color = c.accent) }
                            Text(buildAnnotatedString {
                                append(hit.excerpt)
                                addStyle(SpanStyle(background = c.accentContainer, color = c.onAccentContainer,
                                    fontWeight = FontWeight.SemiBold), hit.match.first, hit.match.last + 1)
                            }, style = MaterialTheme.typography.bodyMedium, color = c.text)
                        }
                        if (actions.canPlay(hit.sentence)) {
                            IconBtn(R.drawable.ic_play, stringResource(R.string.play_from_here), { actions.playFrom(hit.sentence) },
                                Modifier.testTag("reader-play-hit-${hit.sentence}"))
                        }
                    }
                    HorizontalDivider(color = c.divider)
                }
                if (found.size > limit) item { TextButton(onClick = { limit += 100 }) { Text("Show more matches") } }
            }
        }
    }
}
