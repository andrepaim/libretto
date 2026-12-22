package io.github.andrepaim.libretto

import io.github.andrepaim.libretto.covers.CoverArt
import io.github.andrepaim.libretto.data.BookPacks
import io.github.andrepaim.libretto.data.PackStore
import android.content.Context
import android.util.Log
import io.github.andrepaim.libretto.ai.Account
import io.github.andrepaim.libretto.catalog.AppCatalog
import io.github.andrepaim.libretto.catalog.AssetCatalogs
import io.github.andrepaim.libretto.catalog.BundledCatalogs
import io.github.andrepaim.libretto.catalog.PhoneCatalog
import libretto.core.catalog.CatalogKeeper
import io.github.andrepaim.libretto.ai.AiGateway
import io.github.andrepaim.libretto.ai.AiSettingsFile
import io.github.andrepaim.libretto.ai.ChatGptAccount
import io.github.andrepaim.libretto.ai.ChatGptGateway
import io.github.andrepaim.libretto.companion.AppCompanion
import io.github.andrepaim.libretto.companion.CompanionPlace
import io.github.andrepaim.libretto.companion.ReadingCompanion
import io.github.andrepaim.libretto.data.BookRepository
import io.github.andrepaim.libretto.data.BookSource
import io.github.andrepaim.libretto.data.BookState
import io.github.andrepaim.libretto.data.DownloadState
import io.github.andrepaim.libretto.data.Downloads
import io.github.andrepaim.libretto.data.FileSettings
import io.github.andrepaim.libretto.data.OpenBook
import io.github.andrepaim.libretto.data.OpenPlace
import io.github.andrepaim.libretto.data.Player
import io.github.andrepaim.libretto.data.PositionStore
import io.github.andrepaim.libretto.data.SavePoints
import io.github.andrepaim.libretto.data.SavingPlayer
import io.github.andrepaim.libretto.data.Settings
import io.github.andrepaim.libretto.fake.FakeAccount
import io.github.andrepaim.libretto.fake.FakeCatalog
import io.github.andrepaim.libretto.fake.FakeLibrary
import io.github.andrepaim.libretto.library.Catalog
import io.github.andrepaim.libretto.library.Library
import io.github.andrepaim.libretto.fake.FakeGateway
import io.github.andrepaim.libretto.fake.FakePlayer
import io.github.andrepaim.libretto.fake.InMemoryPositionStore
import io.github.andrepaim.libretto.fake.InMemorySettings
import io.github.andrepaim.libretto.fake.SimulatedDownloads
import io.github.andrepaim.libretto.recordings.AppLibrary
import io.github.andrepaim.libretto.recordings.InMemoryShelfStore
import io.github.andrepaim.libretto.recordings.Listing
import io.github.andrepaim.libretto.recordings.Recordings
import io.github.andrepaim.libretto.recordings.OpenRecording
import io.github.andrepaim.libretto.recordings.PackSource
import io.github.andrepaim.libretto.recordings.PositionStores
import io.github.andrepaim.libretto.recordings.RecordingLibrary
import io.github.andrepaim.libretto.playback.AudiobookPlayer
import io.github.andrepaim.libretto.playback.PlaybackIssue
import io.github.andrepaim.libretto.playback.PartSource
import io.github.andrepaim.libretto.playback.Recording
import io.github.andrepaim.libretto.recordings.ShelfLibrary
import io.github.andrepaim.libretto.playback.ServicePlayer
import io.github.andrepaim.libretto.playback.StreamWiring
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.withTimeoutOrNull
import libretto.core.AudioPlace
import libretto.core.PositionRules
import libretto.core.SetBy
import java.io.File

/**
 * What the screens are fed by. One per process, made by [LibrettoApplication] on first use (by the
 * activity, or by the playback service when Android starts it for a media button); a test may set
 * its own before either starts.
 *
 * **The open recording.** [books], [positions] and [player] are always about the one recording
 * open in the player ([recordings]' `open`): its book (prepared or audio only), its download, its
 * stored place. Opening another recording ([Recordings.open]) switches all three at once, after the
 * place of the one open before has been saved. So the screens written for one book (Home's
 * Continue card, the book page, the player, the reader, the companion) keep working unchanged for
 * the open recording; the screens of the library (search, the shelves, the work page, My books)
 * use [library] and [catalog].
 */
interface AppContainer {
    val covers: CoverArt? get() = null

    /** The open recording's book and download. */
    val books: BookRepository
    /** The player the screens use: Play and Resume through the rules; every save point stored by one path. */
    val player: Player
    /** Null while the open recording is changing. */
    val playerRecording: StateFlow<String?>
    /** The open recording's stored place. */
    val positions: PositionStore
    /** Asks the player for a save point; the activity calls it when the app goes to the background. */
    val savePoints: SavePoints
    /** The person's ChatGPT account (ai/). Made on first use; listening and reading never wait for it. */
    val account: Account
    /** Requests to the AI on that account (ai/). Made on first use. */
    val ai: AiGateway
    /** The person's settings: the reader's text sheet, the skipping of notices, the companion's "Not now". */
    val settings: Settings

    /** The AI companion; made the first time it is asked for, when the person opens it. */
    val companion: ReadingCompanion

    /** The catalog on the phone (library/): the made-up one of fake/ until the real catalog takes its place. */
    val catalog: Catalog

    /** The person's shelf as the screens of Phase 4 see it (library/): the made-up one of fake/ until it is joined to [recordings]. */
    val library: Library

    /** The person's recordings on the phone (recordings/): the shelf, opening one, each one's download, storage. */
    val recordings: Recordings

    /**
     * Transcripts made on the phone (transcripts/): in the app the process's one queue
     * ([io.github.andrepaim.libretto.transcripts.AppTranscripts]), which follows the player; fake/'s
     * stand-in in a container made without it.
     */
    val transcripts: io.github.andrepaim.libretto.transcripts.Transcripts

    /** The speech model for transcripts (which one, its download, deleting it): fake/'s stand-in in a container made without it. */
    val speech: io.github.andrepaim.libretto.transcripts.SpeechSetup

    /** The activity is in front: work held back by Android's limits goes on. */
    fun inFront() {}

    val bookPacks: BookPacks? get() = null
    fun downloadPack(id: String, complete: Boolean = false) {}
}

/**
 * The app's wiring. [recordings] holds the shelf, each recording's place and download, and says which
 * recording is open; [player] plays it. For the open recording the container gives the player a
 * [Recording] built from its book and what its download has verified, and a new one whenever that
 * changes (a part checked, the audio deleted), so a part becomes playable and linked without a
 * restart; when another recording is opened, the player is loaded with that one at its own place.
 *
 * In the app ([forApp]) these are the real ones ([AppLibrary], the [ServicePlayer], the screens'
 * shelf over them, [ShelfLibrary]); the other constructor makes a library of the one recording of
 * a [BookSource] over the stand-ins of fake/, as the tests and the first builds had it.
 */
class DefaultAppContainer(
    override val recordings: RecordingLibrary,
    scope: CoroutineScope,
    player: AudiobookPlayer = FakePlayer(),
    private val clock: () -> Long = System::currentTimeMillis,
    override val settings: Settings = InMemorySettings(),
    account: () -> Account = { FakeAccount() },
    ai: () -> AiGateway = { FakeGateway() },
    /**
     * Makes the companion, the first time it is asked for, over this container and its scope: the
     * stand-in of fake/ by default (it sends nothing anywhere), [AppCompanion] in the app.
     */
    companion: (AppContainer, CoroutineScope) -> ReadingCompanion = { c, s -> CompanionPlace.standIn(c.books, c.positions, s) },
    /**
     * The catalog the screens of Phase 4 search: fake/'s made-up one until the catalog on the phone
     * is joined; in the app, with the build's own recording in it ([CATALOG_WITH_BUNDLED]).
     */
    catalog: (DefaultAppContainer, CoroutineScope) -> Catalog = { _, s -> FakeCatalog(s) },
    /**
     * The shelf as the screens of Phase 4 see it: fake/'s made-up one by default, for the tests of
     * the screens; the real one over [recordings] and the catalog in the app ([SHELF]).
     */
    library: (DefaultAppContainer, CoroutineScope) -> Library = { _, s -> FakeLibrary(s, seeded = true) },
    /** Transcripts made on the phone: fake/'s stand-in by default; in the app, the process's queue ([forApp]). */
    transcripts: (DefaultAppContainer, CoroutineScope) -> io.github.andrepaim.libretto.transcripts.Transcripts = { _, _ -> io.github.andrepaim.libretto.fake.FakeTranscripts() },
    /** The speech model: fake/'s stand-in by default; in the app, the transcript work ([forApp]). */
    speech: (DefaultAppContainer, CoroutineScope) -> io.github.andrepaim.libretto.transcripts.SpeechSetup = { _, _ -> io.github.andrepaim.libretto.fake.FakeSpeechSetup() },
    /** Called when the activity comes to the front. */
    private val front: () -> Unit = {},
    override val bookPacks: BookPacks? = null,
    override val covers: CoverArt? = null,
) : AppContainer {
    /**
     * One recording, the one of [source], with its place in [positions] and its download in
     * [downloads]: the container of the tests and of the first builds.
     */
    constructor(
        source: BookSource,
        scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
        positions: PositionStore = InMemoryPositionStore(),
        player: AudiobookPlayer = FakePlayer(),
        downloads: Downloads = SimulatedDownloads(scope),
        @Suppress("UNUSED_PARAMETER") io: CoroutineDispatcher = Dispatchers.IO,
        clock: () -> Long = System::currentTimeMillis,
        settings: Settings = InMemorySettings(),
        account: () -> Account = { FakeAccount() },
        ai: () -> AiGateway = { FakeGateway() },
        companion: (AppContainer, CoroutineScope) -> ReadingCompanion = { c, s -> CompanionPlace.standIn(c.books, c.positions, s) },
        catalog: (DefaultAppContainer, CoroutineScope) -> Catalog = { _, s -> FakeCatalog(s) },
        library: (DefaultAppContainer, CoroutineScope) -> Library = { _, s -> FakeLibrary(s, seeded = true) },
    ) : this(single(source, scope, positions, downloads, clock), scope, player, clock, settings, account, ai, companion, catalog, library)

    override val account: Account by lazy(account)
    override val ai: AiGateway by lazy(ai)
    private val saving: SavingPlayer
    private val openBook = OpenBook(scope, recordings)
    private val openPlace = OpenPlace(scope)
    override val books: OpenBook get() = openBook
    override val positions: PositionStore get() = openPlace
    override val player: Player
    override val savePoints: SavePoints

    /** Made on first use only, when the person opens the companion; nothing of it runs before. */
    override val companion: ReadingCompanion by lazy { companion(this, scope) }

    override val catalog: Catalog by lazy { catalog(this, scope) }
    override val library: Library by lazy { library(this, scope) }
    override val transcripts: io.github.andrepaim.libretto.transcripts.Transcripts by lazy { transcripts(this, scope) }
    override val speech: io.github.andrepaim.libretto.transcripts.SpeechSetup by lazy { speech(this, scope) }

    override fun inFront() {
        front()
        bookPacks?.refresh(settings)
    }

    override fun downloadPack(id: String, complete: Boolean) {
        bookPacks?.download(id, catalog::recording) { ready ->
            recordings.activate(ready)
            if (complete) library.download(id)
        }
    }

    /** The place the player was first loaded at (P16), once known; for the playback service's resumption. */
    val started = CompletableDeferred<AudioPlace?>()

    /**
     * Where a headset's Play after the process died starts ([SavingPlayer.resumePlace]): through the
     * same rules as the app's Play. Null when nothing is to play. Main thread.
     */
    fun resumePlace(): io.github.andrepaim.libretto.playback.FilePoint? = saving.resumePlace()

    /**
     * What a Play from outside the app (the lock screen, the notification, a headset) does on a
     * player that has the recording ([SavingPlayer.outsidePlay]): through the same rules as the
     * app's Play. Main thread.
     */
    fun outsidePlay(): io.github.andrepaim.libretto.data.PlayDecision = saving.outsidePlay()

    /** The id of the recording the player was last given, once it has it. */
    private val inPlayer = MutableStateFlow<String?>(null)
    override val playerRecording: StateFlow<String?> = inPlayer
    private val containerScope = scope
    private var pending: Job? = null

    /**
     * After the library opened recording [id]: once the player has it, move to the chosen offset of [part]
     * (counted from 1; a part chosen for the recording already open, P32) and play it ([play]: the
     * work page's Play and Resume, through the rules). Given up after [AFTER_OPEN_WAIT_MS], or when
     * another recording is opened meanwhile.
     */
    fun afterOpen(id: String, part: io.github.andrepaim.libretto.library.StartAt.Part?, play: Boolean) {
        pending?.cancel()
        pending = containerScope.launch {
            withTimeoutOrNull(AFTER_OPEN_WAIT_MS) { inPlayer.first { it == id } } ?: return@launch
            if (recordings.open.value != id) return@launch
            if (part != null) saving.jumpTo(part.part - 1, part.ms, play || saving.state.value.isPlaying)
            else if (play) saving.play()
        }
    }

    init {
        saving = SavingPlayer(player, openPlace, openBook, scope, settings, clock)
        this.player = saving
        savePoints = saving
        recordings.beforeSwitch = { saving.beforeSwitch() }
        recordings.stopPlayback = { saving.pause() }
        recordings.onRetitled = { id, book -> openBook.retitled(id, book) }
        // What the rules said as a recording was switched to (P21, P23, P17): the player shows it.
        recordings.onArrived = { _, notice -> saving.announce(notice) }

        scope.launch {
            recordings.loaded.first { it }
            recordings.opened.collectLatest { o -> wire(o, player) }
        }
        // The shelf's "last played", and "finished" when playback reaches the end of the recording.
        // "Last played" is when listening last set the open recording's place.
        scope.launch {
            openPlace.position.collect { p ->
                val set = p?.lastSet?.takeIf { it.by == SetBy.LISTENING } ?: return@collect
                val id = p.recording ?: return@collect
                recordings.played(id, set.at)
            }
        }
        // The recordings on the shelf the catalog no longer lists: their addresses are withheld
        // (docs/formats.md section 15). The build's own recording is described by the build, not
        // the catalog, and is never withheld. Downloads wait for this word ([RecordingLibrary.downloadsOf]);
        // it is asked again whenever another catalog is put in use, even one of the same date and counts.
        // Worked out from the catalog of every recording once it is settled, it is also kept for the
        // download worker, which may run without the app (docs/formats.md section 19).
        recordings.judging = true
        scope.launch {
            val own = recordings.bundledInfo()?.id
            combine(
                recordings.shelf.map { s -> s.map { it.recording.id } }.distinctUntilChanged(),
                this@DefaultAppContainer.catalog.state.map { Triple(it.source, it.generation, it.refresh == io.github.andrepaim.libretto.library.Refresh.Idle) }.distinctUntilChanged(),
                ::Pair,
            ).collectLatest { (ids, catalogNow) ->
                val asked = ids.filter { it != own }
                val settled = catalogNow.first is io.github.andrepaim.libretto.library.CatalogSource.Full && catalogNow.third
                recordings.judge(Listing(ids.toSet(), asked.filter { !this@DefaultAppContainer.catalog.listed(it) }.toSet()), keep = settled)
                // One name for a recording on every screen: the catalog's title once it knows the recording.
                for (id in ids) this@DefaultAppContainer.catalog.recording(id)?.title?.let { recordings.retitle(id, it) }
            }
        }
        scope.launch {
            player.issue.collect { issue ->
                if (issue == PlaybackIssue.RecordingEnded) recordings.opened.value?.id?.let { recordings.setFinished(it, true) }
            }
        }
        // Transcripts are made first where the person listens: the recording the player has, and its part.
        scope.launch { io.github.andrepaim.libretto.transcripts.followPlayer(this@DefaultAppContainer.transcripts, this, inPlayer, saving.state) }
    }

    /** Wires the open recording [o] to the screens and the player, until another is opened. */
    private suspend fun wire(o: OpenRecording?, player: AudiobookPlayer) {
        inPlayer.value = null
        openBook.attach(o, o?.book ?: recordings.openBook.value)
        openPlace.attach(o?.positions)
        if (o == null) {
            // None open (the open one was removed): nothing is left for the lock screen or a headset to play.
            if (!started.complete(null)) player.unload()
            return
        }
        val info = (o.book as? BookState.Ready)?.book
        if (info == null) {
            started.complete(null)
            return
        }
        val installed = (o.book as BookState.Ready).installed
        val downloads = o.downloads
        settings.loaded.first { it }
        o.positions.loaded.first { it }
        // What is on the phone, before the player is given anything: a downloaded book is
        // loaded with its files at once, and no part is taken for one just checked.
        downloads.state.first { it != DownloadState.Checking }
        // Once the book and the stored place are known (P16): nothing plays; the text place
        // follows the audio place if its file is linked; the player waits, paused, at the audio place.
        val first = downloads.onPhone.value
        val rules = openBook.rulesBook.value ?: installed?.rules(first) ?: info.withoutTimings()
        var place = o.positions.position.value
        if (place != null) {
            val (updated, notice) = updatedFor(place, rules)
            val reopened = PositionRules.reopen(updated, rules).position
            if (reopened != place) openPlace.save(reopened)
            notice?.let(saving::announce)
            place = reopened
        }
        val start = place?.audio?.takeIf { it.recording == info.librivoxId && it.file in info.files.indices }
        var linked: Set<Int>? = null
        // Streaming (playback/StreamRule): each part not on the phone streams or waits, as the network and the person allow.
        val given = MutableStateFlow<Recording?>(null)
        if (installed != null) CoroutineScope(currentCoroutineContext()).launch { StreamWiring.downloadWhileStreaming(player.state, given, downloads.state) { openBook.startDownload() } }
        // Before the catalog has said whether it is still listed, only the build's own recording streams.
        val own = recordings.bundledInfo()?.id == o.id
        val withheld = recordings.listing.map { !own && it.withholds(o.id) }.distinctUntilChanged()
        combine(downloads.onPhone, StreamWiring.conditions(downloads), withheld) { onPhone, conditions, unlisted ->
            // A recording no longer listed does not stream: its parts wait for a download that cannot come.
            onPhone to conditions.takeUnless { unlisted }
        }.collect { (onPhone, streaming) ->
            val recording = if (installed != null) Recording.of(installed, onPhone, downloads::pathOf, streaming)
            else Recording.of(
                info.librivoxId, info.title, info.author, info.files, null, locate = { i, _ -> downloads.pathOf(i)?.let(::File) }, streaming = streaming,
                onPhoneSha1 = { i -> onPhone.getOrNull(i)?.sha1 },
            )
            given.value = recording
            // The player and the Continue card say "Streaming" for a part played from its address.
            openBook.streams(recording.files.indices.filter { recording.files[it].source is PartSource.Stream }.toSet())
            val now = installed?.linked(onPhone) ?: emptySet()
            val before = linked
            if (before == null) {
                player.load(recording, start)
                if (player.state.value.speed != settings.defaultSpeed.value) player.setSpeed(settings.defaultSpeed.value)
                started.complete(start)
                inPlayer.value = o.id
            } else {
                player.update(recording)
                if (installed != null && (now - before).isNotEmpty()) saving.partsLinked(now - before, installed.rules(onPhone))
            }
            linked = now
        }
    }

    /**
     * [p] carried into the edition and timing map this build has ([rules]), with the notice to show:
     * P27 when its text place is of another edition; P26 when its text place was set last (a place
     * set by listening follows the audio anyway, by [PositionRules.reopen]). Nothing changes when
     * both are the ones the place was set under.
     */
    private fun updatedFor(p: libretto.core.Position, rules: io.github.andrepaim.libretto.data.RulesBook): Pair<libretto.core.Position, libretto.core.Notice?> {
        val edition = rules.edition ?: return p to null
        val text = p.text ?: return p to null
        if (text.edition != edition.version) {
            val out = PositionRules.editionUpdated(p, rules, clock())
            return out.position to out.notice
        }
        if (p.lastSet?.which == libretto.core.Which.TEXT) return PositionRules.timingMapUpdated(p, rules, clock()).position to null
        return p to null
    }

    companion object {
        const val SETTINGS_FILE = io.github.andrepaim.libretto.data.AppSettings.FILE

        /** The phone's catalog, in the app's files (docs/formats.md section 16). */
        const val CATALOG_DIR = "catalog"

        /** How long Play waits for the player to have the recording just opened. */
        const val AFTER_OPEN_WAIT_MS = 60_000L

        /** A library of the one recording of [source]: the shelf in memory, every place in [positions], the download [downloads]. */
        fun single(source: BookSource, scope: CoroutineScope, positions: PositionStore, downloads: Downloads, clock: () -> Long): RecordingLibrary =
            RecordingLibrary(
                scope = scope,
                shelfStore = InMemoryShelfStore(),
                places = PositionStores { positions },
                packs = PackSource.bundled { source.load() },
                bundled = { source.load() },
                downloadsFor = { _, _ -> downloads },
                clock = clock,
            )

        /** The screens' shelf over the container's [recordings] and [catalog]: the app's ([ShelfLibrary]). */
        val SHELF: (DefaultAppContainer, CoroutineScope) -> Library = { c, s -> ShelfLibrary(s, c.recordings, c.catalog, afterOpen = c::afterOpen) }

        /**
         * The catalog on the phone (catalog/): the one kept in [keeper], opened at once; on the first
         * launch the small bundled catalog is taken in first, then the catalog of every recording
         * the build carries, in the background ([AppCatalog]). Parts stream and download from
         * [archive] (the Internet Archive's download address; a local server in tests). The prepared
         * recordings on this phone: the bundled one and verified downloads.
         */
        fun catalogOnPhone(
            keeper: CatalogKeeper,
            bundled: BundledCatalogs,
            archive: String = libretto.core.catalog.AudioFile.ARCHIVE_DOWNLOAD,
            editions: PackStore? = null,
            report: (String) -> Unit = {},
        ): (DefaultAppContainer, CoroutineScope) -> Catalog = { c, s ->
            val kept = AppCatalog(keeper, bundled, s, report = report)
            kept.start()
            PhoneCatalog(
                kept.catalog, kept.status, s,
                prepared = {
                    editions?.scan()
                    setOfNotNull(c.recordings.bundledInfo()?.id)
                },
                downloaded = editions?.local ?: MutableStateFlow(emptySet()),
                offers = editions?.offers ?: MutableStateFlow(emptyMap()),
                archive = archive,
                bytes = { keeper.dir.listFiles()?.filter { it.isFile }?.sumOf { it.length() } },
                damaged = kept::damaged,
            )
        }

        /** fake/'s made-up catalog with the build's own prepared recording in it: for the tests of the screens. */
        val CATALOG_WITH_BUNDLED: (DefaultAppContainer, CoroutineScope) -> Catalog = { c, s -> FakeCatalog(s, bundled = { c.recordings.bundledInfo() }) }

        fun forApp(context: Context): DefaultAppContainer {
            val app = context.applicationContext
            val library = AppLibrary.get(app)
            val scope = library.scope
            // Made now, so that a transcript left unfinished by a killed app goes on at once.
            val transcripts = io.github.andrepaim.libretto.transcripts.AppTranscripts.get(app)
            val aiSettings by lazy { AiSettingsFile(ChatGptAccount.settingsFile(app)) }
            val chatGpt by lazy { ChatGptAccount.forApp(app, aiSettings) }
            return DefaultAppContainer(
                recordings = library.library,
                scope = scope,
                player = ServicePlayer(app),
                settings = io.github.andrepaim.libretto.data.AppSettings.get(app),
                account = { chatGpt },
                ai = { ChatGptGateway(chatGpt.session, aiSettings) },
                companion = AppCompanion.factory(File(app.filesDir, AppCompanion.DIR), Dispatchers.IO, report = { Log.w("Libretto", it) }),
                catalog = catalogOnPhone(CatalogKeeper(File(app.filesDir, CATALOG_DIR)), AssetCatalogs(app.assets), editions = library.editions, report = { Log.i("Libretto", it) }),
                library = { c, s -> ShelfLibrary(s, c.recordings, c.catalog, freeBytes = { app.filesDir.usableSpace }, afterOpen = c::afterOpen) },
                transcripts = { _, _ -> transcripts.queue },
                speech = { _, _ -> transcripts.work },
                front = { transcripts.appInFront(app) },
                bookPacks = library.bookPacks,
                covers = library.covers,
            )
        }
    }
}
