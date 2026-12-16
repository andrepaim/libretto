@file:OptIn(ExperimentalMaterial3Api::class)

package io.github.andrepaim.libretto.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.andrepaim.libretto.R
import io.github.andrepaim.libretto.transcripts.PartState
import io.github.andrepaim.libretto.ui.Format
import io.github.andrepaim.libretto.ui.components.ProgressLine
import io.github.andrepaim.libretto.ui.theme.Libretto
import io.github.andrepaim.libretto.ui.transcript.Words
import io.github.andrepaim.libretto.ui.transcript.rememberWords

/**
 * The player's list of parts, behind its Contents button: every part with its number, title and
 * length, the one playing marked and where in it, and quietly, its audio (on this phone,
 * streams, waits for its download) and its text (read along, a transcript ready or being made).
 * A tap goes to that part's start, playing or paused as it was. It opens at the part playing.
 */
@Composable
internal fun PartsSheet(state: PlayerUiState.Ready, transcript: List<PartState>?, onChoose: (Int) -> Unit, onClose: () -> Unit) {
    val c = Libretto.colors
    val words = rememberWords()
    val current = state.chapterIndex
    val rows = remember(state.parts, state.chapters, current, transcript) {
        val byFile = PartList.rows(state.parts, state.partNumber - 1, transcript)
        state.chapters.mapIndexed { i, chapter ->
            byFile[chapter.file].copy(index = i, title = chapter.title, durationMs = chapter.durationMs, current = i == current)
        }
    }
    val elapsed = state.chapter?.elapsed(state.positionMs) ?: state.positionMs
    // The part playing, with the one before it above: where the list opens.
    val list = rememberLazyListState(initialFirstVisibleItemIndex = (current - 1).coerceAtLeast(0))
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onClose, sheetState = sheetState, containerColor = c.s2, modifier = Modifier.testTag("parts-sheet")) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 8.dp)) {
            Text("Chapters", style = MaterialTheme.typography.titleMedium, color = c.text)
            if (rows.size > 1 && state.knownDuration) {
                Text(
                    "${rows.size} chapters · ${Format.length(state.bookDurationMs)}",
                    style = MaterialTheme.typography.bodySmall, color = c.muted,
                )
            }
        }
        LazyColumn(Modifier.fillMaxWidth().testTag("parts-list"), state = list) {
            items(rows, key = { it.index }) { row ->
                PartRowView(row, elapsed, state.isPlaying, words) {
                    onChoose(row.index)
                    onClose()
                }
            }
            item { Spacer(Modifier.navigationBarsPadding().padding(bottom = 12.dp)) }
        }
    }
}

@Composable
private fun PartRowView(row: PartRow, positionMs: Long, playing: Boolean, words: Words, onClick: () -> Unit) {
    val c = Libretto.colors
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .then(if (row.current) Modifier.background(c.s3) else Modifier)
            .selectable(selected = row.current, role = Role.Button, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 10.dp)
            .testTag("part-${row.index}"),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(Modifier.widthIn(min = 28.dp), contentAlignment = Alignment.CenterEnd) {
            Text(
                row.number.toString(),
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = if (row.current) FontWeight.Bold else FontWeight.Normal),
                color = if (row.current) c.accent else c.muted,
            )
        }
        Column(Modifier.weight(1f)) {
            Text(
                PartList.title(row, words),
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = if (row.current) FontWeight.Bold else FontWeight.Normal),
                color = if (row.current) c.accent else c.text,
            )
            Text(PartList.sub(row, positionMs, playing, words), style = MaterialTheme.typography.bodySmall, color = c.muted, modifier = Modifier.padding(top = 2.dp))
            if (row.current && row.durationMs > 0) {
                ProgressLine((positionMs.toFloat() / row.durationMs).coerceIn(0f, 1f), Modifier.padding(top = 6.dp))
            }
        }
    }
}
