package io.github.andrepaim.libretto.playback

import androidx.media3.common.PlaybackParameters
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertFalse
import org.junit.Test
import java.lang.reflect.Proxy

/**
 * The director over a stand-in ExoPlayer that has no media (a JVM test cannot make a real one):
 * every call is answered with nothing, a zero or false, as an empty, idle, paused player answers.
 */
class PlaybackDirectorTest {
    private fun emptyPlayer(): ExoPlayer = Proxy.newProxyInstance(ExoPlayer::class.java.classLoader, arrayOf(ExoPlayer::class.java)) { _, method, _ ->
        when (method.returnType) {
            java.lang.Integer.TYPE -> 0
            java.lang.Long.TYPE -> 0L
            java.lang.Boolean.TYPE -> false
            java.lang.Float.TYPE -> 1f
            PlaybackParameters::class.java -> PlaybackParameters.DEFAULT
            else -> null
        }
    } as ExoPlayer

    @org.junit.Ignore("issue pending: A recording with no parts crashes the playback service on its first update")
    @Test fun aRecordingWithNoPartsCanBeUpdated() {
        // Review round 2, area A, finding 3 (issue #30's fix covered the screens only). The container
        // loads an open recording with no parts (load handles it), then sends an update whenever the
        // network, the catalog's listing or the files change; update passes the size check (0 parts,
        // 0 items) and reads the current part of an empty list.
        val hub = PlaybackHub()
        val director = PlaybackDirector(emptyPlayer(), hub, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined), now = { 0L })
        val empty = Recording("70001", "No parts", null, emptyList())
        director.load(empty, FilePoint(0, 0))
        director.update(empty)
        assertFalse(hub.state.value.loaded)
    }
}
