@file:OptIn(ExperimentalMaterial3Api::class)

package io.github.andrepaim.libretto.ui.player

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.andrepaim.libretto.R
import io.github.andrepaim.libretto.library.StartAt
import io.github.andrepaim.libretto.ui.theme.Libretto
import io.github.andrepaim.libretto.ui.work.StartChooserSheet

/**
 * Switch recording (walk-through 2, steps 2, 3 and 7): the work's recordings, what carries over
 * to each, and P32's chooser when the one chosen cannot start at the place.
 */
@Composable
fun SwitchRecordingSheet(sheet: SwitchSheet, onSwitch: (String) -> Unit, onChoose: (StartAt) -> Unit, onClose: () -> Unit) {
    val chooser = sheet.chooser
    if (chooser != null) {
        StartChooserSheet(chooser, onChoose, onClose)
        return
    }
    val c = Libretto.colors
    ModalBottomSheet(onDismissRequest = onClose, containerColor = c.s2) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 24.dp).testTag("switch-sheet")) {
            Text(stringResource(R.string.switch_recording), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
            for (o in sheet.options) {
                Column(
                    Modifier.fillMaxWidth().heightIn(min = 56.dp).semantics(mergeDescendants = true) { selected = o.nowPlaying }
                        .clickable(role = Role.Button) { onSwitch(o.recording.id) }
                        .padding(horizontal = 20.dp, vertical = 10.dp)
                        .testTag("switch-${o.recording.id}"),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(if (o.nowPlaying) stringResource(R.string.now_playing_name, o.name) else o.name, style = MaterialTheme.typography.titleSmall)
                    Text(o.line, style = MaterialTheme.typography.bodySmall, color = c.muted)
                    o.carries?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = c.text) }
                }
            }
        }
    }
}
