package io.github.andrepaim.libretto.ui.work

import io.github.andrepaim.libretto.library.ListeningPlace
import io.github.andrepaim.libretto.library.RecordingSummary
import io.github.andrepaim.libretto.ui.player.AudioChapter
import io.github.andrepaim.libretto.ui.player.AudioChapters

/** LibriVox’s own sections, including unnamed files and ones of unknown length. */
internal fun RecordingSummary.catalogChapters(): List<AudioChapter> = List(partCount) { i ->
    val title = partTitles.getOrNull(i)?.trim()?.takeIf { it.isNotEmpty() } ?: "Part ${i + 1}"
    AudioChapter(title, i, 0L, partDurationsMs.getOrNull(i)?.coerceAtLeast(0) ?: 0L)
}

/** The shelf numbers parts from one. A missing part has no current chapter in this list. */
internal fun List<AudioChapter>.currentChapter(place: ListeningPlace?): Int {
    if (place == null) return -1
    val file = place.part - 1
    val index = AudioChapters.current(this, file, place.ms)
    return if (getOrNull(index)?.file == file) index else -1
}
