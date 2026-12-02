package io.github.andrepaim.libretto.companion

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import libretto.core.EditionVersion
import libretto.core.companion.Turn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Each recording keeps its own recaps and conversation; the reports are one file for the installation. */
@OptIn(ExperimentalCoroutinesApi::class)
class CompanionShelfTest {
    @get:Rule val tmp = TemporaryFolder()
    private val e = EditionVersion("e".repeat(64), "0.3.0")

    @Test fun eachRecordingHasItsOwnFilesAndTheReportsAreShared() = runTest(StandardTestDispatcher()) {
        val dispatcher = coroutineContext[kotlinx.coroutines.CoroutineDispatcher]!!
        val shelf = CompanionShelf(tmp.root, dispatcher, this, report = { error(it) })
        shelf.of("100").stores().conversation.add(Turn(e, 3, "Who?", "A ferryman.", 1))
        shelf.of("200").stores().conversation.add(Turn(e, 5, "Where?", "A bridge.", 2))
        assertTrue(shelf.keepReport("{\"libretto_report\":1}"))
        advanceUntilIdle()
        assertTrue(File(tmp.root, "100/conversation.json").readText().contains("ferryman"))
        assertTrue(!File(tmp.root, "100/conversation.json").readText().contains("bridge"))
        assertTrue(File(tmp.root, "200/conversation.json").readText().contains("bridge"))
        assertEquals(listOf("{\"libretto_report\":1}"), File(tmp.root, CompanionFiles.REPORTS).readLines())
        assertEquals(listOf("100", "200"), shelf.recordings().sorted())
    }
}
