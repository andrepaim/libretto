package io.github.andrepaim.libretto.recordings

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * The last [Listing] the app worked out from the catalog of every recording, kept for a process
 * that has no catalog open: the download worker, which WorkManager may start without the app
 * (docs/formats.md section 19). It is good only for the build that wrote it ([build]): another
 * build may carry another catalog.
 */
interface ListingStore {
    /** The listing kept for this build, or null when there is none (none kept, another build's, damaged, unreadable). */
    fun read(): Listing?

    /** Keeps [listing]; a failure to write is told, and leaves the file as it was. */
    fun write(listing: Listing)
}

/**
 * [ListingStore] in one small text file: `libretto_listing\t1`, `build\t<build>`, then one line per
 * recording judged, `listed\t<id>` or `unlisted\t<id>`. Written to `<name>.tmp` and renamed over the
 * old file in one step. Blocking: call it off the main thread.
 */
class FileListingStore(
    private val file: File,
    private val build: String,
    private val report: (String) -> Unit = {},
) : ListingStore {
    @Synchronized
    override fun read(): Listing? {
        if (!file.isFile) return null
        val lines = try {
            file.readLines(Charsets.UTF_8)
        } catch (e: IOException) {
            report("The catalog's listing kept for downloads could not be read (${e.message}).")
            return null
        }
        if (lines.getOrNull(0) != "$KEY\t$VERSION" || lines.getOrNull(1) != "build\t$build") return null
        val judged = HashSet<String>()
        val unlisted = HashSet<String>()
        for (line in lines.drop(2)) {
            if (line.isEmpty()) continue
            val (kind, id) = line.split('\t').takeIf { it.size == 2 && it[1].isNotBlank() } ?: return null
            when (kind) {
                "listed" -> judged += id
                "unlisted" -> {
                    judged += id
                    unlisted += id
                }
                else -> return null
            }
        }
        return Listing(judged, unlisted)
    }

    @Synchronized
    override fun write(listing: Listing) {
        val text = buildString {
            append("$KEY\t$VERSION\n")
            append("build\t$build\n")
            for (id in listing.judged.sorted()) append(if (id in listing.unlisted) "unlisted" else "listed").append('\t').append(id).append('\n')
        }
        try {
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".tmp")
            FileOutputStream(tmp).use { out ->
                out.write(text.toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (e: IOException) {
            report("The catalog's listing could not be kept for downloads (${e.message}).")
        }
    }

    companion object {
        const val FILE = "download-listing.txt"
        private const val KEY = "libretto_listing"
        private const val VERSION = 1
    }
}
