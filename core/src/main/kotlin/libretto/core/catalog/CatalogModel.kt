package libretto.core.catalog

/**
 * The published catalog (docs/formats.md section 15), as the phone holds it: what a file says
 * about itself, and one recording with everything the file says about it.
 *
 * Identifiers are LibriVox's own. [CatalogRecording.id] is the only one anything may be stored
 * against; `rank` and `work` change between catalogs.
 */

/** Which of the two shapes a main file is. */
enum class CatalogShape(val kind: String) {
    /** Shape 1: everything, the audio files included, in one file. */
    ONE_FILE("libretto-catalog"),

    /** Shape 2's index: every field but the audio files, which are in one detail file per recording. */
    INDEX("libretto-catalog-index"),
}

/** `"all"` for the catalog of every recording, `"prepared"` for the small one of the prepared recordings. */
enum class Selection(val value: String) { ALL("all"), PREPARED("prepared") }

/** The rights rule the builder applied: `none`, or `death-year` with its term and year. */
data class RightsRule(val rule: String, val termYears: Int? = null, val year: Int? = null)

/** Everything a catalog file says about itself; [recordings] is how many it holds. */
data class CatalogHeader(
    val shape: CatalogShape,
    val catalogDate: String,
    val copySha256: String,
    val downloadsReadAt: String,
    val toolName: String,
    val toolVersion: String,
    val selection: Selection,
    val rights: RightsRule,
    val leftOutNoAudio: Int,
    val leftOutRights: Int,
    val recordings: Int,
)

/** Enough of a header to tell two catalogs apart, and which of them to keep. */
data class CatalogIdentity(
    val format: Int,
    val shape: CatalogShape,
    val catalogDate: String,
    val copySha256: String,
    val selection: Selection,
)

val CatalogHeader.identity: CatalogIdentity get() = CatalogIdentity(1, shape, catalogDate, copySha256, selection)

/** An author or a translator, with the years as LibriVox writes them. */
data class Person(
    val id: Int?,
    val firstName: String,
    val lastName: String,
    val born: String?,
    val died: String?,
    val deathYear: Int?,
) {
    /** "First Last", trimmed: LibriVox writes " Various" with an empty first name. */
    val displayName: String get() = listOf(firstName.trim(), lastName.trim()).filter { it.isNotEmpty() }.joinToString(" ")
}

data class Reader(val id: Int, val name: String)

enum class TextSourceKind(val value: String) { GUTENBERG("gutenberg"), ARCHIVE("archive"), OTHER("other") }

data class TextSource(val url: String, val kind: TextSourceKind, val gutenbergId: Int?)

/** What a recording offers before anything is downloaded (proposal, section 7). */
data class Offers(val readAlong: Boolean, val transcript: Boolean, val text: Boolean) {
    /** None of the three: "Audio only". */
    val audioOnly: Boolean get() = !readAlong && !transcript && !text

    infix fun or(other: Offers) = Offers(readAlong || other.readAlong, transcript || other.transcript, text || other.text)

    companion object {
        val NONE = Offers(false, false, false)
    }
}

/** One audio file of a recording, in listening order. Exactly one of [name] and [url] is set. */
data class AudioFile(
    val title: String,
    val seconds: Int,
    val readers: List<Int>,
    val name: String?,
    val url: String?,
    val size: Long?,
    val sha1: String?,
) {
    /**
     * Where the file streams from: `url` as given, or the Archive's address for `name`, its path
     * percent-encoded. [base] stands for the Archive's download address (a local server in tests).
     */
    fun address(iaIdentifier: String, base: String = ARCHIVE_DOWNLOAD): String =
        url ?: (base + encodePathSegment(iaIdentifier) + "/" + name!!.split('/').joinToString("/") { encodePathSegment(it) })

    companion object {
        /** Where the Internet Archive serves an item's files (docs/formats.md section 15). */
        const val ARCHIVE_DOWNLOAD = "https://archive.org/download/"

        private const val HEX = "0123456789ABCDEF"

        /** RFC 3986: everything but unreserved characters and the sub-delimiters a path allows, as UTF-8 bytes. */
        internal fun encodePathSegment(s: String): String {
            val out = StringBuilder(s.length + 8)
            for (b in s.toByteArray(Charsets.UTF_8)) {
                val c = b.toInt() and 0xff
                val ch = c.toChar()
                val plain = (ch in 'a'..'z') || (ch in 'A'..'Z') || (ch in '0'..'9') || ch in "-._~!$&'()*+,;=:@"
                if (plain) out.append(ch) else out.append('%').append(HEX[c shr 4]).append(HEX[c and 15])
            }
            return out.toString()
        }
    }
}

/**
 * One recording. [files] is null when it was read from shape 2's index, which leaves the audio
 * files to the detail file.
 */
data class CatalogRecording(
    val id: Int,
    val title: String,
    val sortTitle: String,
    val authors: List<Person>,
    val translators: List<Person>,
    val language: String,
    val readers: List<Reader>,
    val oneReader: Boolean,
    val seconds: Int,
    val fileCount: Int,
    val missingFiles: Int,
    val files: List<AudioFile>?,
    val genres: List<String>,
    val description: String,
    val iaIdentifier: String,
    val downloads: Long?,
    val downloadsMonth: Long?,
    val rank: Int,
    val work: Int,
    val textSource: TextSource?,
    val offers: Offers,
    val librivoxUrl: String,
)

/** A check the file failed, with a stable [code] and a message in words. */
data class CatalogProblem(val code: String, val message: String)
