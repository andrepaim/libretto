package io.github.andrepaim.libretto.download

import libretto.core.Checksums
import libretto.core.FileFit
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
 * Each recording's audio in app-private storage: `root/<librivoxId>/`, one file per part named
 * `NNN-<name>`, with `.part` and `.part.meta` beside a file still downloading, and [RECORD]
 * remembering each finished file's checksum, size and modification time, so that a 15 MB file is
 * not read again at every start. A file whose size or time differs from the record is read again.
 *
 * A finished file is checked against its [DownloadTarget] ([TargetFile.check]): the pack's size and
 * checksum for a prepared recording, what the catalog knows for an audio-only one, and, where the
 * catalog knows no checksum, the one recorded when the file was downloaded. The layout is the
 * same as alpha 2's, so the audio it downloaded is found where it is.
 *
 * A finished file that cannot be read (an I/O error while its checksum is made) counts as not on
 * the phone: it is neither played nor linked, it is kept as it is, and [report] is told.
 *
 * Not safe for two writers at once; [AudioDownloads] runs one download at a time.
 */
class AudioStore(
    val root: File,
    private val hash: (File) -> Checksums.Digest = { f -> f.inputStream().buffered().use { Checksums.digest(it) } },
    private val report: (String) -> Unit = {},
) {
    private data class Record(val sha1: String, val size: Long, val modified: Long)

    fun dir(recording: String): File = File(root, safe(recording))
    fun dir(target: DownloadTarget): File = dir(target.recording)
    fun dir(pack: Pack): File = dir(pack.recording.librivoxId)

    /** The name a part is stored under: its index first, so two parts never share a name. */
    fun fileName(index: Int, name: String): String = index.toString().padStart(3, '0') + "-" + safe(name)

    fun file(t: DownloadTarget, index: Int): File = File(dir(t), fileName(index, t.files[index].name))
    fun partial(t: DownloadTarget, index: Int): File = File(dir(t), fileName(index, t.files[index].name) + ".part")
    fun partialMeta(t: DownloadTarget, index: Int): File = File(dir(t), fileName(index, t.files[index].name) + ".part.meta")
    fun recordFile(t: DownloadTarget): File = File(dir(t), RECORD)

    fun file(pack: Pack, index: Int): File = file(DownloadTarget.layout(pack), index)
    fun partial(pack: Pack, index: Int): File = partial(DownloadTarget.layout(pack), index)
    fun partialMeta(pack: Pack, index: Int): File = partialMeta(DownloadTarget.layout(pack), index)

    /** Makes the folder; throws [IOException] when it cannot be made or written. */
    fun prepare(t: DownloadTarget) {
        val dir = dir(t)
        dir.mkdirs()
        if (!dir.isDirectory || !dir.canWrite()) throw IOException("the folder for the audio cannot be written")
    }

    /** Each file of the recording, in order, as it is on the phone. Reads only files the record does not vouch for. */
    @Synchronized
    fun inventory(t: DownloadTarget): List<OnPhone> {
        val records = load(t)
        var changed = false
        val out = t.files.indices.map { i ->
            val f = file(t, i)
            val part = partial(t, i)
            when {
                f.isFile -> {
                    val name = f.name
                    val before = records[name]
                    val known = before?.takeIf { it.size == f.length() && it.modified == f.lastModified() }
                    val local = known?.let { LocalFile(it.sha1, it.size) } ?: try {
                        LocalFile.of(hash(f))
                    } catch (e: IOException) {
                        // Never a crash (this runs at every start, for every recording on the shelf).
                        report("Part ${i + 1} of recording ${t.recording} (${f.name}) could not be read (${e.message}); it counts as not on the phone.")
                        return@map OnPhone.Absent
                    }
                    // Without a checksum from elsewhere, the one recorded at download is the reference.
                    val fit = t.files[i].check(local, recorded = before?.sha1)
                    if (known == null && (fit.linked || t.files[i].sha1 != null)) {
                        records[name] = Record(local.sha1, local.size, f.lastModified())
                        changed = true
                    }
                    OnPhone.Present(local, fit)
                }
                part.isFile -> OnPhone.Partial(part.length())
                else -> OnPhone.Absent
            }
        }
        if (changed) runCatching { save(t, records) }
        return out
    }

    // A prepared recording's files, by its pack alone (the tests', and the layout of alpha 2).
    fun inventory(pack: Pack): List<OnPhone> = inventory(DownloadTarget.layout(pack))
    fun facts(pack: Pack): List<LocalFile?> = facts(DownloadTarget.layout(pack))
    fun remember(pack: Pack, index: Int, local: LocalFile) = remember(DownloadTarget.layout(pack), index, local)
    fun recordFile(pack: Pack): File = recordFile(DownloadTarget.layout(pack))
    fun deleteAll(pack: Pack) = deleteAll(DownloadTarget.layout(pack))

    /** The facts `Fit.recording` needs: each file's checksum and size, null where there is no finished file. */
    fun facts(t: DownloadTarget): List<LocalFile?> = inventory(t).map { (it as? OnPhone.Present)?.local }

    /** The checksum recorded for part [index] when it was downloaded, or null. */
    @Synchronized
    fun recorded(t: DownloadTarget, index: Int): String? = load(t)[file(t, index).name]?.sha1

    /** Called once [file] holds the verified bytes [local]. */
    @Synchronized
    fun remember(t: DownloadTarget, index: Int, local: LocalFile) {
        val f = file(t, index)
        val records = load(t)
        records[f.name] = Record(local.sha1, local.size, f.lastModified())
        save(t, records)
    }

    /** Deletes one part: the finished file, a partial, and what was remembered of it. */
    @Synchronized
    fun discard(t: DownloadTarget, index: Int) {
        val f = file(t, index)
        f.delete()
        partial(t, index).delete()
        partialMeta(t, index).delete()
        val records = load(t)
        if (records.remove(f.name) != null) runCatching { save(t, records) }
    }

    /** Deletes the unfinished downloads of the recording (Cancel); finished files stay. */
    @Synchronized
    fun discardPartials(t: DownloadTarget) {
        for (i in t.files.indices) {
            partial(t, i).delete()
            partialMeta(t, i).delete()
        }
    }

    /** Deletes the recording's audio: every file, partial and record of it. */
    @Synchronized
    fun deleteAll(t: DownloadTarget) {
        dir(t).deleteRecursively()
    }

    /** The bytes the recording's folder holds on the phone: finished files and partials. No hashing. */
    fun bytesOf(recording: String): Long = audioBytes(dir(recording))

    /** The bytes every recording's audio holds on the phone. */
    fun totalBytes(): Long = root.listFiles()?.filter { it.isDirectory }?.sumOf(::audioBytes) ?: 0

    private fun audioBytes(dir: File): Long =
        dir.listFiles()?.filter { it.isFile && it.name != RECORD && !it.name.endsWith(".tmp") && !it.name.endsWith(".meta") }?.sumOf { it.length() } ?: 0

    /** Moves a verified partial to its final name in one step. */
    fun promote(t: DownloadTarget, index: Int) {
        Files.move(partial(t, index).toPath(), file(t, index).toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    private fun load(t: DownloadTarget): MutableMap<String, Record> {
        val f = recordFile(t)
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

    private fun save(t: DownloadTarget, records: Map<String, Record>) {
        val f = recordFile(t)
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
