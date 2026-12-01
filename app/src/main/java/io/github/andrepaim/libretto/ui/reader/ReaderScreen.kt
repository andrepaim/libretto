package io.github.andrepaim.libretto.ui.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import io.github.andrepaim.libretto.R
import io.github.andrepaim.libretto.ui.Format
import io.github.andrepaim.libretto.ui.components.IconBtn
import io.github.andrepaim.libretto.ui.components.PlayButton
import io.github.andrepaim.libretto.ui.components.ProgressLine
import io.github.andrepaim.libretto.ui.components.SkipButton
import io.github.andrepaim.libretto.ui.components.TopBar
import io.github.andrepaim.libretto.ui.theme.Libretto
import io.github.andrepaim.libretto.ui.theme.ReadingType

/**
 * The reader (design/mockups/screens/reader.html and read-along.html): one scrolling column of the
 * book's text between the chapter's top bar and the dock. The text and the lit band arrive with
 * the next step; the column holds the chapter's heading and a line saying so.
 */
@Composable
fun ReaderScreen(
    state: ReaderUiState,
    onBack: () -> Unit,
    onTogglePlay: () -> Unit,
    onBack15: () -> Unit,
    onForward30: () -> Unit,
    onPreviousPart: () -> Unit,
    onNextPart: () -> Unit,
) {
    val c = Libretto.colors
    val ready = state as? ReaderUiState.Ready
    Column(Modifier.fillMaxSize().background(c.readBg).testTag("reader")) {
        TopBar(
            title = ready?.chapterTitle ?: ready?.bookTitle,
            subtitle = ready?.bookTitle?.takeIf { ready.chapterTitle != null },
            small = true,
            navigation = { IconBtn(R.drawable.ic_back, stringResource(R.string.back), onBack) },
            actions = {
                IconBtn(R.drawable.ic_textsize, stringResource(R.string.text_size), {})
                IconBtn(R.drawable.ic_more, stringResource(R.string.more), {})
            },
        )
        if (ready == null) return@Column
        LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 22.dp)) {
            item {
                Column(Modifier.padding(top = 8.dp, bottom = 18.dp)) {
                    if (ready.partOf != null) Text(ready.partOf.uppercase(), style = ReadingType.chapterNumber, color = c.readMuted)
                    if (ready.chapterTitle != null) {
                        Text(ready.chapterTitle, style = ReadingType.chapterTitle, color = c.readText, modifier = Modifier.padding(top = 4.dp))
                    }
                }
            }
            item { Text(stringResource(R.string.reader_text_pending), style = ReadingType.book, color = c.readMuted) }
        }
        Dock(ready, onTogglePlay, onBack15, onForward30, onPreviousPart, onNextPart)
    }
}

/** The reading dock: progress in the part, where the audio is, and the transport. */
@Composable
private fun Dock(
    state: ReaderUiState.Ready,
    onTogglePlay: () -> Unit,
    onBack15: () -> Unit,
    onForward30: () -> Unit,
    onPreviousPart: () -> Unit,
    onNextPart: () -> Unit,
) {
    val c = Libretto.colors
    Box(Modifier.fillMaxWidth().background(c.s1).testTag("dock")) {
        ProgressLine(if (state.partDurationMs > 0) state.positionMs.toFloat() / state.partDurationMs else 0f)
        Column(Modifier.navigationBarsPadding().padding(start = 8.dp, end = 8.dp, bottom = 4.dp)) {
            Row(Modifier.heightIn(min = 48.dp).padding(start = 10.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    buildAnnotatedString {
                        withStyle(SpanStyle(color = c.text, fontWeight = FontWeight.SemiBold)) { append("Part ${state.partNumber}") }
                        append(" · " + Format.clock(state.positionMs) + " of " + Format.clock(state.partDurationMs))
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = c.muted,
                )
            }
            Row(
                Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                SkipButton(forward = false, onClick = onBack15)
                IconBtn(R.drawable.ic_prev_s, stringResource(R.string.previous_part), onPreviousPart)
                PlayButton(state.isPlaying, onTogglePlay)
                IconBtn(R.drawable.ic_next_s, stringResource(R.string.next_part), onNextPart)
                SkipButton(forward = true, onClick = onForward30)
            }
        }
    }
}
