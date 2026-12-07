package io.github.andrepaim.libretto.playback

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SilenceMediaSource
import androidx.media3.exoplayer.source.WrappingMediaSource
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.mp3.Mp3Extractor

/**
 * Where the player's media come from ([PartSource]). A part that is on the phone is its file; a
 * streamed one is its address, read by [streams] (the app's User-Agent, redirects followed, MP3
 * seeking by the file's own header or its constant bitrate: [StreamSources]). A part waiting for
 * its download is a placeholder media item ([MissingPart]) that keeps its place in the playlist;
 * the player is never asked to play it (PlaybackDirector), but it does read ahead into the next
 * part while the current one plays, and a placeholder pointing at a file that is not there failed
 * there: a "Playback error" near the end of the part before it, or a player stuck buffering in the
 * part's last seconds. So a placeholder is silence of the part's length, which opens at once and
 * never fails.
 *
 * The silence is for its placeholder only. When the part arrives (its file checked, or a stream
 * allowed) the director replaces the media item, and Media3 keeps a source that says it can take
 * the new item instead of making one; Media3's silence says so of any item, so the part played as
 * silence of its given length. [Placeholder] takes only the same placeholder again.
 */
@OptIn(UnstableApi::class)
internal class PartSources(
    private val files: MediaSource.Factory,
    private val streams: MediaSource.Factory = files,
) : MediaSource.Factory by files {
    override fun createMediaSource(mediaItem: MediaItem): MediaSource {
        MissingPart.durationMsOf(mediaItem)?.let { ms ->
            return Placeholder(SilenceMediaSource(ms.coerceAtLeast(1) * 1_000).apply { updateMediaItem(mediaItem) }, ms)
        }
        val scheme = mediaItem.localConfiguration?.uri?.scheme?.lowercase()
        return if (scheme == "http" || scheme == "https") streams.createMediaSource(mediaItem) else files.createMediaSource(mediaItem)
    }

    companion object {
        /**
         * The player's sources in the app. MP3 seeking in a file is exact: the extractor builds an
         * index of the frames it has read ([Mp3Extractor.FLAG_ENABLE_INDEX_SEEKING]), reading the
         * file from its start up to the place, which on the phone's storage is quick. A stream
         * seeks otherwise ([StreamSources.EXTRACTOR_FLAGS]).
         */
        fun of(context: Context): PartSources {
            val extractors = DefaultExtractorsFactory().setMp3ExtractorFlags(Mp3Extractor.FLAG_ENABLE_INDEX_SEEKING)
            return PartSources(DefaultMediaSourceFactory(context, extractors), StreamSources.of(context))
        }
    }

    /** A placeholder's silence, which takes as its item only a placeholder of the same length: anything else gets a source of its own. */
    private class Placeholder(silence: SilenceMediaSource, private val ms: Long) : WrappingMediaSource(silence) {
        override fun canUpdateMediaItem(mediaItem: MediaItem): Boolean = MissingPart.durationMsOf(mediaItem) == ms
    }
}

/** The placeholder of a part waiting for its download ([PartSource.Waiting]): an address that names no file, with the part's length. */
internal object MissingPart {
    private const val PREFIX = "file:///libretto-not-downloaded/"

    fun uri(recordingId: String, index: Int, durationMs: Long): Uri = "$PREFIX$recordingId/$index?ms=$durationMs".toUri()

    /** The length of the part [item] stands for, or null when it is a file. */
    fun durationMsOf(item: MediaItem): Long? {
        val uri = item.localConfiguration?.uri ?: return null
        if (!uri.toString().startsWith(PREFIX)) return null
        return uri.getQueryParameter("ms")?.toLongOrNull() ?: 1
    }
}
