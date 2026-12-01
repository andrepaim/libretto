package io.github.andrepaim.libretto.ui.player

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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.andrepaim.libretto.R
import io.github.andrepaim.libretto.data.DownloadState
import io.github.andrepaim.libretto.ui.Format
import io.github.andrepaim.libretto.ui.components.ActionButton
import io.github.andrepaim.libretto.ui.components.ActionKind
import io.github.andrepaim.libretto.ui.components.Cover
import io.github.andrepaim.libretto.ui.components.CoverSize
import io.github.andrepaim.libretto.ui.components.IconBtn
import io.github.andrepaim.libretto.ui.components.Numbers
import io.github.andrepaim.libretto.ui.components.PlayButton
import io.github.andrepaim.libretto.ui.components.ProgressLine
import io.github.andrepaim.libretto.ui.components.ReadAlongLabel
import io.github.andrepaim.libretto.ui.components.SkipButton
import io.github.andrepaim.libretto.ui.components.SpriteIcon
import io.github.andrepaim.libretto.ui.components.TopBar
import io.github.andrepaim.libretto.ui.theme.Libretto

/**
 * The player (design/mockups/screens/player.html, "Playing, read-along ready"): DistillPod's layout,
 * with Read along as the one filled action. The companion's ✦ is left out (no AI in Phase 2), and
 * so are the speed, sleep and contents sheets: their buttons are there and do nothing yet.
 */
@Composable
fun PlayerScreen(
    state: PlayerUiState,
    onBack: () -> Unit,
    onTogglePlay: () -> Unit,
    onBack15: () -> Unit,
    onForward30: () -> Unit,
    onSeek: (Float) -> Unit,
    onReadAlong: () -> Unit,
) {
    val c = Libretto.colors
    Column(Modifier.fillMaxSize().background(c.bg).testTag("player")) {
        val ready = state as? PlayerUiState.Ready
        TopBar(
            title = ready?.book?.title,
            subtitle = stringResource(R.string.now_playing),
            small = true,
            navigation = { IconBtn(R.drawable.ic_down, stringResource(R.string.close_player), onBack) },
            actions = {
                IconBtn(R.drawable.ic_contents, stringResource(R.string.contents), {})
                IconBtn(R.drawable.ic_more, stringResource(R.string.more), {})
            },
        )
        if (ready == null) return@Column
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Box(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 14.dp), contentAlignment = Alignment.Center) {
                Cover(ready.book.title, ready.book.author, c.tile(ready.book.librivoxId), CoverSize.Large)
            }
            Column(Modifier.padding(horizontal = 24.dp)) {
                Text(ready.book.title, style = MaterialTheme.typography.titleLarge)
                val by = when {
                    ready.book.author != null && ready.readBy != null -> stringResource(R.string.by_read_by, ready.book.author, ready.readBy.removePrefix("Read by "))
                    ready.book.author != null -> ready.book.author
                    else -> ready.readBy
                }
                if (by != null) Text(by, style = MaterialTheme.typography.bodyMedium, color = c.muted, modifier = Modifier.padding(top = 2.dp))
                ReadAlongLabel(ready.readAlong, Modifier.padding(top = 8.dp))
            }
            Scrubber(ready, onSeek)
            Column(Modifier.padding(start = 24.dp, end = 24.dp, top = 10.dp)) {
                Text(
                    stringResource(
                        R.string.whole_book,
                        Format.percent(ready.bookPositionMs, ready.bookDurationMs),
                        Format.length(ready.bookDurationMs - ready.bookPositionMs),
                    ),
                    style = MaterialTheme.typography.bodySmall, color = c.muted,
                )
                ProgressLine(
                    if (ready.bookDurationMs > 0) ready.bookPositionMs.toFloat() / ready.bookDurationMs else 0f,
                    Modifier.padding(top = 4.dp), height = 2.dp,
                )
            }
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                SpeedPill(ready.speed)
                SkipButton(forward = false, onClick = onBack15)
                PlayButton(ready.isPlaying, onTogglePlay, size = 72.dp)
                SkipButton(forward = true, onClick = onForward30)
                IconBtn(R.drawable.ic_moon, stringResource(R.string.sleep_timer), {})
            }
            StatusLine(ready.download)
            ActionButton(
                stringResource(R.string.read_along), R.drawable.ic_book, ActionKind.Filled, onReadAlong,
                Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 12.dp).fillMaxWidth(),
            )
            Spacer(Modifier.navigationBarsPadding())
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Scrubber(state: PlayerUiState.Ready, onSeek: (Float) -> Unit) {
    val c = Libretto.colors
    var dragging by remember { mutableStateOf<Float?>(null) }
    val fraction = dragging ?: if (state.partDurationMs > 0) state.positionMs.toFloat() / state.partDurationMs else 0f
    Column(Modifier.padding(start = 24.dp, end = 24.dp, top = 14.dp)) {
        Text(state.partTitle, style = MaterialTheme.typography.labelLarge)
        Slider(
            value = fraction,
            onValueChange = { dragging = it },
            onValueChangeFinished = { dragging?.let(onSeek); dragging = null },
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            colors = SliderDefaults.colors(thumbColor = c.accent, activeTrackColor = c.accent, inactiveTrackColor = c.divider),
            thumb = { Box(Modifier.size(16.dp).clip(CircleShape).background(c.accent)) },
            track = { slider ->
                Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(c.divider)) {
                    Box(Modifier.fillMaxWidth(slider.value.coerceIn(0f, 1f)).height(4.dp).background(c.accent))
                }
            },
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(Format.clock(state.positionMs), style = Numbers, color = c.muted)
            Text(Format.remaining(state.partDurationMs - state.positionMs), style = Numbers, color = c.muted)
        }
    }
}

@Composable
private fun SpeedPill(speed: Float) {
    val c = Libretto.colors
    val text = "%.1f×".format(java.util.Locale.ROOT, speed)
    val label = stringResource(R.string.speed, text)
    Box(
        Modifier.widthIn(min = 56.dp).heightIn(min = 48.dp).clip(RoundedCornerShape(24.dp)).background(c.s3)
            .semantics { contentDescription = label }
            .clickable(role = Role.Button) {}
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold))
    }
}

@Composable
private fun StatusLine(download: DownloadState) {
    val c = Libretto.colors
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when (download) {
            DownloadState.Downloaded -> {
                SpriteIcon(R.drawable.ic_check, null, size = 16.dp, tint = c.success)
                Text(stringResource(R.string.on_this_phone), style = MaterialTheme.typography.bodySmall, color = c.success, modifier = Modifier.padding(start = 6.dp))
            }
            DownloadState.NotDownloaded -> Text(stringResource(R.string.status_not_downloaded), style = MaterialTheme.typography.bodySmall, color = c.muted)
            is DownloadState.Downloading -> Text(
                stringResource(R.string.status_downloading, Format.megabytes(download.bytesDone), Format.megabytes(download.bytesTotal)),
                style = MaterialTheme.typography.bodySmall, color = c.muted,
            )
            is DownloadState.Failed -> Text(stringResource(R.string.download_failed, download.reason), style = MaterialTheme.typography.bodySmall, color = c.error)
        }
    }
}
