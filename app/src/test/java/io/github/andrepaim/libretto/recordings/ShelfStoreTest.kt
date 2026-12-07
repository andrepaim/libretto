package io.github.andrepaim.libretto.recordings

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ShelfStoreTest {
    @get:Rule val tmp = TemporaryFolder()
    private val scopes = mutableListOf<CoroutineScope>()

    @After fun tearDown() = scopes.forEach { it.cancel() }

    private val audioOnly = RecordingInfo(
        id = "70001", title = "Short Pieces “quoted”", authors = listOf("An Author", "Another"), readers = listOf("A Reader"),
        parts = listOf(
            PartInfo("one.mp3", "Part One", "https://example.invalid/one.mp3", 60_000, 1_234, "a".repeat(40)),
            PartInfo("two.mp3", null, "https://example.invalid/two.mp3", 30_000, null, null),
        ),
        language = "English",
    )
    private val prepared = audioOnly.copy(id = "90001", title = "Lantern", prepared = true, language = null)

    private val shelf = Shelf(
        listOf(
            StoredRecording(audioOnly, addedAt = 10, lastPlayedAt = 20, finishedAt = 30),
            StoredRecording(prepared, addedAt = 11),
        ),
        open = "70001",
    )

    private fun store(file: File = File(tmp.root, "library/shelf.json")): FileShelfStore {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default).also { scopes += it }
        return FileShelfStore(file, Dispatchers.IO, scope, report = {})
    }

    private fun FileShelfStore.read(): Shelf = runBlocking { withTimeout(5_000) { loaded.first { it } }; shelf.value }

    @Test fun theShelfRoundTripsThroughItsStoredForm() {
        val text = ShelfCodec.encode(shelf)
        assertEquals(shelf, (ShelfCodec.decode(text) as ShelfCodec.Decoded.Ok).shelf)
        assertEquals(text, ShelfCodec.encode((ShelfCodec.decode(text) as ShelfCodec.Decoded.Ok).shelf))
        assertTrue(text.startsWith("{\"libretto_shelf\":1,"))
    }

    @Test fun theShelfSurvivesARestart() {
        val first = store()
        first.read()
        runBlocking { first.update { shelf } }
        scopes.forEach { it.cancel() }
        assertEquals(shelf, store().read())
    }

    @Test fun aDamagedShelfIsSetAsideAndTheAppStartsWithAnEmptyOne() {
        val file = File(tmp.root, "library/shelf.json")
        file.parentFile!!.mkdirs()
        file.writeText(ShelfCodec.encode(shelf).replace("\"duration_ms\":60000", "\"duration_ms\":\"long\""))
        assertEquals(Shelf(), store(file).read())
        assertTrue(File(file.parentFile, "shelf.json.refused").isFile)
    }

    @Test fun aShelfThatCannotBeReadOnceIsNotWrittenOver() {
        // Issue #44. A read that fails (here: the file cannot be opened) must not let the next
        // change replace the stored shelf with one that has lost its entries: the shelf stays not
        // loaded, the change waits, and the file is read again until it can be.
        val file = File(tmp.root, "library/shelf.json")
        file.parentFile!!.mkdirs()
        file.writeText(ShelfCodec.encode(shelf))
        val stored = file.readText()
        val told = java.util.Collections.synchronizedList(mutableListOf<String>())
        assertTrue(file.setReadable(false))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default).also { scopes += it }
        val first = FileShelfStore(file, Dispatchers.IO, scope, report = { told += it }, retryMs = 50)
        // What the library does at every start: the build's recording is put on the shelf.
        val change = scope.launch { first.update { it.with(StoredRecording(prepared.copy(id = "90002"), addedAt = 99)) } }
        try {
            Thread.sleep(400)
            assertEquals("not loaded while it cannot be read", false, first.loaded.value)
            assertTrue("the change waits", change.isActive)
            assertEquals("the file is as it was", stored.toByteArray().size.toLong(), file.length())
            assertFalse("nothing was written beside it", File(file.parentFile, "shelf.json.tmp").exists())
            assertEquals("told once, not at every try", 1, told.count { "could not be read" in it })
        } finally {
            file.setReadable(true)
        }
        val after = first.read()
        runBlocking { withTimeout(5_000) { change.join() } }
        assertTrue("every entry survives: $after", after.entries.map { it.id }.containsAll(listOf("70001", "90001")))
        assertEquals("and the change is made on it", setOf("70001", "90001", "90002"), first.shelf.value.entries.map { it.id }.toSet())
        scopes.forEach { it.cancel() }
        assertEquals(setOf("70001", "90001", "90002"), store(file).read().entries.map { it.id }.toSet())
    }

    @Test fun aShelfThatCannotBeSetAsideIsNotWrittenOver() {
        // Issue #117 (review round 2, area A, finding 4). A shelf of a newer version (a downgrade)
        // is refused and moved to shelf.json.refused; here that move fails (a folder with something
        // in it has the name). The shelf is then kept as one that cannot be read: not loaded, the
        // library's first change (the build's recording put on the shelf) waits, nothing is written.
        val file = File(tmp.root, "library/shelf.json")
        file.parentFile!!.mkdirs()
        val newer = ShelfCodec.encode(shelf).replace("\"libretto_shelf\":1", "\"libretto_shelf\":2")
        file.writeText(newer)
        val obstacle = File(file.parentFile, "shelf.json.refused/something").apply { parentFile!!.mkdirs(); writeText("x") }
        val told = java.util.Collections.synchronizedList(mutableListOf<String>())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default).also { scopes += it }
        val s = FileShelfStore(file, Dispatchers.IO, scope, report = { told += it }, retryMs = 50)
        val change = scope.launch { s.update { it.with(StoredRecording(prepared.copy(id = "90002"), addedAt = 99)) } }
        runBlocking { withTimeout(5_000) { while (told.none { "could not be moved aside" in it }) kotlinx.coroutines.delay(10) } }
        assertFalse("not loaded", s.loaded.value)
        assertTrue("the change waits", change.isActive)
        assertEquals(newer, file.readText())
        assertTrue("never said to be kept aside: $told", told.none { "It is kept as" in it })
        // Once it can be set aside, it is, and the shelf starts empty with the change made.
        obstacle.parentFile!!.deleteRecursively()
        runBlocking { withTimeout(5_000) { change.join() } }
        assertEquals(newer, File(file.parentFile, "shelf.json.refused").readText())
        assertEquals(listOf("90002"), s.shelf.value.entries.map { it.id })
    }

    @Test fun anotherVersionIsRefused() {
        val text = ShelfCodec.encode(shelf).replace("\"libretto_shelf\":1", "\"libretto_shelf\":2")
        assertTrue(ShelfCodec.decode(text) is ShelfCodec.Decoded.Refused)
    }
}
