package libretto.core

import java.io.FilterInputStream
import java.io.InputStream
import java.security.MessageDigest

/**
 * Checksums as the pack records them: lower-case hex. Audio files are named by SHA-1
 * (`recording.files[].sha1`), texts by SHA-256. `java.security.MessageDigest` provides both on a
 * desktop JVM and on every Android release.
 */
object Checksums {
    const val SHA1 = "SHA-1"
    const val SHA256 = "SHA-256"

    /** A finished digest, with the number of bytes it covers. */
    data class Digest(val hex: String, val size: Long)

    fun hex(bytes: ByteArray): String {
        val out = CharArray(bytes.size * 2)
        val digits = "0123456789abcdef"
        for ((i, b) in bytes.withIndex()) {
            out[2 * i] = digits[(b.toInt() shr 4) and 0xf]
            out[2 * i + 1] = digits[b.toInt() and 0xf]
        }
        return String(out)
    }

    fun sha1Hex(bytes: ByteArray): String = hex(MessageDigest.getInstance(SHA1).digest(bytes))
    fun sha256Hex(bytes: ByteArray): String = hex(MessageDigest.getInstance(SHA256).digest(bytes))

    /** [s] encoded as UTF-8, as the tools encode a text before its checksum. */
    fun utf8(s: String): ByteArray = s.toByteArray(Charsets.UTF_8)

    /**
     * For the downloader: give it each piece written to the file, then [finish]. Not thread-safe;
     * one download, one sink.
     */
    class Sink(algorithm: String = SHA1) {
        private val md = MessageDigest.getInstance(algorithm)
        private var size = 0L

        fun update(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size) {
            md.update(bytes, offset, length)
            size += length
        }

        fun finish(): Digest = Digest(hex(md.digest()), size)
    }

    /** Reads [stream] to its end (it is not closed) and gives its digest and length. */
    fun digest(stream: InputStream, algorithm: String = SHA1): Digest {
        val sink = Sink(algorithm)
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val n = stream.read(buffer)
            if (n < 0) break
            sink.update(buffer, 0, n)
        }
        return sink.finish()
    }

    /** Passes [input] through unchanged and digests what was read; call [result] at the end. */
    class DigestingStream(input: InputStream, algorithm: String = SHA1) : FilterInputStream(input) {
        private val sink = Sink(algorithm)

        override fun read(): Int {
            val b = super.read()
            if (b >= 0) sink.update(byteArrayOf(b.toByte()), 0, 1)
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = super.read(b, off, len)
            if (n > 0) sink.update(b, off, n)
            return n
        }

        override fun skip(n: Long): Long = throw UnsupportedOperationException("skipping would leave bytes out of the checksum")
        override fun markSupported() = false

        fun result(): Digest = sink.finish()
    }
}
