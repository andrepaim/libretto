package io.github.andrepaim.libretto.ui.reader

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.github.andrepaim.libretto.R
import io.github.andrepaim.libretto.reader.ReaderText
import io.github.andrepaim.libretto.ui.theme.Libretto

/** Read the installed selections only. Browsing a passage leaves the resume point alone. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HighlightsSheet(
    text: ReaderText,
    state: ReaderUiState.Ready,
    onClose: () -> Unit,
    onBrowse: (Int) -> Unit,
) {
    val c = Libretto.colors
    val included = text.edition.included
    val linked = state.readAlong == ReadAlongMode.LINKED
    val visible = included.highlights.filter { item ->
        val end = if (linked) text.timeOf(item.sentences.last) else null
        item.available(end, state.partNumber - 1, state.positionMs, state.place?.sentence)
    }.sortedByDescending { it.sentences.first }
    ModalBottomSheet(
        onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = c.s2, modifier = Modifier.testTag("notable-passages"),
    ) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 16.dp)) {
            Text("Notable passages", Modifier.padding(horizontal = 20.dp), style = MaterialTheme.typography.titleLarge, color = c.text)
            Text(
                if (visible.isEmpty()) "No passages up to your place yet." else "Tap a passage to read it in context.",
                Modifier.padding(horizontal = 20.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyMedium, color = c.muted,
            )
            for (item in visible) {
                val first = item.sentences.first
                val words = item.sentences.joinToString(" ") { included.sentenceText(it).orEmpty() }
                val sources = item.sources.map {
                    when (it) {
                        "wikiquote" -> "Wikiquote"
                        "wikipedia" -> "Wikipedia"
                        "ai" -> "AI selection"
                        else -> "Editor selection"
                    }
                }
                val detail = (listOfNotNull(included.chapterOfSentence(first)?.title) + sources).joinToString(" · ")
                SheetRow(R.drawable.ic_book, words, detail, Modifier.testTag("passage-$first")) { onBrowse(first) }
            }
        }
    }
}
