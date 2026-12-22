package io.github.andrepaim.libretto.data

import android.content.res.AssetManager
import io.github.andrepaim.libretto.download.RecordingList
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import libretto.core.EditionText
import libretto.core.Pack
import libretto.core.PackReader
import libretto.core.PackResult
import libretto.core.Timeline
import java.io.FileNotFoundException
import java.io.InputStream
import java.security.DigestInputStream
import java.security.MessageDigest

/** The files in the app's `pack/` assets folder, where the build's `bundlePack` step puts them. */
interface PackFiles {
    fun list(): List<String>
    fun read(name: String): String?

    /** The file's bytes, or null; a pack is read from here, so it is never held twice. */
    fun open(name: String): InputStream? = read(name)?.byteInputStream(Charsets.UTF_8)
}

class AssetPackFiles(private val assets: AssetManager, private val folder: String = BundledPack.FOLDER) : PackFiles {
    override fun list(): List<String> = assets.list(folder)?.toList() ?: emptyList()
    override fun read(name: String): String? = open(name)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
    override fun open(name: String): InputStream? = try {
        assets.open("$folder/$name")
    } catch (_: FileNotFoundException) {
        null
    }
}

/**
 * Finds the prepared edition that came with the build and installs it: core's [PackReader] reads
 * and validates it (a pack built for inspection is refused, as on any phone), and the result is
 * one [InstalledBook]. Blocking: call it off the main thread, once.
 */
object BundledPack {
    const val FOLDER = "pack"
    const val SUFFIX = ".edition-pack.json"
    const val RECORDING = "recording.json"

    /** How many of core's reasons Home shows; the rest are counted. */
    const val REASONS_SHOWN = 3

    fun load(files: PackFiles): BookState {
        val packs = files.list().filter { it.endsWith(SUFFIX) }.sorted()
        if (packs.isEmpty()) return BookState.NoBook
        if (packs.size > 1) return BookState.Unreadable("The build holds ${packs.size} prepared editions (${packs.joinToString()}); it should hold one.")
        val name = packs.single()
        val stream = files.open(name) ?: return BookState.Unreadable("$name could not be opened.")
        val hash = MessageDigest.getInstance("SHA-256")
        val pack = when (val result = DigestInputStream(stream, hash).use { PackReader.read(it) }) {
            is PackResult.Refused -> return BookState.Unreadable("$name cannot be installed: " + reasons(result.problems.map { it.message }))
            is PackResult.Valid -> result.pack
        }
        // recording.json is read here and nowhere else: the screens' names and the download's addresses.
        var listProblem: String? = null
        val list = files.read(RECORDING)?.let { text ->
            try {
                RecordingList.parse(text)
            } catch (e: IllegalArgumentException) {
                listProblem = e.message
                null
            }
        }
        return ready(pack, list, listProblem, hash.digest().joinToString("") { "%02x".format(it) })
    }

    internal fun ready(pack: Pack, list: RecordingList?, listProblem: String? = null, bundledSha256: String? = null): BookState.Ready {
        val info = info(pack, list)
        return BookState.Ready(info, InstalledBook(pack, Timeline(pack), EditionText.of(pack)?.also(::prepare), info, list, listProblem, bundledSha256))
    }

    /**
     * Makes the text's word spans and their normal forms now, off the main thread. They are made on
     * first use, and the first use is the first save point (a quote is kept with the place), which
     * runs on the main thread at Play: there it held the main thread for seconds with a whole book
     * (an ANR on the emulator). A quote of the first sentence makes the spans; looking for it makes
     * the normal forms.
     */
    private fun prepare(edition: EditionText) {
        val sentences = edition.included.sentences
        if (sentences.size == 0) return
        edition.find(edition.quoteOf(sentences.id(0)))
    }

    private fun reasons(messages: List<String>): String {
        val shown = messages.take(REASONS_SHOWN).joinToString(" ")
        val more = messages.size - REASONS_SHOWN
        return if (more <= 0) shown else "$shown And $more more problem${if (more == 1) "" else "s"}."
    }

    private fun info(pack: Pack, list: RecordingList?): BookInfo {
        val sections = list?.files?.associateBy { it.name } ?: emptyMap()
        val files = pack.recording.files.map { f ->
            val section = sections[f.name]
            AudioFile(f.name, section?.sectionTitle, f.size, f.sha1, f.durationMs, section?.url)
        }
        val readers = pack.recording.files.flatMap { f -> sections[f.name]?.readers ?: emptyList() }.distinct()
        val included = pack.text.included
        val id = pack.recording.librivoxId
        val work = pack.work
        return BookInfo(
            librivoxId = id,
            title = work?.title ?: ownTitle(pack) ?: list?.title?.let(::withoutVersion) ?: "LibriVox recording $id",
            author = if (work != null) authors(work.authors) else included?.notices?.firstNotNullOfOrNull { AUTHOR.find(it)?.groupValues?.get(1)?.trim() },
            readers = readers,
            files = files,
            readAlong = if (pack.review.reviewed) ReadAlong.READY else ReadAlong.NOT_CHECKED,
            chapters = included?.chapters?.map { ChapterTitle(it.title, it.level) } ?: emptyList(),
        )
    }

    /** "A", "A and B", "A, B and C"; null for none. */
    fun authors(names: List<String>): String? = when (names.size) {
        0 -> null
        1 -> names[0]
        else -> names.dropLast(1).joinToString(", ") + " and " + names.last()
    }

    /** LibriVox's "Crocodile (Version 2)" names the recording; the work is "Crocodile", as pack build writes it. */
    private fun withoutVersion(title: String) = title.replace(Regex("""\s*\(version\s+\d+\)\s*$""", RegexOption.IGNORE_CASE), "")

    /** "End of the Project Gutenberg EBook of Short Stories, by Fiodor Dostoievski": a guess, for packs without `work`. */
    private val AUTHOR = Regex("""EBook of .+?, by (.+?)\s*$""", RegexOption.IGNORE_CASE)

    /**
     * For a pack without `work`, the text's own title: the one top-level chapter of the included
     * text, when it spans all of it, as a story inside a collection does (*The Crocodile* in
     * Gutenberg 40745).
     */
    private fun ownTitle(pack: Pack): String? {
        val included = pack.text.included ?: return null
        val only = included.chapters.filter { it.level == 1 }.singleOrNull() ?: return null
        if (only.start != 0 || only.end != included.end - included.start) return null
        return titleCase(only.title).takeIf { it.isNotBlank() }
    }

    private val SMALL = setOf("a", "an", "and", "as", "at", "but", "by", "for", "from", "in", "into", "nor", "of", "on", "or", "the", "to", "with")

    /** A title set in capitals, in title case; one in mixed case is left as the edition spells it. */
    fun titleCase(title: String): String {
        if (title.any { it.isLowerCase() }) return title
        var first = true
        return title.split(' ').joinToString(" ") { word ->
            val lower = word.lowercase()
            val out = if (!first && lower in SMALL) lower else lower.replaceFirstChar { it.titlecase() }
            if (word.isNotEmpty()) first = false
            out
        }
    }
}

/**
 * Where the installed book comes from, read once per process however many ask: the screens'
 * repository and the download (also in the background worker's fresh process) take the same
 * [BookState], so the pack and `recording.json` are read and validated once.
 */
fun interface BookSource {
    suspend fun load(): BookState

    companion object {
        /** [BundledPack.load] of [files] on [io], once; later calls get the same result. */
        fun once(files: PackFiles, io: CoroutineDispatcher): BookSource = OnceBookSource(files, io)
    }
}

private class OnceBookSource(private val files: PackFiles, private val io: CoroutineDispatcher) : BookSource {
    private val lock = Mutex()
    @Volatile private var result: BookState? = null

    override suspend fun load(): BookState = result ?: lock.withLock {
        result ?: withContext(io) { BundledPack.load(files) }.also { result = it }
    }
}

/** The process's one [BookSource]: the build's `assets/pack/`, read once, for the screens and the download alike. */
object AppBook {
    @Volatile private var source: BookSource? = null

    fun source(context: android.content.Context): BookSource = source ?: synchronized(this) {
        source ?: BookSource.once(AssetPackFiles(context.applicationContext.assets), kotlinx.coroutines.Dispatchers.IO).also { source = it }
    }
}
