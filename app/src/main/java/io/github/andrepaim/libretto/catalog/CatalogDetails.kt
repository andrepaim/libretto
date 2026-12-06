package io.github.andrepaim.libretto.catalog

import libretto.core.catalog.AudioFile
import libretto.core.catalog.Catalog
import libretto.core.catalog.CatalogProblem
import libretto.core.catalog.CatalogReader
import libretto.core.catalog.DetailReadResult
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException

sealed class DetailResult {
    data class Files(val files: List<AudioFile>) : DetailResult()
    object NotInCatalog : DetailResult()
    data class Refused(val problems: List<CatalogProblem>) : DetailResult()
    data class Failed(val message: String) : DetailResult()
}

/**
 * A recording's audio files. A catalog taken in from shape 1 holds them, and they are returned at
 * once; one taken in from shape 2's index does not, and they come from the index's detail file,
 * `<base>recordings/<id>.json` (docs/formats.md section 15), checked against the recording the
 * catalog holds and then kept in [dir], per catalog, so it is fetched once. [base] is the address of
 * the folder that holds `index.json`; nothing configures one yet, since nothing is published.
 */
class CatalogDetails(private val client: OkHttpClient, private val dir: File) {
    fun files(catalog: Catalog, id: Int, base: String?): DetailResult {
        val recording = catalog.recording(id) ?: return DetailResult.NotInCatalog
        recording.files?.let { return DetailResult.Files(it) }
        // The folder's name is made of the date and the copy's checksum: checked, so that it never leaves [dir].
        val date = catalog.header.catalogDate
        val copy = catalog.header.copySha256.take(12)
        if (!DATE.matches(date) || !HEX.matches(copy)) return DetailResult.Failed("The catalog's date or checksum cannot name a folder: $date")
        val folder = File(dir, "$date-$copy")
        val kept = File(folder, "$id.json")
        if (kept.isFile) {
            val r = kept.inputStream().use { CatalogReader.readDetail(it, recording) }
            if (r is DetailReadResult.Read) return DetailResult.Files(r.files)
            kept.delete()
        }
        if (base == null) return DetailResult.Failed("No address for the catalog's detail files")
        val url = base.trimEnd('/') + "/recordings/$id.json"
        val body = try {
            client.newCall(Request.Builder().url(url).build()).execute().use { response ->
                if (!response.isSuccessful) return DetailResult.Failed("The detail file answered ${response.code}")
                response.body?.bytes() ?: return DetailResult.Failed("The detail file is empty")
            }
        } catch (e: IOException) {
            return DetailResult.Failed("The detail file could not be downloaded: ${e.message}")
        } catch (e: IllegalArgumentException) {
            return DetailResult.Failed("Not an address: $url")
        }
        return when (val r = CatalogReader.readDetail(body.inputStream(), recording)) {
            is DetailReadResult.Refused -> DetailResult.Refused(r.problems)
            is DetailReadResult.Read -> {
                // Kept by writing beside and renaming, so a cut-short file is never read back as whole.
                if (folder.isDirectory || folder.mkdirs()) {
                    val part = File(folder, "$id.json.part")
                    part.writeBytes(body)
                    if (!part.renameTo(kept)) part.delete()
                }
                // Details of earlier catalogs are no longer needed.
                dir.listFiles()?.filter { it != folder }?.forEach { it.deleteRecursively() }
                DetailResult.Files(r.files)
            }
        }
    }

    private companion object {
        val DATE = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")
        val HEX = Regex("[0-9a-f]{12}")
    }
}
