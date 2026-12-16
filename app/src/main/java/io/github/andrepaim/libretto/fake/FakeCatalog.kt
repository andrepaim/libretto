package io.github.andrepaim.libretto.fake

import io.github.andrepaim.libretto.library.Catalog
import io.github.andrepaim.libretto.library.CatalogSource
import io.github.andrepaim.libretto.library.CatalogState
import io.github.andrepaim.libretto.library.FilterChoices
import io.github.andrepaim.libretto.library.HomeShelf
import io.github.andrepaim.libretto.library.Language
import io.github.andrepaim.libretto.library.Offers
import io.github.andrepaim.libretto.library.RecordingSummary
import io.github.andrepaim.libretto.library.Refresh
import io.github.andrepaim.libretto.library.RefreshProblem
import io.github.andrepaim.libretto.library.SearchQuery
import io.github.andrepaim.libretto.library.ShelfKind
import io.github.andrepaim.libretto.library.WorkDetail
import io.github.andrepaim.libretto.library.WorkSummary
import io.github.andrepaim.libretto.library.fold
import io.github.andrepaim.libretto.recordings.PartInfo
import io.github.andrepaim.libretto.recordings.RecordingInfo
import io.github.andrepaim.libretto.recordings.summary
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * A made-up catalog of public-domain titles, so that the search, shelves and work page can be
 * built and seen before the catalog on the phone exists. The readers ("Reader A"), lengths,
 * listening counts, descriptions and labels are invented; nothing here was fetched from anywhere.
 * It holds every state the screens must show: works with one recording and with several, a
 * recording read by several readers, every label (some recordings have a transcript or a text,
 * which no real recording has in Phase 4), five languages, and works under and over 2 hours.
 *
 * Search waits [searchDelayMs] before it answers, so that "Searching" can be seen; [refresh] takes
 * [refreshMs] and ends as [script] says.
 *
 * With [bundled] (the app's container gives the build's own prepared recording) that recording is
 * the first recording of "The Crocodile", read-along ready, and every made-up recording is audio
 * only: in the app, read-along ready means a prepared edition on the phone. Made-up recordings
 * have parts named `<id>_<n>_64kb.mp3`, at `<audioBase>/<id>/<name>` when [audioBase] is given (a
 * local test server), else at no known address, so that they cannot be downloaded.
 */
class FakeCatalog(
    private val scope: CoroutineScope,
    private val searchDelayMs: Long = 250,
    private val refreshMs: Long = 2_500,
    private val bundled: (suspend () -> RecordingInfo?)? = null,
    private val audioBase: String? = null,
) : Catalog {
    class Script {
        /** How the next refresh ends: null switches to a full catalog. */
        var refreshFails: RefreshProblem? = null
    }

    val script = Script()

    /** Every search asked, in order. */
    val searches: MutableList<SearchQuery> = java.util.Collections.synchronizedList(mutableListOf())

    /** The works, with the build's recording once [bundled] has given it. */
    @Volatile private var works: List<FakeWork> = if (bundled == null) WORKS else WORKS.map { it.withoutReadAlong() }
    @Volatile private var bundledInfo: RecordingInfo? = null
    private val ready = CompletableDeferred<Unit>()

    private val _state = MutableStateFlow(CatalogState(CatalogSource.Bundled, works.size, works.sumOf { it.recordings.size }))
    override val state: StateFlow<CatalogState> = _state.asStateFlow()

    private val _choices = MutableStateFlow(makeChoices())
    override val choices: StateFlow<FilterChoices> = _choices.asStateFlow()

    private val _shelves = MutableStateFlow(makeShelves())
    override val shelves: StateFlow<List<HomeShelf>> = _shelves.asStateFlow()

    init {
        if (bundled == null) ready.complete(Unit)
        else scope.launch {
            val info = bundled.invoke()
            if (info != null) {
                bundledInfo = info
                works = works.map { w -> if (w.id == BUNDLED_WORK) w.leading(info) else w }
                _choices.value = makeChoices()
                _shelves.value = makeShelves()
                _state.update { it.copy(works = works.size, recordings = works.sumOf { w -> w.recordings.size }) }
            }
            ready.complete(Unit)
        }
    }

    private fun makeChoices() = FilterChoices(
        languages = works.groupingBy { it.language }.eachCount().entries.sortedByDescending { it.value }.map { Language(it.key, LANGUAGES.getValue(it.key)) },
        genres = GENRES.filter { g -> works.any { g in it.genres } },
        readAlong = works.any { w -> w.recordings.any { it.offers.readAlong } },
        transcripts = works.any { w -> w.recordings.any { it.offers.transcript } },
        texts = works.any { w -> w.recordings.any { it.offers.text } },
        downloadable = works.any { it.id == "w-frankenstein" },
    )

    private var refreshing: Job? = null

    override suspend fun search(query: SearchQuery): List<WorkSummary> {
        searches += query
        ready.await()
        if (searchDelayMs > 0) delay(searchDelayMs)
        return find(query).map { it.summary }
    }

    override suspend fun work(id: String): WorkDetail? {
        ready.await()
        return works.firstOrNull { it.id == id }?.detail
    }

    override suspend fun workOf(recordingId: String): WorkDetail? {
        ready.await()
        return works.firstOrNull { w -> w.recordings.any { it.id == recordingId } }?.detail
    }

    override suspend fun recording(recordingId: String): RecordingInfo? {
        ready.await()
        bundledInfo?.takeIf { it.id == recordingId }?.let { return it }
        val w = works.firstOrNull { w -> w.recordings.any { it.id == recordingId } } ?: return null
        val r = w.recordings.first { it.id == recordingId }
        return RecordingInfo(
            id = r.id, title = w.title, authors = listOfNotNull(w.author), readers = r.readers,
            parts = r.partTitles.mapIndexed { i, t ->
                val name = "${r.id}_${i + 1}_64kb.mp3"
                PartInfo(name, t, audioBase?.let { "${it.trimEnd('/')}/${r.id}/$name" } ?: "", r.partDurationsMs.getOrElse(i) { 0 })
            },
            language = LANGUAGES[w.language],
        )
    }

    override fun refresh() {
        if (refreshing?.isActive == true) return
        _state.update { it.copy(refresh = Refresh.Refreshing) }
        refreshing = scope.launch {
            delay(refreshMs)
            val fails = script.refreshFails
            _state.update {
                if (fails != null) it.copy(refresh = Refresh.Failed(fails))
                else it.copy(source = CatalogSource.Full(FULL_DATE), refresh = Refresh.Idle)
            }
        }
    }

    private fun find(query: SearchQuery): List<FakeWork> {
        if (query.isBlank) return emptyList()
        val words = fold(query.text).split(' ').filter { it.isNotBlank() }
        val f = query.filters
        return works.filter { w ->
            words.all { it in w.haystack } &&
                (f.language == null || w.language == f.language) &&
                (f.genre == null || f.genre in w.genres) &&
                (f.length == null || w.recordings.any { it.durationMs in f.length }) &&
                (!f.readAlongOnly || w.recordings.any { it.offers.readAlong }) &&
                (!f.downloadable || w.id == "w-frankenstein") &&
                (!f.transcriptOnly || w.recordings.any { it.offers.transcript })
        }.sortedByDescending { it.downloads }
    }

    private fun makeShelves(): List<HomeShelf> {
        val ranked = works.sortedByDescending { it.downloads }
        fun shelf(kind: ShelfKind, name: String?, query: SearchQuery) =
            HomeShelf(kind, name, find(query).take(SHELF_SIZE).map { it.summary }, query)
        val author = works.groupingBy { it.author }.eachCount().maxBy { it.value }.key!!
        val language = works.filter { it.language != "en" }.groupingBy { it.language }.eachCount().maxBy { it.value }.key
        return listOf(
            shelf(ShelfKind.READ_ALONG_READY, null, SearchQuery(filters = io.github.andrepaim.libretto.library.Filters(readAlongOnly = true))),
            shelf(ShelfKind.DOWNLOADABLE, null, SearchQuery(filters = io.github.andrepaim.libretto.library.Filters(downloadable = true))),
            shelf(ShelfKind.SHORT_READS, null, SearchQuery(filters = io.github.andrepaim.libretto.library.Filters(length = io.github.andrepaim.libretto.library.LengthBucket.UNDER_2_H))),
            HomeShelf(ShelfKind.POPULAR, null, ranked.take(SHELF_SIZE).map { it.summary }, SearchQuery(everything = true)),
            shelf(ShelfKind.AUTHOR, author, SearchQuery(author)),
            shelf(ShelfKind.GENRE, "Gothic", SearchQuery(filters = io.github.andrepaim.libretto.library.Filters(genre = "Gothic"))),
            shelf(ShelfKind.LANGUAGE, LANGUAGES.getValue(language), SearchQuery(filters = io.github.andrepaim.libretto.library.Filters(language = language))),
        ).filter { it.works.isNotEmpty() }
    }

    /** One made-up work. */
    class FakeWork(
        val id: String,
        val title: String,
        val author: String?,
        val authorShort: String?,
        val byLine: String?,
        val language: String,
        val genres: Set<String>,
        val description: String,
        /** A made-up listening count: what results rank by. */
        val downloads: Long,
        recordings: List<RecordingSummary>,
    ) {
        val recordings: List<RecordingSummary> =
            recordings.mapIndexed { i, r -> r.copy(workId = id, mostListened = i == 0 && recordings.size > 1) }

        val summary = WorkSummary(
            id = id, title = title, author = author, authorShort = authorShort, language = language,
            recordingCount = this.recordings.size,
            shortestMs = this.recordings.minOf { it.durationMs }, longestMs = this.recordings.maxOf { it.durationMs },
            offers = Offers.best(this.recordings.map { it.offers }),
        )

        val detail = WorkDetail(summary, byLine, description, this.recordings)

        internal val haystack = fold(listOfNotNull(title, author, byLine, description).joinToString(" "))

        private fun with(recordings: List<RecordingSummary>) = FakeWork(id, title, author, authorShort, byLine, language, genres, description, downloads, recordings)

        /** The same work with no recording read-along ready: none of them has a prepared edition on the phone. */
        internal fun withoutReadAlong() = with(recordings.map { it.copy(offers = it.offers.copy(readAlong = false)) })

        /** The same work with [info] (the build's prepared recording) as its first recording. */
        internal fun leading(info: RecordingInfo) = FakeWork(
            id, info.title, info.author ?: author, info.authors.firstOrNull()?.substringAfterLast(' ') ?: authorShort, info.author ?: byLine,
            language, genres, description, downloads, listOf(info.summary(id, Offers(readAlong = true))) + recordings.filter { it.id != info.id },
        )
    }

    companion object {
        const val FULL_DATE = "2026-12-01"

        /** The made-up work the build's own recording leads, when the container gives it. */
        const val BUNDLED_WORK = "w-crocodile"
        private const val SHELF_SIZE = 10

        val LANGUAGES = mapOf("en" to "English", "de" to "German", "es" to "Spanish", "fr" to "French", "pt" to "Portuguese")
        val GENRES = listOf("Satire", "Novel", "Short stories", "Gothic", "Children", "Drama", "Adventure")


        private var serial = 95_000

        /**
         * A recording of [minutes] in [parts] parts read by [readers]; [titles] are LibriVox's part
         * titles (the first ones; the rest are "Chapter n"). About 64 kbit/s, as LibriVox's MP3s.
         */
        private fun rec(readers: List<String>, minutes: Int, parts: Int, offers: Offers = Offers.AUDIO_ONLY, titles: List<String> = emptyList()): RecordingSummary {
            val total = minutes * 60_000L
            val each = total / parts
            val durations = List(parts) { i -> if (i == parts - 1) total - each * (parts - 1) else each }
            return RecordingSummary(
                id = (++serial).toString(), workId = "",
                readers = readers, durationMs = total, partCount = parts, sizeBytes = minutes * 480_000L, offers = offers,
                partTitles = List(parts) { i -> titles.getOrNull(i) ?: "Chapter ${i + 1}" },
                partDurationsMs = durations,
            )
        }

        private fun r(name: String) = listOf("Reader $name")
        private val READY = Offers(readAlong = true)
        private val TEXT_AND_TRANSCRIPT = Offers(text = true, transcript = true)
        private val TRANSCRIPT = Offers(transcript = true)
        private val TEXT = Offers(text = true)
        private val SEVERAL = listOf("Reader F", "Reader G", "Reader H", "Reader J")

        private val ALICE_PARTS = listOf(
            "Chapter 1: Down the Rabbit-Hole", "Chapter 2: The Pool of Tears", "Chapter 3: A Caucus-Race and a Long Tale",
            "Chapter 4: The Rabbit Sends in a Little Bill", "Chapter 5: Advice from a Caterpillar", "Chapter 6: Pig and Pepper",
            "Chapter 7: A Mad Tea-Party", "Chapter 8: The Queen’s Croquet-Ground", "Chapter 9: The Mock Turtle’s Story",
            "Chapter 10: The Lobster Quadrille", "Chapter 11: Who Stole the Tarts?", "Chapter 12: Alice’s Evidence",
        )
        private val FRANK_PARTS = listOf("Letter 1", "Letter 2", "Letters 3 and 4")

        private fun work(
            slug: String, title: String, author: String?, short: String?, language: String, genres: Set<String>,
            downloads: Long, description: String, vararg recordings: RecordingSummary, byLine: String? = author,
        ) = FakeWork("w-$slug", title, author, short, byLine, language, genres, description, downloads, recordings.toList())

        val WORKS: List<FakeWork> = listOf(
            work("crocodile", "The Crocodile", "Fyodor Dostoevsky", "Dostoevsky", "en", setOf("Satire", "Short stories"), 48_000,
                "A civil servant visiting the Arcade with his wife is swallowed whole by a crocodile on show, and finds he rather likes it in there. A satire, about an hour and a half.",
                rec(r("A"), 91, 4, READY, List(4) { "Part ${it + 1}" }), rec(r("B"), 84, 4, READY, List(4) { "Part ${it + 1}" }),
                byLine = "Fyodor Dostoevsky · translated by Constance Garnett"),
            work("underground", "Notes from Underground", "Fyodor Dostoevsky", "Dostoevsky", "en", setOf("Novel"), 91_000,
                "A retired official, bitter and clever, talks to no one in particular about why he has done nothing with his life.",
                rec(r("K"), 250, 11, TRANSCRIPT), rec(r("L"), 262, 11), rec(r("M"), 271, 12),
                byLine = "Fyodor Dostoevsky · translated by Constance Garnett"),
            work("crime", "Crime and Punishment", "Fyodor Dostoevsky", "Dostoevsky", "en", setOf("Novel"), 160_000,
                "A poor student in St Petersburg commits a murder he has argued himself into, and cannot live with it.",
                rec(r("N"), 1_320, 40, TEXT_AND_TRANSCRIPT), rec(r("P"), 1_390, 41),
                byLine = "Fyodor Dostoevsky · translated by Constance Garnett"),
            work("white-nights", "White Nights", "Fyodor Dostoevsky", "Dostoevsky", "en", setOf("Short stories"), 37_000,
                "A lonely dreamer meets a young woman on four light summer nights in St Petersburg.",
                rec(r("Q"), 112, 6), byLine = "Fyodor Dostoevsky · translated by Constance Garnett"),
            work("karamazov", "The Brothers Karamazov", "Fyodor Dostoevsky", "Dostoevsky", "en", setOf("Novel"), 120_000,
                "Three brothers and their father, a murder in a provincial town, and an argument about God that runs the length of the book.",
                rec(r("R"), 2_220, 96, TEXT_AND_TRANSCRIPT), byLine = "Fyodor Dostoevsky · translated by Constance Garnett"),
            work("alice", "Alice’s Adventures in Wonderland", "Lewis Carroll", "Carroll", "en", setOf("Children"), 410_000,
                "A girl follows a white rabbit down a hole into a world of shrinking, growing, riddles and a furious queen.",
                rec(r("A"), 147, 12, READY, ALICE_PARTS), rec(r("B"), 161, 12, TEXT_AND_TRANSCRIPT, ALICE_PARTS), rec(r("C") + SEVERAL, 139, 12, titles = ALICE_PARTS)),
            work("yellow-wallpaper", "The Yellow Wallpaper", "Charlotte Perkins Gilman", "Gilman", "en", setOf("Short stories", "Gothic"), 74_000,
                "Confined to a nursery room for a rest cure, a woman begins to see something moving behind the pattern of the wallpaper.",
                rec(r("S"), 45, 1, titles = listOf("The Yellow Wallpaper"))),
            work("bartleby", "Bartleby, the Scrivener", "Herman Melville", "Melville", "en", setOf("Short stories"), 66_000,
                "A Wall Street lawyer hires a quiet copyist who, one day, would prefer not to.",
                rec(r("T"), 95, 3, TRANSCRIPT)),
            work("pride", "Pride and Prejudice", "Jane Austen", "Austen", "en", setOf("Novel"), 520_000,
                "Elizabeth Bennet, her four sisters and a mother set on marriages, and Mr Darcy, who is proud and not only that.",
                rec(r("U"), 685, 61), rec(r("V"), 712, 61, TEXT), rec(SEVERAL, 701, 61)),
            work("frankenstein", "Frankenstein", "Mary Shelley", "Shelley", "en", setOf("Gothic", "Novel"), 380_000,
                "Letters from an explorer bound for the pole open the story of Victor Frankenstein and the being he made.",
                rec(r("D"), 510, 28, TEXT_AND_TRANSCRIPT, FRANK_PARTS), rec(r("E"), 550, 29, TRANSCRIPT, FRANK_PARTS), rec(SEVERAL, 482, 24, titles = FRANK_PARTS)),
            work("dracula", "Dracula", "Bram Stoker", "Stoker", "en", setOf("Gothic", "Novel"), 350_000,
                "Told in diaries and letters: an English solicitor travels to Transylvania, and what he finds there follows him home.",
                rec(r("W"), 930, 27), rec(SEVERAL, 955, 27)),
            work("jane-eyre", "Jane Eyre", "Charlotte Brontë", "Brontë", "en", setOf("Novel", "Gothic"), 300_000,
                "An orphan becomes a governess at Thornfield Hall, where the master is moody and the attic is not empty.",
                rec(r("X"), 1_110, 38), rec(r("Y"), 1_142, 38)),
            work("wuthering", "Wuthering Heights", "Emily Brontë", "Brontë", "en", setOf("Novel", "Gothic"), 240_000,
                "On the Yorkshire moors, the love of Catherine and Heathcliff turns into a revenge that lasts a generation.",
                rec(r("Z"), 745, 34)),
            work("moby-dick", "Moby-Dick", "Herman Melville", "Melville", "en", setOf("Novel", "Adventure"), 210_000,
                "Ishmael ships aboard a whaler whose captain wants only one whale, the white one that took his leg.",
                rec(SEVERAL, 1_460, 136)),
            work("time-machine", "The Time Machine", "H. G. Wells", "Wells", "en", setOf("Novel", "Adventure"), 190_000,
                "A Victorian inventor travels to the year 802,701 and finds humanity split in two.",
                rec(r("A"), 200, 12), rec(r("K"), 214, 12)),
            work("war-of-the-worlds", "The War of the Worlds", "H. G. Wells", "Wells", "en", setOf("Novel", "Adventure"), 230_000,
                "Cylinders fall on the commons of Surrey, and what climbs out of them has come to stay.",
                rec(r("B"), 380, 27)),
            work("persuasion", "Persuasion", "Jane Austen", "Austen", "en", setOf("Novel"), 150_000,
                "Eight years after she was talked out of marrying him, Anne Elliot meets Captain Wentworth again.",
                rec(r("L"), 520, 24)),
            work("emma", "Emma", "Jane Austen", "Austen", "en", setOf("Novel", "Satire"), 170_000,
                "Handsome, clever and rich, Emma Woodhouse arranges her friends’ marriages, and gets every one of them wrong.",
                rec(r("M"), 970, 55)),
            work("great-expectations", "Great Expectations", "Charles Dickens", "Dickens", "en", setOf("Novel"), 260_000,
                "Pip, an orphan apprenticed to a blacksmith, is told he has a fortune coming from someone he must not ask about.",
                rec(r("N"), 1_090, 59)),
            work("christmas-carol", "A Christmas Carol", "Charles Dickens", "Dickens", "en", setOf("Short stories"), 330_000,
                "A miser is visited by three spirits on Christmas Eve.",
                rec(r("P"), 182, 5), rec(r("Q"), 175, 5), rec(SEVERAL, 190, 5)),
            work("dorian-gray", "The Picture of Dorian Gray", "Oscar Wilde", "Wilde", "en", setOf("Novel", "Gothic"), 280_000,
                "A young man stays beautiful while his portrait, locked away, grows old and cruel.",
                rec(r("R"), 480, 20)),
            work("earnest", "The Importance of Being Earnest", "Oscar Wilde", "Wilde", "en", setOf("Drama", "Satire"), 140_000,
                "Two young men invent people to escape their obligations, and both fall in love under a false name.",
                rec(SEVERAL, 110, 3, titles = listOf("Act 1", "Act 2", "Act 3"))),
            work("little-women", "Little Women", "Louisa May Alcott", "Alcott", "en", setOf("Novel", "Children"), 250_000,
                "Four sisters grow up in New England while their father is away at the war.",
                rec(r("S"), 1_150, 47)),
            work("peter-pan", "Peter Pan", "J. M. Barrie", "Barrie", "en", setOf("Children", "Adventure"), 200_000,
                "The boy who would not grow up takes the Darling children to Neverland.",
                rec(r("T"), 290, 17, READY), rec(r("U"), 301, 17)),
            work("jungle-book", "The Jungle Book", "Rudyard Kipling", "Kipling", "en", setOf("Children", "Short stories"), 180_000,
                "Mowgli, raised by wolves, and other stories of animals and the law of the jungle.",
                rec(r("V"), 330, 13)),
            work("usher", "The Fall of the House of Usher", "Edgar Allan Poe", "Poe", "en", setOf("Short stories", "Gothic"), 120_000,
                "A man visits a childhood friend in a decaying mansion that seems to share its owners’ illness.",
                rec(r("W"), 50, 1, titles = listOf("The Fall of the House of Usher"))),
            work("gulliver", "Gulliver’s Travels", "Jonathan Swift", "Swift", "en", setOf("Satire", "Adventure"), 160_000,
                "A ship’s surgeon is washed up among the tiny people of Lilliput, and that is only the first voyage.",
                rec(r("X"), 600, 39)),
            work("modest-proposal", "A Modest Proposal", "Jonathan Swift", "Swift", "en", setOf("Satire"), 90_000,
                "A reasonable-sounding plan for the poor of Ireland that is not reasonable at all.",
                rec(r("Y"), 20, 1, TEXT, listOf("A Modest Proposal"))),
            work("verwandlung", "Die Verwandlung", "Franz Kafka", "Kafka", "de", setOf("Short stories"), 95_000,
                "Ein Handlungsreisender erwacht eines Morgens als ungeheures Ungeziefer. A travelling salesman wakes up as a monstrous insect.",
                rec(r("Z"), 125, 3)),
            work("faust", "Faust. Der Tragödie erster Teil", "Johann Wolfgang von Goethe", "Goethe", "de", setOf("Drama"), 60_000,
                "Ein Gelehrter schließt einen Pakt mit dem Teufel. A scholar weary of learning makes a wager with the devil.",
                rec(SEVERAL, 330, 26)),
            work("grimm", "Kinder- und Hausmärchen", "Jacob und Wilhelm Grimm", "Grimm", "de", setOf("Children", "Short stories"), 85_000,
                "Die Märchen der Brüder Grimm. The brothers’ collected fairy tales, from the frog king onwards.",
                rec(SEVERAL, 760, 86)),
            work("quijote", "Don Quijote de la Mancha", "Miguel de Cervantes", "Cervantes", "es", setOf("Novel", "Satire"), 110_000,
                "Un hidalgo que ha leído demasiados libros de caballerías sale a buscar aventuras. A gentleman who has read too many romances sets out as a knight.",
                rec(SEVERAL, 2_350, 52)),
            work("miserables", "Les Misérables", "Victor Hugo", "Hugo", "fr", setOf("Novel"), 130_000,
                "Jean Valjean, sorti du bagne, et l’inspecteur Javert qui ne lâche jamais. A released convict and the inspector who will not let him go.",
                rec(SEVERAL, 3_600, 365)),
            work("bovary", "Madame Bovary", "Gustave Flaubert", "Flaubert", "fr", setOf("Novel"), 70_000,
                "Emma, mariée à un médecin de campagne, rêve d’une autre vie. A doctor’s wife in Normandy dreams of another life.",
                rec(r("A"), 830, 35)),
            work("candide", "Candide", "Voltaire", "Voltaire", "fr", setOf("Satire"), 80_000,
                "Candide apprend que tout est au mieux dans le meilleur des mondes, puis voyage. A young man taught that all is for the best sees the world.",
                rec(r("B"), 205, 30), rec(r("C"), 199, 30)),
            work("casmurro", "Dom Casmurro", "Machado de Assis", "Machado", "pt", setOf("Novel"), 65_000,
                "Bento Santiago, já velho, conta como conheceu Capitu e por que desconfia dela. An old man tells how he loved Capitu, and why he came to doubt her.",
                rec(r("D"), 470, 148)),
            work("bras-cubas", "Memórias Póstumas de Brás Cubas", "Machado de Assis", "Machado", "pt", setOf("Novel", "Satire"), 55_000,
                "Um defunto autor conta a sua vida, a começar pela morte. A dead man writes his memoirs, beginning with his funeral.",
                rec(r("E"), 390, 160)),
        )
    }
}
