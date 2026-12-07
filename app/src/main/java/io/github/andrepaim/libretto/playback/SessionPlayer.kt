package io.github.andrepaim.libretto.playback

import androidx.annotation.OptIn
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import io.github.andrepaim.libretto.data.PlayDecision

/**
 * The player the media session exposes. Every player command from outside the service (the
 * notification, the lock screen, a headset, Bluetooth; the app itself sends its own
 * [PlaybackCommands], which reach the same [PlaybackDirector] methods) passes through here, so a
 * seek is known to be the person's (P20), seeking back and forward crosses file boundaries, a
 * chosen part has its opening notice skipped, and the speed stays between 0.5× and 3× with pitch kept.
 */
@OptIn(UnstableApi::class)
internal class SessionPlayer(
    private val exo: ExoPlayer,
    private val director: PlaybackDirector,
    /**
     * What a Play from outside the app does, by the same position rules as the app's Play (the
     * app's own Play is a custom command and does not come here): the container's
     * [io.github.andrepaim.libretto.DefaultAppContainer.outsidePlay]; as the player is, without one.
     */
    private val outsidePlay: () -> PlayDecision = { PlayDecision.Here },
) : ForwardingPlayer(exo) {
    override fun play() {
        // An empty playlist has nothing to decide about (the removed recording, issue #54).
        if (exo.mediaItemCount > 0) {
            when (val d = outsidePlay()) {
                PlayDecision.Not -> return
                is PlayDecision.From -> director.personSeek(d.at)
                PlayDecision.Here, PlayDecision.AtEnd -> Unit
            }
        }
        if (director.readyToPlay()) super.play()
    }

    /** Media3 prepares an idle player before its play: a part not on the phone is not opened (see [PlaybackDirector]). */
    override fun prepare() = director.prepareIfOnPhone()

    override fun seekTo(positionMs: Long) = director.personSeek(FilePoint(currentMediaItemIndex, positionMs))
    override fun seekTo(mediaItemIndex: Int, positionMs: Long) = director.personSeek(FilePoint(mediaItemIndex, positionMs))
    override fun seekBack() = director.seekBy(-SEEK_BACK_MS)
    override fun seekForward() = director.seekBy(SEEK_FORWARD_MS)

    /** Media3's play button calls this at the end of the recording: the book starts again from its beginning. */
    override fun seekToDefaultPosition() = director.chooseFile(if (director.atEnd()) 0 else currentMediaItemIndex)
    override fun seekToDefaultPosition(mediaItemIndex: Int) = director.chooseFile(mediaItemIndex)

    override fun seekToNextMediaItem() {
        if (hasNextMediaItem()) director.chooseFile(nextMediaItemIndex)
    }

    override fun seekToPreviousMediaItem() {
        if (hasPreviousMediaItem()) director.chooseFile(previousMediaItemIndex)
    }

    override fun seekToNext() = seekToNextMediaItem()

    /** As Media3's: back to the start of the part, or to the previous part within its first seconds. */
    override fun seekToPrevious() {
        if (hasPreviousMediaItem() && currentPosition <= maxSeekToPreviousPosition) director.chooseFile(previousMediaItemIndex)
        else director.chooseFile(currentMediaItemIndex)
    }

    /**
     * Media3 sets the items [PlaybackService.onPlaybackResumption] gave (a headset's play after the
     * process died): they are the app's recording, so the director loads it, with its skips and saves.
     */
    override fun setMediaItems(mediaItems: MutableList<MediaItem>, startIndex: Int, startPositionMs: Long) {
        if (!director.loadItems(mediaItems, FilePoint(startIndex, startPositionMs.coerceAtLeast(0)))) super.setMediaItems(mediaItems, startIndex, startPositionMs)
    }

    override fun setMediaItems(mediaItems: MutableList<MediaItem>, resetPosition: Boolean) {
        if (!director.loadItems(mediaItems, FilePoint(0, 0))) super.setMediaItems(mediaItems, resetPosition)
    }

    override fun setPlaybackSpeed(speed: Float) = director.setSpeed(speed)
    override fun setPlaybackParameters(playbackParameters: PlaybackParameters) = director.setSpeed(playbackParameters.speed)
}
