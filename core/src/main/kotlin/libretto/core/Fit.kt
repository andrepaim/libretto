package libretto.core

/** What the phone knows of one downloaded audio file: the SHA-1 of its bytes and their number. */
data class LocalFile(val sha1: String, val size: Long) {
    companion object {
        fun of(d: Checksums.Digest) = LocalFile(d.hex, d.size)
    }
}

/** Whether one downloaded file is the file the pack's timings were made from. */
sealed class FileFit {
    open val linked: Boolean get() = false

    /** Identity established: the file's checksum is the pack's. The file is a linked file. */
    object Linked : FileFit() {
        override val linked get() = true
        override fun toString() = "Linked"
    }

    data class SizeDiffers(val expected: Long, val found: Long) : FileFit()
    data class ChecksumDiffers(val expected: String, val found: String) : FileFit()

    /** The pack has no such file. */
    object NotInPack : FileFit() {
        override fun toString() = "NotInPack"
    }
}

data class PackFit(
    val verdict: Verdict,
    val reasons: List<Reason>,
    /** Files whose identity is established: the linked files. */
    val linked: Set<Int>,
    /** Downloaded files whose bytes are not the pack's: they play as audio only (P23). */
    val changed: List<Int>,
    val files: List<FileFit?>,
) {
    enum class Verdict {
        /** Every downloaded file is the pack's. */
        FITS,

        /** Some downloaded files are not; the pack is kept for the others (P23). */
        PARTLY,

        /** The pack is not for this audio and must be refused. */
        DOES_NOT_FIT,
    }

    enum class Reason { OTHER_RECORDING, FILE_COUNT, NO_FILE_MATCHES }
}

/**
 * Fitting a prepared edition to the audio on the phone. Only downloaded files can be linked
 * (position-rules.md, "Identity established": whether a stream can ever qualify is still open).
 * The size is compared first because it is known before the bytes are read; identity is the
 * checksum.
 */
object Fit {
    fun file(pack: Pack, index: Int, local: LocalFile): FileFit {
        val f = pack.recording.files.getOrNull(index) ?: return FileFit.NotInPack
        if (local.size != f.size) return FileFit.SizeDiffers(f.size, local.size)
        if (local.sha1 != f.sha1) return FileFit.ChecksumDiffers(f.sha1, local.sha1)
        return FileFit.Linked
    }

    /**
     * The pack against recording [librivoxId] as the phone has it: [files] in listening order,
     * null where a file is not downloaded yet. The pack does not fit when it is for another
     * recording, lists another number of files, or when files have been downloaded and not one of
     * them is the pack's.
     */
    fun recording(pack: Pack, librivoxId: String, files: List<LocalFile?>): PackFit {
        val reasons = ArrayList<PackFit.Reason>()
        if (pack.recording.librivoxId != librivoxId) reasons += PackFit.Reason.OTHER_RECORDING
        if (pack.recording.files.size != files.size) reasons += PackFit.Reason.FILE_COUNT
        if (reasons.isNotEmpty()) return PackFit(PackFit.Verdict.DOES_NOT_FIT, reasons, emptySet(), emptyList(), files.map { null })
        val fits = files.mapIndexed { i, local -> local?.let { file(pack, i, it) } }
        val linked = fits.indices.filter { fits[it]?.linked == true }.toSet()
        val changed = fits.indices.filter { fits[it] != null && fits[it]?.linked != true }
        return when {
            changed.isEmpty() -> PackFit(PackFit.Verdict.FITS, emptyList(), linked, changed, fits)
            linked.isEmpty() -> PackFit(PackFit.Verdict.DOES_NOT_FIT, listOf(PackFit.Reason.NO_FILE_MATCHES), emptySet(), changed, fits)
            else -> PackFit(PackFit.Verdict.PARTLY, emptyList(), linked, changed, fits)
        }
    }
}
