package io.github.andrepaim.libretto.data

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Properties

/** The person's settings that outlive the process. */
interface Settings {
    /** "Skip checked LibriVox notices" (position-rules.md P20; confirm 15: on by default). */
    val skipNotices: StateFlow<Boolean>
    fun setSkipNotices(on: Boolean)
}

/**
 * The settings in a small properties file in app storage, read once at start on [io] (until then
 * the defaults hold) and written on [io] at each change, through a temporary file renamed over the
 * old one. A file that cannot be read gives the defaults.
 */
class FileSettings(private val file: File, private val io: CoroutineDispatcher, private val scope: CoroutineScope) : Settings {
    private val _skipNotices = MutableStateFlow(true)
    override val skipNotices: StateFlow<Boolean> = _skipNotices.asStateFlow()
    @Volatile private var changed = false

    init {
        scope.launch {
            val stored = withContext(io) { read() }
            if (!changed) stored?.let { _skipNotices.value = it }
        }
    }

    override fun setSkipNotices(on: Boolean) {
        changed = true
        _skipNotices.value = on
        scope.launch { withContext(io) { write() } }
    }

    private fun read(): Boolean? {
        if (!file.isFile) return null
        val p = Properties()
        return try {
            file.inputStream().use { p.load(it) }
            p.getProperty(SKIP_NOTICES)?.trim()?.toBooleanStrictOrNull()
        } catch (_: IOException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    @Synchronized
    private fun write() {
        val p = Properties()
        p[SKIP_NOTICES] = _skipNotices.value.toString()
        try {
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".tmp")
            tmp.outputStream().use { p.store(it, null) }
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: IOException) {
            // Kept in memory until the app closes; the next change tries again.
        }
    }

    private companion object {
        const val SKIP_NOTICES = "skipNotices"
    }
}
