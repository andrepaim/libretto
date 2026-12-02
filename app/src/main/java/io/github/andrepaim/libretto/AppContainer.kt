package io.github.andrepaim.libretto

import android.content.Context
import android.util.Log
import io.github.andrepaim.libretto.ai.Account
import io.github.andrepaim.libretto.ai.AiGateway
import io.github.andrepaim.libretto.ai.AiSettingsFile
import io.github.andrepaim.libretto.ai.ChatGptAccount
import io.github.andrepaim.libretto.ai.ChatGptGateway
import io.github.andrepaim.libretto.companion.AppCompanion
import io.github.andrepaim.libretto.companion.CompanionPlace
import io.github.andrepaim.libretto.companion.ReadingCompanion
import io.github.andrepaim.libretto.data.AppBook
import io.github.andrepaim.libretto.data.BookRepository
import io.github.andrepaim.libretto.data.BookSource
import io.github.andrepaim.libretto.data.BookState
import io.github.andrepaim.libretto.data.BundledBookRepository
import io.github.andrepaim.libretto.data.DownloadState
import io.github.andrepaim.libretto.data.Downloads
import io.github.andrepaim.libretto.data.FilePositionStore
import io.github.andrepaim.libretto.data.FileSettings
import io.github.andrepaim.libretto.data.Player
import io.github.andrepaim.libretto.data.PositionStore
import io.github.andrepaim.libretto.data.SavePoints
import io.github.andrepaim.libretto.data.SavingPlayer
import io.github.andrepaim.libretto.data.Settings
import io.github.andrepaim.libretto.download.AppDownloads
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
import io.github.andrepaim.libretto.playback.AudiobookPlayer
import io.github.andrepaim.libretto.playback.Recording
import io.github.andrepaim.libretto.playback.ServicePlayer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import libretto.core.AudioPlace
import libretto.core.PositionRules
import java.io.File

/**
 * What the screens are fed by. One per process, made by [LibrettoApplication] on first use (by the
 * activity, or by the playback service when Android starts it for a media button); a test may set
 * its own before either starts.
 */
interface AppContainer {
    val books: BookRepository
    /** The player the screens use: Play and Resume through the rules; every save point stored by one path. */
    val player: Player
    val positions: PositionStore
    /** Asks the player for a save point; the activity calls it when the app goes to the background. */
    val savePoints: SavePoints
    /** The person's ChatGPT account (ai/). Made on first use; listening and reading never wait for it. */
    val account: Account
    /** Requests to the AI on that account (ai/). Made on first use. */
    val ai: AiGateway
    /** The person's settings: the reader's text sheet, and the skipping of notices. */
    val settings: Settings

    /** The AI companion; made the first time it is asked for, when the person opens it. */
    val companion: ReadingCompanion

    /** The catalog on the phone (library/): the made-up one of fake/ until the real catalog takes its place. */
    val catalog: Catalog

    /** The person's shelf (library/): the made-up one of fake/ until the app's library takes its place. */
    val library: Library
}

/**
 * The app's wiring. [source] gives the installed book (read once per process); [downloads] the
 * audio on the phone; [player] plays it. The container gives the player a [Recording] built from
 * the installed book and what the downloader has verified, and a new one whenever that changes (a
 * part checked, the audio deleted), so a part becomes playable and linked without a restart.
 *
 * In the app ([forApp]) these are the real ones: core's reader through [AppBook], the
 * [AppDownloads] download and the [ServicePlayer]; the defaults are the stand-ins of fake/.
 */
class DefaultAppContainer(
    source: BookSource,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    override val positions: PositionStore = InMemoryPositionStore(),
    player: AudiobookPlayer = FakePlayer(),
    downloads: Downloads = SimulatedDownloads(scope),
    @Suppress("UNUSED_PARAMETER") io: CoroutineDispatcher = Dispatchers.IO,
    clock: () -> Long = System::currentTimeMillis,
    override val settings: Settings = InMemorySettings(),
    account: () -> Account = { FakeAccount() },
    ai: () -> AiGateway = { FakeGateway() },
    /**
     * Makes the companion, the first time it is asked for, over this container and its scope: the
     * stand-in of fake/ by default (it sends nothing anywhere), [AppCompanion] in the app.
     */
    companion: (AppContainer, CoroutineScope) -> ReadingCompanion = { c, s -> CompanionPlace.standIn(c.books, c.positions, s) },
    /** The catalog and the shelf the screens of Phase 4 are built against: fake/'s made-up ones until they are joined. */
    catalog: (CoroutineScope) -> Catalog = { FakeCatalog(it) },
    library: (CoroutineScope) -> Library = { FakeLibrary(it, seeded = true) },
) : AppContainer {
    override val account: Account by lazy(account)
    override val ai: AiGateway by lazy(ai)
    private val saving: SavingPlayer
    override val books: BundledBookRepository = BundledBookRepository(source, downloads, scope, stopPlayback = { this.player.pause() })
    override val player: Player
    override val savePoints: SavePoints

    /** Made on first use only, when the person opens the companion; nothing of it runs before. */
    override val companion: ReadingCompanion by lazy { companion(this, scope) }

    override val catalog: Catalog by lazy { catalog(scope) }
    override val library: Library by lazy { library(scope) }

    /** The place the player was first loaded at (P16), once known; for the playback service's resumption. */
    val started = CompletableDeferred<AudioPlace?>()

    init {
        saving = SavingPlayer(player, positions, books, scope, settings, clock)
        this.player = saving
        savePoints = saving

        scope.launch {
            val ready = books.book.filterIsInstance<BookState.Ready>().first()
            positions.loaded.first { it }
            // What is on the phone, before the player is given anything: a downloaded book is
            // loaded with its files at once, and no part is taken for one just checked.
            downloads.state.first { it != DownloadState.Checking }
            val installed = ready.installed
            val info = ready.book
            // Once the book and the stored place are known (P16): nothing plays; the text place
            // follows the audio place if its file is linked; the player waits, paused, at the audio place.
            val first = downloads.onPhone.value
            val rules = installed?.rules(first) ?: info.withoutTimings()
            var place = positions.position.value
            if (place != null) {
                val reopened = PositionRules.reopen(place, rules).position
                if (reopened != place) positions.save(reopened)
                place = reopened
            }
            val start = place?.audio?.takeIf { it.recording == info.librivoxId && it.file in info.files.indices }
            var linked: Set<Int>? = null
            downloads.onPhone.collect { onPhone ->
                val recording = if (installed != null) Recording.of(installed, onPhone, downloads::pathOf)
                else Recording.of(info.librivoxId, info.title, info.author, info.files, null, locate = { i, _ -> downloads.pathOf(i)?.let(::File) })
                val now = installed?.linked(onPhone) ?: emptySet()
                val before = linked
                if (before == null) {
                    player.load(recording, start)
                    started.complete(start)
                } else {
                    player.update(recording)
                    if (installed != null && (now - before).isNotEmpty()) saving.partsLinked(now - before, installed.rules(onPhone))
                }
                linked = now
            }
        }
    }

    companion object {
        const val POSITION_FILE = "position.json"
        const val SETTINGS_FILE = "settings.properties"

        fun forApp(context: Context): DefaultAppContainer {
            val app = context.applicationContext
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            val positions = FilePositionStore(File(app.filesDir, POSITION_FILE), Dispatchers.IO, scope, report = { Log.w("Libretto", it) })
            val aiSettings by lazy { AiSettingsFile(ChatGptAccount.settingsFile(app)) }
            val chatGpt by lazy { ChatGptAccount.forApp(app, aiSettings) }
            return DefaultAppContainer(
                source = AppBook.source(app),
                scope = scope,
                positions = positions,
                player = ServicePlayer(app),
                downloads = AppDownloads.get(app),
                settings = FileSettings(File(app.filesDir, SETTINGS_FILE), Dispatchers.IO, scope),
                account = { chatGpt },
                ai = { ChatGptGateway(chatGpt.session, aiSettings) },
                companion = AppCompanion.factory(File(app.filesDir, AppCompanion.DIR), Dispatchers.IO, report = { Log.w("Libretto", it) }),
            )
        }
    }
}
