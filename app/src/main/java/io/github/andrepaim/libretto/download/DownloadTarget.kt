package io.github.andrepaim.libretto.download

import io.github.andrepaim.libretto.data.DownloadProblem
import io.github.andrepaim.libretto.playback.StreamAddress
import io.github.andrepaim.libretto.recordings.RecordingInfo
import libretto.core.FileFit
import libretto.core.Fit
import libretto.core.LocalFile
import libretto.core.Pack
import libretto.core.PackFit

/**
 * One file to download and what it is checked against: the size and SHA-1 the pack gives (a
 * prepared recording), or those the catalog knows (an audio-only one), either of which may be
 * unknown for an audio-only recording.
 */
data class TargetFile(
    val index: Int,
    val name: String,
    /** Where LibriVox says the file is; empty when not known. */
    val url: String,
    val size: Long?,
    val sha1: String?,
) {
    /**
     * Whether [local] is this file, as far as can be known. [recorded] is the checksum the phone
     * recorded when it downloaded the file, the reference when no other is known, so that a file
     * changed on the phone afterwards is still found out. [FileFit.Linked] here means "checked
     * against everything known"; read-along needs more (a pack's checksum and timings).
     */
    fun check(local: LocalFile, recorded: String? = null): FileFit {
        if (size != null && local.size != size) return FileFit.SizeDiffers(size, local.size)
        val expected = sha1 ?: recorded
        if (expected != null && local.sha1.isNotEmpty() && local.sha1 != expected) return FileFit.ChecksumDiffers(expected, local.sha1)
        return FileFit.Linked
    }
}

/**
 * What [AudioDownloads] downloads for one recording: its files in listening order, the pack they are
 * linked to when it is prepared, and why it cannot be downloaded at all ([refusal]), if it cannot.
 */
data class DownloadTarget(
    val recording: String,
    val files: List<TargetFile>,
    /** The prepared edition the files are fitted to; null for an audio-only recording. */
    val pack: Pack? = null,
    val refusal: DownloadProblem? = null,
) {
    /**
     * The files on the phone against the target: for a prepared recording core's `Fit.recording`
     * (read-along needs the pack's bytes); for an audio-only one each file checked against what is
     * known of it, which never refuses the recording.
     */
    fun fit(onPhone: List<LocalFile?>, recorded: (Int) -> String? = { null }): PackFit {
        val padded = List(files.size) { onPhone.getOrNull(it) }
        if (pack != null) return Fit.recording(pack, recording, padded)
        val fits = padded.mapIndexed { i, local -> local?.let { files[i].check(it, recorded(i)) } }
        val linked = fits.indices.filter { fits[it]?.linked == true }.toSet()
        val changed = fits.indices.filter { fits[it] != null && fits[it]?.linked != true }
        return PackFit(if (changed.isEmpty()) PackFit.Verdict.FITS else PackFit.Verdict.PARTLY, emptyList(), linked, changed, fits)
    }

    companion object {
        /**
         * A prepared recording: the pack's files with the list's addresses. A list that does not
         * fit the pack (another recording, another number of files, no file in common) is refused
         * before any request.
         */
        fun prepared(pack: Pack, list: RecordingList): DownloadTarget {
            // An address that is not a web address is no address: never handed to the HTTP client.
            // A plain-HTTP Archive address is asked over HTTPS, as streaming asks it (StreamAddress).
            val urls = list.files.associate { it.index to StreamAddress.of(it.url) }
            val fit = list.fit(pack)
            val refusal = if (fit.verdict == PackFit.Verdict.DOES_NOT_FIT) {
                DownloadProblem.NotForThisRecording(fit.reasons, pack.recording.librivoxId, list.librivoxId, pack.recording.files.size, list.files.size)
            } else null
            return DownloadTarget(pack.recording.librivoxId, packFiles(pack) { urls[it] ?: "" }, pack, refusal)
        }

        /** The pack's files with no addresses: what the audio store needs to find them on the phone. */
        fun layout(pack: Pack): DownloadTarget = DownloadTarget(pack.recording.librivoxId, packFiles(pack) { "" }, pack)

        /** [url] as streaming asks it (plain-HTTP Archive addresses over HTTPS); kept as given when it is no web address, which refuses the download. */
        private fun web(url: String) = StreamAddress.of(url) ?: url

        private fun packFiles(pack: Pack, url: (Int) -> String) =
            pack.recording.files.mapIndexed { i, f -> TargetFile(i, f.name, url(i), f.size, f.sha1) }

        /**
         * A recording from its description: fitted to [pack] when it is prepared and the pack is
         * installed, else checked against what the description knows. A part without an address
         * refuses the download: it cannot be fetched.
         */
        fun of(info: RecordingInfo, pack: Pack? = null): DownloadTarget {
            val files = if (pack != null && pack.recording.files.size == info.parts.size) {
                packFiles(pack) { web(info.parts[it].url) }
            } else {
                info.parts.mapIndexed { i, p -> TargetFile(i, p.name, web(p.url), p.sizeBytes, p.sha1?.lowercase()) }
            }
            val refusal = when {
                files.isEmpty() -> DownloadProblem.NoList("the recording lists no audio files")
                files.any { it.url.isEmpty() } -> DownloadProblem.NoList("the address of a part is not known")
                files.any { !StreamAddress.isWeb(it.url) } -> DownloadProblem.NoList("the address of a part is not a web address")
                else -> null
            }
            return DownloadTarget(info.id, files, pack?.takeIf { files.size == it.recording.files.size }, refusal)
        }
    }
}
