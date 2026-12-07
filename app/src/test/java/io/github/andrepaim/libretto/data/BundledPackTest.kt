package io.github.andrepaim.libretto.data

import libretto.core.Work
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Finding the pack that came with the build, reading it through core, and what the screens show of it. */
class BundledPackTest {
    private val resources = File(requireNotNull(javaClass.classLoader!!.getResource("pack")).toURI()).parentFile

    /** The app's assets as the build lays them out, with only the files named. */
    private fun assets(vararg files: Pair<String, String>) = object : PackFiles {
        override fun list(): List<String> = files.map { it.first }
        override fun read(name: String): String? = files.firstOrNull { it.first == name }?.second
    }

    private val tinyPack = File(resources, "pack/90001.edition-pack.json").readText()
    private val tinyRecording = File(resources, "pack/recording.json").readText()

    private fun ready(state: BookState) = (state as? BookState.Ready) ?: error("not ready: $state")
    private fun reason(state: BookState) = (state as? BookState.Unreadable)?.reason ?: error("not refused: $state")

    @Test fun noPackMeansNoBook() {
        assertEquals(BookState.NoBook, BundledPack.load(assets()))
        assertEquals(BookState.NoBook, BundledPack.load(assets("recording.json" to tinyRecording)))
    }

    @Test fun theTinyPackGivesItsTitleAuthorAndFiles() {
        val book = ready(BundledPack.load(assets("90001.edition-pack.json" to tinyPack, "recording.json" to tinyRecording))).book
        assertEquals("90001", book.librivoxId)
        // The pack names no work: the text's own title, the one top-level chapter that spans the included text, in title case.
        assertEquals("The Lantern", book.title)
        assertEquals("Ada Example", book.author)
        assertEquals(listOf("Reader A"), book.readers)
        assertEquals(ReadAlong.READY, book.readAlong)
        assertEquals(listOf("lantern_01_example_64kb.mp3", "lantern_02_example_64kb.mp3"), book.files.map { it.name })
        assertEquals(listOf("Chapter One", "Chapter Two"), book.files.map { it.title })
        assertEquals(listOf(1_200_000L, 800_000L), book.files.map { it.sizeBytes })
        assertEquals(listOf(150_000L, 95_000L), book.files.map { it.durationMs })
        assertEquals(40, book.files[0].sha1.length)
        assertEquals(
            listOf(
                "https://www.archive.org/download/lantern_example_librivox/lantern_01_example_64kb.mp3",
                "https://www.archive.org/download/lantern_example_librivox/lantern_02_example_64kb.mp3",
            ),
            book.files.map { it.url },
        )
        assertEquals(245_000L, book.durationMs)
        assertEquals(2_000_000L, book.sizeBytes)
        assertEquals(listOf("THE LANTERN", "I", "II"), book.chapters.map { it.title })
        assertEquals(listOf(1, 2, 2), book.chapters.map { it.level })
    }

    @Test fun theInstalledBookHoldsTheValidatedPackItsTimingsAndItsText() {
        val state = ready(BundledPack.load(assets("90001.edition-pack.json" to tinyPack, "recording.json" to tinyRecording)))
        val installed = state.installed
        assertNotNull(installed)
        installed!!
        assertEquals("90001", installed.recording)
        assertEquals(state.book, installed.info)
        assertEquals("The Lantern", installed.title)
        assertEquals("Ada Example", installed.author)
        assertEquals(2, installed.timeline.fileCount)
        assertEquals(installed.pack.recording.files.map { it.sha1 }, installed.files.map { it.sha1 })
        assertNotNull(installed.edition)
        assertEquals("The lantern hung by the door.", installed.edition!!.included.sentenceText(2))
        assertEquals(libretto.core.SentenceTime(0, 32_000, 37_000), installed.timeline.timeOf(2))
    }

    /**
     * The text's word spans and their normal forms are made while the book loads, off the main
     * thread: made at the first save point instead (SavingPlayer on the main thread, at Play), they
     * held the main thread past Android's 5 s input limit on the emulator with the 77 000-character
     * Crocodile (an ANR at the first Play).
     */
    @Test fun theTextsWordsAreMadeWhileTheBookLoads() {
        val edition = ready(BundledPack.load(assets("90001.edition-pack.json" to tinyPack, "recording.json" to tinyRecording))).installed!!.edition!!
        for (name in listOf("words\$delegate", "norms\$delegate")) {
            val field = libretto.core.EditionText::class.java.getDeclaredField(name).apply { isAccessible = true }
            assertTrue("$name is made at load", (field.get(edition) as Lazy<*>).isInitialized())
        }
    }

    @Test fun aPackThatNamesItsWorkGivesItsTitleAndAuthors() {
        val pack = tinyPack.replaceFirst("\"version\": 1,", "\"version\": 1, \"work\": {\"title\": \"Lantern Light\", \"authors\": [\"Ada Example\", \"Bo Other\"]},")
        val state = ready(BundledPack.load(assets("90001.edition-pack.json" to pack, "recording.json" to tinyRecording)))
        assertEquals(Work("Lantern Light", listOf("Ada Example", "Bo Other")), state.installed!!.pack.work)
        assertEquals("Lantern Light", state.book.title)
        assertEquals("Ada Example and Bo Other", state.book.author)
    }

    @Test fun withoutItsRecordingThePackStillGivesTheBook() {
        val book = ready(BundledPack.load(assets("90001.edition-pack.json" to tinyPack))).book
        assertEquals("The Lantern", book.title)
        assertEquals(emptyList<String>(), book.readers)
        assertEquals(listOf(null, null), book.files.map { it.title })
        assertEquals(listOf(null, null), book.files.map { it.url })
    }

    @Test fun aPackForInspectionIsRefusedWithCoresReason() {
        // position-rules.md, "Timing map": only a checked pack is installed.
        val pack = tinyPack.replace("\"reviewed\": true", "\"reviewed\": false")
        val why = reason(BundledPack.load(assets("90001.edition-pack.json" to pack)))
        assertTrue(why, why.startsWith("90001.edition-pack.json cannot be installed: "))
        assertTrue(why, why.contains("The pack is marked as not reviewed"))
    }

    @Test fun aPackThatIsNotJsonSaysWhy() {
        val why = reason(BundledPack.load(assets("90001.edition-pack.json" to "{ not json")))
        assertTrue(why, why.contains("90001.edition-pack.json") && why.contains("not valid JSON"))
    }

    @Test fun anUnknownFormatIsRefused() {
        val why = reason(BundledPack.load(assets("90001.edition-pack.json" to tinyPack.replaceFirst("\"format\": 1", "\"format\": 2"))))
        assertTrue(why, why.contains("Unknown format 2"))
    }

    @Test fun aPackWithManyProblemsNamesTheFirstAndCountsTheRest() {
        val damaged = tinyPack.replace("\"duration_ms\": 150000", "\"duration_ms\": 0").replace("\"duration_ms\": 95000", "\"duration_ms\": -1")
            .replaceFirst("\"importer\": \"0.3.0\"", "\"importer\": \"\"").replaceFirst("\"minutes\": 3.5", "\"minutes\": -1")
        val why = reason(BundledPack.load(assets("90001.edition-pack.json" to damaged)))
        assertTrue(why, why.contains("lantern_01_example_64kb.mp3") && why.endsWith(" And 1 more problem."))
    }

    @Test fun aDamagedRecordingJsonIsIgnoredForTheScreensAndSaysWhyItCannotBeDownloadedFrom() {
        val state = ready(BundledPack.load(assets("90001.edition-pack.json" to tinyPack, "recording.json" to "{ not json")))
        assertEquals(emptyList<String>(), state.book.readers)
        assertNull(state.installed!!.list)
        val source = io.github.andrepaim.libretto.download.RecordingSource.of(state.installed) as io.github.andrepaim.libretto.download.RecordingSource.Unavailable
        val problem = source.problem as io.github.andrepaim.libretto.data.DownloadProblem.NoList
        assertTrue(problem.detail!!, problem.detail!!.contains("not JSON"))
        // Without recording.json at all, it says there is none.
        val none = ready(BundledPack.load(assets("90001.edition-pack.json" to tinyPack))).installed
        assertEquals(io.github.andrepaim.libretto.data.DownloadProblem.NoList(null), (io.github.andrepaim.libretto.download.RecordingSource.of(none) as io.github.andrepaim.libretto.download.RecordingSource.Unavailable).problem)
    }

    @Test fun theInstalledBookHoldsTheRecordingListTheDownloadUses() {
        val installed = ready(BundledPack.load(assets("90001.edition-pack.json" to tinyPack, "recording.json" to tinyRecording))).installed!!
        val list = installed.list!!
        assertEquals("90001", list.librivoxId)
        assertEquals(listOf("\"5797-1\"", null), list.files.map { it.etag })
        assertEquals(installed.files.map { it.url }, list.files.map { it.url })
        val source = io.github.andrepaim.libretto.download.RecordingSource.of(installed) as io.github.andrepaim.libretto.download.RecordingSource.Ready
        assertTrue(source.target.pack === installed.pack)
    }

    @Test fun twoPacksAreRefused() {
        val why = reason(BundledPack.load(assets("1.edition-pack.json" to tinyPack, "2.edition-pack.json" to tinyPack)))
        assertTrue(why, why.contains("2 prepared editions"))
    }

    @Test fun titleFallsBackToTheRecordingAndThenToItsNumber() {
        // Three top-level chapters: the text has no single title of its own.
        val twoStories = tinyPack.replace("\"level\": 2", "\"level\": 1")
        val withRecording = ready(BundledPack.load(assets("a.edition-pack.json" to twoStories, "recording.json" to tinyRecording))).book
        assertEquals("Lantern", withRecording.title)
        val versioned = tinyRecording.replace("\"title\": \"Lantern\"", "\"title\": \"Lantern (Version 2)\"")
        assertEquals("Lantern", ready(BundledPack.load(assets("a.edition-pack.json" to twoStories, "recording.json" to versioned))).book.title)
        val alone = ready(BundledPack.load(assets("a.edition-pack.json" to twoStories))).book
        assertEquals("LibriVox recording 90001", alone.title)
    }

    @Test fun authorIsAbsentWhenNoNoticeNamesIt() {
        val pack = tinyPack.replace("End of the Project Gutenberg EBook of The Lantern, by Ada Example", "End of the book")
        assertNull(ready(BundledPack.load(assets("a.edition-pack.json" to pack))).book.author)
    }

    @Test fun thePhase0PacksInstallWhenTheyArePresent() {
        // data/ is never committed; with LIBRETTO_DATA set (or data/ in this checkout) the three real
        // packs are installed as the app would install them, beside their recording.json.
        val data = System.getenv("LIBRETTO_DATA")?.let { File(it) } ?: File(System.getProperty("libretto.repoRoot"), "data")
        val found = listOf("11117", "16158", "4139").map { File(data, "recordings/$it") }.filter { File(it, "pack").isDirectory }
        org.junit.Assume.assumeTrue("no prepared editions in data/", found.isNotEmpty())
        for (folder in found) {
            val id = folder.name
            val pack = File(folder, "pack/$id.edition-pack.json").readText()
            val state = ready(BundledPack.load(assets("$id.edition-pack.json" to pack, "recording.json" to File(folder, "recording.json").readText())))
            assertEquals(id, state.installed!!.recording)
            assertTrue(state.book.files.all { it.url != null && it.title != null })
            // The download's source is the same installed book, and its pack fits the listed audio.
            val source = io.github.andrepaim.libretto.download.RecordingSource.of(state.installed) as io.github.andrepaim.libretto.download.RecordingSource.Ready
            assertEquals(null, source.target.refusal)
            println("BundledPackTest: $id installs as '${state.book.title}' by ${state.book.author}, ${state.book.files.size} files")
        }
    }

    @Test fun titleCase() {
        assertEquals("The Crocodile", BundledPack.titleCase("THE CROCODILE"))
        assertEquals("The Fall of the House of Usher", BundledPack.titleCase("THE FALL OF THE HOUSE OF USHER"))
        assertEquals("A Tale of Two Cities", BundledPack.titleCase("A TALE OF TWO CITIES"))
        // A title already in mixed case is the author's spelling and stays.
        assertEquals("Tip Manufactures a Pumpkinhead", BundledPack.titleCase("Tip Manufactures a Pumpkinhead"))
        assertEquals("Mr. Bennet’s Daughters", BundledPack.titleCase("MR. BENNET’S DAUGHTERS"))
    }

    @Test fun aPartTheRecordingListsWithOtherBytesStreamsUnderTheListedChecksum() {
        // Issue #124 (review round 2, area A, finding 11). The bundled recording.json lists other bytes for part 2
        // than the pack was made from. A part not on the phone is streamed from the list's address,
        // so the position rules must see the list's checksum for it (core's AudioFileState: "the one
        // the catalog lists for a stream"); issue #7's rule then starts a text place in it at 0 ms
        // rather than at the timing map's millisecond in other audio.
        val listed = "b".repeat(40)
        val recording = tinyRecording.replace("ad782ecdac770fc6eb9a62e44f90873fb97fb26b", listed)
        val installed = ready(BundledPack.load(assets("90001.edition-pack.json" to tinyPack, "recording.json" to recording))).installed!!
        val rules = installed.rules(emptyList())
        assertEquals(listed, rules.files[1].sha1)
        val sentences = installed.edition!!.included.sentences.size
        val s = (0 until sentences).first { installed.timeline.timeOf(it)?.let { t -> t.file == 1 && t.startMs > 0 } == true }
        val place = libretto.core.Position(
            recording = "90001", text = installed.edition!!.place(s),
            lastSet = libretto.core.LastSet(libretto.core.Which.TEXT, libretto.core.SetBy.READING, 1), changedAt = 1,
        )
        val out = libretto.core.PositionRules.play(place, rules, 2, libretto.core.Playback(playing = false))
        assertEquals(0L, (out.play as libretto.core.PlayCommand.PlayFrom).place.ms)
        // The player's place in the stream is saved with the streamed bytes' checksum too; a part on
        // the phone keeps the pack's (it is linked by it).
        val streamed = io.github.andrepaim.libretto.playback.Recording.of(installed, emptyList()) { null }
        assertEquals(listOf(installed.files[0].sha1, listed), streamed.files.map { it.sha1 })
        val onPhone = listOf(null, libretto.core.LocalFile(installed.files[1].sha1, installed.files[1].sizeBytes))
        assertEquals(installed.files[1].sha1, io.github.andrepaim.libretto.playback.Recording.of(installed, onPhone) { "/audio/$it.mp3" }.files[1].sha1)
    }

    @Test fun authorsAreJoinedAsTheMockupsWriteThem() {
        assertEquals(null, BundledPack.authors(emptyList()))
        assertEquals("A", BundledPack.authors(listOf("A")))
        assertEquals("A and B", BundledPack.authors(listOf("A", "B")))
        assertEquals("A, B and C", BundledPack.authors(listOf("A", "B", "C")))
    }
}
