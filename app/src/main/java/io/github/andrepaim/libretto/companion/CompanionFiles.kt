package io.github.andrepaim.libretto.companion

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import libretto.core.companion.ConversationJson
import libretto.core.companion.InMemoryConversationStore
import libretto.core.companion.InMemoryRecapStore
import libretto.core.companion.RecapsJson
import libretto.core.companion.Turn
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.atomic.AtomicReference

/**
 * One recording's companion files in the app's storage, in [dir] (docs/formats.md section 14):
 * `recaps.json` and `conversation.json` in core's forms; and [reportsFile], the reports kept on
 * the phone (sent nowhere), one file for the installation ([CompanionShelf]).
 *
 * - Nothing is read or written until [stores] is first called; then both files are read on [io].
 * - A file that cannot be used (not UTF-8, not JSON, damaged, another version or kind) or cannot
 *   be read (an I/O error, twice) is empty: [report] is told, and the file is moved aside to
 *   `<name>.refused` so the next change writes a fresh one and never writes over it. When it
 *   cannot even be moved, nothing is written to it until the app closes. Nothing here throws for
 *   a bad file.
 * - Every change is written on [io], as FilePositionStore writes the place: to `<name>.tmp`,
 *   flushed to the disk, then renamed over the old file in one step, so a kill leaves the old
 *   file or the new one. Changes close together end with the last.
 */
class CompanionFiles(
    private val dir: File,
    private val io: CoroutineDispatcher,
    private val scope: CoroutineScope,
    private val report: (String) -> Unit,
    /** Called on the thread that reads or writes, just before; for the tests. */
    private val beforeIo: () -> Unit = {},
    private val reportsFile: File = File(dir, REPORTS),
) {
    /** The stores the driver uses, filled from the files; [turns] follows the conversation for the screens. */
    class Stores(val recaps: InMemoryRecapStore, val conversation: InMemoryConversationStore, val turns: StateFlow<List<Turn>>)

    private val loadLock = Mutex()
    @Volatile private var loaded: Stores? = null
    private val reportLock = Mutex()

    private val recapsSlot = Slot(File(dir, RECAPS))
    private val conversationSlot = Slot(File(dir, CONVERSATION))

    suspend fun stores(): Stores = loaded ?: loadLock.withLock {
        loaded ?: withContext(io) { load() }.also { loaded = it }
    }

    private fun load(): Stores {
        beforeIo()
        val recaps = read(File(dir, RECAPS), recapsSlot, "recaps", emptyList()) { text ->
            when (val d = RecapsJson.decode(text)) {
                is RecapsJson.Decoded.Ok -> d.recaps
                is RecapsJson.Decoded.Refused -> throw Refused(d.message)
            }
        }
        // A sign-out that could not finish forgetting the conversation: it is forgotten now, never read.
        val talk = if (File(dir, FORGET).exists()) ConversationJson.Decoded.Ok(emptyList()).also { eraseConversation() } else read(File(dir, CONVERSATION), conversationSlot, "conversation", ConversationJson.Decoded.Ok(emptyList())) { text ->
            when (val d = ConversationJson.decode(text)) {
                is ConversationJson.Decoded.Ok -> d
                is ConversationJson.Decoded.Refused -> throw Refused(d.message)
            }
        }
        val flow = MutableStateFlow(talk.turns)
        lateinit var conversation: InMemoryConversationStore
        // Called under the store's lock: the owner read here goes with these turns.
        conversation = InMemoryConversationStore(talk.turns, talk.owner) { all ->
            flow.value = all
            val owner = conversation.owner
            conversationSlot.offer { ConversationJson.encode(all, owner) }
        }
        return Stores(InMemoryRecapStore(recaps) { all -> recapsSlot.offer { RecapsJson.encode(all) } }, conversation, flow.asStateFlow())
    }

    private class Refused(message: String) : Exception(message)

    /**
     * [file] decoded, or [empty] when there is none or it cannot be used. A file that cannot be
     * read (an I/O error, twice) is set aside as a damaged one is, so the next change cannot write
     * over it; if even that fails, [slot] keeps the changes in memory only.
     */
    private fun <T> read(file: File, slot: Slot, what: String, empty: T, decode: (String) -> T): T {
        if (!file.exists()) return empty
        val bytes = try {
            file.readBytes()
        } catch (e: IOException) {
            try {
                file.readBytes()
            } catch (again: IOException) {
                refuse(file, slot, what, "it could not be read (${again.message})")
                return empty
            }
        }
        return try {
            val text = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString()
            decode(text)
        } catch (e: CharacterCodingException) {
            refuse(file, slot, what, "it is not UTF-8 text"); empty
        } catch (e: Refused) {
            refuse(file, slot, what, e.message.orEmpty().removeSuffix(".")); empty
        } catch (e: RuntimeException) {
            refuse(file, slot, what, "it could not be decoded (${e.javaClass.simpleName})"); empty
        }
    }

    /** [file] cannot be used: set aside, or, when it cannot even be moved, never written over ([slot] frozen). */
    private fun refuse(file: File, slot: Slot, what: String, why: String) {
        if (!setAside(file, what, why)) slot.freeze()
    }

    /** Moves [file] aside to `<name>.refused`; false when it could not be moved. */
    private fun setAside(file: File, what: String, why: String): Boolean {
        val aside = File(file.parentFile, file.name + ".refused")
        val moved = try {
            Files.move(file.toPath(), aside.toPath(), StandardCopyOption.REPLACE_EXISTING)
            true
        } catch (e: IOException) {
            false
        }
        val kept = if (moved) " It is kept as ${aside.name}." else ""
        report("The stored $what could not be used: $why. The companion starts without it.$kept")
        return moved
    }

    /**
     * Keeps one report, a line of JSON, at the end of `reports.jsonl`: the whole file is written
     * again atomically. False when it could not be kept.
     */
    suspend fun keepReport(line: String): Boolean {
        require('\n' !in line) { "a report is one line" }
        return reportLock.withLock {
            withContext(io) {
                beforeIo()
                try {
                    val file = reportsFile
                    val before = if (file.exists()) file.readText(Charsets.UTF_8).let { if (it.isEmpty() || it.endsWith("\n")) it else it + "\n" } else ""
                    writeAtomically(file, before + line + "\n")
                    true
                } catch (e: IOException) {
                    report("A report could not be kept (${e.message}).")
                    false
                }
            }
        }
    }

    private fun writeAtomically(file: File, text: String) {
        val parent = file.parentFile!!
        if (!parent.isDirectory && !parent.mkdirs()) throw IOException("$parent cannot be made")
        val tmp = File(parent, file.name + ".tmp")
        FileOutputStream(tmp).use { out ->
            out.write(text.toByteArray(Charsets.UTF_8))
            out.fd.sync()
        }
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    /**
     * Forgets the conversation for good (sign-out): `conversation.forget` is written first, then
     * the conversation is emptied, with no owner, and its files (`conversation.json`, its `.tmp`
     * and its `.refused` copy) are deleted; the mark goes last. Whatever fails on the way, the mark
     * stays and the next start forgets the conversation again before reading it, so it is never
     * offered back. False when something could not be deleted (it is reported).
     */
    suspend fun forgetConversation(): Boolean {
        val marked = withContext(io) {
            beforeIo()
            try {
                writeAtomically(File(dir, FORGET), "")
                true
            } catch (e: IOException) {
                report("The companion could not mark the conversation to be forgotten (${e.message}).")
                false
            }
        }
        stores().conversation.claim(null)
        conversationSlot.flush()
        val erased = withContext(io) { beforeIo(); eraseConversation() }
        // No file is left to keep from being written over: later turns are written again.
        if (erased) conversationSlot.thaw()
        return marked && erased
    }

    /** Deletes the conversation's files, then the mark to forget it; false (reported) when one could not be deleted. Call on [io]. */
    private fun eraseConversation(): Boolean {
        val left = listOf(CONVERSATION, "$CONVERSATION.tmp", "$CONVERSATION.refused").map { File(dir, it) }
            .filter { f -> f.exists() && !(if (f.isDirectory) f.deleteRecursively() else f.delete()) }
        if (left.isNotEmpty()) {
            report("The companion could not delete ${left.joinToString { it.name }}; it will try again at the next start.")
            return false
        }
        val mark = File(dir, FORGET)
        if (mark.exists() && !mark.delete()) {
            report("The companion could not delete ${mark.name}.")
            return false
        }
        return true
    }

    /** Waits until every change made so far is written (or could not be). */
    suspend fun flush() {
        recapsSlot.flush()
        conversationSlot.flush()
    }

    /** One file written from the latest of its changes: each change asks for a write, and a write takes the latest. */
    private inner class Slot(private val file: File) {
        private val latest = AtomicReference<(() -> String)?>(null)
        private val lock = Mutex()

        /** Writes asked for and not yet done. */
        private val pending = MutableStateFlow(0)

        /** The file could be neither read nor set aside: nothing is written over it; changes are kept until the app closes. */
        @Volatile private var frozen = false

        fun freeze() {
            frozen = true
            report("The companion's ${file.name} is left as it is; changes to it are kept until the app closes.")
        }

        fun thaw() {
            frozen = false
        }

        suspend fun flush() {
            pending.first { it == 0 }
        }

        fun offer(encode: () -> String) {
            if (frozen) return
            latest.set(encode)
            pending.update { it + 1 }
            scope.launch(io) {
                lock.withLock {
                    val next = latest.getAndSet(null) ?: return@withLock
                    beforeIo()
                    try {
                        writeAtomically(file, next())
                    } catch (e: IOException) {
                        report("The companion's ${file.name} could not be saved (${e.message}); it is kept until the app closes.")
                    }
                }
            }.invokeOnCompletion { pending.update { it - 1 } }
        }
    }

    companion object {
        const val RECAPS = "recaps.json"
        const val CONVERSATION = "conversation.json"
        const val REPORTS = "reports.jsonl"

        /** Present while a sign-out's forgetting of the conversation is not finished (docs/formats.md section 14). */
        const val FORGET = "conversation.forget"
    }
}
