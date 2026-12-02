package io.github.andrepaim.libretto.download

import libretto.core.FileFit
import java.io.IOException
import java.util.Locale

/**
 * Why one file's download ended without a verified file. Each kind is a different thing to tell the
 * person, and a different answer to "will trying again help?" ([retryable]).
 */
sealed class DownloadFailure(val index: Int, message: String, cause: Throwable? = null) : Exception(message, cause) {
    /** Whether the same request later can succeed. */
    abstract val retryable: Boolean

    /**
     * The bytes arrived but are not the bytes the pack's timings were made from ([fit] says how they
     * differ). They were deleted. Trying again fetches the same bytes, so it cannot help.
     */
    class NotTheAudio(index: Int, val fit: FileFit) : DownloadFailure(index, "file $index is not the pack's: $fit") {
        override val retryable get() = false
    }

    /** The connection failed or broke, more than the few spaced retries allowed. The partial file is kept. */
    class Network(index: Int, cause: IOException) : DownloadFailure(index, "network: ${cause.message}", cause) {
        override val retryable get() = true
    }

    /** The archive answered with an error that is not about being busy: 404, 410, 403 and the like. */
    class Unavailable(index: Int, val code: Int) : DownloadFailure(index, "HTTP $code") {
        override val retryable get() = false
    }

    /**
     * The archive answered 429 or 5xx after the allowed waits, or asked for a wait ([retryAfterMs])
     * longer than Libretto keeps a download waiting.
     */
    class ArchiveBusy(index: Int, val retryAfterMs: Long?) : DownloadFailure(index, "busy, retry after $retryAfterMs ms") {
        override val retryable get() = true
    }

    /** The phone could not store the file: [noSpace] when it is full, else the folder could not be written. */
    class Storage(index: Int, val noSpace: Boolean, val neededBytes: Long, cause: Throwable? = null) :
        DownloadFailure(index, if (noSpace) "no space for $neededBytes bytes" else "cannot write: ${cause?.message}", cause) {
        override val retryable get() = noSpace
    }
}

/** The failures in words, for `DownloadState.Failed` and the book page. A file is a "part" there. */
object FailureWords {
    fun of(failure: DownloadFailure): String {
        val part = "Part ${failure.index + 1}"
        return when (failure) {
            is DownloadFailure.NotTheAudio -> {
                val how = when (failure.fit) {
                    is FileFit.SizeDiffers -> "its size differs"
                    is FileFit.ChecksumDiffers -> "its checksum differs"
                    else -> "the prepared edition has no such part"
                }
                "$part is not the audio this read-along was prepared for ($how): the archive's file has changed since. " +
                    "It was not kept, and trying again will not help."
            }
            is DownloadFailure.Network ->
                "The download stopped during ${part.lowercase(Locale.ROOT)}: the connection was lost. Try again; it continues where it stopped."
            is DownloadFailure.Unavailable ->
                if (failure.code == 404 || failure.code == 410) "$part is not on the archive any more (HTTP ${failure.code}). Trying again is unlikely to help."
                else "$part could not be downloaded: the archive answered HTTP ${failure.code}. Trying again later may help."
            is DownloadFailure.ArchiveBusy -> {
                val wait = failure.retryAfterMs?.let { " about ${minutes(it)}" } ?: ""
                "The archive is busy and asked Libretto to wait$wait. Try again later; the download continues where it stopped."
            }
            is DownloadFailure.Storage ->
                if (failure.noSpace) "There is not enough free space on the phone for the audio: about ${megabytes(failure.neededBytes)} more is needed. Free some space and try again."
                else "The audio could not be saved on the phone (${failure.cause?.message ?: "the folder cannot be written"}). Trying again may not help."
        }
    }

    /** A file that was verified once and whose bytes on the phone have since changed. */
    fun changedOnPhone(index: Int): String =
        "Part ${index + 1} on the phone is no longer the audio this read-along was prepared for: it changed after it was downloaded. Download again to replace it."

    private fun minutes(ms: Long): String {
        val m = (ms + 59_999) / 60_000
        return if (m <= 1) "a minute" else "$m minutes"
    }

    fun megabytes(bytes: Long): String = String.format(Locale.ROOT, "%.1f MB", bytes / 1_000_000.0)
}
