@file:OptIn(ExperimentalMaterial3Api::class)

package io.github.andrepaim.libretto.ui.work

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.andrepaim.libretto.R
import io.github.andrepaim.libretto.data.PartStatus
import io.github.andrepaim.libretto.library.AudioOnPhone
import io.github.andrepaim.libretto.library.RecordingSummary
import io.github.andrepaim.libretto.recordings.Recordings
import io.github.andrepaim.libretto.ui.Format
import io.github.andrepaim.libretto.ui.components.ProgressLine
import io.github.andrepaim.libretto.ui.components.SpriteIcon
import io.github.andrepaim.libretto.ui.library.LibraryWords
import io.github.andrepaim.libretto.ui.player.AudioChapter
import io.github.andrepaim.libretto.ui.player.AudioChapters
import io.github.andrepaim.libretto.ui.theme.Libretto

/** Identify whose recording Play and Chapters will use, even above a long book description. */
@Composable
internal fun ChaptersButton(recording: RecordingSummary, onClick: () -> Unit) {
    val c = Libretto.colors
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("work-chapters")
            .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SpriteIcon(R.drawable.ic_contents, null, tint = c.accent)
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.work_chapters), style = MaterialTheme.typography.labelLarge, color = c.accent)
            Text(LibraryWords.readersName(recording), style = MaterialTheme.typography.bodySmall, color = c.muted,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun WorkChapterSheet(row: RecordingRow, recordings: Recordings?, onDismiss: () -> Unit, onPlay: (AudioChapter) -> Unit) {
    val c = Libretto.colors
    val r = row.recording
    val entry = row.entry
    val prepared = r.offers.readAlong || entry?.recording?.offers?.readAlong == true
    // Wait for an installed edition before offering tappable rows. Do not swap their targets mid-tap.
    val chapters by produceState<List<AudioChapter>?>(null, r, prepared) {
        val preview = if (prepared) recordings?.preview(r.id) else null
        value = if (preview != null) AudioChapters.forBook(preview.book, preview.linked) else r.catalogChapters()
    }
    val parts = if (entry?.canStream == false) recordings?.parts(r.id)?.collectAsStateWithLifecycle()?.value else null
    ModalBottomSheet(
        onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = c.s2, modifier = Modifier.testTag("work-chapters-sheet"),
    ) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 10.dp)) {
            Text(stringResource(R.string.work_chapters), style = MaterialTheme.typography.titleMedium)
            Text(LibraryWords.readersName(r), style = MaterialTheme.typography.bodySmall, color = c.muted,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        val rows = chapters ?: return@ModalBottomSheet
        val place = entry?.listening
        val current = remember(rows, place) { rows.currentChapter(place) }
        val list = rememberLazyListState(initialFirstVisibleItemIndex = (current - 1).coerceAtLeast(0))
        LazyColumn(Modifier.fillMaxWidth().navigationBarsPadding().testTag("work-chapter-list"), state = list) {
            itemsIndexed(rows) { i, chapter ->
                val here = i == current
                val playable = entry?.canStream != false || entry.audio == AudioOnPhone.Downloaded ||
                    parts?.any { it.index == chapter.file && (it.status == PartStatus.VERIFIED || it.status == PartStatus.CHANGED) } == true
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("work-chapter-$i")
                        .then(if (here) Modifier.background(c.s3) else Modifier)
                        .clickable(enabled = playable, role = Role.Button, onClickLabel = stringResource(R.string.work_chapter_play)) {
                            onPlay(chapter)
                        }.padding(horizontal = 20.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (playable) SpriteIcon(R.drawable.ic_play, null, size = 18.dp, tint = if (here) c.accent else c.muted)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(chapter.title, style = MaterialTheme.typography.titleSmall, color = if (here) c.accent else c.text)
                        val elapsed = if (here && place != null) chapter.elapsed(place.ms) else 0L
                        val detail = listOfNotNull(
                            if (here) stringResource(R.string.your_place_short) else null,
                            when {
                                chapter.durationMs <= 0 -> null
                                here -> stringResource(R.string.parts_position, Format.clock(elapsed), Format.clock(chapter.durationMs))
                                else -> Format.clock(chapter.durationMs)
                            },
                            if (!playable) stringResource(R.string.work_chapter_missing) else null,
                        ).joinToString(" · ")
                        if (detail.isNotEmpty()) Text(detail, style = MaterialTheme.typography.bodySmall, color = c.muted)
                        if (here) Format.fractionOf(elapsed, chapter.durationMs)?.let { ProgressLine(it) }
                    }
                }
            }
        }
    }
}
