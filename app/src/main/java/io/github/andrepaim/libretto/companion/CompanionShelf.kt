package io.github.andrepaim.libretto.companion

import io.github.andrepaim.libretto.download.AudioStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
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

    /** Keeps one report at the end of `reports.jsonl`, whichever recording it is about. */
    suspend fun keepReport(line: String): Boolean = reportLock.withLock { reports.keepReport(line) }

    /** The reports are written by a [CompanionFiles] whose folder is [dir] itself; it is never asked for recaps. */
    private val reports by lazy { CompanionFiles(dir, io, scope, report, beforeIo) }
}
