package io.github.andrepaim.libretto.speech

import io.github.andrepaim.libretto.download.AudioStore
import io.github.andrepaim.libretto.download.DownloadFailure
import io.github.andrepaim.libretto.download.DownloadTarget
import io.github.andrepaim.libretto.download.FileTransfer
import io.github.andrepaim.libretto.download.TargetFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import libretto.core.Checksums
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Properties
import kotlin.coroutines.coroutineContext

/**
 * The models in app storage: `root/models/NNN-ggml-<id>.bin` (the audio download's layout, since
 * the same [FileTransfer] and [AudioStore] fetch them, with `.part` and `.part.meta` beside an
 * unfinished one), and `root/models/checked.properties`, which remembers each model checked
 * against its SHA-256 by its size and modification time, so the 148 MB file is not read at every
 * start.
 *
 * [address] is the folder the files are fetched from (`<address>ggml-<id>.bin`); the tests give a
 * local server. [transfer] carries the app's HTTP client and its User-Agent.
 *
 * Downloading, taking in and deleting run one at a time; [state] does not wait for them.
 */
class PhoneSpeechModels(
    val root: File,
    private val transfer: FileTransfer,
    private val address: String = SpeechModel.DEFAULT_ADDRESS,
    override val models: List<SpeechModel> = SpeechModel.ALL,
    private val sha256: (File) -> String = { f -> f.inputStream().buffered().use { Checksums.digest(it, Checksums.SHA256).hex } },
    private val usableSpace: (File) -> Long = { it.usableSpace },
) : SpeechModels {
    private val store = AudioStore(root)
    private val target = DownloadTarget(
        FOLDER,
        models.mapIndexed { i, m -> TargetFile(i, m.fileName, address.trimEnd('/') + "/" + m.fileName, m.bytes, sha1 = null) },
    )
    private val lock = Mutex()
    private val checkedFile = File(store.dir(target), CHECKED)

    private fun index(model: SpeechModel): Int {
        val i = models.indexOf(model)
        require(i >= 0) { "unknown speech model ${model.id}" }
        return i
    }

    override fun file(model: SpeechModel): File = store.file(target, index(model))

    override suspend fun state(model: SpeechModel): SpeechModelState = withContext(Dispatchers.IO) {
        val f = file(model)
        if (!f.isFile) {
            val part = store.partial(target, index(model))
            return@withContext if (part.isFile && part.length() > 0) SpeechModelState.Partial(part.length()) else SpeechModelState.Absent
        }
        checkFile(model, f)
    }

    private fun checkFile(model: SpeechModel, f: File): SpeechModelState {
        val size = f.length()
        if (size != model.bytes) return SpeechModelState.Damaged("the file has $size bytes, the model ${model.bytes}")
        val modified = f.lastModified()
        if (checked(model) == Checked(size, modified, model.sha256)) return SpeechModelState.Present(f)
        val actual = try {
            sha256(f)
        } catch (e: IOException) {
            // The file could not be read for its check: a storage failure, not a damaged model (nothing is deleted).
            throw SpeechModelFailure(SpeechModelFailure.Kind.STORAGE, "the model's file could not be read for its check: ${e.message}", e)
        }
        if (actual != model.sha256) return SpeechModelState.Damaged("the file's SHA-256 is $actual, the model's ${model.sha256}")
        remember(model, Checked(size, modified, actual))
        return SpeechModelState.Present(f)
    }

    override suspend fun download(model: SpeechModel, mayGoOn: () -> Boolean, progress: (Long) -> Unit): File = lock.withLock {
        val i = index(model)
        when (val s = state(model)) {
            is SpeechModelState.Present -> return@withLock s.file
            is SpeechModelState.Damaged -> withContext(Dispatchers.IO) { forget(model); file(model).delete() }
            else -> Unit
        }
        val local = try {
            // The retry after a broken connection asks the network rule itself (issue #90).
            transfer.fetch(target, i, store, progress, mayGoOn)
        } catch (e: DownloadFailure) {
            throw failure(e)
        } catch (e: io.github.andrepaim.libretto.download.NetworkWithheld) {
            throw SpeechModelFailure(SpeechModelFailure.Kind.NETWORK, "the network the phone has now may not be used for the model", e)
        }
        withContext(Dispatchers.IO) {
            val f = file(model)
            when (val s = checkFile(model, f)) {
                is SpeechModelState.Present -> s.file
                else -> {
                    store.discard(target, i)
                    throw SpeechModelFailure(SpeechModelFailure.Kind.NOT_THE_MODEL, "the download is not the model ${model.id} (${local.size} bytes): $s")
                }
            }
        }
    }

    override suspend fun takeIn(model: SpeechModel, source: File, progress: (Long) -> Unit): File = lock.withLock {
        val i = index(model)
        withContext(Dispatchers.IO) {
            if (!source.isFile) throw SpeechModelFailure(SpeechModelFailure.Kind.STORAGE, "no file at $source")
            if (source.length() != model.bytes) {
                throw SpeechModelFailure(SpeechModelFailure.Kind.NOT_THE_MODEL, "$source has ${source.length()} bytes, the model ${model.id} ${model.bytes}")
            }
            try {
                store.prepare(target)
            } catch (e: IOException) {
                throw SpeechModelFailure(SpeechModelFailure.Kind.STORAGE, "the models' folder cannot be written", e)
            }
            val dir = store.dir(target)
            if (usableSpace(dir) < model.bytes + SPACE_MARGIN) {
                throw SpeechModelFailure(SpeechModelFailure.Kind.NO_SPACE, "no space for ${model.bytes} bytes")
            }
            val temp = File(dir, model.fileName + ".take")
            val sink = Checksums.Sink(Checksums.SHA256)
            try {
                source.inputStream().use { input ->
                    FileOutputStream(temp).use { out ->
                        val buffer = ByteArray(256 * 1024)
                        var copied = 0L
                        while (true) {
                            coroutineContext.ensureActive()
                            val n = input.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                            sink.update(buffer, 0, n)
                            copied += n
                            progress(copied)
                        }
                        out.flush()
                        out.fd.sync()
                    }
                }
                val digest = sink.finish()
                if (digest.size != model.bytes || digest.hex != model.sha256) {
                    throw SpeechModelFailure(SpeechModelFailure.Kind.NOT_THE_MODEL, "$source is not the model ${model.id}: SHA-256 ${digest.hex}")
                }
                val f = file(model)
                Files.move(temp.toPath(), f.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                store.partial(target, i).delete()
                store.partialMeta(target, i).delete()
                remember(model, Checked(f.length(), f.lastModified(), digest.hex))
                f
            } catch (e: IOException) {
                throw SpeechModelFailure(SpeechModelFailure.Kind.STORAGE, "the model could not be copied: ${e.message}", e)
            } finally {
                temp.delete()
            }
        }
    }

    override suspend fun delete(model: SpeechModel) = lock.withLock {
        withContext(Dispatchers.IO) {
            forget(model)
            store.discard(target, index(model))
            File(store.dir(target), model.fileName + ".take").delete()
            Unit
        }
    }

    private data class Checked(val size: Long, val modified: Long, val sha256: String)

    @Synchronized
    private fun loadChecked(): Properties = Properties().also { p ->
        if (checkedFile.isFile) runCatching { checkedFile.inputStream().use { p.load(it) } }
    }

    @Synchronized
    private fun checked(model: SpeechModel): Checked? {
        val parts = loadChecked().getProperty(model.id)?.split(' ') ?: return null
        if (parts.size != 3) return null
        return Checked(parts[0].toLongOrNull() ?: return null, parts[1].toLongOrNull() ?: return null, parts[2])
    }

    @Synchronized
    private fun remember(model: SpeechModel, c: Checked) = runCatching {
        val p = loadChecked()
        p[model.id] = "${c.size} ${c.modified} ${c.sha256}"
        save(p)
    }

    @Synchronized
    private fun forget(model: SpeechModel) {
        val p = loadChecked()
        if (p.remove(model.id) != null) runCatching { save(p) }
    }

    private fun save(p: Properties) {
        checkedFile.parentFile?.mkdirs()
        val tmp = File(checkedFile.path + ".tmp")
        tmp.outputStream().use { p.store(it, null) }
        Files.move(tmp.toPath(), checkedFile.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    private fun failure(e: DownloadFailure): SpeechModelFailure = when (e) {
        is DownloadFailure.Network -> SpeechModelFailure(SpeechModelFailure.Kind.NETWORK, e.message ?: "network", e)
        is DownloadFailure.ArchiveBusy -> SpeechModelFailure(SpeechModelFailure.Kind.BUSY, e.message ?: "busy", e)
        is DownloadFailure.Unavailable -> SpeechModelFailure(SpeechModelFailure.Kind.UNAVAILABLE, "HTTP ${e.code}", e)
        is DownloadFailure.NotTheAudio -> SpeechModelFailure(SpeechModelFailure.Kind.NOT_THE_MODEL, "the download is not the model: ${e.fit}", e)
        is DownloadFailure.Storage -> SpeechModelFailure(
            if (e.noSpace) SpeechModelFailure.Kind.NO_SPACE else SpeechModelFailure.Kind.STORAGE, e.message ?: "storage", e,
        )
    }

    companion object {
        /**
         * The app's models: in `files/speech/models/`, fetched with the app's HTTP client ([http],
         * from `LibrettoHttp.client(versionName)`, whose User-Agent names the app and its version only).
         */
        fun inApp(filesDir: File, http: okhttp3.OkHttpClient, address: String = SpeechModel.DEFAULT_ADDRESS): PhoneSpeechModels =
            PhoneSpeechModels(File(filesDir, ROOT), FileTransfer(http), address)

        /** The folder under the app's `files/` that holds everything of speech. */
        const val ROOT = "speech"

        /** The folder under [root] that holds the models. */
        const val FOLDER = "models"
        const val CHECKED = "checked.properties"

        /** Free space kept beyond a model taken in, as the download keeps. */
        private const val SPACE_MARGIN = 8_000_000L
    }
}
