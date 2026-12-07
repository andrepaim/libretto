package libretto.core.catalog

import libretto.core.JsonException
import libretto.core.JsonReader
import libretto.core.JsonValue
import libretto.core.JsonWriter
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import kotlin.system.exitProcess

/**
 * The phone's compact store (docs/formats.md section 16) made beforehand, on a desktop, so that the
 * app can carry it instead of the published JSON and take it in by copying and verifying one file
 * (`CatalogKeeper.takeInStore`) rather than reading and indexing the whole catalog.
 *
 * The store is exactly the file a take-in of the same catalog writes ([CompactCatalog.build]); the
 * manifest beside it names its store version, size, SHA-256 and the catalog's header, so the phone
 * can tell whether it is already in use without reading the store, and that its copy is whole.
 *
 * The build runs [main]: `<catalog.json> <store.lbcat> <manifest.json>`.
 */
object BundledStore {
    const val KIND = "libretto-catalog-store"

    class Manifest(val storeVersion: Int, val bytes: Long, val sha256: String, val header: CatalogHeader)

    /** Reads and checks the catalog in [catalog] and writes [store] and [manifest]; on a refusal or a failure neither exists. */
    fun make(catalog: InputStream, store: File, manifest: File): CatalogReadResult = make(catalog, store, manifest, CompactCatalog.MAX_RECORD)

    /** [make], with the writer's limit on one recording's JSON as [maxRecord] (a test makes a store the phone refuses). */
    internal fun make(catalog: InputStream, store: File, manifest: File, maxRecord: Int): CatalogReadResult {
        manifest.delete()
        val result = CompactCatalog.build(catalog, store, 20, maxRecord)
        if (result !is CatalogReadResult.Read) return result
        var ok = false
        try {
            val sha = MessageDigest.getInstance("SHA-256")
            store.inputStream().use { input ->
                val buf = ByteArray(1 shl 16)
                while (true) { val n = input.read(buf); if (n < 0) break; sha.update(buf, 0, n) }
            }
            val json = JsonWriter().beginObject()
                .name("kind").value(KIND)
                .name("store_version").value(CompactCatalog.VERSION)
                .name("bytes").value(store.length())
                .name("sha256").value(hex(sha.digest()))
                .name("catalog")
            val text = json.toString() + CatalogJson.header(result.header) + "}"
            FileOutputStream(manifest).use { it.write(text.toByteArray(Charsets.UTF_8)); it.fd.sync() }
            ok = true
            return result
        } finally {
            if (!ok) { store.delete(); manifest.delete() }
        }
    }

    /** A manifest [make] wrote, or null when [stream] holds none. */
    fun readManifest(stream: InputStream): Manifest? = try {
        val o = JsonReader.fromStream(stream).let { r -> r.readValue().also { r.endDocument() } } as? JsonValue.Obj
        if (o == null || (o["kind"] as? JsonValue.Str)?.value != KIND) null else {
            val version = o["store_version"] as JsonValue.Num
            val bytes = o["bytes"] as JsonValue.Num
            val sha = (o["sha256"] as JsonValue.Str).value
            if (!version.isInt || !bytes.isInt || bytes.long < 0 || !Regex("[0-9a-f]{64}").matches(sha)) null
            else Manifest(version.long.toInt(), bytes.long, sha, CatalogJson.readHeader(o["catalog"] as JsonValue.Obj))
        }
    } catch (e: JsonException) {
        null
    } catch (e: RuntimeException) {
        // a field missing or of the wrong kind
        null
    }

    /**
     * The build's entry: 0 when both files are written, 1 when the catalog is refused or cannot be
     * read, 2 on wrong arguments. With `--check <catalog.json>` it only reads and checks the
     * catalog, as the phone will (the small catalog the build carries as JSON), and writes nothing.
     */
    fun run(args: Array<String>): Int {
        if (args.size == 2 && args[0] == "--check") return check(File(args[1]))
        if (args.size != 3) {
            System.err.println("usage: BundledStore <catalog.json> <store.lbcat> <manifest.json>\n       BundledStore --check <catalog.json>")
            return 2
        }
        val (catalog, store, manifest) = args.map(::File)
        val r = try {
            catalog.inputStream().buffered(1 shl 16).use { make(it, store, manifest) }
        } catch (e: IOException) {
            System.err.println("$catalog: ${e.message}")
            return 1
        }
        if (r is CatalogReadResult.Refused) {
            System.err.println("$catalog is refused:")
            for (p in r.problems) System.err.println("  ${p.code}: ${p.message}")
            return 1
        }
        return 0
    }

    private fun check(catalog: File): Int {
        val r = try {
            catalog.inputStream().buffered(1 shl 16).use { CatalogReader.read(it, { }) }
        } catch (e: IOException) {
            System.err.println("$catalog: ${e.message}")
            return 1
        }
        if (r is CatalogReadResult.Refused) {
            System.err.println("$catalog is refused:")
            for (p in r.problems) System.err.println("  ${p.code}: ${p.message}")
            return 1
        }
        return 0
    }

    @JvmStatic fun main(args: Array<String>) {
        exitProcess(run(args))
    }

    internal fun hex(bytes: ByteArray): String {
        val digits = "0123456789abcdef"
        val out = StringBuilder(bytes.size * 2)
        for (b in bytes) out.append(digits[(b.toInt() ushr 4) and 15]).append(digits[b.toInt() and 15])
        return out.toString()
    }
}
