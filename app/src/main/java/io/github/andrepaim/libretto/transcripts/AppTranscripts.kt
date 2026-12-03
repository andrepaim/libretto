package io.github.andrepaim.libretto.transcripts

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.ContextCompat
import io.github.andrepaim.libretto.data.AppSettings
import io.github.andrepaim.libretto.data.Settings
import io.github.andrepaim.libretto.download.LibrettoHttp
import io.github.andrepaim.libretto.download.SystemNetwork
import io.github.andrepaim.libretto.recordings.AppLibrary
import io.github.andrepaim.libretto.recordings.RecordingLibrary
import io.github.andrepaim.libretto.speech.PhoneSpeechModels
import io.github.andrepaim.libretto.speech.Recogniser
import io.github.andrepaim.libretto.speech.Recognisers
import io.github.andrepaim.libretto.speech.SpeechModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.File

/**
 * The process's one transcript queue and the work that runs it, shared by the screens' container
 * and by [TranscriptService], which Android may start in a fresh process. Beside the library
 * ([AppLibrary]): the queue reads its audio. In the app's `files/`:
 *
 * - `transcripts/`: the transcripts and their queue (docs/formats.md section 17);
 * - `speech/models/`: the speech models ([PhoneSpeechModels]).
 *
 * The queue is read back when this is made, so a transcript left unfinished by a killed app goes
 * on as soon as the app (or the service) next starts.
 */
class AppTranscripts(
    app: Context,
    filesDir: File,
    library: RecordingLibrary,
    settings: Settings,
    /** Where the models are downloaded from; a local server in tests. */
    modelAddress: String = SpeechModel.DEFAULT_ADDRESS,
    recogniser: Recogniser = Recognisers.phone(),
    starter: ServiceStarter = TranscriptService.starter(app),
) {
    /** Not the main thread: the recogniser's callbacks and the store's bookkeeping run here. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val report: (String) -> Unit = { Log.w(TAG, it) }
    private val version = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull() ?: "unknown"

    val models = PhoneSpeechModels.inApp(filesDir, LibrettoHttp.client(version), modelAddress)

    val work = TranscriptWork(
        scope, models, settings,
        network = { SystemNetwork.current(app) },
        networkChanges = SystemNetwork.changes(app),
        service = starter,
        transcriptsDir = File(filesDir, TranscriptQueue.DIR),
        titleOf = { id -> library.shelf.value.firstOrNull { it.recording.id == id }?.recording?.title },
        report = report,
    )

    val queue = TranscriptQueue.forApp(filesDir, library, SpeechPartRecogniser(recogniser), work.gate, scope, work, report)

    init {
        work.attach(queue)
    }

    /** The app came to the front: Android's time limit starts again, and its notice goes. */
    fun appInFront(context: Context) {
        context.getSystemService(NotificationManager::class.java)?.cancel(TranscriptService.LIMIT_NOTIFICATION)
        work.appInFront()
    }

    companion object {
        const val TAG = "LibrettoTranscripts"

        @Volatile private var instance: AppTranscripts? = null

        /** The process's one, made on first use over the app's library and settings. */
        fun get(context: Context): AppTranscripts = instance ?: synchronized(this) {
            instance ?: run {
                val app = context.applicationContext
                AppTranscripts(app, app.filesDir, AppLibrary.get(app).library, AppSettings.get(app))
            }.also { instance = it }
        }

        /** For a device test: the process's one is [made] (over the test's own folders and server). */
        fun install(made: AppTranscripts) = synchronized(this) { instance = made }

        /** Starts the service from [context], as Android allows: false when it refused. */
        internal fun startService(context: Context): Boolean = try {
            ContextCompat.startForegroundService(context, Intent(context, TranscriptService::class.java))
            true
        } catch (e: IllegalStateException) {
            // ForegroundServiceStartNotAllowedException (Android 12+, in the background) is one.
            Log.i(TAG, "The transcript service may not start now: ${e.javaClass.simpleName}")
            false
        } catch (e: SecurityException) {
            Log.w(TAG, "The transcript service may not start: ${e.message}")
            false
        }
    }
}
