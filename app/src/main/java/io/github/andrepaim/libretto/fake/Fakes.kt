package io.github.andrepaim.libretto.fake

import io.github.andrepaim.libretto.data.AudioFile
import io.github.andrepaim.libretto.data.DownloadState
import io.github.andrepaim.libretto.data.Downloads
import io.github.andrepaim.libretto.data.Player
import io.github.andrepaim.libretto.data.PlayerState
import io.github.andrepaim.libretto.data.PositionStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import libretto.core.AudioPlace
import libretto.core.LocalFile
import libretto.core.Position

// Stand-ins for this build only. None of them touches the network, the audio or the disk.

/**
 * A player that plays nothing. It keeps the state a real one would report (playing or paused,
 * file, position, speed) so that the screens can be built and tested; time does not advance
 * unless a test calls [advance].
 */
class FakePlayer : Player {
    private val _state = MutableStateFlow(PlayerState())
    override val state: StateFlow<PlayerState> = _state.asStateFlow()

    override fun load(files: List<AudioFile>, start: AudioPlace?) {
        val index = start?.file?.coerceIn(0, (files.size - 1).coerceAtLeast(0)) ?: 0
        _state.value = PlayerState(
            loaded = files.isNotEmpty(),
            fileIndex = index,
            positionMs = (start?.ms ?: 0).coerceIn(0, files.getOrNull(index)?.durationMs ?: 0),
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

    /** For tests: [ms] of playback pass, as a real player would report them, going on to the next part at the end of one. */
    fun advance(ms: Long) = _state.update {
        if (!it.isPlaying) return@update it
        val end = it.fileDurationMs
        if (it.positionMs + ms < end || it.fileIndex == it.fileDurationsMs.lastIndex) it.copy(positionMs = (it.positionMs + ms).coerceAtMost(end))
        else it.copy(fileIndex = it.fileIndex + 1, positionMs = it.positionMs + ms - end)
    }
}

/** A position kept in memory: lost when the process ends. */
class InMemoryPositionStore(initial: Position? = null) : PositionStore {
    private val _position = MutableStateFlow(initial)
    override val position: StateFlow<Position?> = _position.asStateFlow()
    override val loaded: StateFlow<Boolean> = MutableStateFlow(true).asStateFlow()
    override suspend fun save(position: Position) {
        _position.value = position
    }
}

/**
 * Pretends to download the book, one file per [stepMs] in [chunks] steps each, so that the book
 * page's three download states can be seen. It writes nothing, so nothing is on the phone and no
 * file is linked (read-along waits for the real download, P21), unless a test says what is with
 * [onPhone].
 */
class SimulatedDownloads(
    private val scope: CoroutineScope,
    private val stepMs: Long = 250,
    private val chunks: Int = 4,
    initial: DownloadState = DownloadState.NotDownloaded,
    onPhone: List<LocalFile?> = emptyList(),
) : Downloads {
    private val _state = MutableStateFlow(initial)
    override val state: StateFlow<DownloadState> = _state.asStateFlow()
    override val onPhone: StateFlow<List<LocalFile?>> = MutableStateFlow(onPhone).asStateFlow()
    private var job: Job? = null

    override fun start(files: List<AudioFile>) {
        if (job?.isActive == true || _state.value == DownloadState.Downloaded) return
        job = scope.launch {
            val total = files.sumOf { it.sizeBytes }
            var done = 0L
            files.forEachIndexed { index, file ->
                for (chunk in 1..chunks) {
                    _state.value = DownloadState.Downloading(index, files.size, done + file.sizeBytes * (chunk - 1) / chunks, total)
                    delay(stepMs)
                }
                done += file.sizeBytes
            }
            _state.value = DownloadState.Downloaded
        }
    }
}
