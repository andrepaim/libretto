package io.github.andrepaim.libretto.ui.player

import io.github.andrepaim.libretto.data.DownloadState
import io.github.andrepaim.libretto.data.PartDownload
import io.github.andrepaim.libretto.data.PartStatus
import io.github.andrepaim.libretto.data.ReadAlong
import io.github.andrepaim.libretto.library.Offers
import io.github.andrepaim.libretto.ui.home.BookCard
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The player's status line says only what is true of the part playing and of the recording. */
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
        // No timings, no checked notices: nothing is skipped.
        assertFalse(ready(PartDownload(0, 1, 1, PartStatus.VERIFIED), offers = Offers.AUDIO_ONLY).noticesSkipped)
        // P23: a changed file plays as audio only.
        assertFalse(ready(PartDownload(0, 1, 1, PartStatus.CHANGED)).noticesSkipped)
    }
}
