package io.github.andrepaim.libretto.library

import kotlinx.coroutines.flow.StateFlow

// The catalog as the screens need it (design/mockups/screens/search.html, home.html, book.html;
// proposal.md section 6 "Find", section 7 "What each recording offers"). In the app it is
// catalog/PhoneCatalog, over the catalog on the phone (docs/formats.md sections 15 and 16); the
// made-up catalog of fake/ (FakeCatalog) stands in for it in the tests of the screens.

/** A label of a recording (proposal.md section 7), in the order the screens show them. */
enum class Label { READ_ALONG_READY, TEXT_AVAILABLE, TRANSCRIPT, AUDIO_ONLY }

/**
 * What one recording offers. The labels are worked out from it, never stored: "Audio only" is
 * shown exactly when nothing else is, and "Text available" and "Transcript" only when the
 * recording has them.
 */
data class Offers(
    /** A prepared edition exists for this recording: the book's text follows the voice. */
    val readAlong: Boolean = false,
    /** The catalog links a usable text the app can open; it is read on its own. */
    val text: Boolean = false,
    /** A transcript of this recording's audio exists. */
    val transcript: Boolean = false,
) {
    val labels: List<Label>
        get() = buildList {
            if (readAlong) add(Label.READ_ALONG_READY)
            if (text && !readAlong) add(Label.TEXT_AVAILABLE)
            if (transcript && !readAlong) add(Label.TRANSCRIPT)
            if (isEmpty()) add(Label.AUDIO_ONLY)
        }

    /** Nothing follows the voice and there is nothing to read: no read-along, no companion. */
    val audioOnly: Boolean get() = !readAlong && !text && !transcript

    companion object {
        val AUDIO_ONLY = Offers()

        /**
         * The best a work's recordings offer, for a search result or a shelf tile (search.html: "A
         * work shows the best its recordings offer"): read-along ready if one recording is;
         * otherwise every text and transcript there is; otherwise audio only.
         */
        fun best(recordings: Collection<Offers>): Offers = when {
            recordings.any { it.readAlong } -> Offers(readAlong = true)
            else -> Offers(text = recordings.any { it.text }, transcript = recordings.any { it.transcript })
        }
    }
}

/** The length filter's choices (search.html: "Under 2 h", "2–5 h", "5–10 h", "Over 10 h"). */
enum class LengthBucket(val fromMs: Long, val untilMs: Long) {
    UNDER_2_H(0, 2 * HOUR),
    FROM_2_TO_5_H(2 * HOUR, 5 * HOUR),
    FROM_5_TO_10_H(5 * HOUR, 10 * HOUR),
    OVER_10_H(10 * HOUR, Long.MAX_VALUE);

    operator fun contains(ms: Long): Boolean = ms >= fromMs && ms < untilMs
}

private const val HOUR = 3_600_000L

/** The filters of the search screen. Null and false mean "any". */
data class Filters(
    /** A language's code, as [FilterChoices.languages] gives them. */
    val language: String? = null,
    /** A work matches when one of its recordings is this long. */
    val length: LengthBucket? = null,
    val genre: String? = null,
    /** "Read-along ready only". */
    val readAlongOnly: Boolean = false,
    /** "Has a transcript". */
    val transcriptOnly: Boolean = false,
    val downloadable: Boolean = false,
) {
    val isEmpty: Boolean get() = this == Filters()

    /** How many filters are set, for the Filters chip. */
    val count: Int get() = listOf(language != null, length != null, genre != null, readAlongOnly, transcriptOnly, downloadable).count { it }
}

/**
 * One search: [text] over title, author and description, with [filters]. A blank text with no
 * filters finds nothing unless [everything] is set (a shelf's "See all" of the popular works).
 */
data class SearchQuery(val text: String = "", val filters: Filters = Filters(), val everything: Boolean = false) {
    val isBlank: Boolean get() = text.isBlank() && filters.isEmpty && !everything
}

/**
 * A language the catalog has recordings in: its code and its name in English ("German"). The
 * phone's catalog names languages as LibriVox does, and its code is that name.
 */
data class Language(val code: String, val name: String)

/** What the filter sheet offers: only what the catalog has. */
data class FilterChoices(
    val languages: List<Language> = emptyList(),
    val lengths: List<LengthBucket> = LengthBucket.entries,
    val genres: List<String> = emptyList(),
    /** Some recording is read-along ready: the switch "Read-along ready only" is offered. */
    val readAlong: Boolean = false,
    /** Some recording has a transcript: the switch "Has a transcript" is offered. None has in Phase 4. */
    val transcripts: Boolean = false,
    /** Some recording has a text to read by eye ("Text available", from Phase 5). */
    val texts: Boolean = false,
    val downloadable: Boolean = false,
)

/** A work as a search result and a shelf tile show it. */
data class WorkSummary(
    val id: String,
    val title: String,
    /** The author's full name ("Fyodor Dostoevsky"), or null when LibriVox names none. */
    val author: String?,
    /** The name a tile and a result line use ("Dostoevsky"). */
    val authorShort: String?,
    /** The language's code ([Language.code]). */
    val language: String,
    val recordingCount: Int,
    /** The shortest and the longest of its recordings. */
    val shortestMs: Long,
    val longestMs: Long,
    /** The best its recordings offer ([Offers.best]). */
    val offers: Offers,
    /**
     * The cover and its fallback colour: fixed per work. In the app, the LibriVox id of its leading recording, so
     * that the cover is the one Home and the player draw for that recording (a shelf row's: its own).
     */
    val coverKey: String = id,
    /** Matching recordings with a read-along available for download. */
    val availableIds: List<String> = emptyList(),
)

/** The kinds of shelf on Home, in the plan's order (proposal.md section 6, "Find"). */
enum class ShelfKind { READ_ALONG_READY, DOWNLOADABLE, SHORT_READS, POPULAR, AUTHOR, GENRE, LANGUAGE }

/**
 * A shelf on Home. [name] is the author's, genre's or language's name for those kinds, and null for
 * the others (the screen words them). [seeAll] is the search that lists all of it.
 */
data class HomeShelf(val kind: ShelfKind, val name: String?, val works: List<WorkSummary>, val seeAll: SearchQuery)

/** One recording of a work, as the work page lists it. */
data class RecordingSummary(
    /** LibriVox's id of the recording: what a shelf entry keeps, so it survives a catalog rebuild. */
    val id: String,
    val workId: String,
    /** The readers LibriVox names, in order; several for a collaborative recording. */
    val readers: List<String>,
    val durationMs: Long,
    val partCount: Int,
    val sizeBytes: Long,
    val offers: Offers,
    /** The most listened of the work's recordings, when it has more than one. */
    val mostListened: Boolean = false,
    /** LibriVox's title of each part, in order ("Chapter 2: The Pool of Tears"), for the section chooser. */
    val partTitles: List<String> = emptyList(),
    /** Each part's length, in order. */
    val partDurationsMs: List<Long> = emptyList(),
) {
    val oneReader: Boolean get() = readers.size == 1
}

/** A work with its recordings, for the work page. */
data class WorkDetail(
    val summary: WorkSummary,
    /** "Fyodor Dostoevsky · translated by Constance Garnett". */
    val byLine: String?,
    val description: String?,
    /** Most listened first. */
    val recordings: List<RecordingSummary>,
) {
    val id: String get() = summary.id
    val title: String get() = summary.title
}

/** Which catalog the phone searches. */
sealed interface CatalogSource {
    /** The small catalog that came with the app: the prepared recordings and a few others. */
    data object Bundled : CatalogSource

    /** A full catalog downloaded and checked, of [builtOn] (ISO date, "2026-12-01"). */
    data class Full(val builtOn: String) : CatalogSource

    /**
     * No catalog on the phone: the build carries none (a build without `LIBRETTO_CATALOG`), or what
     * it carries could not be taken in. Search finds nothing; the shelf and the build's own book
     * are there all the same.
     */
    data object None : CatalogSource
}

sealed interface Refresh {
    data object Idle : Refresh
    data object Refreshing : Refresh

    /** The last refresh failed and changed nothing: the catalog in use is the one before it. */
    data class Failed(val reason: RefreshProblem) : Refresh
}

enum class RefreshProblem { NO_NETWORK, SERVICE, DAMAGED }

/**
 * The catalog in use. [refresh] is also a catalog being taken in that came with the app, and a
 * take-in that failed. [refreshable]: an address to refresh from is configured, so the screens
 * offer Refresh; without one a newer catalog comes only with a newer version of the app.
 */
data class CatalogState(
    val source: CatalogSource,
    val works: Int,
    val recordings: Int,
    val refresh: Refresh = Refresh.Idle,
    val refreshable: Boolean = true,
    /** Changes whenever another catalog is put in use, even one of the same date and counts (a corrected one). */
    val generation: Long = 0,
)

/**
 * The catalog on the phone. Search runs on the phone and never blocks the screen: [search] is
 * suspending and the screens call it off the main thread's work, showing "Searching" meanwhile.
 */
interface Catalog {
    val state: StateFlow<CatalogState>

    val choices: StateFlow<FilterChoices>

    /** Home's shelves, in order; an empty shelf is left out. */
    val shelves: StateFlow<List<HomeShelf>>

    /**
     * The works that match [query], ranked by listening (the Internet Archive's download count),
     * matching title, author and description without regard to case or accents. Empty when
     * [SearchQuery.isBlank]. Cancelled when the person types on.
     */
    suspend fun search(query: SearchQuery): List<WorkSummary>

    /** At most this many works are listed by [search]; a list of this length may be cut short (then [count] tells). */
    val searchLimit: Int get() = Int.MAX_VALUE

    /** How many works [query] finds in all ([search] may list only the first of them): the filter sheet's "Show 12 results". */
    suspend fun count(query: SearchQuery): Int = search(query).size

    /** The work and its recordings; null when the catalog no longer has it. */
    suspend fun work(id: String): WorkDetail?

    /**
     * The work that recording [recordingId] (a LibriVox id) belongs to in this catalog, with its
     * recordings; null when the catalog no longer has the recording. The shelf keeps no work id
     * (the catalog's grouping may change between rebuilds): a shelf entry's work is found here.
     */
    suspend fun workOf(recordingId: String): WorkDetail?

    /**
     * Recording [recordingId] as the phone keeps it on the shelf: its names and its parts in
     * listening order, each with its address and length, and its size and SHA-1 where the catalog
     * knows them. Null when the catalog does not have it. A recording put on the shelf is played
     * and downloaded from this, without the catalog, from then on.
     */
    suspend fun recording(recordingId: String): io.github.andrepaim.libretto.recordings.RecordingInfo?

    /**
     * False when recording [recordingId] is no longer listed (docs/formats.md section 15,
     * "Recordings that disappear"): the catalog in use lists every recording and not this one. Its
     * shelf entry stays, plays what is downloaded and does not stream. True otherwise, also when the
     * catalog in use is too small to tell. Suspends while the catalog kept on the phone is still
     * being opened: until it answers, the app streams nothing but the build's own recording.
     */
    suspend fun listed(recordingId: String): Boolean = true

    /** What the catalog in use takes on the phone, or null when not known. */
    suspend fun bytesOnPhone(): Long? = null

    /** Downloads a newer catalog, checks it and switches to it in one step; a failure changes nothing. Does nothing unless [CatalogState.refreshable]. */
    fun refresh()
}
