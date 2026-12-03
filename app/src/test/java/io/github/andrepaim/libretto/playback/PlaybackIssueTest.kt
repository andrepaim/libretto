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

    @Test fun aStreamTheArchiveRefusesSaysWhatItAnswered() {
        for (code in listOf(404, 410, 403, 500, 503)) {
            assertEquals(PlaybackIssue.StreamFailed(2, code),
                PlaybackIssue.ofStream(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, code, file = 2, now = PartPlay.STREAMED, wasPlaying = true))
        }
        assertEquals(PlaybackIssue.StreamFailed(0, 416),
            PlaybackIssue.ofStream(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE, null, file = 0, now = PartPlay.STREAMED, wasPlaying = false))
        // Plain HTTP refused by Android: it cannot be reached either.
        assertEquals(PlaybackIssue.StreamFailed(1, null),
            PlaybackIssue.ofStream(PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED, null, file = 1, now = PartPlay.STREAMED, wasPlaying = true))
    }

    @Test fun aConnectionCutShortAsTheNetworkGoesWaitsForItRatherThanBlamingTheArchive() {
        // The body ended before its length (Media3: read position out of range) with no answer of
        // the archive's, and the rule says the network is gone: it was the network, not a 416.
        assertEquals(PlaybackIssue.StreamWaits(0, wifi = false, playsWhenBack = true),
            PlaybackIssue.ofStream(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE, null, file = 0, now = PartPlay.WAITS_FOR_NETWORK, wasPlaying = true))
        // An answer of 416 the archive did give stands.
        assertEquals(PlaybackIssue.StreamFailed(0, 416),
            PlaybackIssue.ofStream(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE, 416, file = 0, now = PartPlay.WAITS_FOR_NETWORK, wasPlaying = true))
    }

    @Test fun aStreamThatLostTheNetworkWaitsForItAndGoesOnIfItWasPlaying() {
        for (code in listOf(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT)) {
            assertEquals(PlaybackIssue.StreamWaits(3, wifi = false, playsWhenBack = true),
                PlaybackIssue.ofStream(code, null, file = 3, now = PartPlay.WAITS_FOR_NETWORK, wasPlaying = true))
            assertEquals(PlaybackIssue.StreamWaits(3, wifi = false, playsWhenBack = false),
                PlaybackIssue.ofStream(code, null, file = 3, now = PartPlay.WAITS_FOR_NETWORK, wasPlaying = false))
            // On mobile data that is not allowed: it waits for Wi-Fi.
            assertEquals(PlaybackIssue.StreamWaits(3, wifi = true, playsWhenBack = true),
                PlaybackIssue.ofStream(code, null, file = 3, now = PartPlay.WAITS_FOR_WIFI, wasPlaying = true))
            // The phone has a network and the archive did not answer: the part cannot be reached.
            assertEquals(PlaybackIssue.StreamFailed(3, null),
                PlaybackIssue.ofStream(code, null, file = 3, now = PartPlay.STREAMED, wasPlaying = true))
        }
    }

    @Test fun aStreamThatIsNotAudioCannotBeDecodedAndAnythingElseCannotPlay() {
        assertEquals(PlaybackIssue.CannotDecode(1),
            PlaybackIssue.ofStream(PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED, null, file = 1, now = PartPlay.STREAMED, wasPlaying = true))
        assertEquals(PlaybackIssue.CannotPlay(1, PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED),
            PlaybackIssue.ofStream(PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED, null, file = 1, now = PartPlay.STREAMED, wasPlaying = true))
    }

    @Test fun aPartThatWaitsSaysForWhat() {
        assertEquals(PlaybackIssue.FileMissing(0, playsWhenDownloaded = true), PlaybackIssue.waiting(0, PartPlay.WAITS_FOR_DOWNLOAD, playWhenPossible = true))
        assertEquals(PlaybackIssue.FileMissing(0), PlaybackIssue.waiting(0, PartPlay.WAITS_FOR_DOWNLOAD, playWhenPossible = false))
        assertEquals(PlaybackIssue.StreamWaits(1, wifi = false, playsWhenBack = true), PlaybackIssue.waiting(1, PartPlay.WAITS_FOR_NETWORK, playWhenPossible = true))
        assertEquals(PlaybackIssue.StreamWaits(1, wifi = true, playsWhenBack = false), PlaybackIssue.waiting(1, PartPlay.WAITS_FOR_WIFI, playWhenPossible = false))
        assertEquals(null, PlaybackIssue.waiting(1, PartPlay.STREAMED, playWhenPossible = true))
        assertEquals(null, PlaybackIssue.waiting(1, PartPlay.ON_PHONE, playWhenPossible = true))
    }

    @Test fun anythingElseIsAFailureToPlay() {
        assertEquals(PlaybackIssue.CannotPlay(1, PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED),
            PlaybackIssue.of(PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED, file = 1, fileExists = true))
        assertEquals(PlaybackIssue.CannotPlay(0, PlaybackException.ERROR_CODE_IO_NO_PERMISSION),
            PlaybackIssue.of(PlaybackException.ERROR_CODE_IO_NO_PERMISSION, file = 0, fileExists = true))
    }
}
