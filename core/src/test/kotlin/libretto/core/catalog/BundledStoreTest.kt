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

    @Test fun aStoreWhoseHeaderIsNotItsManifestsIsRefused() {
        val k = keeper()
        val made = make(full)
        // a manifest of the right size and checksum, but another catalog date: the store says otherwise
        val lying = String(made.manifest).replace("\"catalog_date\":\"2026-11-30\"", "\"catalog_date\":\"2027-03-01\"").toByteArray()
        val r = k.takeInStore({ lying.inputStream() }, { made.store.inputStream() })
        assertTrue("$r", r is TakeInResult.Refused)
        assertEquals(null, k.open())
    }
}

/** See [BundledStoreTest.theStoreOfTheSharedFixtureHasFixedBytes]. */
private const val FIXTURE_STORE_SHA256 = "b50ae225c75a3a08da877d8413f3fbb9395c86caf720877459701a2a86ae7397"
