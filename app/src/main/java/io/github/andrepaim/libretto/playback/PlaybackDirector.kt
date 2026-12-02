package io.github.andrepaim.libretto.playback

import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.PlayerMessage
import androidx.media3.session.SessionCommand
import io.github.andrepaim.libretto.data.AudioPlace
import io.github.andrepaim.libretto.data.PlayerState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

/**
 * The thin layer between the pure rules of this package and the ExoPlayer of the playback
 * service. It runs on the main thread, like the player and the media session. While playing it
 * ticks every [tickMs]: it reports the position, applies the checked-skip decision, advances the
 * sleep timer and asks the save cadence; while paused nothing ticks. It publishes to [hub].
 *
 * Seeks by the person arrive through [SessionPlayer] (from the app, the lock screen or a headset)
 * and are told apart from its own jumps over skips, which go to the player directly.
 */
@OptIn(UnstableApi::class)
internal class PlaybackDirector(
    private val exo: ExoPlayer,
    private val hub: PlaybackHub,
    private val scope: CoroutineScope,
    private val now: () -> Long = SystemClock::elapsedRealtime,
    private val tickMs: Long = POSITION_TICK_MS,
) : Player.Listener {
    private var recording: Recording? = null
    private var durations: List<Long> = emptyList()
    private val skipper = NoticeSkipper()
    private val sleep = SleepTimer()
    private val cadence = SaveCadence()
    private var ticker: Job? = null
    private var counting = false
    private var lastTick = 0L
    private var sleepMessage: PlayerMessage? = null
    private var fadeBaseline: Float? = null

    init {
        exo.addListener(this)
    }

    private val place: FilePoint get() = FilePoint(exo.currentMediaItemIndex, exo.currentPosition.coerceAtLeast(0))

    // Commands

    fun load(rec: Recording, start: FilePoint) {
        exo.pause()
        sleep.cancel()
        scheduleSleepStop()
        restoreVolume()
        recording = rec
        durations = rec.files.map { it.durationMs }
        hub.skipped.value = null
        hub.issue.value = null
        if (rec.files.isEmpty()) {
            exo.clearMediaItems()
        } else {
            val at = rec.clock.clamp(start)
            exo.setMediaItems(rec.files.mapIndexed { i, f -> mediaItem(rec, i, f) }, at.file, at.ms)
            exo.prepare()
            skipper.fileStarted(at)
            checkMissing()
        }
        publishSleep()
        publish()
    }

    /** A seek by the person: a checked skip it lands in is not jumped (P20). */
    fun personSeek(to: FilePoint) {
        val rec = recording ?: return
        val at = rec.clock.clamp(to)
        skipper.personSeeked(at)
        moveTo(at, SaveReason.SEEK)
    }

    fun seekBy(deltaMs: Long) {
        val rec = recording ?: return
        personSeek(rec.clock.seekBy(place, deltaMs))
    }

    /** A part chosen (next, previous, a chapter in the player): it starts at 0, and its opening notice is skipped. */
    fun chooseFile(file: Int) {
        val rec = recording ?: return
        if (file !in rec.files.indices) return
        val at = FilePoint(file, 0)
        skipper.fileStarted(at)
        moveTo(at, if (file != exo.currentMediaItemIndex) SaveReason.FILE_CHANGE else SaveReason.SEEK)
    }

    /** Called before the player plays: false when the current file cannot play, which is then the issue. */
    fun readyToPlay(): Boolean {
        if (exo.playerError != null) exo.prepare()
        if (hub.issue.value != PlaybackIssue.RecordingEnded) hub.issue.value = null
        return !checkMissing()
    }

    /** Play, as Media3's play button: at the end of the recording the last part starts again. */
    fun play() {
        if (recording == null || exo.mediaItemCount == 0) return
        if (exo.playbackState == Player.STATE_ENDED) chooseFile(exo.currentMediaItemIndex)
        if (readyToPlay()) exo.play()
    }

    fun playSkipped() {
        val notice = hub.skipped.value ?: return
        if (recording == null) return
        skipper.playIt(notice)
        hub.skipped.value = null
        moveTo(FilePoint(notice.file, notice.startMs), SaveReason.SEEK)
        if (readyToPlay()) exo.play()
    }

    fun setSpeed(speed: Float) {
        exo.playbackParameters = PlaybackParameters(PlaybackSpeed.clamp(speed))
    }

    fun sleepFor(durationMs: Long) {
        if (durationMs <= 0) return
        account()
        restoreVolume()
        sleep.start(durationMs)
        scheduleSleepStop()
        publishSleep()
    }

    fun sleepAtEndOfChapter() {
        val rec = recording ?: return
        account()
        restoreVolume()
        sleep.startEndOfChapter(place, rec.chapterStops)
        scheduleSleepStop()
        publishSleep()
    }

    fun extendSleep() {
        account()
        if (sleep.extend()) restoreVolume()
        publishSleep()
    }

    fun cancelSleep() {
        sleep.cancel()
        restoreVolume()
        scheduleSleepStop()
        publishSleep()
    }

    /** The app's own custom commands ([PlaybackCommands]). False for one it does not know. */
    fun handle(command: SessionCommand, args: Bundle): Boolean {
        when (command.customAction) {
            PlaybackCommands.LOAD.customAction -> {
                val rec = hub.recording.value ?: return false
                load(rec, FilePoint(args.getInt(PlaybackCommands.FILE), args.getLong(PlaybackCommands.MS)))
            }
            PlaybackCommands.SEEK_BY.customAction -> seekBy(args.getLong(PlaybackCommands.DELTA_MS))
            PlaybackCommands.PLAY_SKIPPED.customAction -> playSkipped()
            PlaybackCommands.SLEEP_FOR.customAction -> sleepFor(args.getLong(PlaybackCommands.DURATION_MS))
            PlaybackCommands.SLEEP_END_OF_CHAPTER.customAction -> sleepAtEndOfChapter()
            PlaybackCommands.SLEEP_EXTEND.customAction -> extendSleep()
            PlaybackCommands.SLEEP_CANCEL.customAction -> cancelSleep()
            PlaybackCommands.APP_BACKGROUND.customAction -> save(SaveReason.BACKGROUND)
            PlaybackCommands.PLAY.customAction -> play()
            PlaybackCommands.PAUSE.customAction -> exo.pause()
            PlaybackCommands.SEEK_TO.customAction -> personSeek(FilePoint(args.getInt(PlaybackCommands.FILE), args.getLong(PlaybackCommands.MS)))
            PlaybackCommands.SKIP_TO_FILE.customAction -> chooseFile(args.getInt(PlaybackCommands.FILE))
            PlaybackCommands.SET_SPEED.customAction -> setSpeed(args.getFloat(PlaybackCommands.SPEED, 1f))
            else -> return false
        }
        return true
    }

    /** A moment to save the place. Nothing is emitted before a recording is loaded. */
    fun save(reason: SaveReason) {
        val rec = recording ?: return
        if (exo.mediaItemCount == 0) return
        val at = place
        val file = rec.files.getOrNull(at.file) ?: return
        hub.saves.tryEmit(SavePoint(reason, AudioPlace(at.file, file.sha1, at.ms), isPlaying()))
        cadence.saved(now())
    }

    /** The service is going: stop ticking and let go of the player. The caller saves first. */
    fun release() {
        ticker?.cancel()
        ticker = null
        sleepMessage?.cancel()
        sleepMessage = null
        exo.removeListener(this)
        hub.state.value = hub.state.value.copy(isPlaying = false)
        hub.sleep.value = null
    }

    // Player.Listener

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        val t = now()
        if (isPlaying) {
            counting = true
            lastTick = t
            cadence.playing(t)
            startTicker()
            // Playback that starts inside a checked skip jumps at once (P20).
            tick()
        } else {
            account()
            counting = false
            cadence.paused(t)
            ticker?.cancel()
            ticker = null
        }
        publishSleep()
        publish()
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        if (!playWhenReady) {
            if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM && sleep.fileEnded(exo.currentMediaItemIndex)) {
                scheduleSleepStop()
                publishSleep()
            }
            save(SaveReason.PAUSE)
        }
        publish()
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO || reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) {
            skipper.fileStarted(place)
            save(SaveReason.FILE_CHANGE)
        }
        scheduleSleepStop()
        if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED && checkMissing()) exo.pause()
        publish()
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        if (playbackState == Player.STATE_ENDED) {
            hub.issue.value = PlaybackIssue.RecordingEnded
            // Nothing is left "playing" at the end: the lock screen shows Play, and the place is saved.
            exo.pause()
        } else if (hub.issue.value == PlaybackIssue.RecordingEnded) {
            hub.issue.value = null
        }
        publish()
    }

    override fun onPlayerError(error: PlaybackException) {
        val file = exo.currentMediaItemIndex
        hub.issue.value = PlaybackIssue.of(error.errorCode, file, fileExists(file))
        exo.pause()
        publish()
    }

    override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) = publish()
    override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) = publish()

    // The tick

    private fun startTicker() {
        if (ticker?.isActive == true) return
        ticker = scope.launch {
            while (isActive) {
                delay(tickMs)
                tick()
            }
        }
    }

    private fun tick() {
        val rec = recording ?: return
        if (exo.mediaItemCount == 0) return
        val t = now()
        var at = place
        val file = rec.files.getOrNull(at.file)
        if (file != null) {
            skipper.decide(at, file.skips, hub.skipNotices.value, file.linked, rec.clock)?.let { jump ->
                exo.seekTo(jump.to.file, jump.to.ms)
                at = jump.to
                hub.skipped.value = jump.skipped
                save(SaveReason.SKIP)
            }
        }
        account()
        when (val step = sleep.check(at)) {
            is SleepStep.PauseAt -> stopAt(step.at)
            else -> Unit
        }
        if (counting && cadence.tick(t)) save(SaveReason.PERIODIC)
        publish()
    }

    /** Feeds the countdown the playing time since the last call, and applies its step. */
    private fun account() {
        val t = now()
        val played = if (counting) t - lastTick else 0
        lastTick = t
        when (val step = sleep.advance(played)) {
            is SleepStep.Play -> fade(step.volume)
            SleepStep.Pause -> {
                restoreVolume()
                exo.pause()
                publishSleep()
            }
            else -> Unit
        }
    }

    // Moving and stopping

    private fun moveTo(at: FilePoint, reason: SaveReason) {
        val rec = recording ?: return
        if (exo.playerError != null) exo.prepare()
        exo.seekTo(at.file, at.ms)
        sleep.moved(at, rec.chapterStops)
        scheduleSleepStop()
        if (hub.issue.value != null) hub.issue.value = null
        checkMissing()
        save(reason)
        publishSleep()
        publish()
    }

    /** The chapter's end was reached: the place is the boundary exactly, and playback pauses there. */
    private fun stopAt(stop: FilePoint) {
        val clock = recording?.clock ?: return
        // Seek first, then pause, so the pause saves the boundary itself.
        if (clock.toRecording(place) != clock.toRecording(stop)) exo.seekTo(stop.file, stop.ms)
        exo.pause()
        scheduleSleepStop()
        publishSleep()
    }

    /**
     * Makes "end of chapter" exact rather than a tick late: at a file's end the player pauses by
     * itself (pauseAtEndOfMediaItems, set only while that file plays); inside a file a player message
     * at the boundary pauses within the player's own loop of about 10 ms. The tick remains the fallback.
     */
    private fun scheduleSleepStop() {
        sleepMessage?.cancel()
        sleepMessage = null
        val rec = recording
        val stop = sleep.chapterStop
        if (rec == null || stop == null) {
            exo.pauseAtEndOfMediaItems = false
            return
        }
        val atFileEnd = sleep.chapterStopIsFileEnd(rec.clock)
        exo.pauseAtEndOfMediaItems = atFileEnd && stop.file == exo.currentMediaItemIndex
        if (!atFileEnd && stop.file < exo.mediaItemCount) {
            sleepMessage = exo.createMessage { _, _ ->
                if (sleep.chapterStop == stop) {
                    sleep.cancel()
                    stopAt(stop)
                }
            }.setLooper(Looper.getMainLooper()).setPosition(stop.file, stop.ms).setDeleteAfterDelivery(true).send()
        }
    }

    // Volume fade of the countdown, as DistillPod's SleepTimerController (commit 8b204f7).

    private fun fade(volume: Float) {
        if (volume >= 1f) {
            restoreVolume()
            return
        }
        val baseline = fadeBaseline ?: exo.volume.also { fadeBaseline = it }
        exo.volume = baseline * volume
    }

    private fun restoreVolume() {
        fadeBaseline?.let { exo.volume = it }
        fadeBaseline = null
    }

    // Files

    private fun fileExists(file: Int): Boolean = recording?.files?.getOrNull(file)?.path?.let { File(it).isFile } == true

    /** True, with the issue set, when the current file is not on the phone. */
    private fun checkMissing(): Boolean {
        val rec = recording ?: return false
        val file = exo.currentMediaItemIndex
        if (file !in rec.files.indices || fileExists(file)) return false
        hub.issue.value = PlaybackIssue.FileMissing(file)
        return true
    }

    // Publishing

    private fun isPlaying(): Boolean =
        exo.playWhenReady && exo.playerError == null && exo.playbackState != Player.STATE_ENDED && exo.playbackState != Player.STATE_IDLE

    private fun publish() {
        val loaded = recording != null && exo.mediaItemCount > 0
        hub.state.value = PlayerState(
            loaded = loaded,
            isPlaying = loaded && isPlaying(),
            fileIndex = if (loaded) exo.currentMediaItemIndex else 0,
            positionMs = if (loaded) exo.currentPosition.coerceAtLeast(0) else 0,
            fileDurationsMs = durations,
            speed = exo.playbackParameters.speed,
        )
    }

    private fun publishSleep() {
        hub.sleep.value = sleep.status(counting = counting, nowMs = now())
    }

    companion object {
        /** The notification and the lock screen: the book's title, and the part with the author. */
        fun mediaItem(rec: Recording, index: Int, file: RecordingFile): MediaItem {
            val uri = file.path?.let { Uri.fromFile(File(it)) } ?: Uri.parse("file:///libretto-not-downloaded/${rec.id}/$index")
            val metadata = MediaMetadata.Builder()
                .setTitle(rec.title)
                .setArtist(listOfNotNull(file.title, rec.author).joinToString(" · "))
                .setAlbumTitle(rec.title)
                .setAlbumArtist(rec.author)
                .setSubtitle(file.title)
                .setTrackNumber(index + 1)
                .setTotalTrackCount(rec.files.size)
                .setMediaType(MediaMetadata.MEDIA_TYPE_AUDIO_BOOK_CHAPTER)
                .setIsPlayable(true)
                .setIsBrowsable(false)
                .build()
            return MediaItem.Builder().setMediaId("${rec.id}/$index").setUri(uri).setMediaMetadata(metadata).build()
        }
    }
}
