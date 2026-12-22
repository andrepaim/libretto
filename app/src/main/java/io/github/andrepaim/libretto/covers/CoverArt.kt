package io.github.andrepaim.libretto.covers

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import io.github.andrepaim.libretto.data.Settings
import io.github.andrepaim.libretto.download.NetworkAccess
import io.github.andrepaim.libretto.download.SystemNetwork
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.shareIn
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient

/** Covers may be missing. A connection becoming usable lets visible tiles try again. */
interface CoverArt {
    val connected: Flow<Boolean>
    suspend fun load(id: String, online: Boolean): Bitmap?
}

internal fun canFetchCover(network: NetworkAccess?, loaded: Boolean, wifiOnly: Boolean) =
    loaded && network != null && !network.blocked && !network.metered && (!wifiOnly || network.wifi)

internal class ArchiveCovers(
    app: Context,
    client: OkHttpClient,
    settings: Settings,
    changes: Flow<NetworkAccess?>,
    scope: CoroutineScope,
) : CoverArt {
    override val connected = combine(
        changes.onStart { emit(SystemNetwork.current(app)) }, settings.loaded, settings.wifiOnly,
    ) { network, loaded, wifiOnly -> canFetchCover(network, loaded, wifiOnly) }
        .distinctUntilChanged()
        .shareIn(scope, SharingStarted.WhileSubscribed(5_000, replayExpirationMillis = 0), replay = 1)

    private val http = client.newBuilder()
        .followSslRedirects(false)
        .callTimeout(15, TimeUnit.SECONDS)
        .addNetworkInterceptor { chain ->
            val url = chain.request().url
            if (!url.isHttps || (url.host != "archive.org" && !url.host.endsWith(".archive.org"))) {
                throw IOException("Unexpected cover redirect")
            }
            chain.proceed(chain.request())
        }.build()

    private val cache = CoverCache(
        dir = File(app.cacheDir, "covers"),
        index = {
            app.assets.open("covers.tsv").bufferedReader().useLines { rows ->
                rows.associate { it.substringBefore('\t') to it.substringAfter('\t') }
            }
        },
        fetch = { path ->
            // Recheck after waiting for a download slot. Never fetch a whole shelf on mobile data.
            if (canFetchCover(SystemNetwork.current(app), settings.loaded.value, settings.wifiOnly.value)) {
                fetchCover(http, "https://archive.org/download/$path".toHttpUrl())
            } else null
        },
        decode = ::decodeCover,
    )

    override suspend fun load(id: String, online: Boolean) = cache.load(id, online)
}

/** The usual cover is 300 px square. Reject implausible headers and downsample larger scans. */
internal fun decodeCover(bytes: ByteArray): Bitmap? {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    val side = maxOf(options.outWidth, options.outHeight)
    if (options.outMimeType != "image/jpeg" || minOf(options.outWidth, options.outHeight) < 32 || side > 4096) return null
    options.inJustDecodeBounds = false
    options.inSampleSize = 1
    while (side / options.inSampleSize > 400) options.inSampleSize *= 2
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
}
