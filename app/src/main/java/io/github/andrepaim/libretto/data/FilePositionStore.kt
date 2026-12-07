package io.github.andrepaim.libretto.data

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import libretto.core.Position
import libretto.core.PositionCodec
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.atomic.AtomicLong

/**
 * The Position kept in one file in app storage, as core's [PositionCodec] encodes it.
 *
 * - Read once, at start, on [io]; until then [loaded] is false and [position] null.
 * - A file that cannot be used (not UTF-8, not JSON, damaged, another version) is refused as a
 *   whole: the app starts with no place, [report] is told once, and the file is moved aside to
 *   `<name>.refused` (replacing an older one) so that the next start does not report it again and
 *   the next save writes a fresh one. Nothing here throws on a bad file. [trouble] says so too,
 *   for Home to say once.
 * - A file that cannot be read (an I/O error), or a refused one that cannot be moved aside, is
 *   never written over: the store stays not [loaded], [trouble] says [PlaceTrouble.UNREADABLE],
 *   and the file is read again, every [retryMs] at first, then less often. Saves made meanwhile
 *   are not written; once the file is read, its place wins over them (it is what the person had).
 * - Written on [io], never on the caller's thread: the bytes go to `<name>.tmp`, are flushed to the
 *   disk, and the temporary file is renamed over the old one in one step, so a kill leaves either
 *   the old Position or the new one, never part of one.
 * - Saves made close together are written in order and the file ends with the last; a save that
 *   finds a newer Position already written does nothing.
 */
class FilePositionStore(
    private val file: File,
    private val io: CoroutineDispatcher,
    scope: CoroutineScope,
    private val report: (String) -> Unit,
    /** Called on the thread that writes, just before it writes; for the tests. */
    private val beforeWrite: () -> Unit = {},
    private val retryMs: Long = 1_000,
) : PositionStore {
    private val _position = MutableStateFlow<Position?>(null)
    override val position: StateFlow<Position?> = _position.asStateFlow()
    private val _loaded = MutableStateFlow(false)
    override val loaded: StateFlow<Boolean> = _loaded.asStateFlow()
    private val _trouble = MutableStateFlow<PlaceTrouble?>(null)
    override val trouble: StateFlow<PlaceTrouble?> = _trouble.asStateFlow()

    override fun dismissTrouble() {
        _trouble.value = null
    }

    private val lock = Mutex()
    private val requested = AtomicLong(0)
    private var written = 0L // under lock

    val refusedFile: File get() = File(file.parentFile, file.name + ".refused")
    private val tmpFile: File get() = File(file.parentFile, file.name + ".tmp")

    /** What reading the file came to when it could not be read, or could not be set aside. */
    private class Unreadable(val message: String?)

    /** What reading the file came to otherwise: the place in it, or none. */
    private class Read(val position: Position?)

    init {
        scope.launch {
            var wait = retryMs
            var told = false
            while (true) {
                when (val r = withContext(io) { read() }) {
                    is Read -> {
                        if (told) {
                            // The place the person had wins over anything saved while it could not be read.
                            lock.withLock {
                                if (written < requested.get()) report("A place saved while the stored one could not be read is dropped; the stored one is kept.")
                                written = requested.get()
                                _position.value = r.position
                            }
                            report("The saved place could be read again.")
                            if (_trouble.value == PlaceTrouble.UNREADABLE) _trouble.value = null
                        } else if (requested.get() == 0L) {
                            _position.value = r.position
                        } // else: a save made while the file was read is newer than what was in it.
                        _loaded.value = true
                        // A save made before the file was read waited for it.
                        if (!told && requested.get() > 0L) withContext(io) { writeLatest() }
                        return@launch
                    }
                    is Unreadable -> {
                        if (!told) {
                            report("The saved place could not be read (${r.message}); it is kept as it is and read again.")
                            _trouble.value = PlaceTrouble.UNREADABLE
                        }
                        told = true
                        delay(wait)
                        wait = (wait * 2).coerceAtMost(MAX_RETRY_MS)
                    }
                }
            }
        }
    }

    override suspend fun save(position: Position) {
        _position.value = position
        val ticket = requested.incrementAndGet()
        withContext(io) {
            lock.withLock {
                // Not read yet (or not readable): never written over; written once it has been read.
                if (!_loaded.value) return@withLock
                if (written >= ticket) return@withLock
                writeLocked()
            }
        }
    }

    private suspend fun writeLatest() = lock.withLock { if (written < requested.get()) writeLocked() }

    /** Writes the newest Position; under [lock]. */
    private fun writeLocked() {
        val upTo = requested.get()
        val latest = _position.value ?: return
        try {
            write(latest)
            written = upTo
        } catch (e: IOException) {
            report("The place could not be saved (${e.message}); it is kept until the app closes.")
            _trouble.value = PlaceTrouble.NOT_SAVED
        }
    }

    /** The stored place ([Read]), or [Unreadable]. */
    private fun read(): Any {
        if (!file.exists()) return Read(null)
        val text = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(file.readBytes())).toString()
        } catch (e: CharacterCodingException) {
            return refuse("it is not UTF-8 text")
        } catch (e: IOException) {
            return Unreadable(e.message)
        }
        return when (val decoded = PositionCodec.decode(text)) {
            is PositionCodec.Decoded.Ok -> Read(decoded.position)
            is PositionCodec.Decoded.Refused -> refuse(decoded.message.removeSuffix("."))
        }
    }

    /** Sets a file that cannot be used aside; one that cannot be moved aside is [Unreadable], and kept as it is. */
    private fun refuse(why: String): Any {
        try {
            Files.move(file.toPath(), refusedFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } catch (e: IOException) {
            return Unreadable("it could not be used: $why; and it could not be moved aside: ${e.message}")
        }
        report("The saved place could not be used: $why. The app starts with no place. It is kept as ${refusedFile.name}.")
        _trouble.value = PlaceTrouble.REFUSED
        return Read(null)
    }

    private fun write(position: Position) {
        beforeWrite()
        val bytes = PositionCodec.encode(position).toByteArray(Charsets.UTF_8)
        file.parentFile?.mkdirs()
        val tmp = tmpFile
        FileOutputStream(tmp).use { out ->
            out.write(bytes)
            out.fd.sync()
        }
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    private companion object {
        /** The longest wait between two reads of a place that could not be read. */
        const val MAX_RETRY_MS = 30_000L
    }
}
