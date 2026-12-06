package io.github.andrepaim.libretto.ui

import io.github.andrepaim.libretto.R
import libretto.core.ChapterRef
import libretto.core.EditionVersion
import libretto.core.Notice
import libretto.core.Quote
import libretto.core.TextPlace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The words of the notices the player and the reader show (P17, P21 to P25, P27). */
class NoticeWordsTest {
    private val edition = EditionVersion("c".repeat(64), "0.3.0")

    /** #51, P27 case 4: the place is now the start of a chapter, named as the reader names it. */
    @Test fun anUpdatedEditionNamesTheChapterThePlaceIsNowAt() {
        assertEquals(NoticeWords(R.string.notice_edition_to_chapter, listOf("Chapter II")), noticeWords(Notice.EditionUpdatedToChapter(ChapterRef("Chapter II", 1, 3))))
    }

    /** #51, P27 case 5: the place was lost; the notice says where it was. */
    @Test fun anUpdatedEditionThatLostThePlaceSaysWhereItWas() {
        val was = TextPlace(edition, 12, Quote("", "‘A capital idea!’ he said, and went on talking about the crocodile", ""), ChapterRef("Chapter II", 1, 3))
        assertEquals(
            NoticeWords(R.string.notice_edition_place_lost, listOf("Chapter II", "‘A capital idea!’ he said, and went on…")),
            noticeWords(Notice.EditionUpdatedPlaceLost(was)),
        )
        // A place with no chapter: where it was, by its words alone.
        assertEquals(
            NoticeWords(R.string.notice_edition_place_lost_no_chapter, listOf("‘A capital idea!’ he said, and went on…")),
            noticeWords(Notice.EditionUpdatedPlaceLost(was.copy(chapter = null))),
        )
    }

    /** #7: a recording switch's notices, kept until the first Play: each worded, or said elsewhere on purpose. */
    @Test fun aSwitchsNoticesAreWordedOrSaidElsewhere() {
        assertEquals(NoticeWords(R.string.notice_part_changed), noticeWords(Notice.PartChanged(0)))
        assertEquals(NoticeWords(R.string.notice_not_in_recording), noticeWords(Notice.NotInRecording(3)))
        // P21: the player says it already, on its status line ("Read-along starts when this part has
        // downloaded", with the bytes) or as the missing part's issue, so not twice.
        assertNull(noticeWords(Notice.WaitingForDownload(1, 40)))
    }
}
