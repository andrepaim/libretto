package io.github.andrepaim.libretto.ui

import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import io.github.andrepaim.libretto.R
import io.github.andrepaim.libretto.data.DownloadProblem
import libretto.core.PackFit

// What went wrong with the download, in the app's words (strings.xml). The seam gives it as data.

/** "Part 2", "Parts 2 and 3", "Parts 2, 3 and 5"; [parts] counted from 0. */
fun partsPhrase(res: Resources, parts: List<Int>): String {
    val n = parts.sorted().map { it + 1 }
    return when (n.size) {
        0 -> ""
        1 -> res.getString(R.string.part_n, n[0])
        else -> res.getString(R.string.parts_n, n.dropLast(1).joinToString(", "), n.last())
    }
}

fun problemText(res: Resources, p: DownloadProblem): String {
    val parts = partsPhrase(res, p.parts)
    return when (p) {
        DownloadProblem.NoBook -> res.getString(R.string.problem_no_book)
        is DownloadProblem.NoList ->
            if (p.detail == null) res.getString(R.string.problem_no_list) else res.getString(R.string.problem_list_unusable, p.detail)
        is DownloadProblem.NotForThisRecording -> {
            val why = p.reasons.map { reason ->
                when (reason) {
                    PackFit.Reason.OTHER_RECORDING -> res.getString(R.string.problem_other_recording, p.packRecording, p.listRecording)
                    PackFit.Reason.FILE_COUNT -> res.getString(R.string.problem_file_count, p.packParts, p.listParts)
                    PackFit.Reason.NO_FILE_MATCHES -> res.getString(R.string.problem_no_file_matches)
                }
            }
            (listOf(res.getString(R.string.problem_not_for_recording)) + why).joinToString(" ")
        }
        is DownloadProblem.NotTheAudio -> res.getString(R.string.problem_not_the_audio, parts)
        is DownloadProblem.Connection -> res.getString(R.string.problem_connection, parts)
        is DownloadProblem.ArchiveAnswered ->
            res.getString(if (p.gone) R.string.problem_gone else R.string.problem_archive_error, parts, p.code)
        is DownloadProblem.ArchiveBusy -> p.retryAfterMs?.let { res.getString(R.string.problem_busy_wait, ((it + 59_999) / 60_000).toInt().coerceAtLeast(1)) }
            ?: res.getString(R.string.problem_busy)
        is DownloadProblem.NoSpace -> res.getString(R.string.problem_no_space, Format.megabytes(p.neededBytes))
        is DownloadProblem.CannotSave ->
            if (p.detail.isNullOrBlank()) res.getString(R.string.problem_cannot_save_plain) else res.getString(R.string.problem_cannot_save, p.detail)
        is DownloadProblem.ChangedOnPhone -> res.getString(R.string.problem_changed_on_phone, parts)
    }
}

@Composable
fun problemText(p: DownloadProblem): String = problemText(LocalContext.current.resources, p)

@Composable
fun partsPhrase(parts: List<Int>): String = partsPhrase(LocalContext.current.resources, parts)
