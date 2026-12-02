package io.github.andrepaim.libretto.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import io.github.andrepaim.libretto.R
import libretto.core.ResumeButton
import libretto.core.Which

// How the Continue card and the book page write a place to resume (position-rules.md P1 to P3).

/** "Part 1 · 1:41". */
@Composable
fun listeningText(l: Listening): String = stringResource(R.string.part_at, l.partNumber, Format.clock(l.positionMs))

/** "Chapter II · “A capital idea!…”", or what of it is known. */
fun readingText(r: Reading): String = listOfNotNull(r.chapter, r.quote).joinToString(" · ")

/**
 * P2 and P3: each place on its own line, the leader first, each named ("Listening: Part 1 · 1:41",
 * "Reading: …") when there are two.
 */
@Composable
fun placeLines(resume: Resume): List<String> {
    val listening = resume.listening?.let { listeningText(it) }
    val reading = resume.reading?.let { readingText(it) }?.takeIf { it.isNotEmpty() }
    if (listening == null || reading == null) return listOfNotNull(listening, reading)
    val lines = listOf(stringResource(R.string.listening_at, listening), stringResource(R.string.reading_at, reading))
    return if (resume.leader == Which.AUDIO) lines else lines.reversed()
}

@StringRes
fun ResumeButton.label(): Int = when (this) {
    ResumeButton.RESUME -> R.string.resume
    ResumeButton.CONTINUE_LISTENING -> R.string.continue_listening
    ResumeButton.CONTINUE_READING -> R.string.continue_reading
}

@DrawableRes
fun ResumeButton.icon(): Int = if (this == ResumeButton.CONTINUE_READING) R.drawable.ic_book else R.drawable.ic_play
