package io.github.andrepaim.libretto.playback

import libretto.core.PackReader
import libretto.core.PackResult
import libretto.core.SentenceTime
import libretto.core.Timeline
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** Where chapters end in the audio, worked out from the pack's chapters and sentence times. */
class ChapterEndsTest {
    private val durations = listOf(150_000L, 95_000L)

    @Test fun aChapterThatStartsInTheSameFileEndsWhereTheNextBegins() {
        val end = ChapterEnds.between(SentenceTime(1, 30_000, 34_000), SentenceTime(1, 36_500, 40_000), durations)
        assertEquals(FilePoint(1, 36_500), end)
    }

    @Test fun aChapterWhoseSuccessorStartsInALaterFileEndsWithItsOwnFile() {
        // The rest of file 0 is its closing notice; the next file opens with its own notice.
        val end = ChapterEnds.between(SentenceTime(0, 50_000, 55_000), SentenceTime(1, 15_000, 20_000), durations)
        assertEquals(FilePoint(0, 150_000), end)
    }

    @Test fun theTinyPacksChapters() {
        val resources = File(requireNotNull(javaClass.classLoader!!.getResource("pack")).toURI())
        val pack = (PackReader.read(File(resources, "90001.edition-pack.json").readText()) as PackResult.Valid).pack
        // Chapters: "THE LANTERN" (sentence 0 on), "I" (sentence 1 on), "II" (sentence 6 on, in file 1).
        // The first has nothing before it; "I" begins in file 0 at 26 s; "II" begins in file 1, so
        // the chapter before it ends with file 0.
        assertEquals(listOf(FilePoint(0, 26_000), FilePoint(0, 150_000)), ChapterEnds.of(pack, Timeline(pack)))
    }
}
