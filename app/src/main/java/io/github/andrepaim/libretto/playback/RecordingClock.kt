package io.github.andrepaim.libretto.playback

/** A place in the recording: the audio file by its index in listening order, and milliseconds into it. */
data class FilePoint(val file: Int, val ms: Long)

/**
 * Maps between a place in one file and a place in the whole recording, from each file's length
 * in listening order (the pack's `duration_ms`, or the catalog's stated length). Seeking by an
 * amount uses it to cross file boundaries both ways; the ends of the recording stop it. Immutable;
 * no Android.
 *
 * A length of 0 is not known (the catalog says 0 seconds when LibriVox gives no playtime,
 * docs/formats.md section 15): a place in such a file is never clamped to its length, a seek stays
 * inside it (it cannot be crossed by an amount, nor entered backwards), and it is never taken to
 * have ended. The player's own length replaces it once known (PlaybackDirector).
 */
class RecordingClock(durationsMs: List<Long>) {
    private val durations: LongArray = LongArray(durationsMs.size) { durationsMs[it].coerceAtLeast(0) }

    /** starts[i] is where file i begins in the recording; starts[n] is its length. */
    private val starts: LongArray = LongArray(durations.size + 1).also {
        for (i in durations.indices) it[i + 1] = it[i] + durations[i]
    }

    val fileCount: Int get() = durations.size
    val totalMs: Long get() = starts[durations.size]

    fun durationOf(file: Int): Long = durations.getOrElse(file) { 0 }

    /** Whether file [file]'s length is known (not 0). */
    fun known(file: Int): Boolean = durations.getOrElse(file) { 0 } > 0

    /** [point] inside the recording: a file index outside it is the nearer end, a time outside its file the nearer edge. */
    fun clamp(point: FilePoint): FilePoint = when {
        durations.isEmpty() -> FilePoint(0, 0)
        point.file < 0 -> FilePoint(0, 0)
        point.file >= durations.size -> FilePoint(durations.size - 1, durations.last())
        !known(point.file) -> FilePoint(point.file, point.ms.coerceAtLeast(0))
        else -> FilePoint(point.file, point.ms.coerceIn(0, durations[point.file]))
    }

    fun toRecording(point: FilePoint): Long {
        val p = clamp(point)
        return starts[p.file] + p.ms
    }

    /**
     * The file holding [recordingMs]. A boundary belongs to the file that starts there; the end of
     * the recording is the last file at its end.
     */
    fun at(recordingMs: Long): FilePoint {
        if (durations.isEmpty()) return FilePoint(0, 0)
        val ms = recordingMs.coerceIn(0, totalMs)
        if (ms == totalMs) return FilePoint(durations.size - 1, durations.last())
        // The last file whose start is at or before ms (binary search over starts[0 until n]).
        var lo = 0
        var hi = durations.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (starts[mid] <= ms) lo = mid else hi = mid - 1
        }
        return FilePoint(lo, ms - starts[lo])
    }

    /** [from] moved by [deltaMs] of audio, across file boundaries, stopping at the ends of the recording. */
    fun seekBy(from: FilePoint, deltaMs: Long): FilePoint {
        if (durations.isEmpty()) return FilePoint(0, 0)
        val start = clamp(from)
        var file = start.file
        var ms = start.ms + deltaMs
        while (true) {
            if (ms < 0) {
                // Before the file's start: into the one before, unless its length is not known.
                if (file == 0 || !known(file - 1)) return FilePoint(file, 0)
                file--
                ms += durations[file]
                continue
            }
            if (!known(file)) return FilePoint(file, ms)
            if (ms < durations[file] || file == durations.size - 1) return FilePoint(file, ms.coerceAtMost(durations[file]))
            ms -= durations[file]
            file++
        }
    }
}
