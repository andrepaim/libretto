package io.github.andrepaim.libretto.ui

import java.util.Locale
import kotlin.math.roundToLong

/** Times, lengths and sizes written the way the mockups write them. English only for now. */
object Format {
    /** "1:41", "11:56", "1:02:03". */
    fun clock(ms: Long): String {
        val total = ms.coerceAtLeast(0) / 1000
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) "%d:%02d:%02d".format(Locale.ROOT, h, m, s) else "%d:%02d".format(Locale.ROOT, m, s)
    }

    /** "−8:44", with a true minus sign. */
    fun remaining(ms: Long): String = "−" + clock(ms)

    /** "1 h 31 min", "45 min", "2 h"; rounded to the minute, never below 1 min. */
    fun length(ms: Long): String {
        val minutes = (ms / 60_000.0).roundToLong().coerceAtLeast(1)
        val h = minutes / 60
        val m = minutes % 60
        return when {
            h == 0L -> "$m min"
            m == 0L -> "$h h"
            else -> "$h h $m min"
        }
    }

    /** "41 MB" from 10 MB up; one decimal below. Megabytes of 1,000,000 bytes, as Android shows them. */
    fun megabytes(bytes: Long): String {
        val mb = bytes / 1_000_000.0
        return if (mb >= 10) "${mb.roundToLong()} MB" else "%.1f MB".format(Locale.ROOT, mb)
    }

    /** How far [done] is of [total], 0 to 1; null when the total is not known, or is less than what is done (part sizes not known). */
    fun fractionOf(done: Long, total: Long): Float? = if (total > 0 && done <= total) done.toFloat() / total else null

    /** "9.6 MB of 41 MB"; only "52 MB" when the total cannot be trusted ([fractionOf] is null). */
    fun bytesOf(done: Long, total: Long): String = if (fractionOf(done, total) != null) "${megabytes(done)} of ${megabytes(total)}" else megabytes(done)

    fun percent(part: Long, whole: Long): Int = if (whole <= 0) 0 else (part * 100 / whole).toInt().coerceIn(0, 100)

    /** "Read by A", "Read by A and B", "Read by A, B and C"; null without readers. */
    fun readBy(readers: List<String>): String? = when (readers.size) {
        0 -> null
        1 -> "Read by ${readers[0]}"
        else -> "Read by ${readers.dropLast(1).joinToString(", ")} and ${readers.last()}"
    }
}
