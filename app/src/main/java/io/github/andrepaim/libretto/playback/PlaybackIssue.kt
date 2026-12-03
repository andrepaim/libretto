package io.github.andrepaim.libretto.playback

import androidx.media3.common.PlaybackException

/**
 * Why nothing is playing when something should be. Each pauses playback (nothing is left
 * "playing" in silence) and stays until the person plays, seeks or chooses a part again.
 */
sealed interface PlaybackIssue {
    /**
     * File [file] is not on the phone, or no longer is, and cannot be streamed (no address): it
     * needs downloading. [playsWhenDownloaded]: playback was asked for, and starts when the part
     * has been downloaded and checked.
     */
    data class FileMissing(val file: Int, val playsWhenDownloaded: Boolean = false) : PlaybackIssue

    /**
     * Part [file] is streamed, and the phone has no network ([wifi] false), or is on mobile data
     * that the person has not allowed for this recording ([wifi] true: it waits for Wi-Fi, or for
     * the answer). [playsWhenBack]: playback was asked for, or was going on when the network went,
     * and it goes on by itself, at the same place, when the part can be streamed again.
     */
    data class StreamWaits(val file: Int, val wifi: Boolean, val playsWhenBack: Boolean = false) : PlaybackIssue

    /**
     * Part [file] could not be streamed: the archive answered [httpCode] (404 or 410: the file is not
     * there), or no answer came although the phone has a network (null). Playback pauses there and
     * does not skip to the next part; Play tries again, and downloading the part is the other way.
     */
    data class StreamFailed(val file: Int, val httpCode: Int?) : PlaybackIssue

    /** File [file] is there but cannot be read as audio: damaged, or not what it should be. */
    data class CannotDecode(val file: Int) : PlaybackIssue

    /** Anything else the player gave up on, with Media3's error code for the logs. */
    data class CannotPlay(val file: Int, val errorCode: Int) : PlaybackIssue

    /** Playback reached the end of the last file. Not a fault: the screen says the book is finished. */
    data object RecordingEnded : PlaybackIssue

    companion object {
        /** The issue for Media3's [errorCode] while playing [file]; [fileExists] is checked on the disk. */
        fun of(errorCode: Int, file: Int, fileExists: Boolean): PlaybackIssue = when {
            !fileExists || errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> FileMissing(file)
            errorCode in DECODE_ERRORS -> CannotDecode(file)
            else -> CannotPlay(file, errorCode)
        }

        /**
         * The issue for Media3's [errorCode] while streaming [file]: [httpCode] is the archive's
         * answer when there was one, [now] what the streaming rule says of the part at this moment
         * (it knows whether the network went), [wasPlaying] whether playback was going on.
         */
        fun ofStream(errorCode: Int, httpCode: Int?, file: Int, now: PartPlay, wasPlaying: Boolean): PlaybackIssue = when (errorCode) {
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> StreamFailed(file, httpCode)
            // Also a body cut short (fewer bytes than its length) with no answer of the archive's:
            // when the network has gone meanwhile, it was the network.
            PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE ->
                if (httpCode == null) waiting(file, now, wasPlaying)?.takeIf { it is StreamWaits } ?: StreamFailed(file, 416)
                else StreamFailed(file, httpCode)
            in NETWORK_ERRORS -> waiting(file, now, wasPlaying)?.takeIf { it is StreamWaits } ?: StreamFailed(file, null)
            in UNREACHABLE_ERRORS -> StreamFailed(file, httpCode)
            in DECODE_ERRORS -> CannotDecode(file)
            else -> CannotPlay(file, errorCode)
        }

        /** What a part that waits ([PartPlay.waits]) says; null for one that can be played now. */
        fun waiting(file: Int, play: PartPlay, playWhenPossible: Boolean): PlaybackIssue? = when (play) {
            PartPlay.WAITS_FOR_DOWNLOAD -> FileMissing(file, playWhenPossible)
            PartPlay.WAITS_FOR_NETWORK -> StreamWaits(file, wifi = false, playsWhenBack = playWhenPossible)
            PartPlay.WAITS_FOR_WIFI -> StreamWaits(file, wifi = true, playsWhenBack = playWhenPossible)
            PartPlay.ON_PHONE, PartPlay.STREAMED -> null
        }

        private val NETWORK_ERRORS = setOf(
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
        )

        private val UNREACHABLE_ERRORS = setOf(
            PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED,
            PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE,
            PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
        )

        private val DECODE_ERRORS = setOf(
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        )
    }
}
