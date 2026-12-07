package libretto.core.catalog

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.DigestInputStream
import java.security.MessageDigest

sealed class TakeInResult {
    /** The catalog was checked, kept and switched to; [catalog] is open. */
    data class Taken(val catalog: Catalog) : TakeInResult()

    /** The file was refused; nothing changed. */
    data class Refused(val problems: List<CatalogProblem>) : TakeInResult()

    /** The catalog is the one in use, older, or a smaller selection; nothing changed. */
    data class Unchanged(val reason: String) : TakeInResult()

    /** Reading or writing failed half-way (a dropped connection, a full disk); nothing changed. */
    data class Failed(val message: String) : TakeInResult()
}

/**
 * What the phone knows of the catalog it keeps: its header's [identity], and the SHA-256 (lower-case
 * hex) of its store file ([store], the `.lbcat`, which depends only on the catalog it was made from)
 * and of the published JSON it was read from ([source], uncompressed); each null when not known.
 */
data class KeptCatalog(val identity: CatalogIdentity, val store: String?, val source: String?)

/**
 * Which of two catalogs the phone keeps (docs/formats.md section 16, "Taking in"). The header cannot
 * tell apart two catalogs built from one copy (another corrections file, builder version, set of
 * prepared editions or rights rule); their content does, by the SHA-256 of the store or of the JSON.
 */
object CatalogChoice {
    /**
     * Null to take [candidate] in, or why not. [store] and [source] are the candidate's SHA-256s, of
     * its store and of its JSON, when known. With neither, only the header rules answer, and null
     * then means that the content must be read to tell.
     */
    fun whyNot(installed: KeptCatalog?, candidate: CatalogIdentity, store: String? = null, source: String? = null): String? {
        if (installed == null) return null
        val kept = installed.identity
        if (candidate.selection == Selection.PREPARED && kept.selection == Selection.ALL) {
            return "the catalog of the prepared recordings does not replace the catalog of every recording"
        }
        if (candidate.catalogDate < kept.catalogDate) return "the catalog of ${candidate.catalogDate} is older than the one in use (${kept.catalogDate})"
        val sameCopy = candidate.catalogDate == kept.catalogDate && candidate.copySha256 == kept.copySha256 && candidate.selection == kept.selection
        if (sameCopy && candidate.shape == CatalogShape.INDEX && kept.shape == CatalogShape.ONE_FILE) {
            return "an index of this copy does not replace its catalog in one file"
        }
        if (store != null && store == installed.store) return "this catalog is already in use"
        if (source != null && source == installed.source) return "this catalog is already in use"
        return null
    }
}

/**
 * The phone's catalog folder: at most one catalog in use, named by the file `current`, and
 * nothing else once a take-in or [clean] has finished.
 *
 * A catalog is taken in by reading and checking it into a new file beside the one in use, opening
 * that file to be sure it reads, and then replacing `current` by renaming a new pointer over it:
 * the switch is that one rename. Until then the catalog in use is untouched; a refusal, a failure
 * or a crash half-way leaves only a stray file, which the next take-in or [clean] removes. A
 * [Catalog] already open stays readable after the switch (its file is removed from the folder but
 * stays mapped), so a search in progress finishes on the old catalog.
 *
 * `current` holds the file's name on its first line, then `store <sha256>` and, for a catalog read
 * from JSON, `source <sha256>`: what tells a catalog of the same header but other content.
 */
class CatalogKeeper(val dir: File) {
    /** Held while a catalog is taken in or the folder cleaned; opening never waits for it. */
    private val lock = Any()
    private val pointer get() = File(dir, CURRENT)

    companion object {
        /** The catalog last found damaged in use, set aside by [setAside]; at most one is kept. */
        const val REFUSED = "refused.lbcat"
        private const val CURRENT = "current"
        private const val SUFFIX = ".lbcat"
        private val HEX64 = Regex("[0-9a-f]{64}")
    }

    /**
     * The catalog in use, opened, or null when there is none or its file is damaged. It does not
     * wait for a take-in in progress: `current` is only ever replaced whole, by a rename.
     */
    fun open(): Catalog? {
        repeat(2) {
            val file = currentFile() ?: return null
            try {
                return CompactCatalog.open(file)
            } catch (e: IOException) {
                // The file may have been switched away between reading `current` and opening it.
                if (currentFile() == file) return null
            }
        }
        return null
    }

    /** The header of the catalog in use, or null. */
    fun installed(): CatalogHeader? = open()?.use { it.header }

    private class Pointer(val file: File, val store: String?, val source: String?)

    /** The pointer `current`, or null when there is none or it names no catalog file; [IOException] when it is there but cannot be read. */
    private fun readPointer(): Pointer? = readPointer(pointer)

    private fun readPointer(from: File): Pointer? {
        if (!from.exists()) return null
        val lines = from.readLines(Charsets.UTF_8)
        val name = lines.firstOrNull()?.trim().orEmpty()
        if (name.isEmpty() || name.contains('/') || !name.endsWith(SUFFIX)) return null
        val file = File(dir, name).takeIf { it.isFile } ?: return null
        fun key(k: String) = lines.drop(1).map { it.trim().split(' ') }
            .firstOrNull { it.size == 2 && it[0] == k && HEX64.matches(it[1]) }?.get(1)
        return Pointer(file, key("store"), key("source"))
    }

    /** The catalog file in use, or null, also when `current` cannot be read now. */
    private fun currentFile(): File? = try { readPointer()?.file } catch (e: IOException) { null }

    /**
     * Null when `current` reads (or is absent), else why not: a take-in then changes nothing, since
     * without it the catalog in use cannot be told from a stray file.
     */
    private fun unreadablePointer(): String? = try { readPointer(); null } catch (e: IOException) { "The catalog in use cannot be read now (${e.message}); nothing was changed" }

    /** The catalog in use and what is known of its content, or null. */
    private fun kept(): KeptCatalog? {
        val p = try { readPointer() } catch (e: IOException) { null } ?: return null
        val identity = open()?.use { it.header.identity } ?: return null
        return KeptCatalog(identity, p.store, p.source)
    }

    /**
     * Takes in the published catalog [source] gives. [source] is called once to peek at the header,
     * so that an older or smaller catalog is skipped without reading the rest, and one already in
     * use is told by the SHA-256 of its bytes, hashed in the same pass without being parsed; it is
     * called once more to read it whole. A catalog of the same header whose JSON is not the one in
     * use is read whole and dropped if its store comes out the same as the one in use.
     */
    fun takeIn(source: () -> InputStream): TakeInResult = synchronized(lock) {
        if (!dir.isDirectory && !dir.mkdirs()) return TakeInResult.Failed("Cannot create $dir")
        unreadablePointer()?.let { return TakeInResult.Failed(it) }
        clean()
        val installed = kept()
        try {
            source().use { input ->
                val sha = MessageDigest.getInstance("SHA-256")
                val hashed = DigestInputStream(input, sha)
                val peeked = CatalogReader.peek(hashed)
                if (peeked != null) {
                    CatalogChoice.whyNot(installed, peeked)?.let { return TakeInResult.Unchanged(it) }
                    if (installed?.source != null) {
                        drain(hashed)
                        CatalogChoice.whyNot(installed, peeked, source = BundledStore.hex(sha.digest()))?.let { return TakeInResult.Unchanged(it) }
                    }
                }
            }
        } catch (e: IOException) {
            return TakeInResult.Failed("The catalog could not be read: ${e.message}")
        }
        val incoming = File(dir, "incoming-${System.nanoTime()}$SUFFIX")
        try {
            val sha = MessageDigest.getInstance("SHA-256")
            val result = source().use { input ->
                val hashed = DigestInputStream(input, sha)
                CompactCatalog.build(hashed, incoming).also { if (it is CatalogReadResult.Read) drain(hashed) }
            }
            if (result is CatalogReadResult.Refused) return TakeInResult.Refused(result.problems)
            val header = (result as CatalogReadResult.Read).header
            val json = BundledStore.hex(sha.digest())
            val store = sha256(incoming)
            CatalogChoice.whyNot(installed, header.identity, store, json)?.let { incoming.delete(); return TakeInResult.Unchanged(it) }
            return keep(incoming, header, store, json)
        } catch (e: IOException) {
            incoming.delete()
            return TakeInResult.Failed("The catalog could not be taken in: ${e.message}")
        }
    }

    /**
     * Takes in a store made beforehand ([BundledStore]): [manifest] is read first, and a store
     * already in use (its SHA-256 is the kept store's), older, or of a smaller selection is skipped
     * without calling [store]. Otherwise the store is copied beside the one in use and kept only if
     * its size and SHA-256 are the manifest's and it opens with the manifest's header; then it is
     * switched to as [takeIn] does. A store of another version, or one that does not match its
     * manifest, is refused.
     */
    fun takeInStore(manifest: () -> InputStream, store: () -> InputStream): TakeInResult = synchronized(lock) {
        if (!dir.isDirectory && !dir.mkdirs()) return TakeInResult.Failed("Cannot create $dir")
        unreadablePointer()?.let { return TakeInResult.Failed(it) }
        clean()
        val installed = kept()
        val m = try {
            manifest().use { BundledStore.readManifest(it) }
        } catch (e: IOException) {
            return TakeInResult.Failed("The store's manifest could not be read: ${e.message}")
        } ?: return refused("not_store", "The file is not the manifest of a catalog store.")
        if (m.storeVersion != CompactCatalog.VERSION) {
            return refused("format", "The store is of version ${m.storeVersion}; this app reads version ${CompactCatalog.VERSION}.")
        }
        CatalogChoice.whyNot(installed, m.header.identity, store = m.sha256)?.let { return TakeInResult.Unchanged(it) }
        val incoming = File(dir, "incoming-${System.nanoTime()}$SUFFIX")
        try {
            val sha = MessageDigest.getInstance("SHA-256")
            var count = 0L
            store().use { input ->
                FileOutputStream(incoming).use { out ->
                    val buf = ByteArray(1 shl 16)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        count += n
                        if (count > m.bytes) break
                        sha.update(buf, 0, n)
                        out.write(buf, 0, n)
                    }
                    out.fd.sync()
                }
            }
            if (count != m.bytes || BundledStore.hex(sha.digest()) != m.sha256) {
                incoming.delete()
                return refused("damaged", "The store is not the one its manifest describes: it is damaged.")
            }
            val header = try {
                // Every record is inflated once, so that no store the reader would refuse is kept.
                CompactCatalog.open(incoming).use { it.checkRecords(); it.header }
            } catch (e: IOException) {
                incoming.delete()
                return refused("damaged", "The store does not read: ${e.message}")
            }
            if (header != m.header) {
                incoming.delete()
                return refused("damaged", "The store holds another catalog than its manifest names.")
            }
            return keep(incoming, header, m.sha256, null)
        } catch (e: IOException) {
            incoming.delete()
            return TakeInResult.Failed("The store could not be taken in: ${e.message}")
        }
    }

    private fun refused(code: String, message: String) = TakeInResult.Refused(listOf(CatalogProblem(code, message)))

    private fun drain(input: InputStream) {
        val buf = ByteArray(1 shl 16)
        while (input.read(buf) >= 0) { /* hashed as it is read */ }
    }

    private fun sha256(file: File): String {
        val sha = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { drain(DigestInputStream(it, sha)) }
        return BundledStore.hex(sha.digest())
    }

    /**
     * Names [incoming], checked and holding [header], as a kept catalog, opens it and switches to it,
     * with the SHA-256 of the file ([store]) and of the JSON it was read from ([source]) in `current`.
     */
    private fun keep(incoming: File, header: CatalogHeader, store: String, source: String?): TakeInResult {
        // Only letters, digits and '-' from the header, whatever it holds: the name is a line of `current`.
        val safe = { s: String -> s.filter { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' } }
        val name = "catalog-${safe(header.catalogDate)}-${safe(header.copySha256.take(12))}-${safe(header.selection.value)}-${store.take(12)}-${System.currentTimeMillis()}$SUFFIX"
        val kept = File(dir, name)
        if (!incoming.renameTo(kept)) { incoming.delete(); return TakeInResult.Failed("Cannot name the new catalog $kept") }
        val catalog = try {
            CompactCatalog.open(kept)
        } catch (e: IOException) {
            kept.delete()
            return TakeInResult.Failed("The new catalog does not read back: ${e.message}")
        }
        try {
            val next = File(dir, "$CURRENT.tmp")
            val text = buildString {
                append(name).append('\n')
                append("store ").append(store).append('\n')
                if (source != null) append("source ").append(source).append('\n')
            }
            FileOutputStream(next).use { out ->
                out.write(text.toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
            // The pointer must name the new file when read back, or the clean-up below would
            // remove every catalog: switch only then.
            if (readPointer(next)?.file?.name != name) {
                catalog.close(); next.delete(); kept.delete()
                return TakeInResult.Failed("The new catalog's pointer does not read back")
            }
            if (!next.renameTo(pointer)) {
                catalog.close(); next.delete(); kept.delete()
                return TakeInResult.Failed("Cannot switch to the new catalog")
            }
        } catch (e: IOException) {
            catalog.close(); kept.delete()
            return TakeInResult.Failed("Cannot switch to the new catalog: ${e.message}")
        }
        clean()
        return TakeInResult.Taken(catalog)
    }

    /**
     * The catalog in use, [damaged], was found damaged when it was read (its file changed on the
     * phone after it was checked): it is set aside, renamed [REFUSED] (replacing one set aside
     * before), and `current` is removed, so that no catalog is in use and the next take-in is a
     * first one. False, changing nothing, when [damaged] is not the catalog in use (another was
     * switched to since, or it is not a file of this folder).
     */
    fun setAside(damaged: Catalog): Boolean = synchronized(lock) {
        val file = currentFile() ?: return false
        if ((damaged as? CompactCatalog)?.file?.absoluteFile != file.absoluteFile) return false
        val aside = File(dir, REFUSED)
        if (!file.renameTo(aside)) {
            aside.delete()
            if (!file.renameTo(aside)) return false
        }
        pointer.delete()
        true
    }

    /**
     * Removes everything in the folder but `current`, the file it names and the one set aside
     * ([REFUSED]); nothing when `current` is there but cannot be read now.
     */
    fun clean() = synchronized(lock) {
        val keep = try { readPointer()?.file?.name } catch (e: IOException) { return@synchronized }
        for (f in dir.listFiles().orEmpty()) {
            if (f.name == CURRENT || f.name == keep || f.name == REFUSED) continue
            f.deleteRecursively()
        }
    }
}
