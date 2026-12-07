package libretto.core.catalog

import libretto.core.JsonValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.InputStream

/** Taking in a catalog on the phone: verify, then switch in one step; anything else changes nothing. */
class CatalogKeeperTest {
    @get:Rule val tmp = TemporaryFolder()

    private val full get() = CatalogFixtures.oneFile.readBytes()
    private val prepared get() = CatalogFixtures.prepared.readBytes()

    private fun keeper() = CatalogKeeper(File(tmp.root, "catalog"))

    private fun source(bytes: ByteArray): () -> InputStream = { bytes.inputStream() }

    private fun withDate(bytes: ByteArray, date: String): ByteArray =
        String(bytes).replace("\"catalog_date\":\"2026-11-30\"", "\"catalog_date\":\"$date\"").toByteArray()

    private fun files(k: CatalogKeeper) = k.dir.list()!!.sorted()

    @Test fun nothingIsOpenBeforeACatalogIsTakenIn() {
        val k = keeper()
        assertNull(k.open())
        assertNull(k.installed())
    }

    @Test fun aCatalogTakenInIsOpenedAgainLater() {
        val k = keeper()
        val r = k.takeIn(source(full))
        assertTrue("$r", r is TakeInResult.Taken)
        assertEquals(8, (r as TakeInResult.Taken).catalog.header.recordings)
        val again = keeper().open()!!
        assertEquals("2026-11-30", again.header.catalogDate)
        assertTrue(9 in again)
    }

    @Test fun theCatalogOfEveryRecordingReplacesThePreparedOne() {
        val k = keeper()
        assertTrue(k.takeIn(source(prepared)) is TakeInResult.Taken)
        assertEquals(Selection.PREPARED, k.installed()!!.selection)
        assertTrue(k.takeIn(source(full)) is TakeInResult.Taken)
        assertEquals(Selection.ALL, k.open()!!.header.selection)
        assertEquals(1, files(k).count { it.endsWith(".lbcat") })
    }

    @Test fun thePreparedCatalogNeverReplacesTheCatalogOfEveryRecording() {
        val k = keeper()
        k.takeIn(source(full))
        val r = k.takeIn(source(withDate(prepared, "2027-01-01")))
        assertTrue("$r", r is TakeInResult.Unchanged)
        assertEquals(Selection.ALL, k.open()!!.header.selection)
    }

    @Test fun theSameCatalogIsNotTakenInTwiceAndIsSkippedBeforeItIsRead() {
        val k = keeper()
        k.takeIn(source(full))
        var opened = 0
        val r = k.takeIn { opened++; full.inputStream() }
        assertTrue("$r", r is TakeInResult.Unchanged)
        assertEquals("only the header was read", 1, opened)
    }

    @Test fun anOlderCatalogIsNotTakenInAndANewerOneIs() {
        val k = keeper()
        k.takeIn(source(full))
        assertTrue(k.takeIn(source(withDate(full, "2026-10-01"))) is TakeInResult.Unchanged)
        assertTrue(k.takeIn(source(withDate(full, "2027-01-15"))) is TakeInResult.Taken)
        assertEquals("2027-01-15", k.open()!!.header.catalogDate)
    }

    @Test fun aDamagedCatalogOrOneOfAnotherFormatChangesNothing() {
        val k = keeper()
        k.takeIn(source(full))
        val before = files(k)
        val newer = withDate(full, "2027-02-01")
        val damaged = newer.copyOf(newer.size / 2)
        assertTrue(k.takeIn(source(damaged)) is TakeInResult.Refused)
        val otherFormat = String(newer).replaceFirst("\"format\":1", "\"format\":2").toByteArray()
        assertTrue(k.takeIn(source(otherFormat)) is TakeInResult.Refused)
        val badWork = CatalogFixtures.tree(CatalogFixtures.oneFile).with("catalog_date", str("2027-02-01"))
            .withRecording(0) { it.with("work", JsonValue.Num(true, 8, 8.0)) }.toJson().toByteArray()
        assertTrue(k.takeIn(source(badWork)) is TakeInResult.Refused)
        assertEquals(before, files(k))
        assertEquals("2026-11-30", k.open()!!.header.catalogDate)
    }

    @Test fun aCatalogInterruptedHalfWayChangesNothing() {
        val k = keeper()
        k.takeIn(source(full))
        val before = files(k)
        val newer = withDate(full, "2027-02-01")
        val r = k.takeIn {
            object : InputStream() {
                val inner = newer.inputStream()
                var read = 0
                override fun read(): Int {
                    if (read++ > newer.size / 2) throw IOException("the connection dropped")
                    return inner.read()
                }
            }
        }
        assertTrue("$r", r is TakeInResult.Failed)
        assertEquals(before, files(k))
        assertEquals("2026-11-30", k.open()!!.header.catalogDate)
    }

    @Test fun whatACrashLeftBehindIsRemovedAndTheOldCatalogStaysInUse() {
        val k = keeper()
        k.takeIn(source(full))
        val before = files(k)
        File(k.dir, "incoming-123.lbcat").writeBytes(ByteArray(1000))
        File(k.dir, "current.tmp").writeText("nothing")
        k.clean()
        assertEquals(before, files(k))
        assertNotNull(k.open())
    }

    @Test fun aCatalogFileDamagedOnThePhoneIsNotOpened() {
        val k = keeper()
        k.takeIn(source(full))
        val file = k.dir.listFiles()!!.first { it.name.endsWith(".lbcat") }
        file.writeBytes(file.readBytes().copyOf(100))
        assertNull(k.open())
        // and a good catalog can still be taken in
        assertTrue(k.takeIn(source(full)) is TakeInResult.Taken)
        assertNotNull(k.open())
    }

    @Test fun theOldCatalogStaysReadableWhileTheNewOneIsSwitchedTo() {
        val k = keeper()
        val old = (k.takeIn(source(full)) as TakeInResult.Taken).catalog
        assertTrue(k.takeIn(source(withDate(full, "2027-01-15"))) is TakeInResult.Taken)
        // a search already holding the old catalog still answers
        assertEquals(listOf(2, 3, 4, 5), old.search("ivan").works.map { it.leadRecordingId })
        assertEquals("2026-11-30", old.header.catalogDate)
    }

    @Test fun theCatalogInUseOpensWhileANewOneIsBeingTakenIn() {
        val k = keeper()
        k.takeIn(source(full))
        val newer = withDate(full, "2027-01-15")
        val seconds = java.util.concurrent.TimeUnit.SECONDS
        val reading = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(2)
        try {
            // The take-in holds the keeper's lock while it waits; never for more than 10 s.
            val slow = pool.submit<TakeInResult> {
                k.takeIn {
                    object : InputStream() {
                        val inner = newer.inputStream()
                        var n = 0
                        override fun read(): Int {
                            if (n++ == 2000) { reading.countDown(); release.await(10, seconds) }
                            return inner.read()
                        }
                    }
                }
            }
            assertTrue("the take-in did not start reading", reading.await(10, seconds))
            // Opened on a thread of its own and waited for with a limit: an open that waits for
            // the lock fails here, it does not hang the test.
            val opening = pool.submit<String?> { k.open()?.header?.catalogDate }
            val opened = try {
                opening.get(2, seconds)
            } catch (e: java.util.concurrent.TimeoutException) {
                null.also { org.junit.Assert.fail("open waited for the take-in") }
            }
            assertEquals("2026-11-30", opened)
            release.countDown()
            assertTrue("${slow.get(10, seconds)}", slow.get() is TakeInResult.Taken)
            assertEquals("2027-01-15", k.open()!!.header.catalogDate)
        } finally {
            release.countDown()
            pool.shutdownNow()
            pool.awaitTermination(10, seconds)
        }
    }

    @Test fun aRecordingTheNewCatalogLacksIsNotInIt() {
        val k = keeper()
        k.takeIn(source(full))
        assertTrue(9 in k.open()!!)
        val tree = CatalogFixtures.tree(CatalogFixtures.oneFile).with("catalog_date", str("2027-01-15"))
        val without9 = tree.with("recordings", JsonValue.Arr(tree.recordings().filter { (it["id"] as JsonValue.Num).long != 9L }))
        assertTrue(k.takeIn(source(without9.toJson().toByteArray())) is TakeInResult.Taken)
        val c = k.open()!!
        assertFalse(9 in c)
        assertNull(c.recording(9))
    }

    // --- a catalog rebuilt from the same copy, with a correction ---------------------------------

    /** [bytes] rebuilt from the same copy with a correction that joins recording 9 to work 6: the header is the same. */
    private fun corrected(bytes: ByteArray): ByteArray =
        String(bytes).replace("\"work\":9,", "\"work\":6,").toByteArray().also { check(!it.contentEquals(bytes)) }

    @Test fun aCorrectedCatalogOfTheSameCopyReplacesTheKeptOne() {
        val k = keeper()
        k.takeIn(source(full))
        val old = files(k).single { it.endsWith(".lbcat") }
        val r = k.takeIn(source(corrected(full)))
        assertTrue("$r", r is TakeInResult.Taken)
        assertEquals(6, k.open()!!.recording(9)!!.work)
        val now = files(k).filter { it.endsWith(".lbcat") }
        assertEquals(1, now.size)
        assertFalse("the old file is gone", old in now)
    }

    @Test fun theCorrectedCatalogIsNotTakenInAgainAndIsNotParsedToTellSo() {
        val k = keeper()
        k.takeIn(source(full))
        k.takeIn(source(corrected(full)))
        val before = files(k)
        var opened = 0
        val r = k.takeIn { opened++; corrected(full).inputStream() }
        assertTrue("$r", r is TakeInResult.Unchanged)
        assertEquals("its bytes are hashed in the one pass that peeks at the header", 1, opened)
        assertEquals(before, files(k))
    }

    @Test fun anOlderOrSmallerCorrectedCatalogChangesNothing() {
        val k = keeper()
        k.takeIn(source(withDate(full, "2027-01-15")))
        val before = files(k)
        assertTrue(k.takeIn(source(corrected(full))) is TakeInResult.Unchanged)
        val k2 = CatalogKeeper(File(tmp.root, "other"))
        k2.takeIn(source(full))
        val smaller = String(prepared).replace("\"rank\":3,", "\"rank\":30,").toByteArray().also { check(!it.contentEquals(prepared)) }
        assertTrue(k2.takeIn(source(smaller)) is TakeInResult.Unchanged)
        assertEquals(before, files(k))
        assertEquals("2027-01-15", k.open()!!.header.catalogDate)
        assertEquals(Selection.ALL, k2.open()!!.header.selection)
    }

    @Test fun aDamagedCorrectedCatalogChangesNothing() {
        val k = keeper()
        k.takeIn(source(full))
        val before = files(k)
        val c = corrected(full)
        assertTrue(k.takeIn(source(c.copyOf(c.size / 2))) is TakeInResult.Refused)
        assertEquals(before, files(k))
        assertEquals(9, k.open()!!.recording(9)!!.work)
    }

    @Test fun aCatalogKeptByAnEarlierAppIsReplacedOnceByTheSameOrACorrectedOne() {
        val k = keeper()
        k.takeIn(source(full))
        // an earlier app wrote only the file's name in `current`
        val pointer = File(k.dir, "current")
        pointer.writeText(pointer.readLines().first())
        assertNotNull(k.open())
        assertTrue(k.takeIn(source(corrected(full))) is TakeInResult.Taken)
        assertEquals(6, k.open()!!.recording(9)!!.work)
        assertTrue(k.takeIn(source(corrected(full))) is TakeInResult.Unchanged)
    }

    @Test fun whichCatalogToKeep() {
        val all = CatalogIdentity(1, CatalogShape.ONE_FILE, "2026-11-30", "a".repeat(64), Selection.ALL)
        val kept = KeptCatalog(all, store = "1".repeat(64), source = "2".repeat(64))
        assertNull(CatalogChoice.whyNot(null, all))
        // the same header says nothing on its own: the content decides
        assertNull(CatalogChoice.whyNot(kept, all))
        assertNull(CatalogChoice.whyNot(kept, all, store = "3".repeat(64)))
        assertNotNull(CatalogChoice.whyNot(kept, all, store = "1".repeat(64)))
        assertNotNull(CatalogChoice.whyNot(kept, all, source = "2".repeat(64)))
        assertNotNull(CatalogChoice.whyNot(kept, all.copy(catalogDate = "2026-10-01"), store = "3".repeat(64)))
        assertNotNull(CatalogChoice.whyNot(kept, all.copy(selection = Selection.PREPARED, catalogDate = "2027-01-01")))
        // nothing known of the kept one's content: anything not older or smaller is taken
        assertNull(CatalogChoice.whyNot(KeptCatalog(all, null, null), all, store = "1".repeat(64)))
        // an index does not replace the one file of the same copy (it has no audio files)
        assertNotNull(CatalogChoice.whyNot(kept, all.copy(shape = CatalogShape.INDEX), store = "3".repeat(64)))
    }

    @Test fun theHeaderIsPeekedWithoutReadingTheRecordings() {
        val peek = CatalogReader.peek(full.inputStream())!!
        assertEquals(CatalogIdentity(1, CatalogShape.ONE_FILE, "2026-11-30", "882856fae9ad1534d0df27005293d82df79662459457f27a45c206692f1df773", Selection.ALL), peek)
        assertNull(CatalogReader.peek("[1,2]".byteInputStream()))
        assertNull(CatalogReader.peek("{\"format\":1,".byteInputStream()))
    }

    // --- Codex review, round 1 (area D) ------------------------------------------------------

    @Test fun aCatalogDateWithALineBreakDoesNotLoseTheKeptCatalog() {
        val k = keeper()
        assertTrue(k.takeIn(source(full)) is TakeInResult.Taken)
        // A newer catalog whose date ends in an escaped line break: valid JSON, a string the
        // reader accepts as a date, and a file name the pointer `current` cannot hold on one line.
        val r = k.takeIn(source(withDate(full, "2026-12-01\\n")))
        val again = keeper().open()
        assertNotNull("after $r the folder holds ${files(k)}: no catalog opens", again)
        // It is refused: a catalog date is YYYY-MM-DD.
        assertEquals(listOf("field"), (r as TakeInResult.Refused).problems.map { it.code })
        assertEquals("2026-11-30", again!!.header.catalogDate)
    }

    @Test fun aCatalogFoundDamagedInUseIsSetAsideAndTheNextTakeInStartsAfresh() {
        val k = keeper()
        val inUse = (k.takeIn(source(full)) as TakeInResult.Taken).catalog
        val kept = files(k).single { it.endsWith(".lbcat") }
        assertTrue(k.setAside(inUse))
        // Renamed, not deleted; no catalog is in use any more.
        assertEquals(listOf(CatalogKeeper.REFUSED), files(k))
        assertNull(keeper().open())
        // The next take-in is a first one, and the file set aside stays through its clean-up.
        assertTrue(k.takeIn(source(prepared)) is TakeInResult.Taken)
        assertEquals(Selection.PREPARED, keeper().open()!!.header.selection)
        assertTrue(CatalogKeeper.REFUSED in files(k))
        assertEquals(3, files(k).size) // current, the new catalog, the one set aside
        assertFalse(kept in files(k))
        // A catalog that is not the one in use (one replaced since, or another file) is not set aside.
        assertFalse(k.setAside(inUse))
        assertEquals(Selection.PREPARED, keeper().open()!!.header.selection)
        // A second one set aside replaces the first: at most one is kept.
        assertTrue(k.setAside(keeper().open()!!))
        assertEquals(listOf(CatalogKeeper.REFUSED), files(k))
        assertEquals(Selection.PREPARED, CompactCatalog.open(java.io.File(k.dir, CatalogKeeper.REFUSED)).header.selection)
    }

    // --- Codex review, round 2 (area D) ------------------------------------------------------

    @Test fun aPointerThatCannotBeReadForAMomentDoesNotCostTheCatalogInUse() {
        val k = keeper()
        k.takeIn(source(full))
        val pointer = File(k.dir, "current")
        // Reading `current` fails (an I/O error) while the folder can still be written.
        assertTrue(pointer.setReadable(false))
        try {
            assumeFalse("the tests run with permission to read anything", pointer.canRead())
            val damaged = withDate(full, "2027-02-01").let { it.copyOf(it.size / 2) }
            assertTrue(k.takeIn(source(damaged)) !is TakeInResult.Taken)
        } finally {
            pointer.setReadable(true)
        }
        // The pointer reads again: the catalog it names must still be there.
        assertEquals("after the take-in the folder holds ${files(k)}", "2026-11-30", k.open()?.header?.catalogDate)
    }

    @Test fun aCatalogWithARecordingTooLargeToOpenIsRefusedAndTheOldOneStays() {
        val k = keeper()
        k.takeIn(source(full))
        // A newer catalog whose first recording's JSON is over 8 MiB (it deflates to a few KB).
        val huge = CatalogFixtures.tree(CatalogFixtures.oneFile).with("catalog_date", str("2027-02-01"))
            .withRecording(0) { it.with("description", str("word ".repeat(1_800_000))) }.toJson().toByteArray()
        val r = k.takeIn(source(huge))
        val opened = (r as? TakeInResult.Taken)?.catalog
        val lookup = opened?.let { c -> runCatching { c.recording(1) }.exceptionOrNull() }
        assertFalse("taken in, and then opening recording 1 throws $lookup", r is TakeInResult.Taken)
        assertEquals(listOf("too_large"), (r as TakeInResult.Refused).problems.map { it.code })
        assertEquals("2026-11-30", k.open()!!.header.catalogDate)
    }
}
