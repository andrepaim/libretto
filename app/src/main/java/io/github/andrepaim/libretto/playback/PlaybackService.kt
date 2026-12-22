package io.github.andrepaim.libretto.playback

// The player's set-up (audio attributes for speech with audio focus, pause when headphones are
// unplugged, a local wake lock, the session and its activity) is copied from DistillPod's
// app/src/main/java/dev/distillpod/android/PlaybackService.kt at commit
// 8b204f715d3d175b49089420c0f31e17b79effee (GPL-3.0-only). The rest is rebuilt for a book: one
// recording as a playlist, no library browsing, Android Auto, queue or cloud.

import android.app.PendingIntent
import android.graphics.Bitmap
import android.net.Uri
import androidx.media3.common.util.BitmapLoader
import androidx.media3.datasource.DataSourceBitmapLoader
import io.github.andrepaim.libretto.covers.CoverArt
import kotlinx.coroutines.flow.first
import java.io.IOException
import android.content.Intent
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.extractor.mp3.Mp3Extractor
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import io.github.andrepaim.libretto.DefaultAppContainer
import io.github.andrepaim.libretto.LibrettoApplication
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import io.github.andrepaim.libretto.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

/**
 * Plays the book's audio files with a media session, so the notification, the lock screen,
 * headset buttons and Bluetooth controls work, and playback goes on with the screen off and the
 * app in the background (Media3 keeps the service in the foreground while it plays).
 *
 * MP3 seeking is exact: the extractor builds an index of the frames it has read
 * ([Mp3Extractor.FLAG_ENABLE_INDEX_SEEKING]) instead of estimating a byte offset from the bitrate
 * or the Xing table, so a seek lands on the frame holding the asked millisecond.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var session: MediaSession? = null
    private var director: PlaybackDirector? = null

    override fun onCreate() {
        super.onCreate()
        val exo = ExoPlayer.Builder(this, PartSources.of(this))
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .setSeekBackIncrementMs(SEEK_BACK_MS)
            .setSeekForwardIncrementMs(SEEK_FORWARD_MS)
            .build()
        val director = PlaybackDirector(exo, PlaybackHub.shared, scope).also { this.director = it }
        setMediaNotificationProvider(DefaultMediaNotificationProvider.Builder(this).build().apply { setSmallIcon(R.drawable.ic_book) })
        // A Play from outside the app goes through the same position rules as the app's (issue #123).
        val outside = {
            runCatching { (application as LibrettoApplication).container as? DefaultAppContainer }.getOrNull()?.outsidePlay()
                ?: io.github.andrepaim.libretto.data.PlayDecision.Here
        }
        val builder = MediaSession.Builder(this, SessionPlayer(exo, director, outside)).setCallback(Callback(director))
        (application as LibrettoApplication).container?.covers?.let { covers ->
            builder.setBitmapLoader(SessionCovers(covers, scope, DataSourceBitmapLoader(this)))
        }
        packageManager.getLaunchIntentForPackage(packageName)?.let { launch ->
            builder.setSessionActivity(PendingIntent.getActivity(this, 0, launch, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        }
        session = builder.build()
    }

    internal companion object {
        /** How long a media button waits for the book and the stored place to be read. */
        const val RESUMPTION_WAIT_MS = 10_000L

        /**
         * What a headset's Play after the process died plays: the recording the app loaded into
         * [hub], from where the same rules as the app's Play start it ([DefaultAppContainer.resumePlace]:
         * P17, P18, P24, P25), not the stored offset as it is. Null when there is nothing to play.
         * Main thread.
         */
        suspend fun resumption(container: DefaultAppContainer?, hub: PlaybackHub): MediaSession.MediaItemsWithStartPosition? {
            withTimeoutOrNull(RESUMPTION_WAIT_MS) { container?.started?.await() }
            val rec = hub.recording.value ?: return null
            if (rec.files.isEmpty()) return null
            val state = hub.state.value
            val at = if (container != null) container.resumePlace() ?: return null else FilePoint(state.fileIndex, state.positionMs)
            val items = rec.files.mapIndexed { i, f -> PlaybackDirector.mediaItem(rec, i, f) }
            return MediaSession.MediaItemsWithStartPosition(items, at.file.coerceIn(items.indices), at.ms)
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    /** The app was swiped away: save the place; go on playing if it plays, stop otherwise. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        director?.save(SaveReason.SERVICE_STOPPED)
        val player = session?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) pauseAllPlayersAndStopSelf()
    }

    override fun onDestroy() {
        // The last moment to save: an abrupt kill gives none, so the periodic save is what is left then.
        director?.save(SaveReason.SERVICE_STOPPED)
        director?.release()
        director = null
        session?.run {
            player.release()
            release()
        }
        session = null
        scope.cancel()
        super.onDestroy()
    }

    private inner class Callback(private val director: PlaybackDirector) : MediaSession.Callback {
        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
            val ours = controller.packageName == packageName
            val builder = MediaSession.ConnectionResult.AcceptedResultBuilder(session)
            if (ours) {
                builder.setAvailableSessionCommands(PlaybackCommands.sessionCommands(MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS))
            } else {
                // Others may play, pause and seek; only the app chooses what is in the playlist.
                builder.setAvailablePlayerCommands(
                    MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.buildUpon()
                        .removeAll(Player.COMMAND_SET_MEDIA_ITEM, Player.COMMAND_CHANGE_MEDIA_ITEMS)
                        .build(),
                )
            }
            return builder.build()
        }

        /**
         * A headset's or Bluetooth play after the process died (MediaButtonReceiver): the app's
         * container is made (it reads the book and the stored place, and keeps the saves), it loads
         * the recording at the stored place (P16), and that is what plays.
         */
        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val result = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
            val container = runCatching { (application as LibrettoApplication).container as? DefaultAppContainer }.getOrNull()
            scope.launch {
                val items = resumption(container, PlaybackHub.shared)
                if (items == null) result.setException(UnsupportedOperationException("No book to resume"))
                else result.set(items)
            }
            return result
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            val done = controller.packageName == packageName && director.handle(customCommand, args)
            return Futures.immediateFuture(SessionResult(if (done) SessionResult.RESULT_SUCCESS else SessionError.ERROR_NOT_SUPPORTED))
        }
    }
}

/** Resolve the recording id locally. No image bytes are repeated in each chapter's metadata. */
@OptIn(UnstableApi::class)
internal class SessionCovers(
    private val covers: CoverArt,
    private val scope: CoroutineScope,
    private val decoder: BitmapLoader,
) : BitmapLoader {
    override fun supportsMimeType(mimeType: String) = decoder.supportsMimeType(mimeType)
    override fun decodeBitmap(data: ByteArray) = decoder.decodeBitmap(data)

    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> {
        if (uri.scheme != "libretto-cover") return Futures.immediateFailedFuture(IOException("Unknown cover"))
        val result = SettableFuture.create<Bitmap>()
        scope.launch {
            val image = covers.load(uri.schemeSpecificPart, covers.connected.first())
            if (image == null) result.setException(IOException("No cached or available cover"))
            else result.set(image)
        }.invokeOnCompletion { if (it != null) result.cancel(false) }
        return result
    }
}
