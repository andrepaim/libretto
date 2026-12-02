package io.github.andrepaim.libretto.download

import android.content.Context
import io.github.andrepaim.libretto.data.AppBook
import io.github.andrepaim.libretto.data.BookState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.File

/**
 * The app's one [AudioDownloads], shared by the screens and by [DownloadWorker], which WorkManager
 * may start in a fresh process: the audio under `filesDir/audio/<librivoxId>/`, the mobile-data
 * answers in `filesDir/download-answers.properties`, the work handed to WorkManager. Its pack and
 * file list are the installed book's ([AppBook]): the bundled files are read and validated once per
 * process, the same way for the screens and for the worker.
 */
object AppDownloads {
    @Volatile private var instance: AudioDownloads? = null

    fun get(context: Context): AudioDownloads =
        instance ?: synchronized(this) { instance ?: create(context.applicationContext).also { instance = it } }

    private fun create(app: Context): AudioDownloads {
        val version = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull() ?: "unknown"
        val book = AppBook.source(app)
        return AudioDownloads(
            source = { RecordingSource.of((book.load() as? BookState.Ready)?.installed) },
            store = AudioStore(File(app.filesDir, "audio")),
            transfer = FileTransfer(LibrettoHttp.client(version)),
            network = { SystemNetwork.current(app) },
            answers = MobileDataAnswers(File(app.filesDir, "download-answers.properties")),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            background = WorkManagerBackground(app),
            networkChanges = SystemNetwork.changes(app),
        )
    }
}
