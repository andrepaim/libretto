package io.github.andrepaim.libretto.ui.work

import io.github.andrepaim.libretto.fake.FakeCatalog
import io.github.andrepaim.libretto.library.ListeningPlace
import io.github.andrepaim.libretto.ui.player.AudioChapter
import org.junit.Assert.assertEquals
import org.junit.Test

class WorkChaptersTest {
    private val recording = FakeCatalog.WORKS.first { it.id == "w-alice" }.recordings.first().copy(
        partCount = 3, partTitles = listOf("Preface", "  Chapter one  ", ""),
        partDurationsMs = listOf(45_000, 1_800_000),
    )

    @Test fun aRecordingOutsideTheShelfKeepsItsTitlesAndMissingLengthsDoNotHideAnyPart() {
        val chapters = recording.catalogChapters()
        assertEquals(listOf("Preface", "Chapter one", "Part 3"), chapters.map { it.title })
        assertEquals(listOf(0, 1, 2), chapters.map { it.file })
        assertEquals(listOf(45_000L, 1_800_000L, 0L), chapters.map { it.durationMs })
        assertEquals(listOf(0L, 0L, 0L), chapters.map { it.ms })
        assertEquals(-1, chapters.currentChapter(null))
        assertEquals(2, chapters.currentChapter(ListeningPlace(3, null, 100)))
    }

    @Test fun theSavedPlaceSelectsTheCorrectChapterWithinAFile() {
        val chapters = listOf(
            AudioChapter("One", 0, 0, 30_000),
            AudioChapter("Two", 0, 30_000, 30_000),
            AudioChapter("Three", 1, 0, 30_000),
        )
        fun current(part: Int, ms: Long) = chapters.currentChapter(ListeningPlace(part, null, ms))
        assertEquals(0, current(1, 0))
        assertEquals(0, current(1, 29_999))
        assertEquals(1, current(1, 30_000))
        assertEquals(2, current(2, 0))
        assertEquals(-1, current(3, 1_000))
    }
}
