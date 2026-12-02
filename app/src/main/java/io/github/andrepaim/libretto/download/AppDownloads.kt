package io.github.andrepaim.libretto.download

import android.content.Context
import io.github.andrepaim.libretto.data.AssetPackFiles
import io.github.andrepaim.libretto.data.BundledPack
import io.github.andrepaim.libretto.data.PackFiles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import libretto.core.PackReader
import libretto.core.PackResult
import java.io.File

/** The pack and `recording.json` that came with the build (`assets/pack/`), as [AudioDownloads] needs them. */
object BundledRecording {
    fun load(files: PackFiles): RecordingSource {
        val packs = files.list().filter { it.endsWith(BundledPack.SUFFIX) }
        if (packs.isEmpty()) return RecordingSource.Unavailable("This build has no book.")
        val name = packs.singleOrNull() ?: return RecordingSource.Unavailable("This build holds ${packs.size} prepared editions; it should hold one.")
        val text = files.read(name) ?: return RecordingSource.Unavailable("The prepared edition $name could not be opened.")
        // The download does not depend on the review: an unchecked pack's audio is still the recording's.
        val pack = when (val r = PackReader.read(text, allowUnreviewed = true)) {
            is PackResult.Valid -> r.pack
            is PackResult.Refused -> return RecordingSource.Unavailable(
                "The prepared edition cannot be used, so its audio is not downloaded: ${r.problems.joinToString("; ") { it.message }}",
            )
        }
        val listText = files.read(BundledPack.RECORDING)
            ?: return RecordingSource.Unavailable("This build has no list of the recording's audio files (recording.json), so its audio cannot be downloaded.")
        val list = try {
            RecordingList.parse(listText)
        } catch (e: IllegalArgumentException) {
            return RecordingSource.Unavailable("The recording's list of audio files cannot be used: ${e.message}")
        }
        return RecordingSource.Ready(pack, list)
    }
}

/**
 * The app's one [AudioDownloads], shared by the screens and by [DownloadWorker], which WorkManager
 * may start in a fresh process: the audio under `filesDir/audio/<librivoxId>/`, the mobile-data
 * answers in `filesDir/download-answers.properties`, the work handed to WorkManager.
 */
object AppDownloads {
    @Volatile private var instance: AudioDownloads? = null

    fun get(context: Context): AudioDownloads =
        instance ?: synchronized(this) { instance ?: create(context.applicationContext).also { instance = it } }

    private fun create(app: Context): AudioDownloads {
        val version = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull() ?: "unknown"
        return AudioDownloads(
            source = { BundledRecording.load(AssetPackFiles(app.assets)) },
            store = AudioStore(File(app.filesDir, "audio")),
            transfer = FileTransfer(LibrettoHttp.client(version)),
            network = { SystemNetwork.current(app) },
            answers = MobileDataAnswers(File(app.filesDir, "download-answers.properties")),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            background = WorkManagerBackground(app),
        )
    }
}
