package libretto.core.catalog

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/**
 * The compact store made beforehand, by the build on a desktop (docs/formats.md section 16,
 * "Made beforehand"), and taken in on the phone by copying and verifying it.
 */
class BundledStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private val full get() = CatalogFixtures.oneFile.readBytes()

    private fun keeper() = CatalogKeeper(File(tmp.root, "catalog"))

    private fun files(k: CatalogKeeper) = k.dir.list()!!.sorted()

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    private class Made(val store: ByteArray, val manifest: ByteArray)

    private fun make(catalog: ByteArray, name: String = "all"): Made {
        val store = File(tmp.root, "$name.lbcat")
        val manifest = File(tmp.root, "$name.lbcat.json")
        val r = BundledStore.make(catalog.inputStream(), store, manifest)
        assertTrue("$r", r is CatalogReadResult.Read)
        return Made(store.readBytes(), manifest.readBytes())
    }

    private fun withDate(bytes: ByteArray, date: String): ByteArray =
        String(bytes).replace("\"catalog_date\":\"2026-11-30\"", "\"catalog_date\":\"$date\"").toByteArray()

    private fun take(k: CatalogKeeper, m: Made, store: ByteArray = m.store): TakeInResult =
        k.takeInStore({ m.manifest.inputStream() }, { store.inputStream() })

    @Test fun theStoreIsTheFileATakeInOfTheSameCatalogWrites() {
        val made = make(full)
        val built = File(tmp.root, "built.lbcat")
        assertTrue(CompactCatalog.build(full.inputStream(), built) is CatalogReadResult.Read)
        assertArrayEquals(built.readBytes(), made.store)
    }

    /**
     * The bytes the store of testdata/catalog/one-file/catalog.json has, on any machine. The device
     * test `CatalogDeviceTest.theStoreMadeOnThePhoneIsTheOneTheDesktopMakes` asserts the same SHA-256
     * for the store Android makes, so a store the build makes is the file the phone would make.
     * A change to the fixture or to the store's layout changes it, in both places.
     */
    @Test fun theStoreOfTheSharedFixtureHasFixedBytes() {
        assertEquals(FIXTURE_STORE_SHA256, hex(MessageDigest.getInstance("SHA-256").digest(make(full).store)))
    }

    @Test fun theManifestNamesTheStoresSizeChecksumAndHeader() {
        val made = make(full)
        val m = BundledStore.readManifest(made.manifest.inputStream())!!
        assertEquals(CompactCatalog.VERSION, m.storeVersion)
        assertEquals(made.store.size.toLong(), m.bytes)
        assertEquals(hex(MessageDigest.getInstance("SHA-256").digest(made.store)), m.sha256)
        val file = File(tmp.root, "x.lbcat").apply { writeBytes(made.store) }
        assertEquals(CompactCatalog.open(file).header, m.header)
    }

    @Test fun aRefusedCatalogMakesNoStore() {
        val store = File(tmp.root, "all.lbcat")
        val manifest = File(tmp.root, "all.lbcat.json")
        val r = BundledStore.make(full.copyOf(full.size / 2).inputStream(), store, manifest)
        assertTrue("$r", r is CatalogReadResult.Refused)
        assertFalse(store.exists())
        assertFalse(manifest.exists())
    }

    @Test fun theToolMakesBothFilesAndFailsOnARefusedCatalog() {
        val catalog = File(tmp.root, "c.json").apply { writeBytes(full) }
        val store = File(tmp.root, "t.lbcat")
        val manifest = File(tmp.root, "t.lbcat.json")
        assertEquals(0, BundledStore.run(arrayOf(catalog.path, store.path, manifest.path)))
        assertArrayEquals(make(full).store, store.readBytes())
        assertNotNull(BundledStore.readManifest(manifest.inputStream()))
        catalog.writeBytes(full.copyOf(100))
        assertEquals(1, BundledStore.run(arrayOf(catalog.path, store.path, manifest.path)))
        assertFalse(store.exists() || manifest.exists())
        assertEquals(2, BundledStore.run(arrayOf(catalog.path)))
    }

    @Test fun aStoreIsTakenInAndSearchesAsTheCatalogDoes() {
        val k = keeper()
        val r = take(k, make(full))
        assertTrue("$r", r is TakeInResult.Taken)
        val fromJson = CatalogKeeper(File(tmp.root, "json")).also { it.takeIn { full.inputStream() } }.open()!!
        val c = keeper().open()!!
        assertEquals(fromJson.header, c.header)
        for (q in listOf("ivan", "dostoevsky", "the")) assertEquals(fromJson.search(q), c.search(q))
        assertEquals(1, files(k).count { it.endsWith(".lbcat") })
    }

    @Test fun theSameStoreIsNotTakenInTwiceAndIsNotReadToTellSo() {
        val k = keeper()
        val made = make(full)
        take(k, made)
        var opened = 0
        val r = k.takeInStore({ made.manifest.inputStream() }, { opened++; made.store.inputStream() })
        assertTrue("$r", r is TakeInResult.Unchanged)
        assertEquals(0, opened)
        // nor is the catalog itself, once its store is in use
        assertTrue(k.takeIn { full.inputStream() } is TakeInResult.Unchanged)
    }

    @Test fun aStoreOfAnOlderCatalogOrOfThePreparedOnesDoesNotReplaceTheOneInUse() {
        val k = keeper()
        k.takeIn { withDate(full, "2027-01-15").inputStream() }
        assertTrue(take(k, make(full)) is TakeInResult.Unchanged)
        val prepared = CatalogFixtures.prepared.readBytes()
        assertTrue(take(k, make(withDate(prepared, "2027-02-01"), "prepared")) is TakeInResult.Unchanged)
        assertEquals("2027-01-15", k.open()!!.header.catalogDate)
    }

    @Test fun aDamagedStoreChangesNothing() {
        val k = keeper()
        k.takeIn { full.inputStream() }
        val before = files(k)
        val made = make(withDate(full, "2027-02-01"))
        val cut = made.store.copyOf(made.store.size - 10)
        assertTrue(take(k, made, cut) is TakeInResult.Refused)
        val flipped = made.store.copyOf().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() }
        assertTrue(take(k, made, flipped) is TakeInResult.Refused)
        val longer = made.store + byteArrayOf(0)
        assertTrue(take(k, made, longer) is TakeInResult.Refused)
        assertEquals(before, files(k))
        assertEquals("2026-11-30", k.open()!!.header.catalogDate)
    }

    @Test fun aStoreInterruptedHalfWayChangesNothing() {
        val k = keeper()
        k.takeIn { full.inputStream() }
        val before = files(k)
        val made = make(withDate(full, "2027-02-01"))
        val r = k.takeInStore({ made.manifest.inputStream() }) {
            object : InputStream() {
                val inner = made.store.inputStream()
                var read = 0
                override fun read(): Int {
                    if (read++ > made.store.size / 2) throw IOException("the read failed")
                    return inner.read()
                }
            }
        }
        assertTrue("$r", r is TakeInResult.Failed)
        assertEquals(before, files(k))
        assertEquals("2026-11-30", k.open()!!.header.catalogDate)
    }

    @Test fun aCopyCutOffByTheAppBeingKilledIsRemovedAndTheNextLaunchCopiesAgain() {
        val k = keeper()
        k.takeIn { CatalogFixtures.prepared.readBytes().inputStream() }
        val made = make(full)
        // what a copy stopped half-way leaves: a part of the store under an incoming name
        File(k.dir, "incoming-1.lbcat").writeBytes(made.store.copyOf(made.store.size / 2))
        assertEquals(Selection.PREPARED, k.open()!!.header.selection)
        val r = take(k, made)
        assertTrue("$r", r is TakeInResult.Taken)
        assertEquals(Selection.ALL, k.open()!!.header.selection)
        assertEquals(listOf("current"), files(k).filter { !it.startsWith("catalog-") })
        assertEquals(1, files(k).count { it.endsWith(".lbcat") })
    }

    @Test fun aManifestThatIsNotOneOrDoesNotMatchItsStoreIsRefused() {
        val k = keeper()
        val made = make(full)
        val other = make(withDate(full, "2027-02-01"), "other")
        // the manifest of one store with the bytes of another
        assertTrue(k.takeInStore({ made.manifest.inputStream() }, { other.store.inputStream() }) is TakeInResult.Refused)
        val version = String(made.manifest).replace("\"store_version\":1", "\"store_version\":2").toByteArray()
        assertTrue(k.takeInStore({ version.inputStream() }, { made.store.inputStream() }) is TakeInResult.Refused)
        assertTrue(k.takeInStore({ "{}".byteInputStream() }, { made.store.inputStream() }) is TakeInResult.Refused)
        assertTrue(k.takeInStore({ "not json".byteInputStream() }, { made.store.inputStream() }) is TakeInResult.Refused)
        assertEquals(null, k.open())
        assertTrue(files(k).isEmpty())
    }

    // --- a catalog rebuilt from the same copy, with a correction ---------------------------------

    /** [bytes] rebuilt from the same copy with a correction that joins recording 9 to work 6: the header is the same. */
    private fun corrected(bytes: ByteArray): ByteArray =
        String(bytes).replace("\"work\":9,", "\"work\":6,").toByteArray().also { check(!it.contentEquals(bytes)) }

    @Test fun aCorrectedStoreOfTheSameCopyReplacesTheKeptOneOnce() {
        val k = keeper()
        take(k, make(full))
        val old = files(k).single { it.endsWith(".lbcat") }
        val fixed = make(corrected(full), "fixed")
        assertEquals(BundledStore.readManifest(make(full).manifest.inputStream())!!.header, BundledStore.readManifest(fixed.manifest.inputStream())!!.header)
        val r = take(k, fixed)
        assertTrue("$r", r is TakeInResult.Taken)
        assertEquals(6, k.open()!!.recording(9)!!.work)
        val now = files(k).filter { it.endsWith(".lbcat") }
        assertEquals(1, now.size)
        assertFalse("the old file is gone", old in now)
        // a later launch with the same build reads the manifest only
        var opened = 0
        assertTrue(k.takeInStore({ fixed.manifest.inputStream() }, { opened++; fixed.store.inputStream() }) is TakeInResult.Unchanged)
        assertEquals(0, opened)
        // nor is the corrected catalog taken in again from its JSON
        assertTrue(k.takeIn { corrected(full).inputStream() } is TakeInResult.Unchanged)
        assertEquals(now, files(k).filter { it.endsWith(".lbcat") })
    }

    @Test fun aCorrectedStoreReplacesACatalogTakenInFromJson() {
        val k = keeper()
        k.takeIn { full.inputStream() }
        assertTrue(take(k, make(corrected(full))) is TakeInResult.Taken)
        assertEquals(6, k.open()!!.recording(9)!!.work)
        // and the store of what was kept before is no longer the same catalog either
        assertTrue(take(k, make(full, "again")) is TakeInResult.Taken)
        assertEquals(9, k.open()!!.recording(9)!!.work)
    }

    @Test fun anOlderOrSmallerCorrectedStoreChangesNothing() {
        val k = keeper()
        take(k, make(withDate(full, "2027-01-15")))
        val before = files(k)
        var opened = 0
        val older = make(corrected(full), "older")
        assertTrue(k.takeInStore({ older.manifest.inputStream() }, { opened++; older.store.inputStream() }) is TakeInResult.Unchanged)
        val prepared = CatalogFixtures.prepared.readBytes()
        val small = make(String(withDate(prepared, "2027-01-15")).replace("\"rank\":3,", "\"rank\":30,").toByteArray(), "small")
        assertTrue(k.takeInStore({ small.manifest.inputStream() }, { opened++; small.store.inputStream() }) is TakeInResult.Unchanged)
        assertEquals(0, opened)
        assertEquals(before, files(k))
        assertEquals(Selection.ALL, k.open()!!.header.selection)
    }

    @Test fun aDamagedCorrectedStoreChangesNothing() {
        val k = keeper()
        take(k, make(full))
        val before = files(k)
        val fixed = make(corrected(full), "fixed")
        assertTrue(take(k, fixed, fixed.store.copyOf(fixed.store.size - 10)) is TakeInResult.Refused)
        val flipped = fixed.store.copyOf().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() }
        assertTrue(take(k, fixed, flipped) is TakeInResult.Refused)
        assertEquals(before, files(k))
        assertEquals(9, k.open()!!.recording(9)!!.work)
        // the next launch tries again, and takes it when it is whole
        assertTrue(take(k, fixed) is TakeInResult.Taken)
    }

    @Test fun aStoreKeptByAnEarlierAppIsCopiedOnceMore() {
        val k = keeper()
        val made = make(full)
        take(k, made)
        // an earlier app wrote only the file's name in `current`: what it holds is not known
        val pointer = File(k.dir, "current")
        pointer.writeText(pointer.readLines().first())
        assertTrue(take(k, made) is TakeInResult.Taken)
        var opened = 0
        assertTrue(k.takeInStore({ made.manifest.inputStream() }, { opened++; made.store.inputStream() }) is TakeInResult.Unchanged)
        assertEquals(0, opened)
    }

    @Test fun theBuildCanCheckACatalogWithoutMakingAStore() {
        assertEquals(0, BundledStore.run(arrayOf("--check", CatalogFixtures.prepared.path)))
        val bad = File(tmp.root, "bad.json").apply { writeText(CatalogFixtures.prepared.readText().replace("\"catalog_date\":\"2026-11-30\"", "\"catalog_date\":\"soon\"")) }
        assertEquals(1, BundledStore.run(arrayOf("--check", bad.path)))
        assertEquals(1, BundledStore.run(arrayOf("--check", File(tmp.root, "missing.json").path)))
        assertEquals(listOf("bad.json"), tmp.root.list()!!.toList())
    }

    @Test fun aManifestWhoseDateIsNotADateIsRefused() {
        val k = keeper()
        val made = make(full)
        val bad = String(made.manifest).replace("\"catalog_date\":\"2026-11-30\"", "\"catalog_date\":\"2026-12-01\\n\"").toByteArray()
        var opened = 0
        val r = k.takeInStore({ bad.inputStream() }, { opened++; made.store.inputStream() })
        assertEquals("$r", "not_store", (r as TakeInResult.Refused).problems.single().code)
        assertEquals(0, opened)
    }

    @Test fun aStoreWhoseHeaderIsNotItsManifestsIsRefused() {
        val k = keeper()
        val made = make(full)
        // a manifest of the right size and checksum, but another catalog date: the store says otherwise
        val lying = String(made.manifest).replace("\"catalog_date\":\"2026-11-30\"", "\"catalog_date\":\"2027-03-01\"").toByteArray()
        val r = k.takeInStore({ lying.inputStream() }, { made.store.inputStream() })
        assertTrue("$r", r is TakeInResult.Refused)
        assertEquals(null, k.open())
    }

    // --- Codex review, round 2 (area D) ------------------------------------------------------

    /** The fixture with recording 1's JSON over the reader's 8 MiB limit (it deflates to a few KB), dated [date]. */
    private fun oversized(date: String): ByteArray =
        CatalogFixtures.tree(CatalogFixtures.oneFile).with("catalog_date", str(date))
            .withRecording(0) { it.with("description", str("word ".repeat(1_800_000))) }.toJson().toByteArray()

    @Test fun theBuildRefusesARecordTooLargeForThePhone() {
        val store = File(tmp.root, "big.lbcat")
        val manifest = File(tmp.root, "big.lbcat.json")
        val r = BundledStore.make(oversized("2027-02-01").inputStream(), store, manifest)
        assertEquals(listOf("too_large"), (r as CatalogReadResult.Refused).problems.map { it.code })
        assertFalse(store.exists())
        assertFalse(manifest.exists())
    }

    @Test fun aStoreWithARecordThePhoneWouldRefuseIsNotTakenIn() {
        val k = keeper()
        assertTrue(take(k, make(full)) is TakeInResult.Taken)
        // A store made without the writer's limit (by another build of core): its header opens,
        // its record does not.
        val store = File(tmp.root, "big.lbcat")
        val manifest = File(tmp.root, "big.lbcat.json")
        assertTrue(BundledStore.make(oversized("2027-02-01").inputStream(), store, manifest, Int.MAX_VALUE) is CatalogReadResult.Read)
        val r = take(k, Made(store.readBytes(), manifest.readBytes()))
        assertTrue("$r", r is TakeInResult.Refused)
        assertEquals("2026-11-30", k.open()!!.header.catalogDate)
        assertEquals(1, files(k).count { it.endsWith(".lbcat") })
    }
}

/** See [BundledStoreTest.theStoreOfTheSharedFixtureHasFixedBytes]. */
private const val FIXTURE_STORE_SHA256 = "b50ae225c75a3a08da877d8413f3fbb9395c86caf720877459701a2a86ae7397"
