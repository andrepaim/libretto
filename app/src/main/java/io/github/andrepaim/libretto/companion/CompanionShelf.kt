package io.github.andrepaim.libretto.companion

import io.github.andrepaim.libretto.download.AudioStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * The companion's files for every recording, in [dir]: `<librivox id>/recaps.json` and
 * `<librivox id>/conversation.json` ([CompanionFiles], one per recording, made on first use), and
 * `reports.jsonl`, one for the installation. Nothing is read until a recording's files are asked for.
 */
class CompanionShelf(
    private val dir: File,
    private val io: CoroutineDispatcher,
    private val scope: CoroutineScope,
    private val report: (String) -> Unit,
    private val beforeIo: () -> Unit = {},
) {
    private val files = ConcurrentHashMap<String, CompanionFiles>()
    private val reportLock = Mutex()

    /** Recording [id]'s files. */
    fun of(id: String): CompanionFiles = files.getOrPut(id) {
        CompanionFiles(File(dir, AudioStore.safe(id)), io, scope, report, beforeIo, reportsFile = File(dir, CompanionFiles.REPORTS))
    }

    /** The recordings that have companion files on the phone, or have been asked for in this process. */
    suspend fun recordings(): List<String> = withContext(io) {
        val stored = dir.listFiles()?.filter { it.isDirectory }?.map { it.name } ?: emptyList()
        (stored + files.keys).distinct()
    }

    private val dueFile get() = File(dir, OWNERS_DUE)

    /**
     * Marks on the disk that every conversation must be checked for its owner before anything of
     * it is shown or sent (a sign-in is beginning): `owners.due`, an empty file (docs/formats.md
     * section 14). False, reported, when it could not be written.
     */
    suspend fun markOwnersDue(): Boolean = withContext(io) {
        beforeIo()
        try {
            if (!dir.isDirectory && !dir.mkdirs()) throw IOException("$dir cannot be made")
            FileOutputStream(dueFile).use { it.fd.sync() }
            true
        } catch (e: IOException) {
            report("The companion could not mark its conversations to be checked (${e.message}).")
            false
        }
    }

    /** Whether a check of every conversation's owner is due ([markOwnersDue]). */
    suspend fun ownersDue(): Boolean = withContext(io) { beforeIo(); dueFile.exists() }

    /** The check is done: the mark goes. */
    suspend fun clearOwnersDue() {
        withContext(io) {
            beforeIo()
            if (dueFile.exists() && !dueFile.delete()) report("The companion could not delete ${dueFile.name}.")
        }
    }

    /** Keeps one report at the end of `reports.jsonl`, whichever recording it is about. */
    suspend fun keepReport(line: String): Boolean = reportLock.withLock { reports.keepReport(line) }

    /** The reports are written by a [CompanionFiles] whose folder is [dir] itself; it is never asked for recaps. */
    private val reports by lazy { CompanionFiles(dir, io, scope, report, beforeIo) }

    companion object {
        /** Present while a check of every conversation's owner is due. */
        const val OWNERS_DUE = "owners.due"
    }
}
