package io.github.andrepaim.libretto.playback

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.mp3.Mp3Extractor
import io.github.andrepaim.libretto.download.LibrettoHttp

/**
 * How a streamed part is read (PartSources): over HTTPS from its address, with the app's
 * User-Agent ("Libretto/<version> (Android)", as downloads send it: the app and nothing about the
 * person), following the Internet Archive's redirect from `archive.org/download/…` to its storage
 * server. Nothing is cached on the phone: what is streamed lives only in the player's buffer, a
 * few tens of seconds ahead ([androidx.media3.exoplayer.DefaultLoadControl]), so what "My books"
 * says Libretto holds on the phone stays true.
 *
 * **Seeking.** The exact seek of files ([Mp3Extractor.FLAG_ENABLE_INDEX_SEEKING]) reads the part
 * from its start up to the place: at 64 kbit/s that is 480 KB a minute, so resuming at 25:00 of a
 * part would fetch 12 MB before a sound is heard (seconds on a good Wi-Fi, a minute or more on a
 * slow mobile connection), and the data is spent again on every seek beyond what was read. A
 * stream seeks instead by the MP3 file's own header (LAME's Info header of a constant-bitrate
 * file, a Xing or VBRI table) or, without one, by its constant bitrate: one request with a Range
 * header at the byte the place falls on. LibriVox's files are constant-bitrate MP3s, where that
 * byte is exact to within one MP3 frame (about 26 ms), so a seek and a resumed place are as exact
 * as the place's milliseconds need; in a variable-bitrate file a seek lands within about 1% of
 * the part's length of the place asked (a Xing table has 100 points).
 */
@OptIn(UnstableApi::class)
internal object StreamSources {
    /** Seek by the file's header, or by its constant bitrate when it has none (see the class comment). */
    const val EXTRACTOR_FLAGS = Mp3Extractor.FLAG_ENABLE_CONSTANT_BITRATE_SEEKING

    const val CONNECT_TIMEOUT_MS = 15_000
    const val READ_TIMEOUT_MS = 20_000

    /**
     * The HTTP side. Redirects are followed by Media3 itself, carrying the User-Agent and the
     * Range header to the storage server; one from HTTPS to plain HTTP would still be refused by
     * Android, which allows no plain HTTP to the Archive.
     */
    fun http(userAgent: String): HttpDataSource.Factory = DefaultHttpDataSource.Factory()
        .setUserAgent(userAgent)
        .setConnectTimeoutMs(CONNECT_TIMEOUT_MS)
        .setReadTimeoutMs(READ_TIMEOUT_MS)
        .setAllowCrossProtocolRedirects(true)

    fun of(context: Context, userAgent: String = LibrettoHttp.userAgent(appVersion(context))): MediaSource.Factory =
        ProgressiveMediaSource.Factory(
            DefaultDataSource.Factory(context, http(userAgent)),
            DefaultExtractorsFactory().setMp3ExtractorFlags(EXTRACTOR_FLAGS),
        ).setLoadErrorHandlingPolicy(StreamLoadErrors())

    private fun appVersion(context: Context): String =
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "unknown"
}

/**
 * Media3's retries (a few, a second or more apart, then the player's error), except for an answer
 * that trying again will not change: a 404 or another refusal is reported at once ([StreamRetry]),
 * so a missing file costs the Archive one request and the person no wait.
 */
@OptIn(UnstableApi::class)
internal class StreamLoadErrors : DefaultLoadErrorHandlingPolicy() {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        val e = loadErrorInfo.exception
        if (e is HttpDataSource.InvalidResponseCodeException && StreamRetry.isFinal(e.responseCode)) return C.TIME_UNSET
        return super.getRetryDelayMsFor(loadErrorInfo)
    }
}

/** Which of the archive's answers to a stream are final. */
object StreamRetry {
    /** A refusal (4xx) other than a timeout (408) or "too many requests" (429): asking again gives the same answer. */
    fun isFinal(httpCode: Int): Boolean = httpCode in 400..499 && httpCode != 408 && httpCode != 429
}
