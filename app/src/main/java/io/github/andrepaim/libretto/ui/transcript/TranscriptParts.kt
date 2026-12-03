@file:OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)

package io.github.andrepaim.libretto.ui.transcript

import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.andrepaim.libretto.R
import io.github.andrepaim.libretto.speech.SpeechModel
import io.github.andrepaim.libretto.speech.SpeechModelFailure
import io.github.andrepaim.libretto.speech.SpeechModelState
import io.github.andrepaim.libretto.ui.Format
import io.github.andrepaim.libretto.ui.components.ActionButton
import io.github.andrepaim.libretto.ui.components.ActionKind
import io.github.andrepaim.libretto.ui.components.ConfirmDialog
import io.github.andrepaim.libretto.ui.components.ProgressLine
import io.github.andrepaim.libretto.ui.components.SpriteIcon
import io.github.andrepaim.libretto.ui.components.TextAction
import io.github.andrepaim.libretto.ui.theme.Libretto
import kotlinx.coroutines.flow.Flow
import libretto.core.transcript.FailReason

/**
 * What a screen needs to show recordings' transcripts: each one's [status], and [act] for what
 * the person presses (recording, action, whether some of its audio is on the phone).
 */
class TranscriptUi(
    val status: (String) -> Flow<TranscriptStatus?>,
    val act: (String, TranscriptAction, Boolean) -> Unit,
) {
    companion object {
        fun of(vm: MakeTranscriptViewModel) = TranscriptUi(vm::status, vm::act)
    }
}

/** Recording [id]'s transcript status, as it changes; null until known. */
@Composable
fun TranscriptUi.statusOf(id: String): TranscriptStatus? {
    val flow = remember(this, id) { status(id) }
    return flow.collectAsStateWithLifecycle(null).value
}

/** The words of part [part] (from 0): "Part 3". */
@Composable
fun partName(part: Int): String = stringResource(R.string.part_n, part + 1)

/** The status line's words. */
@Composable
fun statusWords(line: StatusLine): String = when (line) {
    StatusLine.NotMade -> stringResource(R.string.transcript_none)
    StatusLine.ModelNotChosen -> stringResource(R.string.transcript_model_not_chosen)
    is StatusLine.ModelDownloading -> stringResource(R.string.transcript_model_downloading, Format.megabytes(line.bytes), Format.megabytes(line.total))
    is StatusLine.ModelWaits -> stringResource(if (line.forWifi) R.string.transcript_model_waits_wifi else R.string.transcript_model_waits_network)
    is StatusLine.ModelFailed -> stringResource(R.string.transcript_model_failed, modelFailure(line.kind))
    StatusLine.WaitsForModel -> stringResource(R.string.transcript_waits_model)
    StatusLine.WaitsForAudio -> stringResource(R.string.transcript_waits_audio)
    StatusLine.WaitsForRoom -> stringResource(R.string.transcript_waits_room)
    StatusLine.WaitsForTurn -> stringResource(R.string.transcript_waits_turn)
    is StatusLine.Making -> stringResource(R.string.transcript_making, line.percent)
    is StatusLine.Stopped -> stringResource(R.string.transcript_stopped, line.percent)
    StatusLine.Made -> stringResource(R.string.transcript_made)
    is StatusLine.Failed -> stringResource(
        if (line.reason == FailReason.DAMAGED_AUDIO) R.string.transcript_failed_audio else R.string.transcript_failed_recogniser,
        partName(line.part),
    )
}

@Composable
private fun modelFailure(kind: SpeechModelFailure.Kind): String = stringResource(
    when (kind) {
        SpeechModelFailure.Kind.NETWORK -> R.string.model_failed_network
        SpeechModelFailure.Kind.BUSY -> R.string.model_failed_busy
        SpeechModelFailure.Kind.UNAVAILABLE -> R.string.model_failed_unavailable
        SpeechModelFailure.Kind.NO_SPACE -> R.string.model_failed_no_space
        SpeechModelFailure.Kind.STORAGE -> R.string.model_failed_storage
        SpeechModelFailure.Kind.NOT_THE_MODEL -> R.string.model_failed_not_the_model
    },
)

@Composable
fun actionWords(action: TranscriptAction): String = stringResource(
    when (action) {
        TranscriptAction.MAKE -> R.string.transcript_make
        TranscriptAction.GO_ON -> R.string.transcript_go_on
        TranscriptAction.CANCEL -> R.string.transcript_cancel_action
        TranscriptAction.TRY_AGAIN, TranscriptAction.RETRY_MODEL -> R.string.transcript_try_again
        TranscriptAction.USE_MOBILE_DATA -> R.string.use_mobile_data
        TranscriptAction.CHOOSE_MODEL -> R.string.transcript_choose_model
        TranscriptAction.REMOVE -> R.string.transcript_remove
    },
)

/**
 * A recording's transcript line: the wave, the words, a progress while it is made or its model
 * downloads, and (with [actions]) what can be done, Stop and Remove asking first.
 */
@Composable
fun TranscriptLine(
    status: TranscriptStatus,
    onAction: (TranscriptAction) -> Unit,
    modifier: Modifier = Modifier,
    actions: Boolean = true,
    /** Actions the screen shows in its own way (the player's Make transcript button). */
    leaveOut: Set<TranscriptAction> = emptySet(),
) {
    val c = Libretto.colors
    val color = when (status.line) {
        StatusLine.Made -> c.success
        is StatusLine.Failed, is StatusLine.ModelFailed -> c.error
        is StatusLine.Making, is StatusLine.ModelDownloading -> c.text
        else -> c.muted
    }
    var confirm by remember { mutableStateOf<TranscriptAction?>(null) }
    // What starts work in the background asks for the notification first (Android 13+), as a download does.
    val ask = io.github.andrepaim.libretto.ui.rememberNotificationAsk()
    Column(modifier.testTag("transcript-line")) {
        Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SpriteIcon(if (status.line == StatusLine.Made) R.drawable.ic_check else R.drawable.ic_wave, null, size = 16.dp, tint = color)
            Text(statusWords(status.line), style = MaterialTheme.typography.bodySmall, color = color, modifier = Modifier.testTag("transcript-status"))
        }
        status.progress?.let { ProgressLine(it, Modifier.padding(top = 6.dp)) }
        val shown = if (actions) status.actions.filter { it !in leaveOut } else emptyList()
        if (shown.isNotEmpty()) {
            FlowRow(Modifier.padding(top = 2.dp).testTag("transcript-actions"), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (a in shown) {
                    val danger = a == TranscriptAction.CANCEL || a == TranscriptAction.REMOVE
                    TextAction(actionWords(a), { if (danger) confirm = a else ask { onAction(a) } }, Modifier.testTag("transcript-${a.name}"), danger = danger)
                }
            }
        }
    }
    val asked = confirm ?: return
    val remove = asked == TranscriptAction.REMOVE
    ConfirmDialog(
        title = stringResource(if (remove) R.string.transcript_remove_title else R.string.transcript_cancel_title),
        body = stringResource(if (remove) R.string.transcript_remove_body else R.string.transcript_cancel_body),
        confirm = stringResource(if (remove) R.string.transcript_remove else R.string.transcript_stop_it),
        dismiss = stringResource(R.string.keep),
        onConfirm = {
            confirm = null
            onAction(asked)
        },
        onDismiss = { confirm = null },
    )
}

/** What "Make transcript" asks first, over any screen: the download, or the sheet. */
@Composable
fun MakeTranscriptHost(vm: MakeTranscriptViewModel) {
    val notify = io.github.andrepaim.libretto.ui.rememberNotificationAsk()
    when (val ask = vm.ask.collectAsStateWithLifecycle().value) {
        null -> Unit
        is MakeAsk.NeedsAudio -> ConfirmDialogPlain(
            title = stringResource(R.string.transcript_needs_audio_title),
            body = stringResource(R.string.transcript_needs_audio_body),
            confirm = stringResource(R.string.transcript_download_audio),
            dismiss = stringResource(R.string.transcript_not_now),
            onConfirm = { notify(vm::downloadAudio) },
            onDismiss = vm::dismiss,
        )
        is MakeAsk.Sheet -> MakeTranscriptSheet(ask, vm.models.collectAsStateWithLifecycle().value.associate { it.model to it.state }, vm) { notify(vm::goAhead) }
    }
}

/** A question whose answer is not a loss: the confirm in the accent colour. */
@Composable
private fun ConfirmDialogPlain(title: String, body: String, confirm: String, dismiss: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val c = Libretto.colors
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.s1,
        modifier = Modifier.testTag("needs-audio"),
        title = { Text(title, style = MaterialTheme.typography.titleMedium) },
        text = { Text(body, style = MaterialTheme.typography.bodyMedium, color = c.muted) },
        confirmButton = { androidx.compose.material3.TextButton(onClick = onConfirm, modifier = Modifier.testTag("needs-audio-download")) { Text(confirm, color = c.accent, style = MaterialTheme.typography.labelLarge) } },
        dismissButton = { androidx.compose.material3.TextButton(onClick = onDismiss) { Text(dismiss, color = c.text, style = MaterialTheme.typography.labelLarge) } },
    )
}

/**
 * The first time: what will happen, in a few lines; Tiny and Base with their sizes and how they
 * differ; that the model is downloaded once and waits for Wi-Fi unless mobile data is allowed;
 * and one button.
 */
@Composable
private fun MakeTranscriptSheet(ask: MakeAsk.Sheet, onPhone: Map<SpeechModel, SpeechModelState>, vm: MakeTranscriptViewModel, onGo: () -> Unit) {
    val c = Libretto.colors
    // Opened whole: the button at its foot is never under the navigation bar.
    val sheetState = androidx.compose.material3.rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = vm::dismiss, sheetState = sheetState, containerColor = c.s2, modifier = Modifier.testTag("make-sheet")) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 16.dp)) {
            Text(stringResource(R.string.transcript_sheet_title), style = MaterialTheme.typography.titleMedium, color = c.text, modifier = Modifier.padding(horizontal = 20.dp).padding(bottom = 8.dp))
            Text(stringResource(R.string.transcript_sheet_body), style = MaterialTheme.typography.bodyMedium, color = c.text, modifier = Modifier.padding(horizontal = 20.dp))
            Text(
                stringResource(R.string.transcript_sheet_model).uppercase(), style = io.github.andrepaim.libretto.ui.theme.ReadingType.sectionLabel, color = c.muted,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 4.dp),
            )
            Column(Modifier.selectableGroup()) {
                for (m in SpeechModel.ALL) {
                    val title = stringResource(if (m == SpeechModel.BASE) R.string.transcript_model_base else R.string.transcript_model_tiny, Format.megabytes(m.bytes))
                    val sub = stringResource(if (m == SpeechModel.BASE) R.string.transcript_model_base_sub else R.string.transcript_model_tiny_sub)
                    val here = onPhone[m] is SpeechModelState.Present
                    ModelRow(title, if (here) sub + " · " + stringResource(R.string.transcript_model_on_phone) else sub, ask.model == m, { vm.pick(m) }, Modifier.testTag("model-${m.id}"))
                }
            }
            if (onPhone[ask.model] !is SpeechModelState.Present) {
                Text(stringResource(R.string.transcript_sheet_download_note), style = MaterialTheme.typography.bodySmall, color = c.muted, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 56.dp)
                        .toggleable(value = ask.mobileData, role = Role.Switch, onValueChange = vm::setMobileData)
                        .padding(horizontal = 20.dp, vertical = 8.dp).testTag("model-mobile-data"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.use_mobile_data), style = MaterialTheme.typography.titleSmall, color = c.text)
                        Text(stringResource(R.string.transcript_sheet_mobile_sub, Format.megabytes(ask.model.bytes)), style = MaterialTheme.typography.bodySmall, color = c.muted)
                    }
                    Switch(checked = ask.mobileData, onCheckedChange = null)
                }
            }
            ActionButton(
                stringResource(R.string.transcript_sheet_go), R.drawable.ic_wave, ActionKind.Filled, onGo,
                Modifier.padding(horizontal = 20.dp).padding(top = 12.dp).fillMaxWidth().testTag("make-go"),
            )
        }
    }
}

@Composable
private fun ModelRow(title: String, sub: String, on: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val c = Libretto.colors
    Row(
        modifier.fillMaxWidth().heightIn(min = 56.dp).selectable(selected = on, role = Role.RadioButton, onClick = onClick).padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box(Modifier.size(22.dp).clip(CircleShape).border(2.dp, if (on) c.accent else c.outline, CircleShape), contentAlignment = Alignment.Center) {
            if (on) Box(Modifier.size(12.dp).clip(CircleShape).background(c.accent))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = c.text)
            Text(sub, style = MaterialTheme.typography.bodySmall, color = c.muted)
        }
    }
}

/** For the storage head: the speech models on the phone, each with its size and Delete. */
@Composable
fun ModelStorage(models: List<io.github.andrepaim.libretto.transcripts.ModelOnPhone>, transcriptBytes: Long?, onDelete: (SpeechModel) -> Unit) {
    val c = Libretto.colors
    var confirm by remember { mutableStateOf<SpeechModel?>(null) }
    for (m in models.filter { it.state is SpeechModelState.Present }) {
        Row(Modifier.fillMaxWidth().testTag("storage-model-${m.model.id}"), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.storage_model, m.model.title, Format.megabytes(m.model.bytes)), style = MaterialTheme.typography.bodySmall, color = c.muted, modifier = Modifier.weight(1f))
            TextAction(stringResource(R.string.storage_model_delete), { confirm = m.model }, danger = true)
        }
    }
    transcriptBytes?.takeIf { it > 0 }?.let {
        Text(stringResource(R.string.storage_transcripts, if (it < 100_000) "${(it + 999) / 1000} KB" else Format.megabytes(it)), style = MaterialTheme.typography.bodySmall, color = c.muted, modifier = Modifier.testTag("storage-transcripts"))
    }
    val asked = confirm ?: return
    ConfirmDialog(
        title = stringResource(R.string.storage_model_delete_title),
        body = stringResource(R.string.storage_model_delete_body, asked.title, Format.megabytes(asked.bytes)),
        confirm = stringResource(R.string.delete),
        dismiss = stringResource(R.string.keep),
        onConfirm = {
            confirm = null
            onDelete(asked)
        },
        onDismiss = { confirm = null },
    )
}
