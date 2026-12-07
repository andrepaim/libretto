package io.github.andrepaim.libretto.transcripts

import io.github.andrepaim.libretto.data.Downloads
import io.github.andrepaim.libretto.data.PartStatus
import io.github.andrepaim.libretto.data.PlayerState
import io.github.andrepaim.libretto.recordings.RecordingInfo
import io.github.andrepaim.libretto.recordings.RecordingLibrary
import io.github.andrepaim.libretto.recordings.ShelfItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import libretto.core.transcript.AudioIdentity
import java.io.File

/**
 * The library's audio as the transcript queue sees it: a recording's description from the
 * shelf, and its parts whose finished file is on the phone, as the player plays them: checked
 * ([PartStatus.VERIFIED]) or changed since ([PartStatus.CHANGED]), with the checksum and size of
 * the bytes there. A transcript of other bytes is then not used for the part, which is made again
 * from these when the recording is asked for. A part still downloading has no file here, unless it
 * is a finished file being replaced: that one is offered, not to be recognised.
 */
class LibraryAudio(
    private val shelf: StateFlow<List<ShelfItem>>,
    private val loaded: StateFlow<Boolean>,
    private val downloads: suspend (String) -> Downloads?,
) : TranscriptAudio {
    override suspend fun recording(id: String): RecordingInfo? = item(id)?.recording

    override suspend fun placePart(id: String): Int? = item(id)?.place?.audio?.takeIf { it.recording == id }?.file

    private suspend fun item(id: String): ShelfItem? {
        loaded.first { it }
        shelf.value.firstOrNull { it.recording.id == id }?.let { return it }
        // The shelf as the screens see it follows the stored one by a moment.
        return withTimeoutOrNull(SHELF_WAIT_MS) { shelf.first { list -> list.any { it.recording.id == id } } }?.firstOrNull { it.recording.id == id }
    }

    override fun onPhone(id: String): Flow<List<AudioOnPhone?>> = flow {
        val d = downloads(id)
        if (d == null) {
            emit(emptyList())
            return@flow
        }
        emitAll(
            combine(d.onPhone, d.parts) { local, parts ->
                local.mapIndexed { i, l ->
                    // Any finished file: also a changed one whose replacement is downloading, which
                    // still plays; its bytes, not the catalog's, judge the transcript (issue #87).
                    if (l == null) null
                    else d.pathOf(i)?.let { AudioOnPhone(File(it), AudioIdentity(l.size, l.sha1), recognisable = parts.getOrNull(i)?.status in PLAYED) }
                }
            }.distinctUntilChanged(),
        )
    }

    companion object {
        const val SHELF_WAIT_MS = 5_000L

        /**
         * The finished files the player plays: checked, or changed on the phone since (played as
         * audio only). A transcript is judged against these bytes, and made from them (issue #72).
         */
        private val PLAYED = setOf(PartStatus.VERIFIED, PartStatus.CHANGED)

        /** Over [library]'s downloads as they are on the phone, also of a recording the catalog no longer lists (issue #88). */
        fun of(library: RecordingLibrary) = LibraryAudio(library.shelf, library.loaded, library::downloadsOnPhone)
    }
}

/**
 * Makes [transcripts] follow the player: the recording open ([open]) and the part the player is
 * at ([player]), whether playing or paused, so that the part being listened to is recognised
 * first. Runs until [scope] ends or the job returned is cancelled.
 */
fun followPlayer(transcripts: Transcripts, scope: CoroutineScope, open: Flow<String?>, player: Flow<PlayerState>): Job = scope.launch {
    combine(open, player.map { if (it.loaded) it.fileIndex else null }.distinctUntilChanged()) { id, part -> if (id == null || part == null) null else id to part }
        .distinctUntilChanged()
        .collect { at -> transcripts.listening(at?.first, at?.second ?: 0) }
}
