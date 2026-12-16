package libretto.core.catalog

import java.io.Closeable

/**
 * A catalog taken in on the phone: what the Find screens ask of it (proposal, section 6, "Find").
 *
 * Everything answers offline. A work is never named by the catalog's `work` number, which changes
 * between catalogs: a [WorkResult] is opened through one of its recordings' ids ([work]), and only
 * recording ids may be stored.
 */
interface Catalog : Closeable {
    val header: CatalogHeader

    /**
     * Works whose recordings match every word of [query] (each word matches a word of the title,
     * an author's or translator's name, or the description that begins with it, with or without its
     * accents and regardless of case) and pass [filter]. An empty query matches every recording.
     *
     * Order: works with a recording matched in its title or names come before works matched only
     * through a description; within each, by the catalog's `rank` of the work's best-ranked
     * matching recording, whichever field that one matched in.
     */
    fun search(query: String, filter: CatalogFilter = CatalogFilter.NONE, limit: Int = 50): SearchResult

    /** One of the home screen's shelves. */
    fun shelf(shelf: HomeShelf, limit: Int = 20): SearchResult = search("", shelf.filter, limit)

    /** Every recording of the work [recordingId] belongs to, in rank order, with their audio files; null when the id is not in this catalog. */
    fun work(recordingId: Int): List<CatalogRecording>?

    /** One recording with its audio files (none in a catalog read from shape 2's index), or null: not in this catalog. */
    fun recording(id: Int): CatalogRecording?

    /** False for a recording that is not in this catalog (docs/formats.md section 15, "Recordings that disappear"). */
    operator fun contains(id: Int): Boolean

    /** The languages, most recordings first, with counts, for the filter sheet and the by-language shelf. */
    fun languages(): List<Facet>

    /** The genres, most recordings first, with counts. */
    fun genres(): List<Facet>

    /** Authors for the by-author shelf, by the rank of their best-ranked recording; "Various", "Anonymous" and "Unknown" are left out. */
    fun authors(limit: Int = 50): List<AuthorFacet>
}

/** The lengths the filter offers. A recording is in the band whose range holds its stated length. */
enum class LengthBand(val fromSeconds: Int, val untilSeconds: Int) {
    UNDER_2_HOURS(0, 2 * 3600),
    FROM_2_TO_5_HOURS(2 * 3600, 5 * 3600),
    FROM_5_TO_10_HOURS(5 * 3600, 10 * 3600),
    OVER_10_HOURS(10 * 3600, Int.MAX_VALUE);

    fun holds(seconds: Int) = seconds >= fromSeconds && seconds < untilSeconds
}

/** What a recording offers, as a filter. */
enum class Offer { READ_ALONG, TRANSCRIPT, TEXT, AUDIO_ONLY }

/**
 * A recording passes when it is in one of the chosen values of every group that has any: any of
 * [languages], any of [lengths], any of [genres], any of [offers], by any of [authorIds]. An empty
 * group does not filter.
 */
data class CatalogFilter(
    val languages: Set<String> = emptySet(),
    val lengths: Set<LengthBand> = emptySet(),
    val genres: Set<String> = emptySet(),
    val offers: Set<Offer> = emptySet(),
    val authorIds: Set<Int> = emptySet(),
    /** Restrict to these recordings before grouping works. Null is unrestricted, empty matches none. */
    val recordingIds: Set<Int>? = null,
) {
    fun passesLength(seconds: Int) = lengths.isEmpty() || lengths.any { it.holds(seconds) }

    fun passesOffers(o: Offers) = offers.isEmpty() || offers.any {
        when (it) {
            Offer.READ_ALONG -> o.readAlong
            Offer.TRANSCRIPT -> o.transcript
            Offer.TEXT -> o.text
            Offer.AUDIO_ONLY -> o.audioOnly
        }
    }

    companion object {
        val NONE = CatalogFilter()
    }
}

/** The home screen's shelves (proposal, section 6); Continue is the shelf's, not the catalog's. */
sealed class HomeShelf(val filter: CatalogFilter) {
    object ReadAlongReady : HomeShelf(CatalogFilter(offers = setOf(Offer.READ_ALONG)))
    object ShortReads : HomeShelf(CatalogFilter(lengths = setOf(LengthBand.UNDER_2_HOURS)))
    object Popular : HomeShelf(CatalogFilter.NONE)
    data class ByAuthor(val authorId: Int) : HomeShelf(CatalogFilter(authorIds = setOf(authorId)))
    data class ByGenre(val genre: String) : HomeShelf(CatalogFilter(genres = setOf(genre)))
    data class ByLanguage(val language: String) : HomeShelf(CatalogFilter(languages = setOf(language)))
}

/**
 * One work in a list of results, summarising the recordings of it that matched.
 *
 * [title], [authors] and [language] are those of [leadRecordingId], the best-ranked matching
 * recording. [offers] is what the matching recordings offer between them ("a work shows the best its
 * recordings offer"); [recordingsInWork] counts all of the work's recordings, matching or not.
 */
data class WorkResult(
    val leadRecordingId: Int,
    val title: String,
    val authors: List<AuthorName>,
    val language: String,
    val recordingIds: List<Int>,
    val recordingsInWork: Int,
    val shortestSeconds: Int,
    val longestSeconds: Int,
    val offers: Offers,
    /**
     * The id of the work's best-ranked recording, matching or not: the same for the work whichever
     * search found it, so it names the work while this catalog is in use. Like `work`, it may
     * change in another catalog; nothing stores it.
     */
    val workRecordingId: Int = leadRecordingId,
)

data class AuthorName(val id: Int?, val firstName: String, val lastName: String) {
    val displayName: String get() = listOf(firstName.trim(), lastName.trim()).filter { it.isNotEmpty() }.joinToString(" ")
}

/** The first works of a search, and how many works and recordings matched in all. */
data class SearchResult(val works: List<WorkResult>, val totalWorks: Int, val totalRecordings: Int)

/** A language or a genre with how many recordings and works have it. */
data class Facet(val name: String, val recordings: Int, val works: Int)

data class AuthorFacet(val id: Int, val name: AuthorName, val recordings: Int, val works: Int)
