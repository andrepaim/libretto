package io.github.andrepaim.libretto.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import io.github.andrepaim.libretto.R
import io.github.andrepaim.libretto.ui.reader.openingWords
import libretto.core.Notice

/** A notice's words: string [id] with its [args]. */
data class NoticeWords(val id: Int, val args: List<String> = emptyList())

@Composable
fun NoticeWords.text(): String = stringResource(id, *args.toTypedArray())

/**
 * The words of a notice from Play, a recording switch or an updated edition (P17, P22 to P25, P27),
 * or null for those the player and the reader do not show this way: the reader's own (P10, P28),
 * and P21's, which the player's status line says with the bytes downloaded.
 */
fun noticeWords(notice: Notice): NoticeWords? = when (notice) {
    is Notice.FileChanged -> NoticeWords(if (notice.fromText) R.string.notice_file_changed_text else R.string.notice_file_changed)
    is Notice.RecordingChanged -> NoticeWords(if (notice.fromText) R.string.notice_recording_changed_text else R.string.notice_recording_changed)
    is Notice.NotInRecording -> NoticeWords(R.string.notice_not_in_recording)
    is Notice.RecordingEndsBefore -> NoticeWords(R.string.notice_ends_before)
    Notice.ReadAlongOn -> NoticeWords(R.string.notice_read_along_on)
    // P23: a part changed since its read-along was made, downloaded or known so from its listed checksum.
    is Notice.PartChanged -> NoticeWords(R.string.notice_part_changed)
    // P27 case 4: the chapter by its title, as the reader's top bar names it.
    is Notice.EditionUpdatedToChapter -> NoticeWords(R.string.notice_edition_to_chapter, listOf(notice.chapter.title))
    // P27 case 5: where the place was, by its chapter and its first words.
    is Notice.EditionUpdatedPlaceLost -> {
        val words = openingWords(notice.was.quote.opening, 8)
        val chapter = notice.was.chapter?.title
        if (chapter != null) NoticeWords(R.string.notice_edition_place_lost, listOf(chapter, words))
        else NoticeWords(R.string.notice_edition_place_lost_no_chapter, listOf(words))
    }
    else -> null
}

/** P27's notices of an updated edition: the reader shows these as well as the player. */
fun Notice.isEditionUpdate(): Boolean = this is Notice.EditionUpdatedToChapter || this is Notice.EditionUpdatedPlaceLost
