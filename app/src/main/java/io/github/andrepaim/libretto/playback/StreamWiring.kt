package io.github.andrepaim.libretto.playback

import io.github.andrepaim.libretto.data.DownloadState
import io.github.andrepaim.libretto.data.Downloads
import io.github.andrepaim.libretto.data.PlayerState
import io.github.andrepaim.libretto.download.AudioDownloads
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/** What the container needs to stream the open recording (AppContainer's `wire`). */
object StreamWiring {
    /**
     * The open recording's [StreamConditions] as they change: the network its download sees (one
     * callback for every recording, `SystemNetwork.changes`) and the person's mobile-data answer
     * for it. Null, so nothing streams, for downloads that know neither (the stand-ins of fake/).
     */
    fun conditions(downloads: Downloads): Flow<StreamConditions?> =
        (downloads as? AudioDownloads)?.detail
            ?.map { StreamConditions.of(it.currentNetwork, it.mobileAllowed) }
            ?.distinctUntilChanged()
            ?: flowOf(null)

    /**
     * A prepared recording's part heard by streaming is downloaded too, so that read-along can start
     * (P21, confirm 13; [StreamRule.downloadsWhileStreaming]): [start] is called once, the first time
     * playback goes on in a streamed part while nothing of the recording was downloaded or started.
     * Once only, so a download the person paused or cancelled is not started again behind their back.
     */
    suspend fun downloadWhileStreaming(player: StateFlow<PlayerState>, recording: StateFlow<Recording?>, download: StateFlow<DownloadState>, start: () -> Unit) {
        combine(player, recording, download) { s, r, d ->
            s.isPlaying && d == DownloadState.NotDownloaded &&
                StreamRule.downloadsWhileStreaming(prepared = true, r?.files?.getOrNull(s.fileIndex)?.play ?: PartPlay.WAITS_FOR_DOWNLOAD)
        }.first { it }
        start()
    }
}
