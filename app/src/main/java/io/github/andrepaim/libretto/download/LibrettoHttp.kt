// The HTTP client of the audio download. The User-Agent interceptor and the choice of OkHttp follow
// DistillPod's DistillPodApplication.kt at commit 8b204f715d3d175b49089420c0f31e17b79effee
// (GPL-3.0-only).
package io.github.andrepaim.libretto.download

import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

object LibrettoHttp {
    /**
     * "Libretto/<version> (Android)": the app and its version, nothing about the person or the
     * phone. One connection is kept, since the downloads run one file at a time.
     */
    fun userAgent(appVersion: String) = "Libretto/$appVersion (Android)"

    fun client(appVersion: String): OkHttpClient {
        val agent = userAgent(appVersion)
        return OkHttpClient.Builder()
            .addInterceptor { chain -> chain.proceed(chain.request().newBuilder().header("User-Agent", agent).build()) }
            .connectionPool(ConnectionPool(1, 5, TimeUnit.MINUTES))
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }
}

/**
 * How patient the download is with archive.org, and how little it asks of it: a few spaced retries
 * at most, never a loop. All delays are in milliseconds.
 */
data class Politeness(
    /** Waits after a 429 or a 5xx without `Retry-After`; one try more than waits, then the file fails. */
    val busyBackoffMs: List<Long> = listOf(30_000, 60_000, 120_000),
    /** Waits after a broken connection, before resuming from the partial file. */
    val networkBackoffMs: List<Long> = listOf(2_000, 10_000, 30_000),
    /** The longest `Retry-After` honoured by waiting; a longer one fails the file at once, saying how long. */
    val maxWaitMs: Long = 5 * 60_000,
    /** Times a file may start over because the server's answer to a resumed request did not fit. */
    val maxRestarts: Int = 2,
    /** Free space kept beyond the file itself, so the download never fills the phone. */
    val spaceMarginBytes: Long = 8_000_000,
)
