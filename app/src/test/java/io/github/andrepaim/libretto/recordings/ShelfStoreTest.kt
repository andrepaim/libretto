package io.github.andrepaim.libretto.recordings

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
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

    @org.junit.Ignore("issue pending: a shelf that cannot be read once is replaced by an empty one")
    @Test fun aShelfThatCannotBeReadOnceIsNotWrittenOver() {
        // Review round 1, area A, finding 1. A read that fails (here: the file cannot be opened)
        // must not let the next change replace the stored shelf with one that has lost its entries.
        val file = File(tmp.root, "library/shelf.json")
        file.parentFile!!.mkdirs()
        file.writeText(ShelfCodec.encode(shelf))
        val stored = file.readText()
        assertTrue(file.setReadable(false))
        try {
            val first = store(file)
            first.read()
            // What the library does at every start: the build's recording is put on the shelf.
            runBlocking { first.update { it.with(StoredRecording(prepared.copy(id = "90002"), addedAt = 99)) } }
            scopes.forEach { it.cancel() }
        } finally {
            file.setReadable(true)
        }
        val after = store(file).read()
        assertEquals("every entry survives", setOf("70001", "90001"), after.entries.map { it.id }.toSet() - "90002")
        assertTrue("the shelf on disk was not replaced: ${file.readText()}", file.readText() == stored || after.entries.size == 3)
    }

    @Test fun anotherVersionIsRefused() {
        val text = ShelfCodec.encode(shelf).replace("\"libretto_shelf\":1", "\"libretto_shelf\":2")
        assertTrue(ShelfCodec.decode(text) is ShelfCodec.Decoded.Refused)
    }
}
