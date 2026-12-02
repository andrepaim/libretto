package io.github.andrepaim.libretto.playback

import androidx.media3.common.PlaybackException

/**
 * Why nothing is playing when something should be. Each pauses playback (nothing is left
 * "playing" in silence) and stays until the person plays, seeks or chooses a part again.
 */
sealed interface PlaybackIssue {
    /**
     * File [file] is not on the phone, or no longer is: it needs downloading (no streaming in this
     * build). [playsWhenDownloaded]: playback was asked for, and starts when the part has been
     * downloaded and checked.
     */
    data class FileMissing(val file: Int, val playsWhenDownloaded: Boolean = false) : PlaybackIssue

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
