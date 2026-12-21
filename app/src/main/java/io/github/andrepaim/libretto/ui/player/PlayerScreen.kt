@file:OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)

package io.github.andrepaim.libretto.ui.player

import android.os.SystemClock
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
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
import io.github.andrepaim.libretto.playback.PlaybackIssue
import io.github.andrepaim.libretto.playback.SleepStatus
import io.github.andrepaim.libretto.ui.Format
import io.github.andrepaim.libretto.ui.noticeWords
import io.github.andrepaim.libretto.ui.text
import io.github.andrepaim.libretto.ui.components.ActionButton
import io.github.andrepaim.libretto.ui.components.ActionKind
import io.github.andrepaim.libretto.ui.components.Chip
import io.github.andrepaim.libretto.ui.components.Cover
import io.github.andrepaim.libretto.ui.components.CoverSize
import io.github.andrepaim.libretto.ui.components.IconBtn
import io.github.andrepaim.libretto.ui.components.Numbers
import io.github.andrepaim.libretto.ui.components.PlayButton
import io.github.andrepaim.libretto.ui.components.ProgressLine
import io.github.andrepaim.libretto.ui.components.ReadAlongLabel
import io.github.andrepaim.libretto.ui.components.SkipButton
import io.github.andrepaim.libretto.ui.components.SpriteIcon
import io.github.andrepaim.libretto.ui.components.TextAction
import io.github.andrepaim.libretto.ui.components.TopBar
import io.github.andrepaim.libretto.ui.companion.CompanionSpark
import io.github.andrepaim.libretto.ui.library.LibraryWords
import io.github.andrepaim.libretto.ui.library.OfferLabel
import io.github.andrepaim.libretto.ui.rememberNotificationAsk
import io.github.andrepaim.libretto.ui.theme.Libretto
import kotlinx.coroutines.delay
import libretto.core.Notice
import java.util.Locale
import io.github.andrepaim.libretto.ui.transcript.TranscriptAction
import io.github.andrepaim.libretto.ui.transcript.TranscriptLine
import io.github.andrepaim.libretto.ui.transcript.TranscriptStatus
import io.github.andrepaim.libretto.ui.components.ConfirmDialog

/**
 * The player's way to an audio-only recording's transcript: its [status], the transcript page
 * ([onOpen]), the actions on it, and the companion from it.
 */
class PlayerTranscript(
    val status: TranscriptStatus?,
    val onOpen: () -> Unit,
    val onAction: (TranscriptAction) -> Unit,
    val onCompanion: (() -> Unit)? = null,
    /** A transcript removed now can be made again (TranscriptStatus.canMakeAgain): Remove's confirmation says so. */
    val canMakeAgain: Boolean = true,
)

/** What the player screen can ask for besides its transport row. */
data class PlayerActions(
    val onSpeed: (Float) -> Unit = {},
    val onSkipNotices: (Boolean) -> Unit = {},
    val onPlaySkipped: () -> Unit = {},
    val onPlayLastReadAloud: () -> Unit = {},
    val onDismissNotice: () -> Unit = {},
    val onSleepAfter: (Int) -> Unit = {},
    val onSleepAtEndOfChapter: () -> Unit = {},
    val onExtendSleep: () -> Unit = {},
    val onCancelSleep: () -> Unit = {},
    val onDownload: () -> Unit = {},
    val onUseMobileData: () -> Unit = {},
    /** A part chosen in the list of parts (counted from 0). */
    val onChoosePart: (Int) -> Unit = {},
    val onChooseChapter: ((AudioChapter) -> Unit)? = null,
    val onBeforeJump: () -> Unit = {},
    val onBookmarks: (() -> Unit)? = null,
    val onCharacters: (() -> Unit)? = null,
    val onSearch: (() -> Unit)? = null,
)

/**
 * The player (design/mockups/screens/player.html): DistillPod's layout, with Read along as the one
 * filled action, the line that says what plays (on this phone, the notice skipped with Play it, a
 * part that is not on the phone, one that cannot be decoded, the end of the book, what the rules
 * said at Play), and the speed, sleep and notices sheet behind the speed pill and the moon, and
 * the companion's ✦ beside Read along.
 */
@Composable
fun PlayerScreen(
    state: PlayerUiState,
    onBack: () -> Unit,
    onTogglePlay: () -> Unit,
    onBack15: () -> Unit,
    onForward30: () -> Unit,
    onSeek: (Float) -> Unit,
    /** Read along; null for a recording whose text is not in this build: the button is shown, disabled. */
    onReadAlong: (() -> Unit)?,
    actions: PlayerActions = PlayerActions(),
    /** ✦ beside Read along (ui/companion); none without it. */
    onCompanion: (() -> Unit)? = null,
    /** The overflow menu's Switch recording, for a work with other recordings ([PlayerUiState.Ready.canSwitch]). */
    onSwitch: (() -> Unit)? = null,
    /** For a recording without read-along: its transcript (ui/transcript); none without it. */
    transcript: PlayerTranscript? = null,
    undo: (@Composable () -> Unit)? = null,
) {
    val c = Libretto.colors
    var sheet by remember { mutableStateOf(false) }
    var partsOpen by remember((state as? PlayerUiState.Ready)?.book?.librivoxId) { mutableStateOf(false) }
    // The recording Remove transcript was pressed for (#155): its confirmation is for that one only.
    var confirmRemove by remember { mutableStateOf<String?>(null) }
    val ask = rememberNotificationAsk()
    Column(Modifier.fillMaxSize().background(c.bg).testTag("player")) {
        val ready = state as? PlayerUiState.Ready
        TopBar(
            title = ready?.book?.title,
            subtitle = stringResource(R.string.now_playing),
            small = true,
            navigation = { IconBtn(R.drawable.ic_down, stringResource(R.string.close_player), onBack) },
            actions = {
                IconBtn(R.drawable.ic_contents, stringResource(R.string.contents), { if (ready != null && ready.parts.isNotEmpty()) partsOpen = true }, Modifier.testTag("player-contents"))
                val transcriptActions = transcript?.status?.actions.orEmpty()
                OverflowMenu(
                    if (ready?.canSwitch == true) onSwitch else null,
                    onCharacters = actions.onCharacters,
                    onMake = transcript?.takeIf { TranscriptAction.MAKE in transcriptActions || TranscriptAction.GO_ON in transcriptActions }?.let { t ->
                        { t.onAction(if (TranscriptAction.MAKE in transcriptActions) TranscriptAction.MAKE else TranscriptAction.GO_ON) }
                    },
                    onRemove = ready?.takeIf { transcript != null && TranscriptAction.REMOVE in transcriptActions }?.let { r -> { confirmRemove = r.book.librivoxId } },
                )
            },
        )
        undo?.invoke()
        if (ready == null) return@Column
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Box(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 14.dp), contentAlignment = Alignment.Center) {
                Cover(ready.book.title, ready.book.author, c.tile(ready.book.librivoxId), CoverSize.Shelf)
            }
            Column(Modifier.padding(horizontal = 24.dp)) {
                Text(ready.book.title, style = MaterialTheme.typography.titleLarge)
                val by = when {
                    ready.book.author != null && ready.readBy != null -> stringResource(R.string.by_read_by, ready.book.author, ready.readBy.removePrefix("Read by "))
                    ready.book.author != null -> ready.book.author
                    else -> ready.readBy
                }
                if (by != null) Text(by, style = MaterialTheme.typography.bodyMedium, color = c.muted, modifier = Modifier.padding(top = 2.dp))
                FlowRow(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    // A recording of the library has its own labels; the build's book, its read-along label.
                    if (ready.offers != null) for (l in transcript?.status?.labels(ready.offers) ?: ready.offers.labels) OfferLabel(l) else ReadAlongLabel(ready.readAlong)
                    if (ready.audioOnly) {
                        Text(
                            stringResource(R.string.audio_only_parts, stringResource(R.string.part_n, ready.partNumber)),
                            style = MaterialTheme.typography.labelMedium, color = c.muted,
                            modifier = Modifier.heightIn(min = 26.dp).clip(RoundedCornerShape(8.dp)).background(c.s3).padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }
                BookProgress(ready)
            }
            Scrubber(ready, actions, onSeek) { partsOpen = true }
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                ChapterButton(ready, actions, forward = false)
                SkipButton(forward = false, onClick = onBack15)
                PlayButton(ready.isPlaying, { if (ready.isPlaying) onTogglePlay() else ask(onTogglePlay) }, size = 72.dp)
                SkipButton(forward = true, onClick = onForward30)
                ChapterButton(ready, actions, forward = true)
            }
            FlowRow(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                SpeedPill(ready.speed) { sheet = true }
                actions.onBookmarks?.let {
                    TextAction("Bookmarks", it, Modifier.testTag("player-bookmarks"))
                }
                actions.onSearch?.let {
                    IconBtn(R.drawable.ic_search, "Search in book", it, Modifier.testTag("player-search"))
                }
                IconBtn(R.drawable.ic_moon, sleepLabel(ready.sleep), { sheet = true })
            }
            SleepLine(ready.sleep, actions)
            IssueLine(ready, actions)
            StatusLine(ready, actions)
            if (ready.readsAlong) {
                Row(
                    Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 12.dp).fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ActionButton(stringResource(R.string.read_along), R.drawable.ic_book, ActionKind.Filled, onReadAlong ?: {}, Modifier.weight(1f), enabled = onReadAlong != null)
                    if (onCompanion != null) CompanionSpark(onCompanion, tonal = true)
                }
            } else if (transcript?.status != null) {
                TranscriptActions(transcript, transcript.status)
            } else {
                // No read-along: no Read along and no companion, and the player says why (walk-through 4).
                val offers = ready.offers
                Text(
                    if (offers == null || offers.audioOnly) stringResource(R.string.player_audio_only)
                    else listOfNotNull(LibraryWords.offerNote(offers), stringResource(R.string.player_no_text_here)).joinToString(" "),
                    style = MaterialTheme.typography.bodySmall, color = c.muted,
                    modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 10.dp, bottom = 16.dp).testTag("no-read-along"),
                )
            }
            Spacer(Modifier.navigationBarsPadding())
        }
    }
    val ready = state as? PlayerUiState.Ready
    if (sheet && ready != null) PlaybackSheet(ready, actions) { sheet = false }
    if (partsOpen && ready != null) PartsSheet(ready, transcript?.status?.parts, { choose(ready, actions, it) }) { partsOpen = false }
    // Another recording opened meanwhile (a switch that ends): the question was not about it, and is gone.
    val shownId = ready?.book?.librivoxId
    LaunchedEffect(shownId) { if (confirmRemove != null && confirmRemove != shownId) confirmRemove = null }
    if (ready != null && transcript != null && removalAsked(confirmRemove, shownId)) {
        ConfirmDialog(
            title = stringResource(R.string.transcript_remove_title_of, ready.book.title),
            body = stringResource(io.github.andrepaim.libretto.ui.transcript.removeBody(transcript.canMakeAgain)),
            confirm = stringResource(R.string.transcript_remove),
            dismiss = stringResource(R.string.keep),
            onConfirm = {
                // Only for the recording it was asked for, which is the one shown (removalAsked).
                if (removalAsked(confirmRemove, shownId)) transcript.onAction(TranscriptAction.REMOVE)
                confirmRemove = null
            },
            onDismiss = { confirmRemove = null },
        )
    }
}

/**
 * A recording without read-along, with a transcript (player.html, "A transcript recording"):
 * Transcript as the one filled action, and the companion's ✦ beside it once there is text; its
 * status under them. Without one yet: what a transcript would give, and Make transcript.
 */
@Composable
private fun TranscriptActions(t: PlayerTranscript, status: TranscriptStatus) {
    val c = Libretto.colors
    val ask = rememberNotificationAsk()
    if (status.hasText || status.requested) {
        Row(
            Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp).fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ActionButton(stringResource(R.string.transcript_open), R.drawable.ic_wave, ActionKind.Filled, t.onOpen, Modifier.weight(1f).testTag("player-transcript"))
            if (t.onCompanion != null && status.hasText) CompanionSpark(t.onCompanion, tonal = true)
        }
        TranscriptLine(status, t.onAction, Modifier.padding(start = 24.dp, end = 24.dp, bottom = 16.dp), canMakeAgain = t.canMakeAgain)
    } else {
        Text(
            stringResource(R.string.transcript_player_none),
            style = MaterialTheme.typography.bodySmall, color = c.muted,
            modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 10.dp).testTag("no-read-along"),
        )
        ActionButton(
            stringResource(R.string.transcript_make), R.drawable.ic_wave, ActionKind.Filled, { ask { t.onAction(TranscriptAction.MAKE) } },
            Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 16.dp).fillMaxWidth().testTag("player-make-transcript"),
        )
    }
}

/** A chapter jump leaves the current row untouched and preserves the existing play/pause state. */
private fun choose(state: PlayerUiState.Ready, actions: PlayerActions, index: Int) {
    val target = state.chapters.getOrNull(index) ?: return
    if (index == state.chapterIndex) return
    actions.onBeforeJump()
    if (actions.onChooseChapter != null) actions.onChooseChapter.invoke(target) else actions.onChoosePart(target.file)
}

@Composable
private fun ChapterButton(state: PlayerUiState.Ready, actions: PlayerActions, forward: Boolean) {
    val target = state.chapterIndex + if (forward) 1 else -1
    val enabled = target in state.chapters.indices
    IconButton(
        { choose(state, actions, target) },
        enabled = enabled,
        modifier = Modifier.size(48.dp).testTag(if (forward) "player-next-chapter" else "player-prev-chapter"),
    ) {
        SpriteIcon(
            if (forward) R.drawable.ic_next_s else R.drawable.ic_prev_s,
            if (forward) "Next chapter" else "Previous chapter",
            tint = if (enabled) Libretto.colors.text else Libretto.colors.muted.copy(alpha = 0.4f),
        )
    }
}

@Composable
private fun BookProgress(state: PlayerUiState.Ready) {
    val timeLeftMs = state.bookTimeLeftMs ?: return
    val c = Libretto.colors
    val known = state.knownDuration
    FlowRow(
        Modifier.fillMaxWidth().padding(top = 16.dp).semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            if (known) stringResource(R.string.whole_book_percent, Format.percent(state.bookPositionMs, state.bookDurationMs))
            else stringResource(R.string.whole_book),
            modifier = Modifier.padding(end = 12.dp),
            style = MaterialTheme.typography.bodySmall, color = c.muted,
        )
        Text(
            stringResource(R.string.time_left, Format.clock(timeLeftMs)),
            style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"), color = c.accent,
        )
    }
    if (known) ProgressLine(
        state.bookPositionMs.toFloat() / state.bookDurationMs,
        Modifier.padding(top = 6.dp),
    )
}

@Composable
private fun Scrubber(state: PlayerUiState.Ready, actions: PlayerActions, onSeek: (Float) -> Unit, open: () -> Unit) {
    val c = Libretto.colors
    val chapter = state.chapter
    val duration = chapter?.durationMs ?: state.partDurationMs
    val position = chapter?.elapsed(state.positionMs) ?: state.positionMs
    var dragging by remember(chapter) { mutableStateOf<Float?>(null) }
    val fraction = dragging ?: if (duration > 0) position.toFloat() / duration else 0f
    Column(Modifier.padding(start = 24.dp, end = 24.dp, top = 14.dp)) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp))
                .background(c.s3).clickable(enabled = chapter != null, role = Role.Button, onClick = open)
                .testTag("player-chapter").padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SpriteIcon(R.drawable.ic_contents, null, size = 20.dp, tint = c.accent)
            Column(Modifier.weight(1f)) {
                Text(chapter?.title ?: state.partTitle, style = MaterialTheme.typography.titleSmall)
                if (chapter != null) Text(
                    "Chapters · ${state.chapterIndex + 1} of ${state.chapters.size}",
                    style = MaterialTheme.typography.labelMedium, color = c.muted,
                )
            }
            SpriteIcon(R.drawable.ic_down, null, size = 18.dp, tint = c.muted)
        }
        Slider(
            value = fraction,
            enabled = duration > 0,
            onValueChange = { dragging = it },
            onValueChangeFinished = {
                dragging?.let {
                    if (kotlin.math.abs(it * duration - position) >= 30_000) actions.onBeforeJump()
                    onSeek(chapter?.seekFraction(it, state.partDurationMs) ?: it)
                }
                dragging = null
            },
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics { contentDescription = "Chapter position" },
            colors = SliderDefaults.colors(thumbColor = c.accent, activeTrackColor = c.accent, inactiveTrackColor = c.divider),
            thumb = { Box(Modifier.size(16.dp).clip(CircleShape).background(c.accent)) },
            track = { slider ->
                Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(c.divider)) {
                    Box(Modifier.fillMaxWidth(slider.value.coerceIn(0f, 1f)).height(4.dp).background(c.accent))
                }
            },
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(Format.clock(position), style = Numbers, color = c.muted)
            remainingOf(position, duration)?.let { Text(it, style = Numbers, color = c.muted) }
        }
    }
}

/**
 * Remove transcript's confirmation is shown, and acts, only for the recording it was asked for
 * ([asked]) while that recording is the one the player shows ([shown]) (#155).
 */
internal fun removalAsked(asked: String?, shown: String?): Boolean = asked != null && asked == shown

/** The scrubber's remaining time: "−9:00"; none while the part's length is not known (#167). */
internal fun remainingOf(positionMs: Long, partDurationMs: Long): String? = if (partDurationMs > 0) Format.remaining(partDurationMs - positionMs) else null

private fun speedText(speed: Float): String {
    val rounded = Math.round(speed * 10) / 10f
    return if (rounded == rounded.toInt().toFloat()) "%.0f".format(Locale.ROOT, rounded) else "%.1f".format(Locale.ROOT, rounded)
}

@Composable
private fun SpeedPill(speed: Float, onClick: () -> Unit) {
    val c = Libretto.colors
    val text = "%.1f×".format(Locale.ROOT, speed)
    val label = stringResource(R.string.speed, text)
    Box(
        Modifier.widthIn(min = 56.dp).heightIn(min = 48.dp).clip(RoundedCornerShape(24.dp)).background(c.s3)
            .semantics { contentDescription = label }
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold))
    }
}

/** The countdown's time left, counted down on the screen from the player's anchor (a monotonic clock). */
@Composable
private fun remaining(status: SleepStatus.Countdown): Long {
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(status) {
        while (status.counting) {
            now = SystemClock.elapsedRealtime()
            delay(1_000)
        }
    }
    return status.remainingAt(now)
}

@Composable
private fun sleepLabel(sleep: SleepStatus?): String = when (sleep) {
    null -> stringResource(R.string.sleep_timer)
    is SleepStatus.Countdown -> stringResource(R.string.sleep_timer_set, stringResource(R.string.sleep_in, Format.clock(remaining(sleep))))
    is SleepStatus.EndOfChapter -> stringResource(R.string.sleep_timer_set, stringResource(R.string.sleep_at_chapter_end))
}

@Composable
private fun SleepLine(sleep: SleepStatus?, actions: PlayerActions) {
    if (sleep == null) return
    val c = Libretto.colors
    FlowRow(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp).testTag("sleep"),
        horizontalArrangement = Arrangement.Center,
        verticalArrangement = Arrangement.Center,
    ) {
        SpriteIcon(R.drawable.ic_moon, null, size = 16.dp, tint = c.muted, modifier = Modifier.align(Alignment.CenterVertically))
        val text = when (sleep) {
            is SleepStatus.Countdown -> stringResource(R.string.sleep_in, Format.clock(remaining(sleep)))
            is SleepStatus.EndOfChapter -> stringResource(R.string.sleep_at_chapter_end)
        }
        Text(text, style = MaterialTheme.typography.bodySmall, color = c.muted, modifier = Modifier.padding(start = 6.dp).align(Alignment.CenterVertically))
        if (sleep is SleepStatus.Countdown) TextAction(stringResource(R.string.sleep_extend), actions.onExtendSleep)
        TextAction(stringResource(R.string.sleep_cancel), actions.onCancelSleep)
    }
}

/** Why nothing plays, and what the rules said at Play: the part not on the phone, the end of the book, P17, P18, P24… */
@Composable
private fun IssueLine(state: PlayerUiState.Ready, actions: PlayerActions) {
    val c = Libretto.colors
    val issue = state.issue
    val issueText = when (issue) {
        null -> null
        is PlaybackIssue.FileMissing ->
            if (state.downloading) stringResource(R.string.issue_missing_downloading, issue.file + 1) else stringResource(R.string.issue_missing, issue.file + 1)
        is PlaybackIssue.CannotDecode -> stringResource(R.string.issue_cannot_decode, issue.file + 1)
        is PlaybackIssue.CannotPlay -> stringResource(R.string.issue_cannot_play, issue.file + 1, issue.errorCode)
        PlaybackIssue.RecordingEnded -> stringResource(R.string.issue_ended)
        is PlaybackIssue.StreamWaits -> stringResource(if (issue.wifi) R.string.issue_stream_wifi else R.string.issue_stream_no_network, issue.file + 1)
        is PlaybackIssue.StreamFailed ->
            if (issue.httpCode != null) stringResource(R.string.issue_stream_answered, issue.file + 1, issue.httpCode) else stringResource(R.string.issue_stream_unreachable, issue.file + 1)
    }
    if (issueText != null) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp).testTag("issue"), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(issueText, style = MaterialTheme.typography.bodySmall, color = if (issue == PlaybackIssue.RecordingEnded) c.muted else c.error)
            if (state.offersDownload) TextAction(stringResource(R.string.download_part), actions.onDownload)
            if (state.saysNotInCatalog) Text(stringResource(R.string.issue_not_in_catalog), style = MaterialTheme.typography.bodySmall, color = c.muted, modifier = Modifier.padding(top = 2.dp).testTag("not-in-catalog"))
            if (state.waitsForWifi) TextAction(stringResource(R.string.use_mobile_data_for_book), actions.onUseMobileData, modifier = Modifier.testTag("use-mobile-data"))
        }
    } else if (state.waitsForWifi) {
        // Paused on a part that would stream: it says so before Play is pressed.
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp).testTag("issue"), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(stringResource(R.string.issue_stream_wifi, state.partNumber), style = MaterialTheme.typography.bodySmall, color = c.muted)
            TextAction(stringResource(R.string.use_mobile_data_for_book), actions.onUseMobileData, modifier = Modifier.testTag("use-mobile-data"))
        }
    }
    val notice = state.notice
    val noticeText = notice?.let(::noticeWords)?.text() ?: return
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp).testTag("notice"), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(noticeText, style = MaterialTheme.typography.bodySmall, color = c.text)
        FlowRow(horizontalArrangement = Arrangement.Center) {
            if (notice is Notice.RecordingEndsBefore && notice.lastReadAloud != null) TextAction(stringResource(R.string.play_last_read_aloud), actions.onPlayLastReadAloud)
            TextAction(stringResource(R.string.ok), actions.onDismissNotice)
        }
    }
}

/** "On this phone · LibriVox notices skipped", "Skipped the LibriVox notice (0:18) · Play it", the download under way. */
@Composable
private fun StatusLine(state: PlayerUiState.Ready, actions: PlayerActions) {
    val c = Libretto.colors
    if (state.issue is PlaybackIssue.FileMissing) return
    FlowRow(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 2.dp).testTag("status"),
        horizontalArrangement = Arrangement.Center,
        verticalArrangement = Arrangement.Center,
    ) {
        val small = MaterialTheme.typography.bodySmall
        val center = Modifier.align(Alignment.CenterVertically)
        val skipped = state.skipped
        if (state.streaming) {
            Text(stringResource(R.string.streaming), style = small, color = c.muted, modifier = center)
            if (state.readAlongWaits) {
                val d = state.download as? DownloadState.Downloading
                val part = state.part?.takeIf { d != null && it.sizeBytes > 0 }
                val words = if (d != null) stringResource(R.string.reader_waiting_progress, Format.bytesOf(part?.bytesOnPhone ?: d.bytesDone, part?.sizeBytes ?: d.bytesTotal))
                else stringResource(R.string.reader_waiting)
                Text(" · $words", style = small, color = c.muted, modifier = center.testTag("read-along-waits"))
            }
        } else when (val d = state.download) {
            is DownloadState.Downloading -> Text(
                stringResource(R.string.status_downloading, Format.bytesOf(d.bytesDone, d.bytesTotal)),
                style = small, color = c.muted, modifier = center,
            )
            else -> if (state.partOnPhone) {
                SpriteIcon(R.drawable.ic_check, null, size = 16.dp, tint = c.success, modifier = center)
                Text(stringResource(R.string.on_this_phone), style = small, color = c.success, modifier = Modifier.padding(start = 6.dp).align(Alignment.CenterVertically))
            }
        }
        val separator = if (state.streaming || state.download is DownloadState.Downloading || state.partOnPhone) " · " else ""
        if (skipped != null) {
            Text(separator + stringResource(R.string.skipped_notice, Format.clock(skipped.durationMs)), style = small, color = c.muted, modifier = center)
            TextAction(stringResource(R.string.play_it), actions.onPlaySkipped, modifier = center)
        } else if (state.noticesSkipped) {
            Text(separator + stringResource(R.string.notices_skipped), style = small, color = c.muted, modifier = center)
        }
    }
}

/** Only actions available for the current recording appear in the menu. */
@Composable
private fun OverflowMenu(onSwitch: (() -> Unit)?, onCharacters: (() -> Unit)?, onMake: (() -> Unit)? = null, onRemove: (() -> Unit)? = null) {
    var open by remember { mutableStateOf(false) }
    val any = onCharacters != null || onSwitch != null || onMake != null || onRemove != null
    Box {
        IconBtn(R.drawable.ic_more, stringResource(R.string.more), { if (any) open = true }, Modifier.testTag("player-more"))
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, containerColor = Libretto.colors.s2) {
            if (onCharacters != null) MenuItem(stringResource(R.string.characters), R.drawable.ic_person, "menu-characters") { open = false; onCharacters() }
            if (onSwitch != null) MenuItem(stringResource(R.string.switch_recording), R.drawable.ic_swap, "menu-switch") { open = false; onSwitch() }
            if (onMake != null) MenuItem(stringResource(R.string.transcript_make), R.drawable.ic_wave, "menu-make-transcript") { open = false; onMake() }
            if (onRemove != null) MenuItem(stringResource(R.string.transcript_remove), R.drawable.ic_close, "menu-remove-transcript") { open = false; onRemove() }
        }
    }
}

@Composable
private fun MenuItem(text: String, icon: Int, tag: String, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(text, style = MaterialTheme.typography.bodyLarge) },
        leadingIcon = { SpriteIcon(icon, null) },
        onClick = onClick,
        modifier = Modifier.testTag(tag),
    )
}

/** The mockup's "Speed, sleep and notices" sheet. */
@Composable
private fun PlaybackSheet(state: PlayerUiState.Ready, actions: PlayerActions, onClose: () -> Unit) {
    val c = Libretto.colors
    ModalBottomSheet(onDismissRequest = onClose, containerColor = c.s1) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp).testTag("playback-sheet")) {
            Text(stringResource(R.string.sheet_playback), style = MaterialTheme.typography.titleMedium)
            Text(
                stringResource(R.string.speed_value, speedText(state.speed)),
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.align(Alignment.CenterHorizontally).padding(top = 8.dp),
            )
            Slider(
                value = state.speed,
                onValueChange = { actions.onSpeed(Math.round(it * 10) / 10f) },
                valueRange = 0.5f..3f,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                colors = SliderDefaults.colors(thumbColor = c.accent, activeTrackColor = c.accent, inactiveTrackColor = c.divider),
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (speed in listOf(0.8f, 1f, 1.2f, 1.5f, 2f)) {
                    Chip(stringResource(R.string.speed_value, speedText(speed)), on = Math.abs(state.speed - speed) < 0.05f, onClick = { actions.onSpeed(speed) })
                }
            }
            Text(stringResource(R.string.sheet_sleep), style = MaterialTheme.typography.titleSmall, color = c.muted, modifier = Modifier.padding(top = 16.dp, bottom = 4.dp))
            val sleep = state.sleep
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (minutes in listOf(15, 30, 60)) {
                    val on = sleep is SleepStatus.Countdown && Math.abs(sleep.remainingMs - minutes * 60_000L) < 60_000
                    Chip(stringResource(R.string.sleep_minutes, minutes), on = on, onClick = { actions.onSleepAfter(minutes) })
                }
                Chip(stringResource(R.string.sleep_end_of_chapter), on = sleep is SleepStatus.EndOfChapter, onClick = actions.onSleepAtEndOfChapter)
                if (sleep != null) Chip(stringResource(R.string.sleep_off), on = false, onClick = actions.onCancelSleep)
            }
            Text(stringResource(R.string.sheet_notices), style = MaterialTheme.typography.titleSmall, color = c.muted, modifier = Modifier.padding(top = 16.dp, bottom = 4.dp))
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.s2).clickable(role = Role.Switch) { actions.onSkipNotices(!state.skipNotices) }
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.skip_notices_title), style = MaterialTheme.typography.bodyLarge)
                    Text(stringResource(R.string.skip_notices_sub), style = MaterialTheme.typography.bodySmall, color = c.muted)
                }
                Switch(
                    checked = state.skipNotices,
                    onCheckedChange = null,
                    colors = SwitchDefaults.colors(checkedTrackColor = c.accent, checkedThumbColor = c.onAccent),
                )
            }
        }
    }
}
