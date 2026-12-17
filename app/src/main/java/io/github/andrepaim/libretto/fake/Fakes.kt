package io.github.andrepaim.libretto.fake

import io.github.andrepaim.libretto.data.AudioFile
import io.github.andrepaim.libretto.data.DownloadState
import io.github.andrepaim.libretto.data.Downloads
import io.github.andrepaim.libretto.data.PartDownload
import io.github.andrepaim.libretto.data.PartStatus
import io.github.andrepaim.libretto.data.PlayerState
import io.github.andrepaim.libretto.data.PositionStore
import io.github.andrepaim.libretto.data.Settings
import io.github.andrepaim.libretto.playback.AudiobookPlayer
import io.github.andrepaim.libretto.playback.FilePoint
import io.github.andrepaim.libretto.playback.PartSource
import io.github.andrepaim.libretto.playback.PlaybackIssue
import io.github.andrepaim.libretto.playback.Recording
import io.github.andrepaim.libretto.playback.SaveReason
import io.github.andrepaim.libretto.playback.SavePoint
import io.github.andrepaim.libretto.playback.SkippedNotice
import io.github.andrepaim.libretto.playback.SleepStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import io.github.andrepaim.libretto.data.PackOffer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import libretto.core.AudioPlace
import libretto.core.LocalFile
import libretto.core.Position

// Stand-ins for the JVM and instrumented tests. None of them touches the network, the audio or the disk.

/**
 * A player that plays nothing, at the level of the real one ([AudiobookPlayer]). It keeps the
 * state a real one would report (playing or paused, file, position, speed) and emits the save
 * points the playback service emits, for the same causes: the app's commands, and, through
 * [externalPause], [advance], [skipNotice] and [serviceStopped], the lock screen, the player itself
 * and the service going. Time does not advance unless a test calls [advance].
 *
 * With [requireFiles], a part whose file is not on the phone (no path in the [Recording]) does not
 * play: the issue says so, and it plays once [update] brings its file, as the service does.
 */
class FakePlayer(private val requireFiles: Boolean = false, private val clock: () -> Long = { 0 }) : AudiobookPlayer {
    private val stamped = MutableStateFlow(PlayerState())
    override val state: StateFlow<PlayerState> = stamped.asStateFlow()

    /** Every state is stamped with [clock], as the service stamps its with the monotonic clock. */
    private val _state = object {
        var value: PlayerState
            get() = stamped.value
            set(v) {
                stamped.value = v.copy(positionAtMs = clock())
            }

        fun update(f: (PlayerState) -> PlayerState) {
            value = f(value)
        }
    }
    private val _issue = MutableStateFlow<PlaybackIssue?>(null)
    override val issue: StateFlow<PlaybackIssue?> = _issue.asStateFlow()
    private val _skipped = MutableStateFlow<SkippedNotice?>(null)
    override val skipped: StateFlow<SkippedNotice?> = _skipped.asStateFlow()
    private val _skipNotices = MutableStateFlow(true)
    override val skipNotices: StateFlow<Boolean> = _skipNotices.asStateFlow()
    private val _sleep = MutableStateFlow<SleepStatus?>(null)
    override val sleep: StateFlow<SleepStatus?> = _sleep.asStateFlow()
    private val _saves = MutableSharedFlow<SavePoint>(extraBufferCapacity = 256)
    override val saves: SharedFlow<SavePoint> = _saves.asSharedFlow()

    /** The recordings given, in order: by [load] (first of a series) and by [update]. */
    val recordings = mutableListOf<Recording>()
    var recording: Recording? = null
        private set
    var updates = 0
        private set

    private var touched = false
    private var played = 0L
    private var playWhenAvailable = false

    override fun load(files: List<AudioFile>, start: AudioPlace?) =
        load(Recording.of("", "", null, files, null, locate = { _, _ -> null }).copy(id = start?.recording ?: ""), start)

    override fun load(recording: Recording, start: AudioPlace?) {
        this.recording = recording
        recordings += recording
        val files = recording.files
        val index = start?.file?.coerceIn(0, (files.size - 1).coerceAtLeast(0)) ?: 0
        touched = false
        played = 0
        playWhenAvailable = false
        _issue.value = null
        _skipped.value = null
        _state.value = PlayerState(
            loaded = files.isNotEmpty(),
            fileIndex = index,
            positionMs = (start?.ms ?: 0).coerceIn(0, files.getOrNull(index)?.durationMs ?: 0),
            fileDurationsMs = files.map { it.durationMs },
            speed = _state.value.speed,
        )
    }

    override fun update(recording: Recording) {
        this.recording = recording
        recordings += recording
        updates++
        val i = _state.value.fileIndex
        val missing = _issue.value as? PlaybackIssue.FileMissing
        if (missing != null && missing.file == i && recording.files.getOrNull(i)?.let { it.source != PartSource.Waiting } == true) {
            _issue.value = null
            if (playWhenAvailable) {
                playWhenAvailable = false
                _state.update { it.copy(isPlaying = true) }
                touched = true
            }
        }
    }

    override fun saveNow(reason: SaveReason) = emit(reason)

    override fun unload() {
        recording = null
        touched = false
        played = 0
        playWhenAvailable = false
        _issue.value = null
        _skipped.value = null
        _state.value = PlayerState(speed = _state.value.speed)
    }

    private fun missing(file: Int): Boolean = requireFiles && recording?.files?.getOrNull(file)?.source.let { it == null || it == PartSource.Waiting }

    override fun play() {
        if (!_state.value.loaded) return
        val s = _state.value
        if (_issue.value == PlaybackIssue.RecordingEnded || atEnd()) skipToFile(0)
        if (missing(_state.value.fileIndex)) {
            playWhenAvailable = true
            _issue.value = PlaybackIssue.FileMissing(_state.value.fileIndex, playsWhenDownloaded = true)
            return
        }
        if (!s.isPlaying) {
            _issue.value = null
            touched = true
            _state.update { it.copy(isPlaying = true) }
        }
    }

    private fun atEnd(): Boolean {
        val s = _state.value
        return s.fileIndex == s.fileDurationsMs.lastIndex && s.positionMs >= s.fileDurationMs
    }

    override fun pause() {
        playWhenAvailable = false
        if (!_state.value.isPlaying) return
        _state.update { it.copy(isPlaying = false) }
        emit(SaveReason.PAUSE)
    }

    /** A pause from outside the app: the lock screen, a headset, a call taking audio focus. */
    fun externalPause() = pause()

    override fun seekBy(deltaMs: Long) {
        val s = _state.value
        val rec = recording ?: return
        val to = rec.clock.seekBy(FilePoint(s.fileIndex, s.positionMs), deltaMs)
        move(to.file, to.ms, SaveReason.SEEK)
    }

    override fun seekTo(fileIndex: Int, positionMs: Long) {
        if (fileIndex !in _state.value.fileDurationsMs.indices) return
        move(fileIndex, positionMs, SaveReason.SEEK)
    }

    override fun skipToFile(fileIndex: Int) {
        if (fileIndex !in _state.value.fileDurationsMs.indices) return
        move(fileIndex, 0, if (fileIndex != _state.value.fileIndex) SaveReason.FILE_CHANGE else SaveReason.SEEK)
    }

    private fun move(file: Int, ms: Long, reason: SaveReason) {
        touched = true
        playWhenAvailable = false
        if (_issue.value != null) _issue.value = null
        _state.update { it.copy(fileIndex = file, positionMs = ms.coerceIn(0, it.fileDurationsMs[file])) }
        emit(reason)
        if (missing(file)) _issue.value = PlaybackIssue.FileMissing(file)
    }

    override fun setSpeed(speed: Float) = _state.update { it.copy(speed = speed) }

    override fun setSkipNotices(on: Boolean) {
        _skipNotices.value = on
    }

    override fun playSkipped() {
        val notice = _skipped.value ?: return
        _skipped.value = null
        move(notice.file, notice.startMs, SaveReason.SEEK)
        play()
    }

    override fun sleepAfter(minutes: Int) {
        _sleep.value = SleepStatus.Countdown(minutes * 60_000L, counting = _state.value.isPlaying, anchorMs = 0)
    }

    override fun sleepAtEndOfChapter() {
        _sleep.value = SleepStatus.EndOfChapter(FilePoint(_state.value.fileIndex, _state.value.fileDurationMs))
    }

    override fun extendSleep() = _sleep.update { (it as? SleepStatus.Countdown)?.copy(remainingMs = it.remainingMs + 5 * 60_000) ?: it }
    override fun cancelSleep() {
        _sleep.value = null
    }

    /**
     * For tests: [ms] of playback pass, as a real player would report them, going on to the next
     * part at the end of one (a save point), with a periodic save point every 10 s of playing. At
     * the end of the book it stops there, with [PlaybackIssue.RecordingEnded].
     */
    fun advance(ms: Long) {
        val s = _state.value
        if (!s.isPlaying) return
        val end = s.fileDurationMs
        if (s.positionMs + ms < end) {
            _state.value = s.copy(positionMs = s.positionMs + ms)
        } else if (s.fileIndex == s.fileDurationsMs.lastIndex) {
            _state.value = s.copy(positionMs = end, isPlaying = false)
            _issue.value = PlaybackIssue.RecordingEnded
            emit(SaveReason.PAUSE)
            return
        } else {
            val next = s.fileIndex + 1
            _state.value = s.copy(fileIndex = next, positionMs = s.positionMs + ms - end)
            emit(SaveReason.FILE_CHANGE)
            if (missing(next)) {
                _state.update { it.copy(isPlaying = false) }
                playWhenAvailable = true
                _issue.value = PlaybackIssue.FileMissing(next, playsWhenDownloaded = true)
            }
            return
        }
        played += ms
        if (played >= io.github.andrepaim.libretto.playback.SAVE_INTERVAL_MS) emit(SaveReason.PERIODIC)
    }

    /** For tests: the player jumped a checked skip of the current part, to [toMs] (P20). */
    fun skipNotice(startMs: Long, toMs: Long) {
        val s = _state.value
        _skipped.value = SkippedNotice(s.fileIndex, startMs, toMs, "notice")
        _state.value = s.copy(positionMs = toMs)
        touched = true
        emit(SaveReason.SKIP)
    }

    /** For tests: the playback service is being stopped (the app swiped away, the service destroyed). */
    fun serviceStopped() = emit(SaveReason.SERVICE_STOPPED)

    private fun emit(reason: SaveReason) {
        if (!touched) return
        val rec = recording ?: return
        val s = _state.value
        val file = rec.files.getOrNull(s.fileIndex) ?: return
        _saves.tryEmit(SavePoint(reason, AudioPlace(rec.id, s.fileIndex, file.sha1, s.positionMs), s.isPlaying))
        played = 0
    }
}

/** A position kept in memory: lost when the process ends. [saves] counts the stores. */
class InMemoryPositionStore(initial: Position? = null) : PositionStore {
    private val _position = MutableStateFlow(initial)
    override val position: StateFlow<Position?> = _position.asStateFlow()
    override val loaded: StateFlow<Boolean> = MutableStateFlow(true).asStateFlow()
    var saves = 0
        private set

    override suspend fun save(position: Position) {
        saves++
        _position.value = position
    }
}

/** Settings kept in memory. */
class InMemorySettings(skipNotices: Boolean = true) : Settings {
    private val ready = MutableStateFlow(true)
    override val loaded = ready.asStateFlow()
    private val _autoRefresh = MutableStateFlow(true)
    override val autoRefresh = _autoRefresh.asStateFlow()
    private val _wifiOnly = MutableStateFlow(false)
    override val wifiOnly = _wifiOnly.asStateFlow()
    private val _defaultSpeed = MutableStateFlow(1f)
    override val defaultSpeed = _defaultSpeed.asStateFlow()
    private val _seen = MutableStateFlow(emptyMap<String, String>())
    override val seen = _seen.asStateFlow()

    override fun setAutoRefresh(on: Boolean) { _autoRefresh.value = on }
    override fun setWifiOnly(on: Boolean) { _wifiOnly.value = on }
    override fun setDefaultSpeed(speed: Float) { _defaultSpeed.value = io.github.andrepaim.libretto.playback.PlaybackSpeed.clamp(speed) }
    override fun markSeen(offer: PackOffer) { _seen.value = _seen.value + (offer.id to offer.sha256) }

    private val _skipNotices = MutableStateFlow(skipNotices)
    override val skipNotices: StateFlow<Boolean> = _skipNotices.asStateFlow()
    override fun setSkipNotices(on: Boolean) {
        _skipNotices.value = on
    }

    private val _readerTextSize = MutableStateFlow(io.github.andrepaim.libretto.data.ReaderTextSize.DEFAULT)
    override val readerTextSize: StateFlow<Int> = _readerTextSize.asStateFlow()
    override fun setReaderTextSize(step: Int) {
        _readerTextSize.value = io.github.andrepaim.libretto.data.ReaderTextSize.clamp(step)
    }

    private val _theme = MutableStateFlow(io.github.andrepaim.libretto.data.ThemeChoice.SYSTEM)
    override val theme: StateFlow<io.github.andrepaim.libretto.data.ThemeChoice> = _theme.asStateFlow()
    override fun setTheme(choice: io.github.andrepaim.libretto.data.ThemeChoice) {
        _theme.value = choice
    }

    private val _followVoice = MutableStateFlow(true)
    override val followVoice: StateFlow<Boolean> = _followVoice.asStateFlow()
    override fun setFollowVoice(on: Boolean) {
        _followVoice.value = on
    }

    private val _highlightCharacters = MutableStateFlow(true)
    override val highlightCharacters = _highlightCharacters.asStateFlow()
    override fun setHighlightCharacters(on: Boolean) { _highlightCharacters.value = on }

    private val _notNow = MutableStateFlow(false)
    override val companionNotNow: StateFlow<Boolean> = _notNow.asStateFlow()
    override fun setCompanionNotNow(on: Boolean) {
        _notNow.value = on
    }

    private val _speechModel = MutableStateFlow<String?>(null)
    override val speechModel: StateFlow<String?> = _speechModel.asStateFlow()
    override fun setSpeechModel(id: String?) {
        _speechModel.value = id?.takeIf { it in io.github.andrepaim.libretto.data.SPEECH_MODEL_IDS }
    }

    private val _modelMobileData = MutableStateFlow(false)
    override val speechModelMobileData: StateFlow<Boolean> = _modelMobileData.asStateFlow()
    override fun setSpeechModelMobileData(on: Boolean) {
        _modelMobileData.value = on
    }
}

/**
 * Pretends to download the book, one file per [stepMs] in [chunks] steps each, so that the book
 * page's download states can be seen. It writes nothing, so nothing is on the phone and no file
 * is linked (read-along waits for the real download, P21), unless a test says what is with
 * [onPhone]. The library starts a download without naming the files (it knows them itself):
 * then it pretends to download [files].
 */
class SimulatedDownloads(
    private val scope: CoroutineScope,
    private val stepMs: Long = 250,
    private val chunks: Int = 4,
    initial: DownloadState = DownloadState.NotDownloaded,
    onPhone: List<LocalFile?> = emptyList(),
    private val files: List<AudioFile> = emptyList(),
) : Downloads {
    private val _state = MutableStateFlow(initial)
    override val state: StateFlow<DownloadState> = _state.asStateFlow()
    private val _onPhone = MutableStateFlow(onPhone)
    override val onPhone: StateFlow<List<LocalFile?>> = _onPhone.asStateFlow()
    private val _parts = MutableStateFlow<List<PartDownload>>(emptyList())
    override val parts: StateFlow<List<PartDownload>> = _parts.asStateFlow()
    private var job: Job? = null
    var paused = 0
        private set
    var deleted = 0
        private set
    val mobileAnswers = mutableListOf<Boolean>()

    override fun start(files: List<AudioFile>) {
        if (job?.isActive == true || _state.value == DownloadState.Downloaded) return
        @Suppress("NAME_SHADOWING") val files = files.ifEmpty { this.files }
        job = scope.launch {
            val total = files.sumOf { it.sizeBytes }
            var done = 0L
            files.forEachIndexed { index, file ->
                for (chunk in 1..chunks) {
                    _state.value = DownloadState.Downloading(index, files.size, done + file.sizeBytes * (chunk - 1) / chunks, total)
                    _parts.value = files.mapIndexed { i, f ->
                        val status = when {
                            i < index -> PartStatus.VERIFIED
                            i == index -> PartStatus.DOWNLOADING
                            else -> PartStatus.NOT_DOWNLOADED
                        }
                        PartDownload(i, f.sizeBytes, if (i < index) f.sizeBytes else if (i == index) f.sizeBytes * (chunk - 1) / chunks else 0, status)
                    }
                    delay(stepMs)
                }
                done += file.sizeBytes
            }
            _parts.value = files.mapIndexed { i, f -> PartDownload(i, f.sizeBytes, f.sizeBytes, PartStatus.VERIFIED) }
            _state.value = DownloadState.Downloaded
        }
    }

    override fun pause() {
        paused++
        job?.cancel()
    }

    override fun answerMobileData(allow: Boolean) {
        mobileAnswers += allow
    }

    override suspend fun deleteAudio() {
        deleted++
        job?.cancel()
        _onPhone.value = emptyList()
        _parts.value = emptyList()
        _state.value = DownloadState.NotDownloaded
    }

    /** A made-up path for a part the test says is on the phone; nothing is there. */
    override fun pathOf(index: Int): String? = if (_onPhone.value.getOrNull(index) != null) "/simulated/$index" else null

    /** For tests: what is on the phone now. */
    fun setOnPhone(files: List<LocalFile?>) {
        _onPhone.value = files
    }

    /** For tests: the state the book page shows. */
    fun setState(state: DownloadState) {
        _state.value = state
    }
}
