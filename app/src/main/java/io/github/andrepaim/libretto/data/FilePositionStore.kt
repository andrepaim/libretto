package io.github.andrepaim.libretto.data

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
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

    init {
        scope.launch {
            val stored = withContext(io) { read() }
            // A save made while the file was read is newer than what was in it.
            if (requested.get() == 0L) _position.value = stored
            _loaded.value = true
        }
    }

    override suspend fun save(position: Position) {
        _position.value = position
        val ticket = requested.incrementAndGet()
        withContext(io) {
            lock.withLock {
                if (written >= ticket) return@withLock
                val upTo = requested.get()
                val latest = _position.value ?: return@withLock
                try {
                    write(latest)
                    written = upTo
                } catch (e: IOException) {
                    report("The place could not be saved (${e.message}); it is kept until the app closes.")
                    _trouble.value = PlaceTrouble.NOT_SAVED
                }
            }
        }
    }

    private fun read(): Position? {
        if (!file.exists()) return null
        val text = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(file.readBytes())).toString()
        } catch (e: CharacterCodingException) {
            return refuse("it is not UTF-8 text")
        } catch (e: IOException) {
            report("The saved place could not be read (${e.message}); the app starts with no place.")
            _trouble.value = PlaceTrouble.UNREADABLE
            return null
        }
        return when (val decoded = PositionCodec.decode(text)) {
            is PositionCodec.Decoded.Ok -> decoded.position
            is PositionCodec.Decoded.Refused -> refuse(decoded.message.removeSuffix("."))
        }
    }

    private fun refuse(why: String): Position? {
        val kept = try {
            Files.move(file.toPath(), refusedFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
            " It is kept as ${refusedFile.name}."
        } catch (e: IOException) {
            ""
        }
        report("The saved place could not be used: $why. The app starts with no place.$kept")
        _trouble.value = PlaceTrouble.REFUSED
        return null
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
}
