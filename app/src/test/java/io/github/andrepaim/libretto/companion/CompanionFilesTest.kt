package io.github.andrepaim.libretto.companion

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import libretto.core.EditionVersion
import libretto.core.companion.Recap
import libretto.core.companion.Turn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.Executors

/** The companion's recaps, conversation and reports, kept in files in the app's storage. */
class CompanionFilesTest {
    @get:Rule val tmp = TemporaryFolder()

    private val edition = EditionVersion("e".repeat(64), "0.3.0")
    private val dir get() = File(tmp.root, "companion")
    private val dispatcher = StandardTestDispatcher()

    private fun TestScope.files(scope: CoroutineScope = this, report: (String) -> Unit = {}) =
        CompanionFiles(dir, dispatcher, scope, report)

    @Test fun recapsAndTheConversationSurviveARestart() = runTest(dispatcher) {
        val process = CoroutineScope(coroutineContext + Job())
        val first = files(process).stores()
        first.recaps.put(Recap(edition, Recap.Kind.PART, 0, 9, "Chapter one, told short."))
        first.conversation.add(Turn(edition, 9, "Who is Ann?", "The ferry keeper's niece.", 1_000))
        first.conversation.add(Turn(edition, 12, "And the bench?", "It was wet.", 2_000))
        advanceUntilIdle()
        process.cancel()

        val again = files().stores()
        assertEquals(listOf(Recap(edition, Recap.Kind.PART, 0, 9, "Chapter one, told short.")), again.recaps.recaps(edition))
        assertEquals(listOf("Who is Ann?", "And the bench?"), again.conversation.turns(edition).map { it.question })
        assertEquals(2, again.turns.value.size)
        assertEquals(setOf("recaps.json", "conversation.json"), dir.list()!!.toSet())
    }

    @Test fun nothingIsReadOrWrittenUntilTheStoresAreAskedFor() = runTest(dispatcher) {
        files()
        advanceUntilIdle()
        assertFalse(dir.exists())
    }

    @Test fun aDamagedFileIsEmptyAndSetAsideNeverACrash() = runTest(dispatcher) {
        dir.mkdirs()
        File(dir, "recaps.json").writeText("{\"libretto_recaps\":1,\"recaps\":[{\"kind\":\"part\"")
        File(dir, "conversation.json").writeBytes(byteArrayOf(0xC3.toByte(), 0x28)) // not UTF-8
        val reports = mutableListOf<String>()
        val s = files(report = { reports += it }).stores()
        assertTrue(s.recaps.recaps(edition).isEmpty())
        assertTrue(s.conversation.turns(edition).isEmpty())
        assertEquals(2, reports.size)
        assertTrue(File(dir, "recaps.json.refused").exists())
        assertTrue(File(dir, "conversation.json.refused").exists())
        // And the next change writes a fresh file.
        s.recaps.put(Recap(edition, Recap.Kind.PART, 0, 3, "short"))
        advanceUntilIdle()
        assertEquals(1, files().stores().recaps.recaps(edition).size)
    }

    /**
     * A conversation of a later version cannot be read; it is set aside, but the move fails (here a
     * folder with a file in it stands at `conversation.json.refused`). As for a file that cannot be
     * read at all, nothing may be written over the only copy.
     */
    @Test fun aRefusedFileThatCannotBeSetAsideIsNeverWrittenOver() = runTest(dispatcher) {
        dir.mkdirs()
        val newer = "{\"libretto_conversation\":99,\"turns\":[],\"from\":\"a later app\"}"
        File(dir, "conversation.json").writeText(newer)
        File(dir, "conversation.json.refused").mkdirs()
        File(dir, "conversation.json.refused/keep").writeText("in the way")
        val s = files().stores()
        assertTrue(s.conversation.turns(edition).isEmpty())
        s.conversation.add(Turn(edition, 9, "Who is Ann?", "The ferry keeper's niece.", 1_000))
        advanceUntilIdle()
        assertEquals("the only copy of the later conversation was written over", newer, File(dir, "conversation.json").readText())
    }

    /** A sign-out that could not finish forgetting: at the next start nothing of the conversation is read, and its files go. */
    @Test fun aConversationMarkedToBeForgottenIsForgottenBeforeItIsRead() = runTest(dispatcher) {
        val process = CoroutineScope(coroutineContext + Job())
        files(process).stores().conversation.add(Turn(edition, 9, "Who is Ann?", "The ferry keeper's niece.", 1_000))
        advanceUntilIdle()
        process.cancel()
        File(dir, "conversation.json.refused").writeText("an older copy: Who is Ann?")
        File(dir, CompanionFiles.FORGET).writeText("")

        val s = files().stores()
        assertTrue(s.conversation.all().isEmpty())
        assertEquals(null, s.conversation.owner)
        for (name in listOf("conversation.json", "conversation.json.refused", CompanionFiles.FORGET)) assertFalse(name, File(dir, name).exists())
        // Later turns are written as usual.
        s.conversation.add(Turn(edition, 12, "And the bench?", "It was wet.", 2_000))
        advanceUntilIdle()
        assertEquals(listOf("And the bench?"), files().stores().conversation.all().map { it.question })
    }

    @Test fun aFileOfAnotherVersionOrKindIsEmptyToo() = runTest(dispatcher) {
        dir.mkdirs()
        File(dir, "recaps.json").writeText("{\"libretto_recaps\":99,\"recaps\":[]}")
        File(dir, "conversation.json").writeText("{\"libretto_recaps\":1,\"recaps\":[]}")
        val s = files().stores()
        assertTrue(s.recaps.recaps(edition).isEmpty())
        assertTrue(s.conversation.turns(edition).isEmpty())
    }

    @Test fun theFilesAreReadAndWrittenOnTheIoThreadOnly() {
        val io = Executors.newSingleThreadExecutor { Thread(it, "companion-io") }
        val scope = CoroutineScope(Job())
        val threads = java.util.Collections.synchronizedSet(mutableSetOf<String>())
        try {
            val f = CompanionFiles(dir, io.asCoroutineDispatcher(), scope, report = {}, beforeIo = { threads += Thread.currentThread().name.substringBefore(" @") })
            val s = runBlocking { f.stores() }
            s.recaps.put(Recap(edition, Recap.Kind.PART, 0, 3, "short"))
            runBlocking { assertTrue(f.keepReport("{\"a\":1}")) }
            io.submit { }.get()
            assertEquals(setOf("companion-io"), threads.toSet())
            assertTrue(File(dir, "recaps.json").readText().contains("short"))
            assertFalse("no temporary file is left", dir.list()!!.any { it.endsWith(".tmp") })
        } finally {
            scope.cancel()
            io.shutdown()
        }
    }

    @Test fun manyChangesCloseTogetherEndWithTheLast() = runTest(dispatcher) {
        val s = files().stores()
        for (i in 1..50) s.conversation.add(Turn(edition, i, "q$i", "a$i", i.toLong()))
        advanceUntilIdle()
        assertEquals(50, files().stores().conversation.turns(edition).size)
    }

    /**
     * The stored conversation cannot be read (an I/O error); the storage then recovers. The file
     * is set aside as a damaged one is: the next change does not write over it.
     */
    @Test fun aConversationThatCouldNotBeReadIsSetAsideNotReplacedByTheNextChange() = runTest(dispatcher) {
        val process = CoroutineScope(coroutineContext + Job())
        files(process).stores().conversation.add(Turn(edition, 9, "Who is Ann?", "The ferry keeper's niece.", 1_000))
        advanceUntilIdle()
        process.cancel()
        val file = File(dir, "conversation.json")
        val aside = File(dir, "conversation.json.refused")
        assertTrue(file.setReadable(false))
        assumeFalse("this user can read a file whatever its mode", file.canRead())
        val reports = mutableListOf<String>()
        val s = try { files(report = { reports += it }).stores() } finally { file.setReadable(true); aside.setReadable(true) }
        assertEquals(1, reports.size)
        assertTrue(reports.single(), reports.single().contains("could not be read") && reports.single().contains("conversation.json.refused"))
        // The storage is fine again; the person asks another question.
        s.conversation.add(Turn(edition, 12, "And the bench?", "It was wet.", 2_000))
        advanceUntilIdle()
        assertEquals(listOf("And the bench?"), files().stores().conversation.turns(edition).map { it.question })
        assertTrue("the earlier conversation is kept aside, whole", aside.readText().contains("Who is Ann?"))
    }

    @Test fun reportsAreKeptOnThePhoneOneAfterAnother() = runTest(dispatcher) {
        val f = files()
        assertTrue(f.keepReport("{\"n\":1}"))
        assertTrue(files().keepReport("{\"n\":2}"))
        assertEquals(listOf("{\"n\":1}", "{\"n\":2}"), File(dir, "reports.jsonl").readLines())
    }

    @Test fun aReportThatCannotBeWrittenSaysSo() = runTest(dispatcher) {
        tmp.root.resolve("companion").writeText("a file where the folder should be")
        assertFalse(files().keepReport("{\"n\":1}"))
    }
}
