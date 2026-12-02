package io.github.andrepaim.libretto.catalog

import libretto.core.catalog.CatalogHeader
import libretto.core.catalog.CatalogKeeper
import libretto.core.catalog.CatalogProblem
import libretto.core.catalog.TakeInResult
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.GZIPInputStream

sealed class RefreshResult {
    data class Switched(val header: CatalogHeader) : RefreshResult()
    data class Unchanged(val reason: String) : RefreshResult()
    data class Refused(val problems: List<CatalogProblem>) : RefreshResult()
    data class Failed(val message: String) : RefreshResult()

    companion object {
        fun of(r: TakeInResult): RefreshResult = when (r) {
            is TakeInResult.Taken -> Switched(r.catalog.header)
            is TakeInResult.Unchanged -> Unchanged(r.reason)
            is TakeInResult.Refused -> Refused(r.problems)
            is TakeInResult.Failed -> Failed(r.message)
        }
    }
}

/**
 * Refreshes the catalog from a published address (shape 1, plain or gzip-compressed): downloads it
 * whole into [downloads], then lets [keeper] verify it and switch to it. A failed download, a
 * refused file or a catalog that is not newer changes nothing, and the download is removed either
 * way. No address is configured yet: the catalog is not published until the rights rule is decided.
 */
class CatalogRefresher(private val client: OkHttpClient, private val keeper: CatalogKeeper, private val downloads: File) {
    fun refresh(url: String): RefreshResult = RefreshResult.of(refreshTaking(url))

    internal fun refreshTaking(url: String): TakeInResult {
        if (!downloads.isDirectory && !downloads.mkdirs()) return TakeInResult.Failed("Cannot create $downloads")
        val file = File(downloads, "catalog-${System.nanoTime()}.download")
        try {
            val request = try {
                Request.Builder().url(url).build()
            } catch (e: IllegalArgumentException) {
                return TakeInResult.Failed("Not an address: $url")
            }
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return TakeInResult.Failed("The catalog address answered ${response.code}")
                val body = response.body ?: return TakeInResult.Failed("The catalog address sent nothing")
                file.outputStream().use { out -> body.byteStream().copyTo(out, 1 shl 16) }
            }
            return keeper.takeIn { plain(file.inputStream()) }
        } catch (e: IOException) {
            return TakeInResult.Failed("The catalog could not be downloaded: ${e.message}")
        } finally {
            file.delete()
        }
    }

    /** The bytes of the catalog, uncompressed when they are gzip's. */
    private fun plain(stream: InputStream): InputStream {
        val buffered = BufferedInputStream(stream, 1 shl 16)
        buffered.mark(2)
        val a = buffered.read()
        val b = buffered.read()
        buffered.reset()
        return if (a == 0x1f && b == 0x8b) BufferedInputStream(GZIPInputStream(buffered, 1 shl 16), 1 shl 16) else buffered
    }
}
