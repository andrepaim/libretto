// Running a user-started download in the background follows DistillPod's
// app/src/main/java/dev/distillpod/android/work/AppJobs.kt at commit
// 8b204f715d3d175b49089420c0f31e17b79effee (GPL-3.0-only): unique WorkManager work with a network
// constraint, a CoroutineWorker that promotes itself to a dataSync foreground service with an
// ongoing, low-importance notification and a Pause action (WorkManager's cancel intent), a refused
// foreground start tolerated, and a retry after a network failure for the first three attempts.
package io.github.andrepaim.libretto.download

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.github.andrepaim.libretto.MainActivity
import io.github.andrepaim.libretto.R
import io.github.andrepaim.libretto.data.DownloadState
import io.github.andrepaim.libretto.ui.Format
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

/** Hands the download to WorkManager, which runs [DownloadWorker] when the network allows, also after a restart. */
class WorkManagerBackground(private val context: Context) : Background {
    override fun schedule(unmeteredOnly: Boolean) {
        val request = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setConstraints(
                Constraints.Builder().setRequiredNetworkType(if (unmeteredOnly) NetworkType.UNMETERED else NetworkType.CONNECTED).build(),
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .addTag(WORK)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(WORK, ExistingWorkPolicy.KEEP, request)
    }

    override fun cancel() {
        WorkManager.getInstance(context).cancelUniqueWork(WORK)
    }

    /** Enqueued, blocked or running: WorkManager keeps it across restarts and runs it when the network allows. */
    override val pending: Flow<Boolean>
        get() = WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(WORK).map { infos -> infos.any { !it.state.isFinished } }

    companion object {
        const val WORK = "libretto-audio-download"
    }
}

/**
 * Downloads the book's audio as WorkManager work, in a foreground service of type dataSync so that
 * it goes on with the app in the background, with the notification Android requires. When Android
 * refuses the foreground start (an app in the background, Android 12+), it runs as ordinary work;
 * if the process ends, WorkManager runs it again and the download continues from its partial file.
 */
class DownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val downloads = AppDownloads.get(applicationContext)
        promote(downloads.state.value)
        val outcome = coroutineScope {
            val notifier = launch {
                downloads.state.collect { state ->
                    if (state is DownloadState.Downloading) {
                        promote(state)
                        delay(1_000) // at most one notification update a second
                    }
                }
            }
            try {
                downloads.run()
            } finally {
                notifier.cancel()
            }
        }
        return when (outcome) {
            RunOutcome.DONE -> Result.success()
            RunOutcome.RETRY -> if (runAttemptCount < 3) Result.retry() else Result.failure()
            RunOutcome.FAILED -> Result.failure()
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = foregroundInfo(AppDownloads.get(applicationContext).state.value)

    private suspend fun promote(state: DownloadState) {
        try {
            setForeground(foregroundInfo(state))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // ForegroundServiceStartNotAllowedException and the like: go on as ordinary work.
            Log.i(TAG, "The download runs without its foreground service: ${e.javaClass.simpleName}")
        }
    }

    private fun foregroundInfo(state: DownloadState): ForegroundInfo {
        val context = applicationContext
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.download_channel), NotificationManager.IMPORTANCE_LOW).apply {
                description = context.getString(R.string.download_channel_description)
            },
        )
        val open = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(context.getString(R.string.download_notification_title))
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, context.getString(R.string.download_pause), WorkManager.getInstance(context).createCancelPendingIntent(id))
        if (state is DownloadState.Downloading && state.bytesTotal > 0) {
            val part = (state.filesDone + 1).coerceAtMost(state.fileCount)
            builder.setContentText(
                context.getString(
                    R.string.download_notification_progress, part, state.fileCount,
                    Format.megabytes(state.bytesDone), Format.megabytes(state.bytesTotal),
                ),
            )
            builder.setProgress(1000, (state.bytesDone * 1000 / state.bytesTotal).toInt(), false)
        } else {
            builder.setContentText(context.getString(R.string.download_notification_waiting))
            builder.setProgress(0, 0, true)
        }
        return ForegroundInfo(NOTIFICATION_ID, builder.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    private companion object {
        const val TAG = "LibrettoDownload"
        const val CHANNEL = "downloads"
        const val NOTIFICATION_ID = 4101
    }
}
