package io.github.andrepaim.libretto.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Finding the pack that came with the build, and reading what the screens show of it. */
class BundledPackTest {
    private val resources = File(requireNotNull(javaClass.classLoader!!.getResource("pack")).toURI()).parentFile

    /** The app's assets as the build lays them out, with only the files named. */
    private fun assets(vararg files: Pair<String, String>) = object : PackFiles {
        override fun list(): List<String> = files.map { it.first }
        override fun read(name: String): String? = files.firstOrNull { it.first == name }?.second
    }

    private val tinyPack = File(resources, "pack/90001.edition-pack.json").readText()
    private val tinyRecording = File(resources, "pack/recording.json").readText()

    @Test fun noPackMeansNoBook() {
        assertEquals(BookState.NoBook, BundledPack.load(assets()))
        assertEquals(BookState.NoBook, BundledPack.load(assets("recording.json" to tinyRecording)))
    }

    @Test fun theTinyPackGivesItsTitleAuthorAndFiles() {
        val book = (BundledPack.load(assets("90001.edition-pack.json" to tinyPack, "recording.json" to tinyRecording)) as BookState.Ready).book
        assertEquals(90001L, book.librivoxId)
        // The text's own title, the one top-level chapter that spans the included text, in title case.
        assertEquals("The Lantern", book.title)
        assertEquals("Ada Example", book.author)
        assertEquals(listOf("Reader A"), book.readers)
        assertEquals(ReadAlong.READY, book.readAlong)
        assertEquals(listOf("lantern_01_example_64kb.mp3", "lantern_02_example_64kb.mp3"), book.files.map { it.name })
        assertEquals(listOf("Chapter One", "Chapter Two"), book.files.map { it.title })
        assertEquals(listOf(1_200_000L, 800_000L), book.files.map { it.sizeBytes })
        assertEquals(listOf(150_000L, 95_000L), book.files.map { it.durationMs })
        assertEquals(40, book.files[0].sha1.length)
        assertEquals(245_000L, book.durationMs)
        assertEquals(2_000_000L, book.sizeBytes)
        assertEquals(listOf("THE LANTERN", "I", "II"), book.chapters.map { it.title })
        assertEquals(listOf(1, 2, 2), book.chapters.map { it.level })
    }

    @Test fun withoutItsRecordingThePackStillGivesTheBook() {
        val book = (BundledPack.load(assets("90001.edition-pack.json" to tinyPack)) as BookState.Ready).book
        assertEquals("The Lantern", book.title)
        assertEquals(emptyList<String>(), book.readers)
        assertEquals(listOf(null, null), book.files.map { it.title })
    }

    @Test fun aPackForInspectionIsNotReadAlongReady() {
        val pack = tinyPack.replace("\"reviewed\": true", "\"reviewed\": false")
        val book = (BundledPack.load(assets("90001.edition-pack.json" to pack)) as BookState.Ready).book
        assertEquals(ReadAlong.NOT_CHECKED, book.readAlong)
    }

    @Test fun aPackThatIsNotJsonSaysWhy() {
        val state = BundledPack.load(assets("90001.edition-pack.json" to "{ not json"))
        assertTrue(state.toString(), state is BookState.Unreadable)
        assertTrue((state as BookState.Unreadable).reason.contains("90001.edition-pack.json"))
    }

    @Test fun anUnknownFormatIsRefused() {
        val state = BundledPack.load(assets("90001.edition-pack.json" to tinyPack.replaceFirst("\"format\": 1", "\"format\": 2")))
        assertTrue(state.toString(), (state as BookState.Unreadable).reason.contains("format 2"))
    }

    @Test fun twoPacksAreRefused() {
        val state = BundledPack.load(assets("1.edition-pack.json" to tinyPack, "2.edition-pack.json" to tinyPack))
        assertTrue(state.toString(), (state as BookState.Unreadable).reason.contains("2 prepared editions"))
    }

    @Test fun titleFallsBackToTheRecordingAndThenToItsNumber() {
        // Two top-level chapters: the text has no single title of its own.
        val twoStories = tinyPack.replace("\"level\": 2", "\"level\": 1")
        val withRecording = (BundledPack.load(assets("a.edition-pack.json" to twoStories, "recording.json" to tinyRecording)) as BookState.Ready).book
        assertEquals("Lantern", withRecording.title)
        val alone = (BundledPack.load(assets("a.edition-pack.json" to twoStories)) as BookState.Ready).book
        assertEquals("LibriVox recording 90001", alone.title)
    }

    @Test fun authorIsAbsentWhenNoNoticeNamesIt() {
        val pack = tinyPack.replace("End of the Project Gutenberg EBook of The Lantern, by Ada Example", "End of the book")
        val book = (BundledPack.load(assets("a.edition-pack.json" to pack)) as BookState.Ready).book
        assertNull(book.author)
    }

    @Test fun titleCase() {
        assertEquals("The Crocodile", BundledPack.titleCase("THE CROCODILE"))
        assertEquals("The Fall of the House of Usher", BundledPack.titleCase("THE FALL OF THE HOUSE OF USHER"))
        assertEquals("A Tale of Two Cities", BundledPack.titleCase("A TALE OF TWO CITIES"))
        // A title already in mixed case is the author's spelling and stays.
        assertEquals("Tip Manufactures a Pumpkinhead", BundledPack.titleCase("Tip Manufactures a Pumpkinhead"))
        assertEquals("Mr. Bennet’s Daughters", BundledPack.titleCase("MR. BENNET’S DAUGHTERS"))
    }
}
