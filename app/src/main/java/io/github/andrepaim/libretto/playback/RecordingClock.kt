package io.github.andrepaim.libretto.playback

/** A place in the recording: the audio file by its index in listening order, and milliseconds into it. */
data class FilePoint(val file: Int, val ms: Long)

/**
 * Maps between a place in one file and a place in the whole recording, from each file's length
 * in listening order (the pack's `duration_ms`). Seeking by an amount uses it to cross file
 * boundaries both ways; the ends of the recording stop it. Immutable; no Android.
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

    /** [point] inside the recording: a file index outside it is the nearer end, a time outside its file the nearer edge. */
    fun clamp(point: FilePoint): FilePoint = when {
        durations.isEmpty() -> FilePoint(0, 0)
        point.file < 0 -> FilePoint(0, 0)
        point.file >= durations.size -> FilePoint(durations.size - 1, durations.last())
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
    fun seekBy(from: FilePoint, deltaMs: Long): FilePoint = at(toRecording(from) + deltaMs)
}
