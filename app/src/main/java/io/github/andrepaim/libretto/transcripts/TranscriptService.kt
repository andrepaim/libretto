// After DistillPod's app/src/main/java/dev/distillpod/android/work/TranscriptionService.kt
// (GPL-3.0-only; read at DistillPod's main, after commit 8b204f715d3d175b49089420c0f31e17b79effee):
// a plain foreground service of type mediaProcessing on Android 15 and later and dataSync before,
// started by the work, a partial wake lock while it serves, a stop that a newer start overtakes
// (stopSelfResult), a refused foreground start leaving the queued work kept, and Android 15's
// time limit (onTimeout) ending the session at a checkpoint. New here: the decisions live in
// TranscriptWork, the type is dataSync while the speech model downloads, and Cancel in place of Pause.
package io.github.andrepaim.libretto.transcripts

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import io.github.andrepaim.libretto.MainActivity
import io.github.andrepaim.libretto.R
import io.github.andrepaim.libretto.ui.Format
import io.github.andrepaim.libretto.ui.transcript.StatusWords
import io.github.andrepaim.libretto.ui.transcript.TranscriptStatus
import io.github.andrepaim.libretto.ui.transcript.Words
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

/**
 * Runs [TranscriptWork.serve] in a foreground service, with a notification naming the book and
 * the percent made (or the speech model's download) and a Cancel action, and stops itself when
 * the work returns: the queue empty, or waiting for audio, a model, Wi-Fi, room or "Try again".
 *
 * **Its type.** `mediaProcessing` on Android 15 and later: time-consuming work on media files,
 * which recognising audio is, with its own daily allowance apart from the audio download's
 * `dataSync` (WorkManager's). Before Android 15 there is no such type and it is `dataSync`. While
 * the speech model downloads it is `dataSync` on every version: that part is a transfer.
 *
 * **At the limit.** On Android 15 each of these types may run six hours in 24 hours while the app
 * is in the background. When the time is up Android calls [onTimeout]: the work is cancelled at
 * once (what the windows delivered is kept, so at most the window under way is heard again), a
 * notification says the transcript goes on when Libretto is opened, and the service stops within
 * Android's few seconds, so it does not crash. Opening the app resets Android's count and the work
 * goes on from the last window ([AppTranscripts.appInFront]).
 *
 * **After a kill or a restart** nothing is started by Android itself (`START_NOT_STICKY`; Android
 * 15 forbids these types from a boot receiver): the queue is kept on the phone and goes on the
 * next time the app, or the service for another reason, starts.
 */
/**
 * The service's loop, apart from Android, on the thread that delivers its starts: runs [serve],
 * then stops the service with the id of the last start delivered ([lastStart]; [stop] is
 * `stopSelfResult`).
 *
 * - A start delivered while a pass ran found this loop running and launched none: it is served by
 *   one more pass here. Stopping with its id instead would end the service with that start never
 *   served, and the work would wait for a service that never comes (issue #89).
 * - A start Android accepted but has not delivered yet makes [stop] return false; its delivery
 *   then finds this loop ended and launches another. Serving again here would keep this thread
 *   from ever delivering it (issue #76).
 */
internal suspend fun serveUntilStopped(serve: suspend () -> Unit, lastStart: () -> Int, stop: (Int) -> Boolean) {
    while (true) {
        val seen = lastStart()
        serve()
        if (lastStart() != seen) continue
        stop(seen)
        return
    }
}

/**
 * The service's foreground type as the work's phase changes, apart from Android: which type was
 * [granted], and what to do at each update of the notification ([next]).
 *
 * When Android refuses a change of type (on Android 15, a type whose six hours in a day are used
 * up), the service stays in the foreground under the type it has and the work goes on (Android
 * does not stop it); the change is not asked again at every update, only after another type was
 * granted, and the refusal is logged once ([refused]). The notification still shows the phase
 * (issue #95).
 */
internal class ForegroundTypes(private val sdk: Int) {
    enum class Step {
        /** Ask Android for the phase's type (startForeground), with the phase's notification. */
        PROMOTE,

        /** Only update the notification. */
        NOTIFY,
    }

    /** [log]: the first refusal of that type since a grant. [stayInForeground]: the service has a type already, and goes on under it. */
    data class Refusal(val log: Boolean, val stayInForeground: Boolean)

    /** The type Android granted last; 0 before any. */
    var granted = 0
        private set
    private var refused = 0

    /** At an update for [phase]: promote when its type is neither the one granted nor one refused since. */
    fun next(phase: WorkPhase): Step {
        val t = TranscriptService.typeFor(phase, sdk)
        return if (t != granted && t != refused) Step.PROMOTE else Step.NOTIFY
    }

    fun granted(type: Int) {
        granted = type
        refused = 0
    }

    fun refused(type: Int): Refusal {
        val first = refused != type
        refused = type
        return Refusal(log = first, stayInForeground = granted != 0)
    }
}

class TranscriptService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var loop: Job? = null
    private var lastStart = 0
    private val types = ForegroundTypes(Build.VERSION.SDK_INT)
    private var wakeLock: PowerManager.WakeLock? = null
    private val transcripts get() = AppTranscripts.get(applicationContext)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStart = startId
        val work = transcripts.work
        // Android requires the service to be in the foreground soon after each start.
        if (!foreground(work.phase.value)) {
            stopSelf(startId)
            work.served()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_CANCEL) work.cancelRunning()
        if (loop?.isActive != true) loop = scope.launch { serve(work) }
        return START_NOT_STICKY
    }

    private suspend fun serve(work: TranscriptWork) {
        val lock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Libretto:Transcripts").apply {
            setReferenceCounted(false)
            acquire(SESSION_LIMIT_MS)
        }
        wakeLock = lock
        val notifier = scope.launch {
            work.phase.collectLatest { phase ->
                // The type follows the work: a transfer while the model downloads, processing otherwise
                // (a change Android refused is not asked again at every update: issue #95).
                when (types.next(phase)) {
                    ForegroundTypes.Step.PROMOTE -> foreground(phase)
                    ForegroundTypes.Step.NOTIFY -> notify(phase)
                }
                delay(1_000) // at most one update a second
            }
        }
        try {
            // On TranscriptWork's own threads: this one stays free for Android's calls.
            serveUntilStopped({ work.serve() }, { lastStart }, ::stopSelfResult)
        } finally {
            notifier.cancel()
            if (lock.isHeld) lock.release()
        }
    }

    /**
     * Puts the service in the foreground for [phase]: false when Android refused and it is not in
     * the foreground at all. Refused a change of type, it stays under the type it has, and the
     * notification shows [phase] all the same (issue #95).
     */
    private fun foreground(phase: WorkPhase): Boolean {
        val t = typeFor(phase)
        return try {
            // The platform's own overload: older AndroidX Core leaves out the API 35 mediaProcessing bit.
            startForeground(NOTIFICATION, notification(phase), t)
            types.granted(t)
            true
        } catch (e: RuntimeException) {
            val refusal = types.refused(t)
            if (refusal.log) Log.w(AppTranscripts.TAG, "The transcript service could not be put in the foreground as type $t (${e.javaClass.simpleName}: ${e.message})")
            if (refusal.stayInForeground) notify(phase)
            refusal.stayInForeground
        }
    }

    private fun notify(phase: WorkPhase) {
        getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION, notification(phase))
    }

    /** Android 15's time limit for the service's type: stop at the last window kept, within Android's few seconds. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(AppTranscripts.TAG, "Android's time limit for the transcript service ($fgsType) was reached.")
        val work = transcripts.work
        work.timedOut()
        loop?.cancel()
        getSystemService(NotificationManager::class.java)?.notify(LIMIT_NOTIFICATION, limitNotification())
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        wakeLock?.let { if (it.isHeld) it.release() }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    private fun channel() {
        getSystemService(NotificationManager::class.java)?.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.transcript_channel), NotificationManager.IMPORTANCE_LOW).apply {
                description = getString(R.string.transcript_channel_description)
            },
        )
    }

    private fun openApp(): PendingIntent =
        PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    private fun notification(phase: WorkPhase): Notification {
        channel()
        val cancel = PendingIntent.getForegroundService(
            this, 1, Intent(this, TranscriptService::class.java).setAction(ACTION_CANCEL), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val b = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_popup_sync)
            .setContentIntent(openApp())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, getString(R.string.transcript_cancel), cancel)
        when (phase) {
            is WorkPhase.Recognising -> {
                // The part being made and how far it is; from the first part ready, that it can be read (no other notification, no sound).
                val words = Words { id, args -> getString(id, *args) }
                val p = phase.progress ?: TranscriptProgress(phase.recording, percent = phase.percent)
                val text = StatusWords.notification(p, words)
                b.setContentTitle(phase.title ?: getString(R.string.transcript_notification_title))
                b.setContentText(text)
                StatusWords.notificationMore(p, words)?.let { more -> b.setStyle(NotificationCompat.BigTextStyle().bigText(text + "\n" + more)) }
                val running = p.whole as? WholeState.Running
                val percent = running?.let { p.parts.getOrNull(it.part) }?.let(TranscriptStatus::percentOf) ?: phase.percent
                b.setProgress(100, percent, false)
            }
            is WorkPhase.Model -> {
                b.setContentTitle(getString(R.string.transcript_notification_model))
                b.setContentText(getString(R.string.transcript_model_progress_bytes, Format.megabytes(phase.bytes), Format.megabytes(phase.model.bytes)))
                b.setProgress(1000, (phase.bytes * 1000 / phase.model.bytes.coerceAtLeast(1)).toInt(), false)
            }
            WorkPhase.Idle -> {
                b.setContentTitle(getString(R.string.transcript_notification_title))
                b.setContentText(getString(R.string.transcript_notification_preparing))
                b.setProgress(0, 0, true)
            }
        }
        return b.build()
    }

    private fun limitNotification(): Notification {
        channel()
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_popup_sync)
            .setContentTitle(getString(R.string.transcript_limit_title))
            .setContentText(getString(R.string.transcript_limit_body))
            .setStyle(NotificationCompat.BigTextStyle().bigText(getString(R.string.transcript_limit_body)))
            .setContentIntent(openApp())
            .setAutoCancel(true)
            .build()
    }

    companion object {
        const val CHANNEL = "transcripts"
        const val NOTIFICATION = 4201
        const val LIMIT_NOTIFICATION = 4202
        const val ACTION_CANCEL = "io.github.andrepaim.libretto.transcripts.CANCEL"

        /** As long as Android lets one session run (Android 15's limit); the wake lock never outlives it. */
        private val SESSION_LIMIT_MS = TimeUnit.HOURS.toMillis(6)

        /** The service's type for [phase] on this Android (the API 35 constant is used on 35 and later only). */
        @android.annotation.SuppressLint("InlinedApi")
        fun typeFor(phase: WorkPhase, sdk: Int = Build.VERSION.SDK_INT): Int = when {
            phase is WorkPhase.Model -> ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            sdk >= 35 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
            else -> ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        }

        fun starter(context: Context): ServiceStarter {
            val app = context.applicationContext
            return ServiceStarter { AppTranscripts.startService(app) }
        }
    }
}
