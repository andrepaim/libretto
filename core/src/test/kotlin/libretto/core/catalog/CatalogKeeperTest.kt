package libretto.core.catalog

import libretto.core.JsonValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
        val reading = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val slow = Thread {
            k.takeIn {
                object : InputStream() {
                    val inner = newer.inputStream()
                    var n = 0
                    override fun read(): Int {
                        if (n++ == 2000) { reading.countDown(); release.await() }
                        return inner.read()
                    }
                }
            }
        }
        slow.start()
        assertTrue(reading.await(10, java.util.concurrent.TimeUnit.SECONDS))
        val t = System.nanoTime()
        assertEquals("2026-11-30", k.open()!!.header.catalogDate)
        assertTrue("open waited for the take-in", System.nanoTime() - t < 2_000_000_000L)
        release.countDown()
        slow.join(10_000)
        assertEquals("2027-01-15", k.open()!!.header.catalogDate)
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

    @Test fun theHeaderIsPeekedWithoutReadingTheRecordings() {
        val peek = CatalogReader.peek(full.inputStream())!!
        assertEquals(CatalogIdentity(1, CatalogShape.ONE_FILE, "2026-11-30", "882856fae9ad1534d0df27005293d82df79662459457f27a45c206692f1df773", Selection.ALL), peek)
        assertNull(CatalogReader.peek("[1,2]".byteInputStream()))
        assertNull(CatalogReader.peek("{\"format\":1,".byteInputStream()))
    }
}
