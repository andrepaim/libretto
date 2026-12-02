package io.github.andrepaim.libretto.playback

import io.github.andrepaim.libretto.data.PlayerState
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * What the playback service and the app's [ServicePlayer] share inside one process. Commands go
 * to the service through its media session (so the lock screen, the notification and a headset
 * drive the same player); what the session cannot carry comes back here: the position at the
 * service's own cadence, the issue, the skipped notice, the sleep timer and the moments to save.
 * Written on the main thread only.
 */
class PlaybackHub {
    /** The recording the app last loaded; the service builds its playlist from it. */
    val recording = MutableStateFlow<Recording?>(null)

    /** The setting "Skip checked LibriVox notices" (approved choice 15: on by default). */
    val skipNotices = MutableStateFlow(true)

    val state = MutableStateFlow(PlayerState())
    val issue = MutableStateFlow<PlaybackIssue?>(null)

    /** The last checked skip jumped over, for "Skipped the LibriVox notice (0:18) · Play it". */
    val skipped = MutableStateFlow<SkippedNotice?>(null)
    val sleep = MutableStateFlow<SleepStatus?>(null)

    /**
     * The moments to save the place. The last one is replayed to a new collector; a slow
     * collector loses the oldest, never the newest.
     */
    val saves = MutableSharedFlow<SavePoint>(replay = 1, extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    companion object {
        /** The one the service uses. */
        val shared = PlaybackHub()
    }
}
