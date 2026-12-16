package io.github.andrepaim.libretto.ui.player

import io.github.andrepaim.libretto.data.BookState
import io.github.andrepaim.libretto.data.InstalledBook

/** A playable interval within a LibriVox file. All positions are in the original audio. */
data class AudioChapter(val title: String, val file: Int, val ms: Long, val durationMs: Long) {
    fun elapsed(positionMs: Long): Long = (positionMs - ms).coerceIn(0L, durationMs)

    fun seekFraction(fraction: Float, fileDuration: Long): Float =
        if (fileDuration <= 0) 0f else (ms + durationMs * fraction.coerceIn(0f, 1f)) / fileDuration
}

internal data class ChapterStart(val title: String, val file: Int, val ms: Long, val continues: String? = null)

object AudioChapters {
    /** The same chapter ordering for the player and recording details. Only trusted files may be subdivided. */
    fun forBook(book: BookState.Ready, linked: Set<Int>): List<AudioChapter> = build(
        book.book.files.mapIndexed { index, file -> PlayerPart(file.title, file.durationMs, null, index in linked) },
        starts(book.installed),
        linked,
    )

    /** Skip enclosing headings such as the book title. Find each leaf's first timed sentence, including a spoken heading. */
    internal fun starts(installed: InstalledBook?): List<ChapterStart> {
        val text = installed?.edition?.included ?: return emptyList()
        val rows = text.sentences
        val leaves = text.chapters.filterIndexed { i, chapter ->
            val next = text.chapters.getOrNull(i + 1)
            next == null || next.start >= chapter.end || next.level <= chapter.level
        }
        val leafIds = leaves.mapTo(mutableSetOf()) { it.id }
        return leaves.mapNotNull { chapter ->
            var lo = 0
            var hi = rows.size
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (rows.start(mid) < chapter.start) lo = mid + 1 else hi = mid
            }
            while (lo < rows.size && rows.start(lo) < chapter.end) {
                val time = installed.timeline.timeOf(rows.id(lo++)) ?: continue
                if (time.endMs <= time.startMs) continue
                val opening = installed.timeline.firstSentenceOf(time.file)?.let(text::chapterOfSentence)
                val continued = opening?.takeIf { it.id != chapter.id && it.id in leafIds }?.title
                return@mapNotNull ChapterStart(chapter.title, time.file, time.startMs, continued)
            }
            null
        }
    }

    internal fun build(parts: List<PlayerPart>, starts: List<ChapterStart>, linked: Set<Int>): List<AudioChapter> = buildList {
        val byFile = starts.groupBy { it.file }
        parts.forEachIndexed { file, part ->
            val length = part.durationMs.coerceAtLeast(0)
            val fallback = part.title?.trim()?.ifEmpty { null } ?: "Part ${file + 1}"
            val markers = if (file in linked) byFile[file].orEmpty().filter { it.ms in 0 until length }
                .distinctBy { it.ms }.sortedBy { it.ms } else emptyList()
            if (markers.isEmpty()) add(AudioChapter(fallback, file, 0, length))
            val first = markers.firstOrNull()
            val continuation = first?.continues
            if (first != null && continuation != null && first.ms > 0) {
                add(AudioChapter("$continuation (continued)", file, 0, first.ms))
            }
            markers.forEachIndexed { index, marker ->
                // Keep the file introduction audible. Only the playback service can skip checked notices.
                val start = if (index == 0 && continuation == null) 0L else marker.ms
                val end = markers.getOrNull(index + 1)?.ms ?: length
                add(AudioChapter(marker.title.trim().ifEmpty { fallback }, file, start, end - start))
            }
        }
    }

    /** Last chapter starting at or before this point. Called on every tick. */
    fun current(chapters: List<AudioChapter>, file: Int, ms: Long): Int {
        var lo = 0
        var hi = chapters.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            val chapter = chapters[mid]
            if (chapter.file < file || (chapter.file == file && chapter.ms <= ms)) lo = mid + 1 else hi = mid
        }
        return if (chapters.getOrNull(lo - 1)?.file == file) lo - 1 else -1
    }
}
