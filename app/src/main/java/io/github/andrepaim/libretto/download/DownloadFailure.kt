package io.github.andrepaim.libretto.download

import libretto.core.FileFit
import java.io.IOException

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
