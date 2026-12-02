@file:OptIn(ExperimentalLayoutApi::class)

package io.github.andrepaim.libretto.ui.book

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import io.github.andrepaim.libretto.data.WaitReason
import io.github.andrepaim.libretto.ui.Format
import io.github.andrepaim.libretto.ui.components.ActionButton
import io.github.andrepaim.libretto.ui.components.ActionKind
import io.github.andrepaim.libretto.ui.components.ActionRow
import io.github.andrepaim.libretto.ui.components.ConfirmDialog
import io.github.andrepaim.libretto.ui.components.Cover
import io.github.andrepaim.libretto.ui.components.CoverSize
import io.github.andrepaim.libretto.ui.components.IconBtn
import io.github.andrepaim.libretto.ui.components.ProgressLine
import io.github.andrepaim.libretto.ui.components.ReadAlongLabel
import io.github.andrepaim.libretto.ui.components.SectionHeading
import io.github.andrepaim.libretto.ui.components.SpriteIcon
import io.github.andrepaim.libretto.ui.components.TextAction
import io.github.andrepaim.libretto.ui.components.TopBar
import io.github.andrepaim.libretto.ui.listeningText
import io.github.andrepaim.libretto.ui.partsPhrase
import io.github.andrepaim.libretto.ui.placeLines
import io.github.andrepaim.libretto.ui.problemText
import io.github.andrepaim.libretto.ui.rememberNotificationAsk
import io.github.andrepaim.libretto.ui.theme.Libretto

/**
 * The book page (design/mockups/screens/book.html, the walk-through 1 steps 2 and 3, walk-through
 * 3): the work, the place to resume, one filled action and Read, and the one recording with its
 * label and every state its download can be in, with what can be done about it.
 */
@Composable
fun BookScreen(
    state: BookUiState,
    onBack: () -> Unit,
    onPrimary: () -> Unit,
    onRead: () -> Unit,
    onAction: (DownloadAction) -> Unit = {},
) {
    val c = Libretto.colors
    val ask = rememberNotificationAsk()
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
                    // A download or the first playback may need the notification: asked once, on Android 13+.
                    val primary = { ask(onPrimary) }
                    when (state.primary) {
                        PrimaryAction.DOWNLOAD -> ActionButton(stringResource(R.string.download), R.drawable.ic_download, ActionKind.Filled, primary, m, state.primaryEnabled)
                        PrimaryAction.PLAY -> ActionButton(stringResource(R.string.play), R.drawable.ic_play, ActionKind.Filled, primary, m, state.primaryEnabled)
                        PrimaryAction.RESUME -> ActionButton(stringResource(R.string.resume), R.drawable.ic_play, ActionKind.Filled, primary, m, state.primaryEnabled)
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
            item {
                RecordingCard(state) { action ->
                    val starts = action == DownloadAction.CONTINUE || action == DownloadAction.TRY_AGAIN || action == DownloadAction.USE_MOBILE_DATA
                    if (starts) ask { onAction(action) } else onAction(action)
                }
            }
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
private fun RecordingCard(state: BookUiState.Ready, onAction: (DownloadAction) -> Unit) {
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
        // P23: "Read-along ready" with "Part 2: audio only" beside it.
        FlowRow(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            ReadAlongLabel(state.readAlong)
            if (state.audioOnlyParts.isNotEmpty()) {
                Text(
                    stringResource(R.string.audio_only_parts, partsPhrase(state.audioOnlyParts.map { it - 1 })),
                    style = MaterialTheme.typography.labelMedium, color = c.muted,
                    modifier = Modifier.heightIn(min = 26.dp).clip(RoundedCornerShape(8.dp)).background(c.s3).padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        }
        DownloadLine(state.download, state.sizeBytes, state.partCount)
        if (state.download is DownloadState.AskMobileData) MobileDataQuestion(state.download)
        DownloadActions(state, onAction)
    }
}

@Composable
private fun DownloadLine(download: DownloadState, sizeBytes: Long, partCount: Int) {
    val c = Libretto.colors
    val size = Format.megabytes(sizeBytes)
    val small = MaterialTheme.typography.bodySmall
    Column(Modifier.padding(top = 4.dp).testTag("download-state")) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            when (download) {
                DownloadState.Checking -> Text(stringResource(R.string.download_checking), style = small, color = c.muted)
                DownloadState.NotDownloaded, is DownloadState.AskMobileData -> {
                    SpriteIcon(R.drawable.ic_download, null, size = 16.dp, tint = c.muted)
                    Text(stringResource(R.string.not_downloaded, size), style = small, color = c.muted)
                }
                is DownloadState.Downloading -> {
                    SpriteIcon(R.drawable.ic_download, null, size = 16.dp, tint = c.text)
                    val current = (download.filesDone + 1).coerceAtMost(partCount)
                    val text = if (download.filesDone == 0) stringResource(R.string.downloading, current, download.fileCount)
                    else stringResource(
                        R.string.downloading_checked, current, download.fileCount,
                        if (download.filesDone == 1) stringResource(R.string.parts_checked_one) else stringResource(R.string.parts_checked_many, download.filesDone),
                    )
                    Text(text, style = small, color = c.text)
                }
                is DownloadState.Waiting -> {
                    SpriteIcon(R.drawable.ic_download, null, size = 16.dp, tint = c.muted)
                    val done = Format.megabytes(download.bytesDone)
                    val total = Format.megabytes(download.bytesTotal)
                    Text(
                        when (download.reason) {
                            WaitReason.WIFI -> stringResource(R.string.download_waiting_wifi, done, total)
                            WaitReason.NETWORK -> stringResource(R.string.download_waiting_network, done, total)
                            WaitReason.STARTING -> stringResource(R.string.download_waiting_start)
                        },
                        style = small, color = c.muted,
                    )
                }
                DownloadState.Downloaded -> {
                    SpriteIcon(R.drawable.ic_check, null, size = 16.dp, tint = c.success)
                    Text(stringResource(R.string.on_this_phone_size, size), style = small, color = c.success)
                }
                is DownloadState.Partly -> Text(
                    if (download.problem == null) stringResource(R.string.download_paused, download.filesDone, download.fileCount)
                    else stringResource(R.string.download_partly, download.filesDone, download.fileCount),
                    style = small, color = c.text,
                )
                is DownloadState.Failed -> Text(problemText(download.problem), style = small, color = c.error)
            }
        }
        val progress = when (download) {
            is DownloadState.Downloading -> download.bytesDone to download.bytesTotal
            is DownloadState.Waiting -> download.bytesDone to download.bytesTotal
            is DownloadState.Partly -> download.bytesDone to download.bytesTotal
            else -> null
        }
        if (progress != null) {
            ProgressLine(if (progress.second > 0) progress.first.toFloat() / progress.second else 0f, Modifier.padding(top = 8.dp))
        }
        if (download is DownloadState.Partly && download.problem != null) {
            Text(problemText(download.problem), style = small, color = c.error, modifier = Modifier.padding(top = 8.dp))
        }
    }
}

/** position-rules.md, confirm 13: on mobile data, asked once per book. */
@Composable
private fun MobileDataQuestion(ask: DownloadState.AskMobileData) {
    val c = Libretto.colors
    Column(Modifier.padding(top = 8.dp).testTag("mobile-data"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.mobile_data_title), style = MaterialTheme.typography.titleSmall)
        Text(stringResource(R.string.mobile_data_body, Format.megabytes(ask.bytesLeft)), style = MaterialTheme.typography.bodySmall, color = c.muted)
    }
}

@Composable
private fun DownloadActions(state: BookUiState.Ready, onAction: (DownloadAction) -> Unit) {
    if (state.actions.isEmpty()) return
    var confirm by remember { mutableStateOf<DownloadAction?>(null) }
    FlowRow(Modifier.padding(top = 4.dp).testTag("download-actions"), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for (action in state.actions) {
            val label = when (action) {
                DownloadAction.PAUSE -> stringResource(R.string.download_pause_action)
                DownloadAction.CONTINUE -> stringResource(R.string.download_continue)
                DownloadAction.TRY_AGAIN -> stringResource(R.string.download_try_again)
                DownloadAction.CANCEL -> stringResource(R.string.download_cancel)
                DownloadAction.DELETE -> stringResource(R.string.delete_audio)
                DownloadAction.USE_MOBILE_DATA -> stringResource(R.string.use_mobile_data)
                DownloadAction.WAIT_FOR_WIFI -> stringResource(R.string.wait_for_wifi)
            }
            val danger = action == DownloadAction.DELETE || action == DownloadAction.CANCEL
            TextAction(label, { if (danger) confirm = action else onAction(action) }, danger = danger)
        }
    }
    val asked = confirm ?: return
    val deleting = asked == DownloadAction.DELETE
    ConfirmDialog(
        title = stringResource(if (deleting) R.string.delete_audio_title else R.string.cancel_download_title),
        body = if (deleting) stringResource(R.string.delete_audio_body, Format.megabytes(state.sizeBytes)) else stringResource(R.string.cancel_download_body),
        confirm = stringResource(if (deleting) R.string.delete else R.string.cancel_it),
        dismiss = stringResource(R.string.keep),
        onConfirm = {
            confirm = null
            onAction(asked)
        },
        onDismiss = { confirm = null },
    )
}
