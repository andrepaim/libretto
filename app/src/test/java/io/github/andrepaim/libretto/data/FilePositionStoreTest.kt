package io.github.andrepaim.libretto.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import libretto.core.AudioPlace
import libretto.core.EditionVersion
import libretto.core.LastSet
import libretto.core.Position
import libretto.core.PositionCodec
import libretto.core.Quote
import libretto.core.SetBy
import libretto.core.TextPlace
import libretto.core.Which
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.Collections
import java.util.concurrent.Executors

/** The Position kept on the phone: written whole, read back, and a bad file refused once. */
@OptIn(ExperimentalCoroutinesApi::class)
class FilePositionStoreTest {
    @get:Rule val folder = TemporaryFolder()

    private val ioThreads = Executors.newFixedThreadPool(4) { Thread(it, "position-io") }
    private val io = ioThreads.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val reports = Collections.synchronizedList(mutableListOf<String>())
    private val writers = Collections.synchronizedList(mutableListOf<String>())

    @After fun tearDown() = ioThreads.shutdown()

    private val file get() = folder.root.resolve("position.json")

    private fun store() = FilePositionStore(file, io, scope, report = { reports += it }, beforeWrite = { writers += Thread.currentThread().name })

    private fun opened(): FilePositionStore = store().also { s -> runBlocking { withTimeout(5_000) { s.loaded.first { it } } } }

    private fun place(ms: Long) = Position(
        recording = "11117",
        audio = AudioPlace("11117", 1, "a".repeat(40), ms),
        text = TextPlace(EditionVersion("c".repeat(64), "0.3.0"), 12, Quote("before", "“A capital idea!” he said", "after"), null),
        lastSet = LastSet(Which.AUDIO, SetBy.LISTENING, 1_000),
        changedAt = 1_000,
    )

    @Test fun aPlaceThatCouldNotBeReadIsNotWrittenOver() = runBlocking {
        // Issue #115 (review round 2, area A, finding 2). A read that fails (here: the file cannot
        // be opened) must not let the next save replace the place that a second read recovers: the
        // store stays not loaded, says so once, keeps saves from the file and reads it again.
        file.writeText(PositionCodec.encode(place(42_000)))
        val stored = file.readText()
        assertTrue(file.setReadable(false))
        val s = FilePositionStore(file, io, scope, report = { reports += it }, retryMs = 50)
        try {
            withTimeout(5_000) { s.trouble.first { it == PlaceTrouble.UNREADABLE } }
            val saving = scope.launch { s.save(place(0)) }
            withTimeout(5_000) { saving.join() }
            assertFalse("not loaded while it cannot be read", s.loaded.value)
            assertEquals("the file is as it was", stored.toByteArray().size.toLong(), file.length())
            assertFalse("nothing was written beside it", folder.root.resolve("position.json.tmp").exists())
        } finally {
            file.setReadable(true)
        }
        withTimeout(5_000) { s.loaded.first { it } }
        assertEquals("the stored place is the one in use", place(42_000), s.position.value)
        assertEquals(stored, file.readText())
        assertNull("nothing left to say", s.trouble.value)
        assertEquals("told once that it could not be read", 1, reports.count { "could not be read (" in it })
        // From now on saves are written as usual.
        s.save(place(43_000))
        assertEquals(PositionCodec.encode(place(43_000)), file.readText())
    }

    @Test fun aRefusedPlaceThatCannotBeSetAsideIsNotWrittenOver() = runBlocking {
        // Issue #117: a place of another version is moved aside; when that move fails (a folder
        // with something in it has the name), the file is kept as it is, as one that cannot be read.
        val newer = PositionCodec.encode(place(42_000)).replace("\"libretto_position\":1", "\"libretto_position\":9").also { check(it != PositionCodec.encode(place(42_000))) }
        file.writeText(newer)
        folder.root.resolve("position.json.refused/something").apply { parentFile.mkdirs(); writeText("x") }
        val s = FilePositionStore(file, io, scope, report = { reports += it }, retryMs = 50)
        withTimeout(5_000) { s.trouble.first { it == PlaceTrouble.UNREADABLE } }
        val saving = scope.launch { s.save(place(0)) }
        withTimeout(5_000) { saving.join() }
        assertFalse(s.loaded.value)
        assertEquals(newer, file.readText())
        assertTrue(reports.joinToString(), reports.none { "It is kept as" in it })
    }

    @Test fun withoutAFileThereIsNoPlaceAndNothingToReport() {
        val s = opened()
        assertNull(s.position.value)
        assertTrue(reports.isEmpty())
    }

    @Test fun aSavedPlaceIsReadBackAfterARestart() = runBlocking {
        val s = opened()
        s.save(place(42_000))
        assertEquals(place(42_000), s.position.value)
        assertEquals(PositionCodec.encode(place(42_000)), file.readText())
        assertEquals(place(42_000), opened().position.value)
        assertFalse(folder.root.resolve("position.json.tmp").exists())
        assertTrue(reports.isEmpty())
    }

    @Test fun theFileIsWrittenOffTheCallersThread() = runBlocking {
        opened().save(place(1))
        // The test runs on its own thread; the write ran on the store's (with a coroutine's name added in debug mode).
        assertEquals(1, writers.size)
        assertTrue(writers[0], writers[0].startsWith("position-io"))
        assertFalse(Thread.currentThread().name.startsWith("position-io"))
    }

    @Test fun aTornFileIsRefusedReportedOnceAndTheAppStartsWithNoPlace() {
        val whole = PositionCodec.encode(place(42_000))
        file.writeText(whole.substring(0, whole.length / 2))
        val s = opened()
        assertNull(s.position.value)
        assertEquals(1, reports.size)
        assertTrue(reports[0], reports[0].contains("not valid JSON") && reports[0].contains("position.json.refused"))
        assertFalse(file.exists())
        assertEquals(whole.substring(0, whole.length / 2), s.refusedFile.readText())
        // Home is told too, once, until it has said it.
        assertEquals(PlaceTrouble.REFUSED, s.trouble.value)
        s.dismissTrouble()
        assertNull(s.trouble.value)
        // The next start finds no file and reports nothing more; the next save writes a fresh one.
        val next = opened()
        assertNull(next.position.value)
        assertNull(next.trouble.value)
        assertEquals(1, reports.size)
        runBlocking { s.save(place(7)) }
        assertEquals(place(7), opened().position.value)
    }

    @Test fun aPositionOfAnotherVersionIsRefusedNotHalfRead() {
        file.writeText(PositionCodec.encode(place(42_000)).replace("\"libretto_position\":1", "\"libretto_position\":2"))
        assertNull(opened().position.value)
        assertEquals(1, reports.size)
        assertTrue(reports[0], reports[0].contains("version 2"))
    }

    @Test fun bytesThatAreNotUtf8AreRefused() {
        file.writeBytes(byteArrayOf(0x7b, 0xff.toByte(), 0x7d))
        assertNull(opened().position.value)
        assertTrue(reports.single(), reports.single().contains("not UTF-8"))
    }

    @Test fun aLeftoverTemporaryFileFromAKillIsIgnored() = runBlocking {
        opened().save(place(5))
        folder.root.resolve("position.json.tmp").writeText("{\"libretto_po")
        assertEquals(place(5), opened().position.value)
        assertTrue(reports.isEmpty())
    }

    @Test fun twoQuickSavesLeaveTheLastOnDisk() = runBlocking {
        val s = opened()
        repeat(20) { round ->
            val first = place(round * 2L)
            val second = place(round * 2L + 1)
            // The second save is made, on another thread, while the first may still be writing.
            val one = async(io) { s.save(first) }
            while (s.position.value != first) Thread.yield()
            val two = async(io) { s.save(second) }
            listOf(one, two).awaitAll()
            assertEquals(second, s.position.value)
            assertEquals(second, (PositionCodec.decode(file.readText()) as PositionCodec.Decoded.Ok).position)
        }
        assertTrue(reports.isEmpty())
    }
}
