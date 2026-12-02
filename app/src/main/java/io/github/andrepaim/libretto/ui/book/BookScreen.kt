package io.github.andrepaim.libretto.ui.book

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import io.github.andrepaim.libretto.R
import io.github.andrepaim.libretto.data.DownloadState
import io.github.andrepaim.libretto.ui.Format
import io.github.andrepaim.libretto.ui.listeningText
import io.github.andrepaim.libretto.ui.placeLines
import io.github.andrepaim.libretto.ui.components.ActionButton
import io.github.andrepaim.libretto.ui.components.ActionKind
import io.github.andrepaim.libretto.ui.components.ActionRow
import io.github.andrepaim.libretto.ui.components.Cover
import io.github.andrepaim.libretto.ui.components.CoverSize
import io.github.andrepaim.libretto.ui.components.IconBtn
import io.github.andrepaim.libretto.ui.components.ProgressLine
import io.github.andrepaim.libretto.ui.components.ReadAlongLabel
import io.github.andrepaim.libretto.ui.components.SectionHeading
import io.github.andrepaim.libretto.ui.components.SpriteIcon
import io.github.andrepaim.libretto.ui.components.TopBar
import io.github.andrepaim.libretto.ui.theme.Libretto

/**
 * The book page (design/mockups/screens/book.html, the walk-through 1 steps 2 and 3): the work,
 * the place to resume, one filled action and Read, and the one recording with its label and its
 * download state.
 */
@Composable
fun BookScreen(state: BookUiState, onBack: () -> Unit, onPrimary: () -> Unit, onRead: () -> Unit) {
    val c = Libretto.colors
    Column(Modifier.fillMaxSize().background(c.bg).testTag("book")) {
        TopBar(title = null, navigation = { IconBtn(R.drawable.ic_back, stringResource(R.string.back), onBack) })
        if (state !is BookUiState.Ready) return@Column
        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            item { Hero(state) }
            if (state.resume != null) item {
                val resume = state.resume
                // P1: "Part 1 · 1:41 · “…”"; P2 and P3: each place, the leading one first.
                val lines = if (resume.onePlace) listOfNotNull(resume.listening?.let { listeningText(it) }, resume.reading?.quote) else placeLines(resume)
                Text(
                    buildAnnotatedString {
                        append(stringResource(R.string.your_place) + " ")
                        withStyle(SpanStyle(color = c.text, fontWeight = FontWeight.SemiBold)) { append(lines.firstOrNull() ?: "") }
                        for (line in lines.drop(1)) append(" · $line")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = c.muted,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                )
            }
            item {
                ActionRow(Modifier.padding(horizontal = 16.dp)) { m ->
                    when (state.primary) {
                        PrimaryAction.DOWNLOAD -> ActionButton(stringResource(R.string.download), R.drawable.ic_download, ActionKind.Filled, onPrimary, m)
                        PrimaryAction.PLAY -> ActionButton(stringResource(R.string.play), R.drawable.ic_play, ActionKind.Filled, onPrimary, m)
                        PrimaryAction.RESUME -> ActionButton(stringResource(R.string.resume), R.drawable.ic_play, ActionKind.Filled, onPrimary, m)
                    }
                    ActionButton(stringResource(R.string.read), R.drawable.ic_book, ActionKind.Neutral, onRead, m)
                }
            }
            item {
                Text(
                    stringResource(R.string.recordings_count, 1),
                    style = SectionHeading,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 28.dp, bottom = 12.dp),
                )
            }
            item { RecordingCard(state) }
            item { Spacer(Modifier.navigationBarsPadding().height(16.dp)) }
        }
    }
}

@Composable
private fun Hero(state: BookUiState.Ready) {
    val c = Libretto.colors
    Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Cover(state.book.title, state.book.author, c.tile(state.book.librivoxId), CoverSize.Medium)
        Column(Modifier.weight(1f)) {
            Text(state.book.title, style = MaterialTheme.typography.headlineSmall)
            if (state.book.author != null) {
                Text(state.book.author, style = MaterialTheme.typography.bodyMedium, color = c.muted, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
}

@Composable
private fun RecordingCard(state: BookUiState.Ready) {
    val c = Libretto.colors
    Column(
        Modifier.padding(horizontal = 16.dp).fillMaxWidth().heightIn(min = 72.dp).clip(RoundedCornerShape(16.dp)).background(c.s1)
            .padding(horizontal = 14.dp, vertical = 12.dp).testTag("recording"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            state.readers.joinToString(", ").ifEmpty { stringResource(R.string.librivox_recording) },
            style = MaterialTheme.typography.titleSmall,
        )
        val parts = if (state.partCount == 1) stringResource(R.string.one_part) else stringResource(R.string.parts_count, state.partCount)
        val readers = when (state.readers.size) {
            0 -> null
            1 -> stringResource(R.string.one_reader)
            else -> stringResource(R.string.readers_count, state.readers.size)
        }
        Text(
            listOfNotNull(Format.length(state.durationMs), parts, readers).joinToString(" · "),
            style = MaterialTheme.typography.bodySmall, color = c.muted,
        )
        ReadAlongLabel(state.readAlong, Modifier.padding(top = 4.dp))
        DownloadLine(state.download, state.sizeBytes, state.partCount)
    }
}

@Composable
private fun DownloadLine(download: DownloadState, sizeBytes: Long, partCount: Int) {
    val c = Libretto.colors
    val size = Format.megabytes(sizeBytes)
    Column(Modifier.padding(top = 4.dp).testTag("download-state")) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            when (download) {
                DownloadState.NotDownloaded -> {
                    SpriteIcon(R.drawable.ic_download, null, size = 16.dp, tint = c.muted)
                    Text(stringResource(R.string.not_downloaded, size), style = MaterialTheme.typography.bodySmall, color = c.muted)
                }
                is DownloadState.Downloading -> {
                    SpriteIcon(R.drawable.ic_download, null, size = 16.dp, tint = c.text)
                    val current = (download.filesDone + 1).coerceAtMost(partCount)
                    val text = if (download.filesDone == 0) stringResource(R.string.downloading, current, download.fileCount)
                    else stringResource(
                        R.string.downloading_checked, current, download.fileCount,
                        if (download.filesDone == 1) stringResource(R.string.parts_checked_one) else stringResource(R.string.parts_checked_many, download.filesDone),
                    )
                    Text(text, style = MaterialTheme.typography.bodySmall, color = c.text)
                }
                DownloadState.Downloaded -> {
                    SpriteIcon(R.drawable.ic_check, null, size = 16.dp, tint = c.success)
                    Text(stringResource(R.string.on_this_phone_size, size), style = MaterialTheme.typography.bodySmall, color = c.success)
                }
                is DownloadState.Failed -> {
                    Text(stringResource(R.string.download_failed, download.reason), style = MaterialTheme.typography.bodySmall, color = c.error)
                }
            }
        }
        if (download is DownloadState.Downloading) {
            ProgressLine(if (download.bytesTotal > 0) download.bytesDone.toFloat() / download.bytesTotal else 0f, Modifier.padding(top = 8.dp))
        }
    }
}
