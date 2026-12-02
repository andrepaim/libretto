package io.github.andrepaim.libretto.playback

import androidx.media3.common.PlaybackException
import org.junit.Assert.assertEquals
import org.junit.Test

/** What cannot play becomes a state the screen can show. */
class PlaybackIssueTest {
    @Test fun aFileThatIsNotThereIsMissing() {
        assertEquals(PlaybackIssue.FileMissing(2), PlaybackIssue.of(PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND, file = 2, fileExists = false))
        // Whatever the player says, a file that is not on the phone is missing.
        assertEquals(PlaybackIssue.FileMissing(0), PlaybackIssue.of(PlaybackException.ERROR_CODE_UNSPECIFIED, file = 0, fileExists = false))
    }

    @Test fun aFileThatCannotBeReadOrDecodedCannotBeDecoded() {
        for (code in listOf(
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        )) assertEquals(PlaybackIssue.CannotDecode(1), PlaybackIssue.of(code, file = 1, fileExists = true))
    }

    @Test fun anythingElseIsAFailureToPlay() {
        assertEquals(PlaybackIssue.CannotPlay(1, PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED),
            PlaybackIssue.of(PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED, file = 1, fileExists = true))
        assertEquals(PlaybackIssue.CannotPlay(0, PlaybackException.ERROR_CODE_IO_NO_PERMISSION),
            PlaybackIssue.of(PlaybackException.ERROR_CODE_IO_NO_PERMISSION, file = 0, fileExists = true))
    }
}
