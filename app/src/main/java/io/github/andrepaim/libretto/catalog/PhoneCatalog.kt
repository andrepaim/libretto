package io.github.andrepaim.libretto.catalog

import io.github.andrepaim.libretto.data.BundledPack
import io.github.andrepaim.libretto.data.PackOffer
import io.github.andrepaim.libretto.library.Catalog
import io.github.andrepaim.libretto.library.CatalogSource
import io.github.andrepaim.libretto.library.CatalogState
import io.github.andrepaim.libretto.library.FilterChoices
import io.github.andrepaim.libretto.library.Filters
import io.github.andrepaim.libretto.library.LengthBucket
import io.github.andrepaim.libretto.library.HomeShelf
import io.github.andrepaim.libretto.library.Language
import io.github.andrepaim.libretto.library.Offers
import io.github.andrepaim.libretto.library.Refresh
import io.github.andrepaim.libretto.library.RefreshProblem
import io.github.andrepaim.libretto.library.RecordingSummary
import io.github.andrepaim.libretto.library.SearchQuery
import io.github.andrepaim.libretto.library.ShelfKind
import io.github.andrepaim.libretto.library.WorkDetail
import io.github.andrepaim.libretto.library.WorkSummary
import io.github.andrepaim.libretto.recordings.PartInfo
import io.github.andrepaim.libretto.recordings.RecordingInfo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import libretto.core.catalog.AudioFile
import libretto.core.catalog.AuthorName
import libretto.core.catalog.CatalogFilter
import libretto.core.catalog.CatalogRecording
import libretto.core.catalog.CompactCatalog
import java.io.IOException
import libretto.core.catalog.Facet
import libretto.core.catalog.LengthBand
import libretto.core.catalog.Offer
import libretto.core.catalog.Selection
import libretto.core.catalog.WorkResult
import libretto.core.catalog.Catalog as CoreCatalog
import libretto.core.catalog.HomeShelf as CoreShelf

/**
 * The screens' [Catalog] over the catalog on the phone ([catalogs], the one in use; `AppCatalog`
 * in the app, which takes the bundled catalogs in and switches to a new one in one step).
 * Everything answers offline, on [io], and nothing waits for a catalog being taken in: until one is
 * open the catalog is empty, and the screens change over when [catalogs] does.
 *
 * **Works.** Results and shelves list works, each once, placed by its best-ranked matching
 * recording (core's search). A work's id on the seam is `work:<id>`, the id of its best-ranked
 * recording in the catalog in use: the same whichever search found it, and it opens the work of
 * that recording in a later catalog too. It is never stored; neither is the catalog's `work` or
 * `rank`.
 *
 * **Read-along.** A recording is read-along ready, and described as [RecordingInfo.prepared], only
 * when a prepared edition for it is on this phone ([prepared]: the build's own today). The
 * catalog's `offers.read_along` says an edition exists somewhere; one that is not on this phone
 * plays as audio only, so it is labelled "Audio only" and is not on the read-along shelf.
 *
 * **Addresses.** A part streams and downloads from `url` as LibriVox gives it, or from [archive]
 * (the Internet Archive's download address; a local server in tests) with the item and the name
 * percent-encoded (docs/formats.md section 15).
 *
 * **Home's shelves**, in the plan's order (proposal.md section 6, "Find"), each of the first
 * [SHELF_SIZE] works by listening, an empty one left out:
 * - Read-along ready: works with a recording prepared on this phone.
 * - Short reads under 2 hours: works with a recording under 2 hours.
 * - Popular: every work.
 * - By author: the [AUTHOR_SHELVES] authors with at least [AUTHOR_MIN_WORKS] works, whose best
 *   recording ranks highest ("Various", "Anonymous" and "Unknown" are not authors).
 * - By genre: the [GENRE_SHELVES] genres with the most works.
 * - By language: the [LANGUAGE_SHELVES] languages with the most works after the first, which
 *   Popular already shows (English in LibriVox's catalog).
 *
 * No address is configured to refresh from (nothing is published): [CatalogState.refreshable] is
 * false and [refresh] does nothing; a newer catalog comes with a newer version of the app.
 */
class PhoneCatalog(
    private val catalogs: StateFlow<CoreCatalog?>,
    private val status: StateFlow<CatalogStatus>,
    scope: CoroutineScope,
    /** The ids of the recordings whose prepared edition is on this phone. */
    private val prepared: suspend () -> Set<String>,
    private val archive: String = AudioFile.ARCHIVE_DOWNLOAD,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /** What the catalog folder takes on the phone, for My books' storage; null when not known. */
    private val bytes: () -> Long? = { null },
    /**
     * Told when the catalog in use turns out damaged as it is read (core's
     * `CompactCatalog.DamagedException`): `AppCatalog.damaged` in the app, which puts another in
     * its place. Meanwhile the answer is the one for no catalog.
     */
    private val damaged: (CoreCatalog, IOException) -> Unit = { _, _ -> },
    private val downloaded: StateFlow<Set<String>> = MutableStateFlow(emptySet()),
    private val offers: StateFlow<Map<String, PackOffer>> = MutableStateFlow(emptyMap()),
) : Catalog {
    private val onPhone = CompletableDeferred<Set<String>>()

    private suspend fun mine() = onPhone.await() + downloaded.value
    private fun available(mine: Set<String>) = offers.value.keys - mine

    private val _state = MutableStateFlow(CatalogState(CatalogSource.None, 0, 0, refreshable = false))
    override val state: StateFlow<CatalogState> = _state.asStateFlow()

    private val _choices = MutableStateFlow(FilterChoices())
    override val choices: StateFlow<FilterChoices> = _choices.asStateFlow()

    private val _shelves = MutableStateFlow<List<HomeShelf>>(emptyList())
    override val shelves: StateFlow<List<HomeShelf>> = _shelves.asStateFlow()

    init {
        scope.launch(io) { onPhone.complete(runCatching { prepared() }.getOrDefault(emptySet())) }
        scope.launch(io) {
            var counted: CoreCatalog? = null
            var counts = Pair(0, 0)
            var generation = 0L
            var previous = emptySet<String>()
            var previousOffers = emptySet<String>()
            combine(catalogs, status, downloaded, offers) { c, s, local, remote ->
                if (local != previous || remote.keys != previousOffers) {
                    previous = local
                    previousOffers = remote.keys
                    generation++
                }
                c to s
            }.collect { (c, s) ->
                if (c !== counted) {
                    counted = c
                    generation++
                    counts = c?.let { guarded(it, 0 to 0) { it.search("", CatalogFilter.NONE, 0).let { r -> r.totalWorks to r.totalRecordings } } } ?: (0 to 0)
                }
                _state.value = CatalogState(
                    source = when {
                        c == null -> CatalogSource.None
                        c.header.selection == Selection.ALL -> CatalogSource.Full(c.header.catalogDate)
                        else -> CatalogSource.Bundled
                    },
                    works = counts.first,
                    recordings = counts.second,
                    refresh = refreshOf(s),
                    refreshable = false,
                    generation = generation,
                )
            }
        }
        scope.launch(io) {
            val bundled = onPhone.await()
            combine(catalogs, downloaded, offers) { c, local, _ -> c to (bundled + local) }.collect { (c, mine) ->
                if (c == null) {
                    _choices.value = FilterChoices()
                    _shelves.value = emptyList()
                    return@collect
                }
                guarded(c, Unit) {
                    val languages = c.languages().sortedByDescending { it.works }
                    val genres = c.genres().sortedByDescending { it.works }
                    _choices.value = choicesOf(c, mine, languages, genres)
                    _shelves.value = shelvesOf(c, mine, languages, genres)
                }
            }
        }
    }

    /** The catalog in use: once AppCatalog has opened the kept one (at once on a later launch); null when there is none. */
    private suspend fun current(): CoreCatalog? = catalogs.value

    /** [block] over [c]; [otherwise] when [c] turns out damaged, which [damaged] is told. */
    private inline fun <T> guarded(c: CoreCatalog, otherwise: T, block: () -> T): T = try {
        block()
    } catch (e: CompactCatalog.DamagedException) {
        damaged(c, e)
        otherwise
    }

    override suspend fun search(query: SearchQuery): List<WorkSummary> = withContext(io) {
        val c = current() ?: return@withContext emptyList()
        val mine = mine()
        guarded(c, emptyList()) { found(c, query, mine, SEARCH_LIMIT).first }
    }

    override val searchLimit: Int get() = SEARCH_LIMIT

    override suspend fun count(query: SearchQuery): Int = withContext(io) {
        val c = current() ?: return@withContext 0
        val mine = mine()
        guarded(c, 0) { found(c, query, mine, SEARCH_LIMIT).second }
    }

    override suspend fun work(id: String): WorkDetail? {
        val recording = id.removePrefix(WORK).takeIf { id.startsWith(WORK) }?.toIntOrNull() ?: return null
        return detail(recording)
    }

    override suspend fun workOf(recordingId: String): WorkDetail? = recordingId.toIntOrNull()?.let { detail(it) }

    private suspend fun detail(recordingId: Int): WorkDetail? = withContext(io) {
        val c = current() ?: return@withContext null
        val mine = mine()
        guarded(c, null) { c.work(recordingId)?.let { detailOf(it, mine) } }
    }

    override suspend fun recording(recordingId: String): RecordingInfo? = withContext(io) {
        val id = recordingId.toIntOrNull() ?: return@withContext null
        val c = current() ?: return@withContext null
        val r = guarded(c, null) { c.recording(id) } ?: return@withContext null
        val files = r.files ?: return@withContext null
        RecordingInfo(
            id = recordingId,
            title = r.title,
            authors = r.authors.map { it.displayName },
            readers = r.readers.map { it.name },
            parts = files.mapIndexed { i, f ->
                PartInfo(
                    name = f.name ?: nameOf(f.url!!),
                    title = f.title.ifBlank { "Part ${i + 1}" },
                    url = f.address(r.iaIdentifier, archive),
                    durationMs = f.seconds * 1000L,
                    sizeBytes = f.size,
                    sha1 = f.sha1,
                )
            },
            language = r.language,
            prepared = recordingId in mine(),
        )
    }

    /** Answered once the kept catalog has been opened (it is null before, and could not tell). */
    override suspend fun listed(recordingId: String): Boolean = withContext(io) {
        status.first { it != CatalogStatus.Starting }
        val c = current() ?: return@withContext true
        val id = recordingId.toIntOrNull() ?: return@withContext true
        // A damaged catalog cannot tell: listed, as with none.
        c.header.selection != Selection.ALL || guarded(c, true) { id in c }
    }

    override suspend fun bytesOnPhone(): Long? = withContext(io) { bytes() }

    /** No address to refresh from is configured: nothing to do. */
    override fun refresh() {}

    // ------------------------------------------------------------------ mapping

    /** The works [q] finds (at most [limit]) and how many it finds in all. */
    private fun found(c: CoreCatalog, q: SearchQuery, mine: Set<String>, limit: Int): Pair<List<WorkSummary>, Int> {
        if (q.isBlank) return emptyList<WorkSummary>() to 0
        val f = q.filters
        val filter = CatalogFilter(
            languages = setOfNotNull(f.language),
            lengths = setOfNotNull(f.length?.let { LengthBand.entries[it.ordinal] }),
            genres = setOfNotNull(f.genre),
            recordingIds = when {
                f.readAlongOnly -> mine
                f.downloadable -> available(mine)
                else -> null
            }?.mapNotNullTo(mutableSetOf()) { it.toIntOrNull() },
            offers = when {
                f.readAlongOnly -> emptySet()
                f.transcriptOnly -> setOf(Offer.TRANSCRIPT)
                else -> emptySet()
            },
        )
        // Read-along ready means an edition on this phone, which the catalog's flag alone does not say;
        // so few recordings are prepared that every one of them is looked at.
        val narrowed = f.readAlongOnly
        val r = c.search(q.text, filter, if (narrowed) Int.MAX_VALUE else limit)
        var works = r.works
        if (f.readAlongOnly) works = works.filter { w -> w.recordingIds.any { it.toString() in mine } }
        if (f.readAlongOnly && f.transcriptOnly) works = works.filter { it.offers.transcript }
        val total = if (narrowed) works.size else r.totalWorks
        return works.take(limit).map { summaryOf(it, mine) } to total
    }

    private fun summaryOf(w: WorkResult, mine: Set<String>) = WorkSummary(
        id = WORK + w.workRecordingId,
        title = w.title,
        author = authorLine(w.authors.map { it.displayName }),
        authorShort = shortName(w.authors),
        language = w.language,
        recordingCount = w.recordingsInWork,
        shortestMs = w.shortestSeconds * 1000L,
        longestMs = w.longestSeconds * 1000L,
        offers = Offers(readAlong = w.recordingIds.any { it.toString() in mine }, text = w.offers.text, transcript = w.offers.transcript),
        // The cover of its leading recording, coloured by LibriVox id as Home and the player colour it.
        coverKey = w.workRecordingId.toString(),
    )

    private fun offersOf(r: CatalogRecording, mine: Set<String>) =
        Offers(readAlong = r.id.toString() in mine, text = r.offers.text, transcript = r.offers.transcript)

    /** [recordings]: every recording of one work, in rank order. */
    private fun detailOf(recordings: List<CatalogRecording>, mine: Set<String>): WorkDetail {
        val lead = recordings.first()
        val id = WORK + lead.id
        val list = recordings.mapIndexed { i, r ->
            val files = r.files.orEmpty()
            RecordingSummary(
                id = r.id.toString(),
                workId = id,
                readers = r.readers.map { it.name },
                durationMs = r.seconds * 1000L,
                partCount = r.files?.size ?: r.fileCount,
                sizeBytes = files.sumOf { it.size ?: 0 },
                offers = offersOf(r, mine),
                mostListened = i == 0 && recordings.size > 1,
                partTitles = files.mapIndexed { n, f -> f.title.ifBlank { "Part ${n + 1}" } },
                partDurationsMs = files.map { it.seconds * 1000L },
            )
        }
        val authors = lead.authors.map { AuthorName(it.id, it.firstName, it.lastName) }
        val summary = WorkSummary(
            id = id,
            title = lead.title,
            author = authorLine(authors.map { it.displayName }),
            authorShort = shortName(authors),
            language = lead.language,
            recordingCount = recordings.size,
            shortestMs = list.minOf { it.durationMs },
            longestMs = list.maxOf { it.durationMs },
            offers = Offers.best(list.map { it.offers }),
            coverKey = id.removePrefix(WORK),
        )
        val translators = authorLine(lead.translators.map { it.displayName })
        val byLine = listOfNotNull(summary.author, translators?.let { "translated by $it" }).joinToString(" · ").ifEmpty { null }
        return WorkDetail(summary, byLine, lead.description.ifBlank { null }, list)
    }

    private fun choicesOf(c: CoreCatalog, mine: Set<String>, languages: List<Facet>, genres: List<Facet>): FilterChoices = FilterChoices(
        languages = languages.map { Language(it.name, it.name) },
        genres = genres.map { it.name },
        downloadable = available(mine).any { id -> id.toIntOrNull()?.let { it in c } == true },
        readAlong = mine.any { id -> id.toIntOrNull()?.let { it in c } == true },
        transcripts = c.search("", CatalogFilter(offers = setOf(Offer.TRANSCRIPT)), 0).totalRecordings > 0,
        texts = c.search("", CatalogFilter(offers = setOf(Offer.TEXT)), 0).totalRecordings > 0,
    )

    private fun shelvesOf(c: CoreCatalog, mine: Set<String>, allLanguages: List<Facet>, allGenres: List<Facet>): List<HomeShelf> {
        fun shelf(kind: ShelfKind, name: String?, query: SearchQuery, core: CoreShelf? = null): HomeShelf {
            val works = if (core != null) c.shelf(core, SHELF_SIZE).works.map { summaryOf(it, mine) } else found(c, query, mine, SHELF_SIZE).first
            return HomeShelf(kind, name, works, query)
        }
        val authors = c.authors(AUTHORS_LOOKED_AT).filter { it.works >= AUTHOR_MIN_WORKS }.take(AUTHOR_SHELVES)
        val genres = allGenres.take(GENRE_SHELVES)
        val languages = allLanguages.drop(1).take(LANGUAGE_SHELVES)
        return buildList {
            add(shelf(ShelfKind.READ_ALONG_READY, null, SearchQuery(filters = Filters(readAlongOnly = true))))
            add(shelf(ShelfKind.DOWNLOADABLE, null, SearchQuery(filters = Filters(downloadable = true))))
            add(shelf(ShelfKind.SHORT_READS, null, SearchQuery(filters = Filters(length = LengthBucket.UNDER_2_H))))
            add(shelf(ShelfKind.POPULAR, null, SearchQuery(everything = true)))
            for (a in authors) add(shelf(ShelfKind.AUTHOR, a.name.displayName, SearchQuery(a.name.displayName), CoreShelf.ByAuthor(a.id)))
            for (g in genres) add(shelf(ShelfKind.GENRE, g.name, SearchQuery(filters = Filters(genre = g.name))))
            for (l in languages) add(shelf(ShelfKind.LANGUAGE, l.name, SearchQuery(filters = Filters(language = l.name))))
        }.filter { it.works.isNotEmpty() }
    }

    companion object {
        /** The prefix of a work's id on the seam. */
        const val WORK = "work:"

        const val SEARCH_LIMIT = 200
        const val SHELF_SIZE = 12
        const val AUTHOR_SHELVES = 2
        const val AUTHOR_MIN_WORKS = 3
        private const val AUTHORS_LOOKED_AT = 200
        const val GENRE_SHELVES = 2
        const val LANGUAGE_SHELVES = 2

        private fun refreshOf(s: CatalogStatus): Refresh = when (s) {
            CatalogStatus.Starting, CatalogStatus.Ready -> Refresh.Idle
            CatalogStatus.TakingIn -> Refresh.Refreshing
            is CatalogStatus.Failed -> Refresh.Failed(if (s.message.contains("refused")) RefreshProblem.DAMAGED else RefreshProblem.SERVICE)
        }

        /** "A", "A and B", "A, B and C"; null for none. */
        internal fun authorLine(names: List<String>): String? = BundledPack.authors(names.filter { it.isNotBlank() })

        /** The name a tile and a result line use: the first author's last name ("Dostoevsky"). */
        private fun shortName(authors: List<AuthorName>): String? =
            authors.firstOrNull()?.let { a -> a.lastName.trim().ifEmpty { a.displayName }.ifEmpty { null } }

        /** The last segment of [url], percent-decoded: a part's name on the phone when the catalog gives an address and no name. */
        internal fun nameOf(url: String): String {
            val last = url.substringBefore('?').trimEnd('/').substringAfterLast('/')
            return runCatching { percentDecode(last) }.getOrDefault(last)
        }

        private fun percentDecode(s: String): String {
            if ('%' !in s) return s
            val out = java.io.ByteArrayOutputStream()
            var i = 0
            while (i < s.length) {
                val c = s[i]
                if (c == '%' && i + 2 <= s.lastIndex) {
                    out.write(s.substring(i + 1, i + 3).toInt(16)); i += 3
                } else {
                    out.write(c.toString().toByteArray(Charsets.UTF_8)); i++
                }
            }
            return out.toString(Charsets.UTF_8.name())
        }
    }
}
