package io.github.andrepaim.libretto.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.github.andrepaim.libretto.AppContainer
import io.github.andrepaim.libretto.ui.components.TextAction
import io.github.andrepaim.libretto.ui.theme.Libretto
import libretto.core.AudioPlace

/** The previous playhead, captured before the jump, even between periodic saves. */
internal class AudioReturn private constructor(val place: AudioPlace, private val playing: Boolean) {
    fun restore(app: AppContainer) {
        val rules = app.books.rulesBook.value ?: return
        if (place.recording != rules.recording || place.file !in rules.files.indices) return
        if (place.sha1.isNotEmpty() && place.sha1 != rules.sha1Of(place.file)) return
        app.player.jumpTo(place.file, place.ms, playing)
    }

    companion object {
        fun capture(app: AppContainer, recording: String): AudioReturn? {
            val rules = app.books.rulesBook.value
            val p = app.player.state.value
            if (rules?.recording == recording && p.loaded && p.fileIndex in rules.files.indices) {
                return AudioReturn(AudioPlace(recording, p.fileIndex, rules.sha1Of(p.fileIndex).orEmpty(), p.positionMs), p.isPlaying)
            }
            // A jump from a book page should recover that recording's own place.
            val prior = app.library.shelf.value.firstOrNull { it.recording.id == recording }?.listening ?: return null
            return AudioReturn(AudioPlace(recording, prior.part - 1, "", prior.ms), false)
        }
    }
}

@Composable
internal fun ReturnBar(undo: AudioReturn, restore: () -> Unit, dismiss: () -> Unit) {
    val colors = Libretto.colors
    Surface(color = colors.s2, contentColor = colors.text) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Previous position · Part ${undo.place.file + 1} · ${Format.clock(undo.place.ms)}",
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            TextAction("Return", restore, Modifier.testTag("navigation-undo"))
            TextAction("Dismiss", dismiss)
        }
    }
}
