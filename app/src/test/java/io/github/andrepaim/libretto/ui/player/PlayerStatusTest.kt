package io.github.andrepaim.libretto.ui.player

import io.github.andrepaim.libretto.data.DownloadState
import io.github.andrepaim.libretto.data.PartDownload
import io.github.andrepaim.libretto.data.PartStatus
import io.github.andrepaim.libretto.data.ReadAlong
import io.github.andrepaim.libretto.library.Offers
import io.github.andrepaim.libretto.ui.home.BookCard
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The player's status line says only what is true of the part playing and of the recording. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class PlayerStatusTest {
    private fun ready(part: PartDownload?, download: DownloadState = DownloadState.NotDownloaded, offers: Offers? = null) = PlayerUiState.Ready(
        book = BookCard("16158", "The Crocodile", "Fyodor Dostoyevsky", readAlongReady = offers == null), readBy = "Read by Reader B",
        readAlong = if (offers == null) ReadAlong.READY else ReadAlong.AUDIO_ONLY, partTitle = "Part 1", partNumber = 1, partCount = 4,
        positionMs = 0, partDurationMs = 600_000, bookPositionMs = 0, bookDurationMs = 2_400_000, isPlaying = false, speed = 1f,
        download = download, part = part, offers = offers,
    )

    @Test fun aPartNotDownloadedIsNotCalledOnThisPhone() {
        // An audio-only recording opened with no network: its first part is known and not downloaded.
        assertFalse(ready(PartDownload(0, 1_000_000, 0, PartStatus.NOT_DOWNLOADED), offers = Offers.AUDIO_ONLY).partOnPhone)
        assertFalse(ready(PartDownload(0, 1_000_000, 300_000, PartStatus.PARTLY), offers = Offers.AUDIO_ONLY).partOnPhone)
        assertTrue(ready(PartDownload(0, 1_000_000, 1_000_000, PartStatus.VERIFIED), offers = Offers.AUDIO_ONLY).partOnPhone)
        assertTrue(ready(null, download = DownloadState.Downloaded).partOnPhone)
    }

    @Test fun noticesAreSaidToBeSkippedOnlyForARecordingWhoseNoticesAreChecked() {
        assertTrue(ready(PartDownload(0, 1, 1, PartStatus.VERIFIED)).noticesSkipped)
        val preview = ready(PartDownload(0, 1, 1, PartStatus.VERIFIED)).copy(readAlong = ReadAlong.NOT_CHECKED)
        assertTrue(preview.readsAlong)
        assertFalse(preview.noticesSkipped)
        // No timings, no checked notices: nothing is skipped.
        assertFalse(ready(PartDownload(0, 1, 1, PartStatus.VERIFIED), offers = Offers.AUDIO_ONLY).noticesSkipped)
        // P23: a changed file plays as audio only.
        assertFalse(ready(PartDownload(0, 1, 1, PartStatus.CHANGED)).noticesSkipped)
    }

    /** #50: a part not on the phone offers Download, unless the catalog no longer lists the recording (it would only fail). */
    @Test fun aRecordingNoLongerInTheCatalogOffersNoDownload() {
        val missing = ready(PartDownload(0, 1, 0, PartStatus.NOT_DOWNLOADED)).copy(issue = io.github.andrepaim.libretto.playback.PlaybackIssue.FileMissing(0))
        assertTrue(missing.offersDownload)
        assertFalse(missing.copy(listed = false).offersDownload)
        assertTrue(missing.copy(listed = false).saysNotInCatalog)
        assertFalse("nothing is missing: nothing to say", ready(PartDownload(0, 1, 1, PartStatus.VERIFIED)).copy(listed = false).saysNotInCatalog)
        assertFalse("under way already", missing.copy(download = DownloadState.Downloading(0, 4, 0, 100)).offersDownload)
    }

    /**
     * P23 from Play (or a switch): a part whose listed checksum differs from the timing map's
     * starts at 0 without read-along; the player carries the rules' notice and says P23's words,
     * the same as for a downloaded part that changed.
     */
    @Test fun aPartKnownToHaveChangedSaysSoWhenPlayed() {
        val books = object : io.github.andrepaim.libretto.data.BookRepository {
            override val book = kotlinx.coroutines.flow.MutableStateFlow<io.github.andrepaim.libretto.data.BookState>(
                io.github.andrepaim.libretto.data.BookState.Ready(
                    io.github.andrepaim.libretto.data.BookInfo(
                        "16158", "The Crocodile", "Fyodor Dostoyevsky", listOf("Reader B"),
                        listOf(io.github.andrepaim.libretto.data.AudioFile("one.mp3", "Part 1", 1, "a".repeat(40), 600_000)), ReadAlong.READY, emptyList(),
                    ),
                ),
            )
            override val download = kotlinx.coroutines.flow.MutableStateFlow<DownloadState>(DownloadState.NotDownloaded)
            override val rulesBook = kotlinx.coroutines.flow.MutableStateFlow<io.github.andrepaim.libretto.data.RulesBook?>(null)
            override fun startDownload() {}
        }
        val fake = io.github.andrepaim.libretto.fake.FakePlayer()
        val notices = kotlinx.coroutines.flow.MutableStateFlow<libretto.core.Notice?>(null)
        val player = object : io.github.andrepaim.libretto.data.Player by fake {
            override val notice = notices
        }
        kotlinx.coroutines.Dispatchers.setMain(kotlinx.coroutines.test.UnconfinedTestDispatcher())
        try {
            fake.load((books.book.value as io.github.andrepaim.libretto.data.BookState.Ready).book.files, null)
            val vm = PlayerViewModel(books, player, io.github.andrepaim.libretto.fake.InMemoryPositionStore())
            notices.value = libretto.core.Notice.PartChanged(0)
            assertEquals(libretto.core.Notice.PartChanged(0), (vm.state.value as PlayerUiState.Ready).notice)
            assertEquals(io.github.andrepaim.libretto.ui.NoticeWords(io.github.andrepaim.libretto.R.string.notice_part_changed), io.github.andrepaim.libretto.ui.noticeWords(libretto.core.Notice.PartChanged(0)))
        } finally {
            kotlinx.coroutines.Dispatchers.resetMain()
        }
    }

    /** #155: Remove transcript's confirmation is for the recording it was asked for, while the player shows it. */
    @Test fun theRemovalIsForTheRecordingItWasAskedFor() {
        assertTrue(removalAsked("90101", "90101"))
        assertFalse("another recording shown since", removalAsked("90101", "90102"))
        assertFalse("not asked", removalAsked(null, "90101"))
        assertFalse("nothing shown", removalAsked("90101", null))
        assertEquals("Remove the transcript of “The First Book”?", io.github.andrepaim.libretto.ui.transcript.XmlWords.get(io.github.andrepaim.libretto.R.string.transcript_remove_title_of, "The First Book"))
    }
}
