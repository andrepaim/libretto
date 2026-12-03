package io.github.andrepaim.libretto.ui.companion

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.clickable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.andrepaim.libretto.R
import io.github.andrepaim.libretto.ui.components.SpriteIcon
import io.github.andrepaim.libretto.ui.reader.ReaderActions
import io.github.andrepaim.libretto.ui.reader.SentenceAction
import io.github.andrepaim.libretto.ui.reader.SentenceMenu
import io.github.andrepaim.libretto.ui.theme.Libretto

/**
 * Hangs the companion over the app's screens: its answer pages cover [content] (which is then
 * silent for the screen reader), and its sheets open above it. [onOpenReader] is where "Who is
 * this?" and "Explain" lead from the player.
 */
@Composable
fun CompanionHost(vm: CompanionViewModel, onOpenReader: () -> Unit, content: @Composable () -> Unit) {
    val ui by vm.state.collectAsStateWithLifecycle()
    val page = ui.page
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().then(if (page != null) Modifier.clearAndSetSemantics { } else Modifier)) { content() }
        if (page != null) {
            BackHandler { vm.closePage() }
            CompanionPageView(page, ui, vm)
        }
    }
    CompanionSheets(ui, vm, onOpenReader)
}

/** What the reader needs to offer the companion: ✦ in the dock and two rows in the long-press menu. */
class ReaderCompanion(
    val open: () -> Unit,
    val whoIs: (sentence: Int, name: String, move: () -> Unit) -> Unit,
    val explain: (sentence: Int, passage: String, move: () -> Unit) -> Unit,
    /** Whether the book plays now. */
    val playing: () -> Boolean = { false },
) {
    companion object {
        fun of(vm: CompanionViewModel) = ReaderCompanion(
            open = { vm.open(Origin.READER) },
            whoIs = { s, name, move -> vm.whoIs(s, name, move) },
            explain = { s, passage, move -> vm.explain(s, passage, move) },
            playing = vm::audioPlaying,
        )
    }
}

/**
 * The companion's rows of the long-press menu: "Who is this?" when a name was pressed, and
 * "Explain this passage". A passage past the place is moved to as the menu would move it: Mark my
 * place here, or Play from here while a linked part plays ([moveAction]).
 */
@Composable
fun CompanionSentenceRows(menu: SentenceMenu, name: String?, actions: ReaderActions, companion: ReaderCompanion) {
    val move = {
        when (moveAction(menu, companion.playing())) {
            SentenceAction.MARK_MY_PLACE -> actions.markPlace(menu.sentence)
            SentenceAction.PLAY_FROM_HERE -> actions.playFrom(menu.sentence)
        }
    }
    if (name != null) {
        MenuRow(R.drawable.ic_person, stringResource(R.string.feature_who), name, "menu-who") {
            actions.dismissMenu()
            companion.whoIs(menu.sentence, name, move)
        }
    }
    MenuRow(R.drawable.ic_explain, stringResource(R.string.feature_explain), null, "menu-explain") {
        actions.dismissMenu()
        companion.explain(menu.sentence, menu.opening, move)
    }
}

/** A row of the long-press menu, as the reader draws its own. */
@Composable
private fun MenuRow(icon: Int, title: String, sub: String?, tag: String, onClick: () -> Unit) {
    val c = Libretto.colors
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 20.dp, vertical = 8.dp).testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        SpriteIcon(icon, null, tint = c.muted)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = c.text)
            if (sub != null) Text(sub, style = MaterialTheme.typography.bodySmall, color = c.muted)
        }
    }
}

/**
 * How "Move my place here" moves to a passage past the place: as the long-press menu would, but
 * decided when it is pressed. The menu was opened while the book played, and the companion has
 * paused it since: then the place is marked without playing, and the companion's Play when the
 * answer is left goes on from there; if the book plays now, the menu's own move.
 */
internal fun moveAction(menu: SentenceMenu, playingNow: Boolean): SentenceAction =
    if (!playingNow || SentenceAction.MARK_MY_PLACE in menu.actions) SentenceAction.MARK_MY_PLACE else SentenceAction.PLAY_FROM_HERE
