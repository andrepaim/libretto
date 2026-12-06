package io.github.andrepaim.libretto.playback

import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import io.github.andrepaim.libretto.data.AudioFile
import libretto.core.AudioPlace
import io.github.andrepaim.libretto.data.Player
import io.github.andrepaim.libretto.data.PlayerState
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Playback as the app's container sees it: the screens' [Player] (whose issue, skip, sleep and
 * setting members every player here must give), plus what only the container uses: the recording
 * with its files on the phone, and the moments to save the place, which the container turns into
 * the stored Position (data/SavingPlayer).
 */
interface AudiobookPlayer : Player {
    override val issue: StateFlow<PlaybackIssue?>
    override val skipped: StateFlow<SkippedNotice?>

    /** "Skip checked LibriVox notices"; on unless set off. Not stored here: the settings own it. */
    override val skipNotices: StateFlow<Boolean>
    override val sleep: StateFlow<SleepStatus?>

    /**
     * The moments of P4 (pause, seek, change of file, a skip, every 10 s of playing, background,
     * service stopped), whoever caused them: the app, the lock screen, a headset, the player
     * itself. Nothing is emitted before something was played or moved after a load.
     */
    val saves: SharedFlow<SavePoint>

    /** [Player.load] with everything: where the files are, which are linked, their skips, the labels. */
    fun load(recording: Recording, start: AudioPlace?)

    /**
     * The same recording with what changed on the phone: a part downloaded and checked becomes
     * playable and linked (P21, P22), a deleted one stops being playable. Playback goes on.
     */
    fun update(recording: Recording)

    /** Asks for a save point now, for [reason] (going to the background); none when nothing was played or moved. */
    fun saveNow(reason: SaveReason)

    /**
     * No recording is open any more (the open one was removed): the player lets go of it, its
     * playlist, its place and any play it waited to make, so that nothing (the lock screen, a
     * headset) plays it again. Saves nothing.
     */
    fun unload()

    override fun setSkipNotices(on: Boolean)
    override fun playSkipped()
    override fun sleepAfter(minutes: Int)
    override fun sleepAtEndOfChapter()
    override fun extendSleep()
    override fun cancelSleep()
}

/**
 * The app's side of playback: implements the screens' [Player] by sending commands to
 * [PlaybackService] through a Media3 controller, and reads back what the service publishes in
 * [hub]. Build one per process, from any thread; commands may be given before the service is
 * connected and are sent in order once it is. If the service has stopped (the app was swiped away
 * while paused), the next command starts it again with the last recording at the last place.
 *
 * [recordingOf] turns the files the screens give to [load] into a [Recording], usually
 * `{ files -> Recording.of(id, title, author, files, timeline, locate = downloads::fileOf) }`.
 */
class ServicePlayer(
    context: Context,
    private val recordingOf: (List<AudioFile>) -> Recording = { files -> Recording.of("", "", null, files, null, locate = { _, _ -> null }) },
    private val hub: PlaybackHub = PlaybackHub.shared,
) : AudiobookPlayer {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private var controller: MediaController? = null
    private var connecting: ListenableFuture<MediaController>? = null
    private val waiting = ArrayDeque<Pair<SessionCommand, Bundle>>()
    private var inFlight = false
    private var lastRecording: Recording? = null
    private var reloadOnConnect = false

    override val state: StateFlow<PlayerState> = hub.state.asStateFlow()
    override val issue: StateFlow<PlaybackIssue?> = hub.issue.asStateFlow()
    override val skipped: StateFlow<SkippedNotice?> = hub.skipped.asStateFlow()
    override val skipNotices: StateFlow<Boolean> = hub.skipNotices.asStateFlow()
    override val sleep: StateFlow<SleepStatus?> = hub.sleep.asStateFlow()
    override val saves: SharedFlow<SavePoint> = hub.saves.asSharedFlow()

    override fun load(files: List<AudioFile>, start: AudioPlace?) = load(recordingOf(files), start)

    override fun load(recording: Recording, start: AudioPlace?) = onMain {
        lastRecording = recording
        reloadOnConnect = false
        hub.recording.value = recording
        val at = recording.clock.clamp(FilePoint(start?.file ?: 0, start?.ms ?: 0))
        // Shown at once; the service confirms when it has the playlist.
        hub.state.value = PlayerState(
            loaded = recording.files.isNotEmpty(),
            fileIndex = at.file,
            positionMs = at.ms,
            fileDurationsMs = recording.files.map { it.durationMs },
            speed = hub.state.value.speed,
            positionAtMs = android.os.SystemClock.elapsedRealtime(),
            parts = recording.files.map { it.play },
        )
        waiting.removeAll { it.first == PlaybackCommands.LOAD || it.first == PlaybackCommands.UPDATE }
        custom(PlaybackCommands.LOAD, PlaybackCommands.place(at.file, at.ms))
    }

    override fun update(recording: Recording) = onMain {
        if (lastRecording == null) return@onMain load(recording, null)
        lastRecording = recording
        hub.recording.value = recording
        // The service reads the latest recording when the command arrives: one waiting is enough.
        if (waiting.none { it.first == PlaybackCommands.UPDATE || it.first == PlaybackCommands.LOAD }) custom(PlaybackCommands.UPDATE, Bundle.EMPTY)
    }

    override fun unload() = onMain {
        lastRecording = null
        reloadOnConnect = false
        hub.recording.value = null
        hub.issue.value = null
        hub.skipped.value = null
        hub.state.value = PlayerState(speed = hub.state.value.speed)
        waiting.removeAll { it.first == PlaybackCommands.LOAD || it.first == PlaybackCommands.UPDATE || it.first == PlaybackCommands.PLAY }
        // A service that is not running holds nothing; it is not started just to let go.
        if (controller?.isConnected == true) custom(PlaybackCommands.UNLOAD, Bundle.EMPTY)
    }

    /** Only a connected service has a place to save; one that is not running has saved its last already. */
    override fun saveNow(reason: SaveReason) = onMain {
        if (reason == SaveReason.BACKGROUND && controller?.isConnected == true) custom(PlaybackCommands.APP_BACKGROUND, Bundle.EMPTY)
    }

    override fun play() = custom(PlaybackCommands.PLAY, Bundle.EMPTY)
    override fun pause() = custom(PlaybackCommands.PAUSE, Bundle.EMPTY)

    /** Across file boundaries, stopping at the start and the end of the recording. */
    override fun seekBy(deltaMs: Long) = custom(PlaybackCommands.SEEK_BY, PlaybackCommands.delta(deltaMs))
    override fun seekTo(fileIndex: Int, positionMs: Long) = custom(PlaybackCommands.SEEK_TO, PlaybackCommands.place(fileIndex, positionMs))
    override fun skipToFile(fileIndex: Int) = custom(PlaybackCommands.SKIP_TO_FILE, PlaybackCommands.file(fileIndex))
    override fun setSpeed(speed: Float) = custom(PlaybackCommands.SET_SPEED, PlaybackCommands.speed(PlaybackSpeed.clamp(speed)))

    override fun setSkipNotices(on: Boolean) = onMain { hub.skipNotices.value = on }
    override fun playSkipped() = custom(PlaybackCommands.PLAY_SKIPPED, Bundle.EMPTY)
    override fun sleepAfter(minutes: Int) = custom(PlaybackCommands.SLEEP_FOR, PlaybackCommands.duration(minutes * 60_000L))
    override fun sleepAtEndOfChapter() = custom(PlaybackCommands.SLEEP_END_OF_CHAPTER, Bundle.EMPTY)
    override fun extendSleep() = custom(PlaybackCommands.SLEEP_EXTEND, Bundle.EMPTY)
    override fun cancelSleep() = custom(PlaybackCommands.SLEEP_CANCEL, Bundle.EMPTY)

    /** Lets go of the connection; the service stops when nothing plays and nothing is connected. */
    fun release() = onMain {
        waiting.clear()
        inFlight = false
        connecting?.let(MediaController::releaseFuture)
        connecting = null
        controller?.release()
        controller = null
    }

    /**
     * Every command of the app is one of its own session commands, sent one at a time: the next
     * leaves when the service has answered the last. So a seek never overtakes the LOAD before it.
     */
    private fun custom(command: SessionCommand, args: Bundle) = onMain {
        waiting.addLast(command to args)
        pump()
    }

    private fun pump() {
        if (inFlight || waiting.isEmpty()) return
        val c = controller
        if (c == null || !c.isConnected) {
            connect()
            return
        }
        val (command, args) = waiting.removeFirst()
        inFlight = true
        c.sendCustomCommand(command, args).addListener({
            inFlight = false
            pump()
        }, ContextCompat.getMainExecutor(app))
    }

    private fun connect() {
        if (connecting != null) return
        if (controller != null) {
            // Disconnected: the service stopped. Start it again with the last recording.
            controller = null
            reloadOnConnect = lastRecording != null
        }
        val future = MediaController.Builder(app, SessionToken(app, ComponentName(app, PlaybackService::class.java)))
            .setListener(object : MediaController.Listener {
                override fun onDisconnected(controller: MediaController) {
                    if (this@ServicePlayer.controller === controller) {
                        reloadOnConnect = lastRecording != null
                        inFlight = false
                    }
                }
            })
            .setApplicationLooper(Looper.getMainLooper())
            .buildAsync()
        connecting = future
        future.addListener({
            if (connecting !== future) return@addListener
            connecting = null
            val c = runCatching { future.get() }.getOrNull()
            if (c == null) {
                // The service could not be reached; the commands are dropped, and the screen says so.
                waiting.clear()
                hub.issue.value = PlaybackIssue.CannotPlay(hub.state.value.fileIndex, CONNECTION_FAILED)
                return@addListener
            }
            controller = c
            val rec = lastRecording
            if (reloadOnConnect && rec != null && c.mediaItemCount == 0 && waiting.none { it.first == PlaybackCommands.LOAD }) {
                hub.recording.value = rec
                val s = hub.state.value
                waiting.addFirst(PlaybackCommands.LOAD to PlaybackCommands.place(s.fileIndex, s.positionMs))
            }
            reloadOnConnect = false
            pump()
        }, ContextCompat.getMainExecutor(app))
    }

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }

    companion object {
        /** [PlaybackIssue.CannotPlay.errorCode] when the playback service could not be connected. */
        const val CONNECTION_FAILED = -1
    }
}
