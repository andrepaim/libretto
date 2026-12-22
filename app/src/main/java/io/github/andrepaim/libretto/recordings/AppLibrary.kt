package io.github.andrepaim.libretto.recordings

import io.github.andrepaim.libretto.covers.ArchiveCovers
import io.github.andrepaim.libretto.covers.CoverArt
import io.github.andrepaim.libretto.data.BookPacks
import io.github.andrepaim.libretto.data.PackStore
import io.github.andrepaim.libretto.data.githubAssets
import android.content.Context
import android.util.Log
import io.github.andrepaim.libretto.data.AppBook
import io.github.andrepaim.libretto.data.BookState
import io.github.andrepaim.libretto.download.AudioDownloads
import io.github.andrepaim.libretto.download.AudioStore
import io.github.andrepaim.libretto.download.DownloadQueue
import io.github.andrepaim.libretto.download.FileTransfer
import io.github.andrepaim.libretto.download.LibrettoHttp
import io.github.andrepaim.libretto.download.MobileDataAnswers
import io.github.andrepaim.libretto.download.SystemNetwork
import io.github.andrepaim.libretto.download.WorkManagerBackground
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.launch
import java.io.File

/**
 * The process's one library, shared by the screens' container and by the download worker, which
 * WorkManager may start in a fresh process. In the app's `files/`:
 *
 * - `library/shelf.json`: the shelf ([FileShelfStore]); before it is first read, alpha 2's files
 *   are moved into place ([Alpha2Migration]);
 * - `places/<librivox id>.json`: each recording's place ([FilePositionStores]);
 * - `audio/<librivox id>/`: each recording's audio ([AudioStore]), as alpha 2 kept it;
 * - `download-answers.properties`: the mobile-data answer per recording, as alpha 2 kept it;
 * - `download-queue.txt`: the recordings queued for download ([DownloadQueue]), run by WorkManager;
 * - `download-listing.txt`: what the catalog last said of the shelf's recordings, for a worker
 *   started without the app ([FileListingStore]).
 */
class AppLibrary private constructor(app: Context) {
    /** The process's main-thread scope: the library and the container run in it. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val work = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val files: File = app.filesDir
    private val report: (String) -> Unit = { Log.w("Libretto", it) }
    private val book = AppBook.source(app)
    val store = AudioStore(File(files, "audio"), report = report)
    private val version = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull() ?: "unknown"

    /** This build, for the listing kept for the worker: another build may carry another catalog. */
    private val build = runCatching {
        val info = app.packageManager.getPackageInfo(app.packageName, 0)
        "${androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(info)} ${info.versionName} ${info.lastUpdateTime}"
    }.getOrNull() ?: "unknown"
    private val client = LibrettoHttp.client(version)
    private val transfer = FileTransfer(client)
    private val settings = io.github.andrepaim.libretto.data.AppSettings.get(app)
    val editions = PackStore(File(files, "editions"), book, githubAssets(client, allowBook = {
        settings.loaded.value && (!settings.wifiOnly.value || SystemNetwork.current(app)?.let { it.wifi && !it.blocked && !it.metered } == true)
    }))
    val bookPacks = BookPacks(editions, scope)
    private val answers = MobileDataAnswers(File(files, "download-answers.properties"))
    private val network = { SystemNetwork.current(app) }

    /** One network callback for every recording's download, not one each. */
    private val networkChanges = SystemNetwork.changes(app).shareIn(work, SharingStarted.WhileSubscribed(5_000), replay = 1)
    val covers: CoverArt = ArchiveCovers(app, client, settings, networkChanges, work)

    lateinit var library: RecordingLibrary
        private set

    val queue = DownloadQueue(File(files, "download-queue.txt"), work, network, WorkManagerBackground(app)) { id ->
        library.downloadsOf(id) as? AudioDownloads
    }

    init {
        val shelf = FileShelfStore(File(files, "library/shelf.json"), Dispatchers.IO, scope, report, before = {
            val moved = Alpha2Migration.run(files, (book.load() as? BookState.Ready)?.book?.librivoxId)
            if (moved.files.isNotEmpty()) Log.i("Libretto", "Alpha 2's ${moved.files.joinToString()} now belong to recording ${moved.recording}.")
        })
        library = RecordingLibrary(
            scope = scope,
            shelfStore = shelf,
            places = FilePositionStores(File(files, "places"), Dispatchers.IO, scope, report),
            packs = PackSource.bundled { book.load() },
            bundled = { book.load() },
            downloaded = editions::load,
            downloadsFor = { id, source ->
                AudioDownloads(source, store, transfer, network, answers, work, queue.backgroundFor(id), networkChanges, settings)
            },
            storedListing = FileListingStore(File(files, FileListingStore.FILE), build, report),
        )
        // Recordings left queued until the catalog's word was known go on once the app has it.
        scope.launch { library.listing.collect { if (it.judged.isNotEmpty()) queue.kick() } }
    }

    companion object {
        @Volatile private var instance: AppLibrary? = null

        fun get(context: Context): AppLibrary =
            instance ?: synchronized(this) { instance ?: AppLibrary(context.applicationContext).also { instance = it } }
    }
}
