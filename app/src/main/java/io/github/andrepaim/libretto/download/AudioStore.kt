package io.github.andrepaim.libretto.download

import libretto.core.Checksums
import libretto.core.FileFit
import libretto.core.Fit
import libretto.core.LocalFile
import libretto.core.Pack
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** One file of the recording as the phone has it. */
sealed interface OnPhone {
    data object Absent : OnPhone

    /** An unfinished download of [bytes] bytes, kept to resume. Never played, never linked. */
    data class Partial(val bytes: Long) : OnPhone

    /**
     * A finished file: [local] is what its bytes are, [fit] what they are to the pack. Only a
     * verified file is ever given its final name, so a [fit] other than `Linked` means the file
     * changed on the phone after it was verified.
     */
    data class Present(val local: LocalFile, val fit: FileFit) : OnPhone
}

/**
 * The recording's audio in app-private storage: `root/<librivoxId>/`, one file per part named
 * `NNN-<name>`, with `.part` and `.part.meta` beside a file still downloading, and [RECORD]
 * remembering each finished file's checksum, size and modification time, so that a 15 MB file is
 * not read again at every start. A file whose size or time differs from the record is read again.
 *
 * Not safe for two writers at once; [AudioDownloads] runs one download at a time.
 */
class AudioStore(
    val root: File,
    private val hash: (File) -> Checksums.Digest = { f -> f.inputStream().buffered().use { Checksums.digest(it) } },
) {
    private data class Record(val sha1: String, val size: Long, val modified: Long)

    fun dir(pack: Pack): File = File(root, safe(pack.recording.librivoxId))

    /** The name a part is stored under: its index first, so two parts never share a name. */
    fun fileName(index: Int, name: String): String = index.toString().padStart(3, '0') + "-" + safe(name)

    fun file(pack: Pack, index: Int): File = File(dir(pack), fileName(index, pack.recording.files[index].name))
    fun partial(pack: Pack, index: Int): File = File(dir(pack), fileName(index, pack.recording.files[index].name) + ".part")
    fun partialMeta(pack: Pack, index: Int): File = File(dir(pack), fileName(index, pack.recording.files[index].name) + ".part.meta")
    fun recordFile(pack: Pack): File = File(dir(pack), RECORD)

    /** Makes the folder; throws [IOException] when it cannot be made or written. */
    fun prepare(pack: Pack) {
        val dir = dir(pack)
        dir.mkdirs()
        if (!dir.isDirectory || !dir.canWrite()) throw IOException("the folder for the audio cannot be written")
    }

    /** Each file of the pack, in order, as it is on the phone. Reads only files the record does not vouch for. */
    @Synchronized
    fun inventory(pack: Pack): List<OnPhone> {
        val records = load(pack)
        var changed = false
        val out = pack.recording.files.indices.map { i ->
            val f = file(pack, i)
            val part = partial(pack, i)
            when {
                f.isFile -> {
                    val name = f.name
                    val known = records[name]?.takeIf { it.size == f.length() && it.modified == f.lastModified() }
                    val local = if (known != null) {
                        LocalFile(known.sha1, known.size)
                    } else {
                        LocalFile.of(hash(f)).also {
                            records[name] = Record(it.sha1, it.size, f.lastModified())
                            changed = true
                        }
                    }
                    OnPhone.Present(local, Fit.file(pack, i, local))
                }
                part.isFile -> OnPhone.Partial(part.length())
                else -> OnPhone.Absent
            }
        }
        if (changed) runCatching { save(pack, records) }
        return out
    }

    /** The facts `Fit.recording` needs: each file's checksum and size, null where there is no finished file. */
    fun facts(pack: Pack): List<LocalFile?> = inventory(pack).map { (it as? OnPhone.Present)?.local }

    /** Called once [file] holds the verified bytes [local]. */
    @Synchronized
    fun remember(pack: Pack, index: Int, local: LocalFile) {
        val f = file(pack, index)
        val records = load(pack)
        records[f.name] = Record(local.sha1, local.size, f.lastModified())
        save(pack, records)
    }

    /** Deletes one part: the finished file, a partial, and what was remembered of it. */
    @Synchronized
    fun discard(pack: Pack, index: Int) {
        val f = file(pack, index)
        f.delete()
        partial(pack, index).delete()
        partialMeta(pack, index).delete()
        val records = load(pack)
        if (records.remove(f.name) != null) runCatching { save(pack, records) }
    }

    /** Deletes the book's audio: every file, partial and record of this recording. */
    @Synchronized
    fun deleteAll(pack: Pack) {
        dir(pack).deleteRecursively()
    }

    /** Moves a verified partial to its final name in one step. */
    fun promote(pack: Pack, index: Int) {
        Files.move(partial(pack, index).toPath(), file(pack, index).toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    private fun load(pack: Pack): MutableMap<String, Record> {
        val f = recordFile(pack)
        val out = HashMap<String, Record>()
        if (!f.isFile) return out
        runCatching {
            f.forEachLine { line ->
                val p = line.split('\t')
                if (p.size == 4) {
                    val size = p[2].toLongOrNull()
                    val modified = p[3].toLongOrNull()
                    if (size != null && modified != null && SHA1.matches(p[1])) out[p[0]] = Record(p[1], size, modified)
                }
            }
        }
        return out
    }

    private fun save(pack: Pack, records: Map<String, Record>) {
        val f = recordFile(pack)
        val tmp = File(f.parentFile, "$RECORD.tmp")
        tmp.writeText(records.entries.sortedBy { it.key }.joinToString("") { (name, r) -> "$name\t${r.sha1}\t${r.size}\t${r.modified}\n" })
        Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    companion object {
        const val RECORD = "verified.tsv"
        private val SHA1 = Regex("[0-9a-f]{40}")

        /** Letters, digits, '.', '_' and '-' only, never a leading dot: a name cannot leave the folder. */
        fun safe(name: String): String {
            val cleaned = name.map { c -> if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '.' || c == '_' || c == '-') c else '_' }
                .joinToString("").trimStart('.').take(120)
            return cleaned.ifEmpty { "audio" }
        }
    }
}
