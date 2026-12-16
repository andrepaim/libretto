package io.github.andrepaim.libretto.ui.player

import io.github.andrepaim.libretto.data.BookState
import io.github.andrepaim.libretto.data.BundledPack
import io.github.andrepaim.libretto.data.PackFiles
import org.junit.Assert.assertEquals
import org.junit.Test

class AudioChaptersTest {
    private val files = listOf(
        PlayerPart("Opening", 100_000, null, true),
        PlayerPart("Reader’s title", 40_000, null, false),
        PlayerPart(" ", 0, null, false),
    )
    private val starts = listOf(
        ChapterStart("The river", 0, 3_000),
        ChapterStart("The crossing", 0, 80_000),
        ChapterStart("The island", 1, 7_000),
    )

    @Test fun `two literary chapters in one file include its beginning and end without losing the introduction`() {
        val chapters = AudioChapters.build(files, starts, setOf(0))
        assertEquals(
            listOf(
                AudioChapter("The river", 0, 0, 80_000),
                AudioChapter("The crossing", 0, 80_000, 20_000),
                AudioChapter("Reader’s title", 1, 0, 40_000),
                AudioChapter("Part 3", 2, 0, 0),
            ),
            chapters,
        )
        assertEquals(0, AudioChapters.current(chapters, 0, 79_999))
        assertEquals(1, AudioChapters.current(chapters, 0, 80_000))
        assertEquals(1, AudioChapters.current(chapters, 0, 100_000))
        assertEquals(2, AudioChapters.current(chapters, 1, 0))
        assertEquals(0.9f, chapters[1].seekFraction(0.5f, 100_000), 0.0001f)
        assertEquals(10_000L, chapters[1].elapsed(90_000))
    }

    @Test fun `streamed and changed audio only use LibriVox part boundaries`() {
        val chapters = AudioChapters.build(files, starts, emptySet())
        assertEquals(listOf("Opening", "Reader’s title", "Part 3"), chapters.map { it.title })
        assertEquals(listOf(0L, 0L, 0L), chapters.map { it.ms })
        assertEquals(0f, chapters.last().seekFraction(0.8f, 0), 0f)
    }

    @Test fun `continued audio before a new chapter can still be reached`() {
        val markers = listOf(
            ChapterStart("The river", 0, 1_200),
            ChapterStart("The island", 1, 7_000, continues = "The river"),
        )
        val chapters = AudioChapters.build(files, markers, setOf(0, 1))
        assertEquals(AudioChapter("The river (continued)", 1, 0, 7_000), chapters[1])
        assertEquals(AudioChapter("The island", 1, 7_000, 33_000), chapters[2])
    }

    @Test fun `an invalid file cannot mark the previous chapter as current`() {
        val chapters = AudioChapters.build(files, starts, setOf(0))
        assertEquals(-1, AudioChapters.current(chapters, 3, 50))
        assertEquals(-1, AudioChapters.current(chapters, 1, -1))
    }

    @Test fun `verified files use leaf chapters and preserve the LibriVox title of any unverified file`() {
        val files = object : PackFiles {
            override fun list() = listOf("90001.edition-pack.json", "recording.json")
            override fun read(name: String) = javaClass.getResourceAsStream("/pack/$name")?.bufferedReader()?.use { it.readText() }
        }
        val book = BundledPack.load(files) as BookState.Ready
        assertEquals(listOf("I", "II"), AudioChapters.forBook(book, setOf(0, 1)).map { it.title })
        assertEquals(listOf("I", "Chapter Two"), AudioChapters.forBook(book, setOf(0)).map { it.title })
    }

    @Test fun `the player falls back safely on absent or duplicate timings`() {
        val duplicate = starts + listOf(ChapterStart("Another", 0, 80_000), ChapterStart("Outside", 1, 40_000))
        val chapters = AudioChapters.build(files, duplicate, setOf(0, 1))
        assertEquals(listOf("The river", "The crossing", "The island", "Part 3"), chapters.map { it.title })
        assertEquals(-1, AudioChapters.current(emptyList(), 1, 0))
    }
}
