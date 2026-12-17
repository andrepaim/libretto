package io.github.andrepaim.libretto.ui.characters

import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.andrepaim.libretto.AppContainer
import io.github.andrepaim.libretto.ui.companion.CompanionViewModel
import io.github.andrepaim.libretto.ui.nav.Screen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import libretto.core.Playback
import libretto.core.Position
import libretto.core.PositionRules
import libretto.core.companion.BookCharacter
import libretto.core.companion.CharacterIndex
import libretto.core.companion.CharacterTracker
import libretto.core.companion.PhraseIds
import libretto.core.transcript.PhraseRef

internal class Characters(
    val index: CharacterIndex?,
    val open: (BookCharacter, Int) -> Unit,
)

internal val LocalCharacters = compositionLocalOf<Characters?> { null }

/** Only the active reader or the Characters page needs the index. Browsing never advances it. */
@Composable
internal fun rememberCharacters(
    container: AppContainer,
    screen: Screen,
    companion: CompanionViewModel,
    markSentence: (Int) -> Unit,
    markPhrase: (PhraseRef) -> Unit,
): Characters? {
    if (screen != Screen.Reader && screen != Screen.Transcript && screen != Screen.Characters) return null
    if (screen != Screen.Characters && !container.settings.highlightCharacters.collectAsStateWithLifecycle().value) return null
    val book = container.books.rulesBook.collectAsStateWithLifecycle().value ?: return null
    val edition = book.edition
    if (screen == Screen.Reader && edition == null || screen == Screen.Transcript && edition != null) return null
    val transcript = if (edition == null) {
        remember(container, book.recording) { container.transcripts.transcript(book.recording) }
            .collectAsStateWithLifecycle().value ?: return null
    } else null
    return key(book, transcript) {
        val stream = remember {
            val tracker = CharacterTracker(book, transcript)
            combine(container.positions.position, container.player.state, container.playerRecording) { place, player, id ->
                if (id == book.recording && player.loaded && player.isPlaying && player.fileIndex in book.files.indices) {
                    PositionRules.listen(place ?: Position(), book, player.fileIndex, player.positionMs, 0L,
                        Playback(playing = true, skipsOn = false)).position
                } else place
            }.conflate().map(tracker::at).flowOn(Dispatchers.Default)
        }
        val index by stream.collectAsStateWithLifecycle(null)
        remember(index) {
            Characters(index) { person, row ->
                if (container.books.rulesBook.value === book) {
                    if (edition != null) companion.character(person, row, null) { markSentence(row) }
                    else {
                        val phrase = PhraseRef(PhraseIds.part(row), PhraseIds.phrase(row))
                        companion.character(person, row, phrase) { markPhrase(phrase) }
                    }
                }
            }
        }
    }
}
