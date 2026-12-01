package io.github.andrepaim.libretto.fake

import io.github.andrepaim.libretto.data.AudioFile
import io.github.andrepaim.libretto.data.AudioPlace
import io.github.andrepaim.libretto.data.Book
import io.github.andrepaim.libretto.data.DownloadState
import io.github.andrepaim.libretto.data.Downloads
import io.github.andrepaim.libretto.data.Player
import io.github.andrepaim.libretto.data.PlayerState
import io.github.andrepaim.libretto.data.Position
import io.github.andrepaim.libretto.data.PositionStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

// Stand-ins for this build only. None of them touches the network, the audio or the disk.

/**
 * A player that plays nothing. It keeps the state a real one would report (playing or paused,
 * file, position, speed) so that the screens can be built and tested; time does not advance.
 */
class FakePlayer : Player {
    private val _state = MutableStateFlow(PlayerState())
    override val state: StateFlow<PlayerState> = _state.asStateFlow()

    override fun load(files: List<AudioFile>, start: AudioPlace?) {
        val index = start?.fileIndex?.coerceIn(0, (files.size - 1).coerceAtLeast(0)) ?: 0
        _state.value = PlayerState(
            loaded = files.isNotEmpty(),
            fileIndex = index,
            positionMs = (start?.positionMs ?: 0).coerceIn(0, files.getOrNull(index)?.durationMs ?: 0),
            fileDurationsMs = files.map { it.durationMs },
            speed = _state.value.speed,
        )
    }

    override fun play() = _state.update { if (it.loaded) it.copy(isPlaying = true) else it }
    override fun pause() = _state.update { it.copy(isPlaying = false) }
    override fun seekBy(deltaMs: Long) = _state.update { it.copy(positionMs = (it.positionMs + deltaMs).coerceIn(0, it.fileDurationMs)) }
    override fun seekTo(fileIndex: Int, positionMs: Long) = _state.update {
        if (fileIndex !in it.fileDurationsMs.indices) it
        else it.copy(fileIndex = fileIndex, positionMs = positionMs.coerceIn(0, it.fileDurationsMs[fileIndex]))
    }
    override fun skipToFile(fileIndex: Int) = seekTo(fileIndex, 0)
    override fun setSpeed(speed: Float) = _state.update { it.copy(speed = speed) }
}

/** A position kept in memory: lost when the process ends. */
class InMemoryPositionStore(initial: Position? = null) : PositionStore {
    private val _position = MutableStateFlow(initial)
    override val position: StateFlow<Position?> = _position.asStateFlow()
    override suspend fun save(position: Position) {
        _position.value = position
    }
}

/**
 * Pretends to download the book, one file per [stepMs] in [chunks] steps each, so that the book
 * page's three download states can be seen. It writes nothing.
 */
class SimulatedDownloads(
    private val scope: CoroutineScope,
    private val stepMs: Long = 250,
    private val chunks: Int = 4,
    initial: DownloadState = DownloadState.NotDownloaded,
) : Downloads {
    private val _state = MutableStateFlow(initial)
    override val state: StateFlow<DownloadState> = _state.asStateFlow()
    private var job: Job? = null

    override fun start(book: Book) {
        if (job?.isActive == true || _state.value == DownloadState.Downloaded) return
        job = scope.launch {
            val total = book.sizeBytes
            var done = 0L
            book.files.forEachIndexed { index, file ->
                for (chunk in 1..chunks) {
                    _state.value = DownloadState.Downloading(index, book.files.size, done + file.sizeBytes * (chunk - 1) / chunks, total)
                    delay(stepMs)
                }
                done += file.sizeBytes
            }
            _state.value = DownloadState.Downloaded
        }
    }
}
