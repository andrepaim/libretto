package libretto.core.catalog

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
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

/** Which of two catalogs the phone keeps. */
object CatalogChoice {
    /** Null to take [candidate] in, or why not. */
    fun whyNot(installed: CatalogIdentity?, candidate: CatalogIdentity): String? {
        if (installed == null) return null
        if (candidate.selection == Selection.PREPARED && installed.selection == Selection.ALL) {
            return "the catalog of the prepared recordings does not replace the catalog of every recording"
        }
        if (candidate.catalogDate < installed.catalogDate) return "the catalog of ${candidate.catalogDate} is older than the one in use (${installed.catalogDate})"
        val sameCopy = candidate.catalogDate == installed.catalogDate && candidate.copySha256 == installed.copySha256 &&
            candidate.selection == installed.selection
        if (sameCopy && (candidate.shape == installed.shape || candidate.shape == CatalogShape.INDEX)) return "this catalog is already in use"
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
 */
class CatalogKeeper(val dir: File) {
    /** Held while a catalog is taken in or the folder cleaned; opening never waits for it. */
    private val lock = Any()
    private val pointer get() = File(dir, CURRENT)

    companion object {
        private const val CURRENT = "current"
        private const val SUFFIX = ".lbcat"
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

    private fun currentFile(): File? {
        val name = try { pointer.readText().trim() } catch (e: IOException) { return null }
        if (name.isEmpty() || name.contains('/') || !name.endsWith(SUFFIX)) return null
        return File(dir, name).takeIf { it.isFile }
    }

    /**
     * Takes in the catalog [source] gives. [source] is called once to peek at the header, so that a
     * catalog already in use is skipped without reading it, and once more to read it whole.
     */
    fun takeIn(source: () -> InputStream): TakeInResult = synchronized(lock) {
        if (!dir.isDirectory && !dir.mkdirs()) return TakeInResult.Failed("Cannot create $dir")
        clean()
        val installed = open()?.use { it.header.identity }
        try {
            val peeked = source().use { CatalogReader.peek(it) }
            if (peeked != null) CatalogChoice.whyNot(installed, peeked)?.let { return TakeInResult.Unchanged(it) }
        } catch (e: IOException) {
            return TakeInResult.Failed("The catalog could not be read: ${e.message}")
        }
        val incoming = File(dir, "incoming-${System.nanoTime()}$SUFFIX")
        try {
            val result = source().use { CompactCatalog.build(it, incoming) }
            if (result is CatalogReadResult.Refused) return TakeInResult.Refused(result.problems)
            val header = (result as CatalogReadResult.Read).header
            CatalogChoice.whyNot(installed, header.identity)?.let { incoming.delete(); return TakeInResult.Unchanged(it) }
            return keep(incoming, header)
        } catch (e: IOException) {
            incoming.delete()
            return TakeInResult.Failed("The catalog could not be taken in: ${e.message}")
        }
    }

    /**
     * Takes in a store made beforehand ([BundledStore]): [manifest] is read first, and a store
     * already in use, older, or of a smaller selection is skipped without calling [store]. Otherwise
     * the store is copied beside the one in use and kept only if its size and SHA-256 are the
     * manifest's and it opens with the manifest's header; then it is switched to as [takeIn] does.
     * A store of another version, or one that does not match its manifest, is refused.
     */
    fun takeInStore(manifest: () -> InputStream, store: () -> InputStream): TakeInResult = synchronized(lock) {
        if (!dir.isDirectory && !dir.mkdirs()) return TakeInResult.Failed("Cannot create $dir")
        clean()
        val installed = open()?.use { it.header.identity }
        val m = try {
            manifest().use { BundledStore.readManifest(it) }
        } catch (e: IOException) {
            return TakeInResult.Failed("The store's manifest could not be read: ${e.message}")
        } ?: return refused("not_store", "The file is not the manifest of a catalog store.")
        if (m.storeVersion != CompactCatalog.VERSION) {
            return refused("format", "The store is of version ${m.storeVersion}; this app reads version ${CompactCatalog.VERSION}.")
        }
        CatalogChoice.whyNot(installed, m.header.identity)?.let { return TakeInResult.Unchanged(it) }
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
                CompactCatalog.open(incoming).use { it.header }
            } catch (e: IOException) {
                incoming.delete()
                return refused("damaged", "The store does not read: ${e.message}")
            }
            if (header != m.header) {
                incoming.delete()
                return refused("damaged", "The store holds another catalog than its manifest names.")
            }
            return keep(incoming, header)
        } catch (e: IOException) {
            incoming.delete()
            return TakeInResult.Failed("The store could not be taken in: ${e.message}")
        }
    }

    private fun refused(code: String, message: String) = TakeInResult.Refused(listOf(CatalogProblem(code, message)))

    /** Names [incoming], checked and holding [header], as a kept catalog, opens it and switches to it. */
    private fun keep(incoming: File, header: CatalogHeader): TakeInResult {
        val name = "catalog-${header.catalogDate}-${header.copySha256.take(12)}-${header.selection.value}-${System.currentTimeMillis()}$SUFFIX"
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
            FileOutputStream(next).use { out ->
                out.write(name.toByteArray(Charsets.UTF_8))
                out.fd.sync()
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

    /** Removes everything in the folder but `current` and the file it names. */
    fun clean() = synchronized(lock) {
        val keep = currentFile()?.name
        for (f in dir.listFiles().orEmpty()) {
            if (f.name == CURRENT || f.name == keep) continue
            f.deleteRecursively()
        }
    }
}
