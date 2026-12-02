package io.github.andrepaim.libretto.download

import io.github.andrepaim.libretto.recordings.PartInfo
import io.github.andrepaim.libretto.recordings.RecordingInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The download notification names the recording being downloaded. */
class DownloadNotificationTest {
    private fun info(id: String, title: String, readers: List<String>) =
        RecordingInfo(id, title, listOf("An Author"), readers, listOf(PartInfo("a.mp3", null, "", 1_000)))

    @Test fun theRecordingDownloadingIsNamedByItsTitleAndReader() {
        val shelf = listOf(info("1", "Crocodile", listOf("Reader A")), info("2", "Crocodile", listOf("Reader B", "Reader C")))
        assertEquals("Crocodile · Read by Reader A", DownloadNotification.name("1", shelf))
        assertEquals("Crocodile · Read by Reader B and Reader C", DownloadNotification.name("2", shelf))
        assertEquals("Crocodile", DownloadNotification.name("3", shelf + info("3", "Crocodile", emptyList())))
        assertNull("none downloading, or not on the shelf", DownloadNotification.name(null, shelf))
        assertNull(DownloadNotification.name("9", shelf))
    }
}
