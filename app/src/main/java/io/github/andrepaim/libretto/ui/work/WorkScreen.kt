@file:OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)

package io.github.andrepaim.libretto.ui.work

import androidx.compose.foundation.background
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.andrepaim.libretto.data.BookPacks
import io.github.andrepaim.libretto.data.PackOffer
import io.github.andrepaim.libretto.data.PackStatus
import androidx.compose.foundation.border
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.andrepaim.libretto.R
import io.github.andrepaim.libretto.library.AudioOnPhone
import io.github.andrepaim.libretto.library.Label
import io.github.andrepaim.libretto.library.RecordingSummary
import io.github.andrepaim.libretto.library.StartAt
import io.github.andrepaim.libretto.library.WorkSummary
import io.github.andrepaim.libretto.recordings.Recordings
import io.github.andrepaim.libretto.ui.Format
import io.github.andrepaim.libretto.ui.components.ActionButton
import io.github.andrepaim.libretto.ui.components.ActionKind
import io.github.andrepaim.libretto.ui.components.ActionRow
import io.github.andrepaim.libretto.ui.components.ConfirmDialog
import io.github.andrepaim.libretto.ui.components.CoverSize
import io.github.andrepaim.libretto.ui.components.IconBtn
import io.github.andrepaim.libretto.ui.components.NoticeCard
import io.github.andrepaim.libretto.ui.components.ProgressLine
import io.github.andrepaim.libretto.ui.components.SectionHeading
import io.github.andrepaim.libretto.ui.components.SpriteIcon
import io.github.andrepaim.libretto.ui.components.TextAction
import io.github.andrepaim.libretto.ui.components.TopBar
import io.github.andrepaim.libretto.ui.library.LibraryWords
import io.github.andrepaim.libretto.ui.library.OfferLabel
import io.github.andrepaim.libretto.ui.library.OfferLabels
import io.github.andrepaim.libretto.ui.library.WorkCover
import io.github.andrepaim.libretto.ui.rememberNotificationAsk
import io.github.andrepaim.libretto.ui.theme.Libretto
import io.github.andrepaim.libretto.ui.theme.LibrettoFonts
import io.github.andrepaim.libretto.ui.transcript.TranscriptLine
import io.github.andrepaim.libretto.ui.transcript.TranscriptStatus
import io.github.andrepaim.libretto.ui.transcript.TranscriptUi
import io.github.andrepaim.libretto.ui.transcript.statusOf

/** What the work page can ask for. */
class WorkActions(
    val onBack: () -> Unit = {},
    val onSearch: () -> Unit = {},
    val onSelect: (String) -> Unit = {},
    /** Play or Resume; the caller opens the player when the view model says the recording is open. */
    val onPrimary: () -> Unit = {},
    /** Read, for a read-along ready recording; the caller opens the reader when the view model says it is open. */
    val onRead: () -> Unit = {},
    val onAction: (String, RecordingAction) -> Unit = { _, _ -> },
    val onChoose: (StartAt) -> Unit = {},
    val onDismissChooser: () -> Unit = {},
    val onDownloadPack: (String) -> Unit = {},
    val onComplete: (String) -> Unit = {},
    val onSeen: (PackOffer) -> Unit = {},
    /** Play the exact recording and source file (zero-based) at the chapter offset. */
    val onChapter: (RecordingSummary, WorkSummary, Int, Long) -> Unit = { _, _, _, _ -> },
)

/**
 * The work page (design/mockups/screens/book.html; walk-throughs 3 and 4, step 1): the work and its
 * place, Play or Resume for the recording chosen, the description, and the recordings as cards
 * to choose from, each with reader, length, parts, one reader or several, its labels, the line
 * that says what a label means for it, its audio on the phone, and what can be done with it. The
 * ⓘ Labels explains the labels this catalog uses.
 */
@Composable
fun WorkScreen(
    state: WorkUiState,
    actions: WorkActions,
    labelsInCatalog: List<Label> = Label.entries,
    /** Each recording's transcript and what can be done with it (ui/transcript); none without it. */
    transcripts: TranscriptUi? = null,
    packs: BookPacks? = null,
    recordings: Recordings? = null,
) {
    val c = Libretto.colors
    var labelsSheet by remember { mutableStateOf(false) }
    var chapterId by rememberSaveable { mutableStateOf<String?>(null) }
    val ask = rememberNotificationAsk()
    val copies = packs?.copies?.collectAsStateWithLifecycle()?.value.orEmpty()
    val offers = packs?.offers?.collectAsStateWithLifecycle()?.value.orEmpty()
        .filterValues { it.canInstallOver(copies[it.id]) }
    Column(Modifier.fillMaxSize().background(c.bg).testTag("work")) {
        TopBar(title = null, navigation = { IconBtn(R.drawable.ic_back, stringResource(R.string.back), actions.onBack) }, actions = {
            IconBtn(R.drawable.ic_search, stringResource(R.string.search_title), actions.onSearch)
        })
        when (state) {
            WorkUiState.Loading -> Unit
            WorkUiState.Gone -> NoticeCard(stringResource(R.string.work_gone_title), stringResource(R.string.work_gone_body), Modifier.padding(16.dp))
            is WorkUiState.Ready -> LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                item { Hero(state) }
                if (state.place.isNotEmpty()) item { PlaceLine(state.place) }
                item {
                    val label = stringResource(if (state.primary == WorkPrimary.RESUME) R.string.resume else R.string.play)
                    ActionRow(Modifier.padding(horizontal = 16.dp)) { m ->
                        ActionButton(label, R.drawable.ic_play, ActionKind.Filled, { ask(actions.onPrimary) }, m.testTag("work-primary"))
                        if (state.canRead) ActionButton(stringResource(R.string.read), R.drawable.ic_book, ActionKind.Neutral, actions.onRead, m.testTag("work-read"))
                    }
                }
                if (state.selected.recording.partCount > 0) item {
                    ChaptersButton(state.selected.recording) { chapterId = state.selected.recording.id }
                }
                val featured = state.work.summary.availableIds + state.rows.map { it.recording.id }.filter { it in offers && it in copies }
                if (featured.isEmpty()) state.work.description?.let { d ->
                    item {
                        Text(
                            d,
                            style = MaterialTheme.typography.bodyLarge.copy(fontFamily = LibrettoFonts.Newsreader, lineHeight = 24.sp),
                            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp),
                        )
                    }
                }
                item { RecordingsHead(state.rows.size) { labelsSheet = true } }
                items(state.rows.sortedByDescending { it.recording.id in featured }, key = { it.recording.id }) { row ->
                    val id = row.recording.id
                    RecordingCard(row, { actions.onSelect(id) }, transcripts, packs, offers[id], id in copies, actions,
                        { chapterId = row.recording.id },
                        { ask { actions.onComplete(row.recording.id) } }) { action ->
                        if (action == RecordingAction.DOWNLOAD || action == RecordingAction.CONTINUE || action == RecordingAction.TRY_AGAIN || action == RecordingAction.USE_MOBILE_DATA) ask { actions.onAction(row.recording.id, action) }
                        else actions.onAction(row.recording.id, action)
                    }
                }
                if (featured.isNotEmpty()) state.work.description?.let { d ->
                    item { Text(d, style = MaterialTheme.typography.bodyLarge.copy(fontFamily = LibrettoFonts.Newsreader, lineHeight = 24.sp),
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) }
                }
                item { Spacer(Modifier.navigationBarsPadding().height(16.dp)) }
            }
        }
    }
    if (chapterId != null && state is WorkUiState.Ready) {
        state.rows.firstOrNull { it.recording.id == chapterId }?.let { row ->
            WorkChapterSheet(row, recordings, onDismiss = { chapterId = null }) { chapter ->
                chapterId = null
                ask { actions.onChapter(row.recording, state.work.summary, chapter.file, chapter.ms) }
            }
        }
    }
    if (labelsSheet) LabelsSheet(labelsInCatalog) { labelsSheet = false }
    val chooser = (state as? WorkUiState.Ready)?.chooser
    if (chooser != null) StartChooserSheet(chooser, actions.onChoose, actions.onDismissChooser)
}

@Composable
private fun Hero(state: WorkUiState.Ready) {
    val c = Libretto.colors
    Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        if (!Libretto.largeText) WorkCover(state.work.summary, CoverSize.Medium)
        Column(Modifier.weight(1f)) {
            Text(state.work.title, style = MaterialTheme.typography.headlineSmall)
            val by = state.work.byLine ?: state.work.summary.author
            if (by != null) Text(by, style = MaterialTheme.typography.bodyMedium, color = c.muted, modifier = Modifier.padding(top = 4.dp))
        }
    }
}

/** "Your place: Reader A · Part 1 · 1:41"; with two places, both (P2). */
@Composable
private fun PlaceLine(lines: List<String>) {
    val c = Libretto.colors
    Text(
        buildAnnotatedString {
            append(stringResource(R.string.your_place) + " ")
            withStyle(SpanStyle(color = c.text, fontWeight = FontWeight.SemiBold)) { append(lines.first()) }
            for (line in lines.drop(1)) append(" · $line")
        },
        style = MaterialTheme.typography.bodySmall, color = c.muted,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp).testTag("work-place"),
    )
}

@Composable
private fun RecordingsHead(count: Int, onLabels: () -> Unit) {
    val c = Libretto.colors
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 20.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.recordings_count, count), style = SectionHeading, modifier = Modifier.weight(1f).padding(vertical = 13.dp))
        val label = stringResource(R.string.labels_explained)
        Row(
            Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(24.dp)).semantics { contentDescription = label }
                .clickable(role = Role.Button, onClick = onLabels).padding(horizontal = 12.dp).testTag("labels-info"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            SpriteIcon(R.drawable.ic_info, null, size = 18.dp, tint = c.accent)
            Text(stringResource(R.string.labels), style = MaterialTheme.typography.labelLarge, color = c.accent)
        }
    }
}

/** A recording (`.rec`), chosen with its radio; the chosen one has the accent outline. */
@Composable
private fun RecordingCard(
    row: RecordingRow,
    onSelect: () -> Unit,
    transcripts: TranscriptUi?,
    packs: BookPacks?,
    offer: PackOffer?,
    installed: Boolean,
    actions: WorkActions,
    onChapters: () -> Unit,
    complete: () -> Unit,
    onAction: (RecordingAction) -> Unit,
) {
    val c = Libretto.colors
    val name = LibraryWords.readersName(row.recording)
    val id = row.recording.id
    if (offer != null) androidx.compose.runtime.LaunchedEffect(offer) { actions.onSeen(offer) }
    // A recording with a prepared edition keeps it: no transcript is offered there. One not on the
    // shelf has none to show (its audio is not on the phone): it is not asked of the queue, which
    // knows only the shelf's recordings, and the line is there at once.
    val transcript = when {
        transcripts == null || row.recording.offers.readAlong -> null
        row.entry == null -> TranscriptStatus.NOT_MADE
        else -> transcripts.statusOf(row.recording.id)
    }
    val note = if (transcript?.hasText == true) LibraryWords.offerNote(row.recording.offers.copy(transcript = true)) else row.note
    Column(
        Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.s1)
            .then(if (row.selected) Modifier.border(2.dp, c.accent, RoundedCornerShape(16.dp)) else Modifier)
            .testTag("recording-${row.recording.id}"),
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 72.dp)
                .semantics(mergeDescendants = true) { selected = row.selected }
                .clickable(role = Role.RadioButton, onClick = onSelect)
                .padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Radio(row.selected)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(name, style = MaterialTheme.typography.titleSmall)
                Text(LibraryWords.recordingLine(row.recording), style = MaterialTheme.typography.bodySmall, color = c.muted)
                if (offer != null) {
                    val label = when {
                        installed -> "Read-along update available"
                        offer.preview -> "Read-along preview available"
                        else -> "Read-along available"
                    }
                    Text(label,
                        style = MaterialTheme.typography.labelLarge, color = c.accent)
                } else OfferLabels(transcript?.labels(row.recording.offers) ?: row.labels, Modifier.padding(top = 4.dp))
                if (offer == null) note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = c.text, modifier = Modifier.padding(top = 6.dp)) }
                row.entry?.let { e -> AudioLine(e.audio, e.bytesOnPhone, text = LibraryWords.audioLine(e)) }
                if (transcript != null && transcripts != null) {
                    TranscriptLine(
                        transcript, { a -> transcripts.act(row.recording.id, a, TranscriptStatus.audioReady(row.entry)) }, Modifier.testTag("transcript-${row.recording.id}"),
                        canMakeAgain = TranscriptStatus.canMakeAgain(row.entry),
                    )
                }
            }
        }
        if (packs != null && offer != null) {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp)) {
                val status = packs.status.collectAsStateWithLifecycle().value[id]
                if (status == PackStatus.DOWNLOADING) {
                    Text("Downloading and checking text…", style = MaterialTheme.typography.bodySmall)
                } else {
                    if (status == PackStatus.FAILED) Text("Couldn’t install the text. Try again.", color = c.error)
                    if (status == PackStatus.WIFI_REQUIRED) Text("Connect to Wi-Fi and try again.", color = c.error)
                    if (offer.preview) Text("Automatic timing. No listening review yet.", style = MaterialTheme.typography.bodySmall, color = c.muted)
                    val kb = (offer.size + 1023) / 1024
                    if (installed) {
                        Text("Synchronized text · $kb KB. Keeps your audio and place.", style = MaterialTheme.typography.bodySmall, color = c.muted)
                        ActionButton("Update read-along", R.drawable.ic_download, ActionKind.Neutral, { actions.onDownloadPack(id) },
                            Modifier.fillMaxWidth().padding(top = 8.dp).testTag("update-$id"))
                    } else if (row.canComplete) {
                        val size = row.recording.sizeBytes.takeIf { it > 0 }?.let { " · " + Format.megabytes(it + offer.size) }.orEmpty()
                        Text("Audio and synchronized text$size", style = MaterialTheme.typography.bodySmall, color = c.muted)
                        ActionButton("Download complete book", R.drawable.ic_download, ActionKind.Filled, complete,
                            Modifier.fillMaxWidth().padding(top = 8.dp).testTag("complete-$id"))
                    }
                    if (!installed) TextAction("Download read-along · $kb KB", { actions.onDownloadPack(id) })
                }
            }
        }
        RecordingActions(row.actions, name, row.entry?.bytesOnPhone ?: 0L, onAction,
            canDownloadAgain = row.entry?.canStream != false, audioOnlyLabel = offer != null && !installed,
            chapters = if (row.recording.partCount > 0) {
                { TextAction(stringResource(R.string.work_chapters), onChapters, Modifier.testTag("chapters-$id")) }
            } else null)
    }
}

@Composable
private fun Radio(on: Boolean) {
    val c = Libretto.colors
    Box(
        Modifier.padding(top = 2.dp).size(22.dp).clip(CircleShape).border(2.dp, if (on) c.accent else c.outline, CircleShape),
        contentAlignment = Alignment.Center,
    ) { if (on) Box(Modifier.size(12.dp).clip(CircleShape).background(c.accent)) }
}

/** "On this phone · 41 MB", the download under way with its progress, a problem. */
@Composable
fun AudioLine(audio: AudioOnPhone, bytesOnPhone: Long, modifier: Modifier = Modifier, text: String = LibraryWords.audioLine(audio, bytesOnPhone)) {
    val c = Libretto.colors
    val color = when (audio) {
        AudioOnPhone.Downloaded -> c.success
        is AudioOnPhone.Failed -> c.error
        is AudioOnPhone.Downloading -> c.text
        else -> c.muted
    }
    Column(modifier.padding(top = 6.dp).testTag("audio-line")) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SpriteIcon(if (audio == AudioOnPhone.Downloaded) R.drawable.ic_check else R.drawable.ic_download, null, size = 16.dp, tint = color)
            Text(text, style = MaterialTheme.typography.bodySmall, color = color)
        }
        val progress = when (audio) {
            is AudioOnPhone.Downloading -> audio.bytesDone to audio.bytesTotal
            is AudioOnPhone.Waiting -> audio.bytesDone to audio.bytesTotal
            else -> null
        }
        progress?.let { (done, total) -> Format.fractionOf(done, total) }?.let { ProgressLine(it, Modifier.padding(top = 6.dp)) }
    }
}

@Composable
fun actionLabel(action: RecordingAction): String = stringResource(
    when (action) {
        RecordingAction.ADD -> R.string.add_to_my_books
        RecordingAction.REMOVE -> R.string.remove_from_my_books
        RecordingAction.DOWNLOAD -> R.string.download
        RecordingAction.PAUSE -> R.string.download_pause_action
        RecordingAction.CONTINUE -> R.string.download_continue
        RecordingAction.TRY_AGAIN -> R.string.download_try_again
        RecordingAction.CANCEL -> R.string.download_cancel
        RecordingAction.DELETE_AUDIO -> R.string.delete_audio
        RecordingAction.USE_MOBILE_DATA -> R.string.use_mobile_data
        RecordingAction.WAIT_FOR_WIFI -> R.string.wait_for_wifi
    },
)

/** Delete audio's confirmation: a download again is promised only for audio that can be downloaded again. */
fun deleteAudioBody(canDownloadAgain: Boolean): Int = if (canDownloadAgain) R.string.delete_audio_body else R.string.delete_audio_body_gone

/** The recording's actions as text buttons; Delete audio, Cancel and Remove ask first. */
@Composable
fun RecordingActions(row: RecordingRow, onAction: (RecordingAction) -> Unit) =
    RecordingActions(row.actions, LibraryWords.readersName(row.recording), row.entry?.bytesOnPhone ?: 0, onAction, canDownloadAgain = row.entry?.canStream != false)

@Composable
fun RecordingActions(
    actions: List<RecordingAction>,
    name: String,
    bytesOnPhone: Long,
    onAction: (RecordingAction) -> Unit,
    modifier: Modifier = Modifier,
    /** Its audio can be downloaded again once deleted (it can stream); Delete audio says so only then. */
    canDownloadAgain: Boolean = true,
    audioOnlyLabel: Boolean = false,
    chapters: (@Composable () -> Unit)? = null,
) {
    if (actions.isEmpty() && chapters == null) return
    var confirm by remember { mutableStateOf<RecordingAction?>(null) }
    FlowRow(modifier.padding(start = 44.dp, end = 4.dp, bottom = 4.dp).testTag("recording-actions"), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        chapters?.invoke()
        for (a in actions) {
            if (a == RecordingAction.USE_MOBILE_DATA && io.github.andrepaim.libretto.ui.LocalWifiOnly.current) continue
            val danger = a == RecordingAction.DELETE_AUDIO || a == RecordingAction.CANCEL || a == RecordingAction.REMOVE
            TextAction(if (audioOnlyLabel && a == RecordingAction.DOWNLOAD) "Download audio only" else actionLabel(a), { if (danger) confirm = a else onAction(a) }, danger = danger)
        }
    }
    val asked = confirm ?: return
    ConfirmDialog(
        title = stringResource(
            when (asked) {
                RecordingAction.DELETE_AUDIO -> R.string.delete_audio_title
                RecordingAction.CANCEL -> R.string.cancel_download_title
                else -> R.string.remove_title
            },
        ),
        body = when (asked) {
            RecordingAction.DELETE_AUDIO -> stringResource(deleteAudioBody(canDownloadAgain), Format.megabytes(bytesOnPhone))
            RecordingAction.CANCEL -> stringResource(R.string.cancel_download_body)
            else -> stringResource(R.string.remove_body, name)
        },
        confirm = stringResource(
            when (asked) {
                RecordingAction.DELETE_AUDIO -> R.string.delete
                RecordingAction.CANCEL -> R.string.cancel_it
                else -> R.string.remove
            },
        ),
        dismiss = stringResource(R.string.keep),
        onConfirm = {
            confirm = null
            onAction(asked)
        },
        onDismiss = { confirm = null },
    )
}

/** The ⓘ's sheet: each label the catalog uses, explained once in plain words. */
@Composable
private fun LabelsSheet(labels: List<Label>, onClose: () -> Unit) {
    val c = Libretto.colors
    ModalBottomSheet(onDismissRequest = onClose, containerColor = c.s2) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 24.dp).testTag("labels-sheet")) {
            Text(stringResource(R.string.labels_sheet_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(bottom = 8.dp))
            for (l in labels) {
                Column(Modifier.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    OfferLabel(l)
                    Text(
                        stringResource(
                            when (l) {
                                Label.READ_ALONG_READY -> R.string.label_ready_body
                                Label.TEXT_AVAILABLE -> R.string.label_text_body
                                Label.TRANSCRIPT -> R.string.label_transcript_body
                                Label.AUDIO_ONLY -> R.string.label_audio_body
                            },
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
    }
}

/** P32: "Where should Reader B start?", the parts by their LibriVox titles; nothing is guessed. */
@Composable
fun StartChooserSheet(chooser: StartChooser, onChoose: (StartAt) -> Unit, onDismiss: () -> Unit) {
    val c = Libretto.colors
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = c.s2) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 24.dp).testTag("start-chooser")) {
            Text(stringResource(R.string.chooser_title, chooser.readerName), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 20.dp))
            chooser.readingPlace?.let {
                Text(stringResource(R.string.chooser_reading_place, it), style = MaterialTheme.typography.bodySmall, color = c.muted, modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
            }
            ChooserRow(stringResource(R.string.chooser_beginning), null) { onChoose(StartAt.Part(1)) }
            for (p in chooser.parts) {
                ChooserRow("Part ${p.part} · ${p.title}", Format.length(p.durationMs).takeIf { p.durationMs > 0 }) { onChoose(StartAt.Part(p.part)) }
            }
            Text(stringResource(R.string.chooser_note), style = MaterialTheme.typography.bodySmall, color = c.muted, modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp))
        }
    }
}

@Composable
private fun ChooserRow(title: String, sub: String?, onClick: () -> Unit) {
    val c = Libretto.colors
    Column(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 20.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        if (sub != null) Text(sub, style = MaterialTheme.typography.bodySmall, color = c.muted)
    }
}
