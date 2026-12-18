package io.github.andrepaim.libretto.playback

import io.github.andrepaim.libretto.download.NetworkAccess
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** When a part plays from its file, is streamed, or waits (StreamRule). */
class StreamRuleTest {
    private val url = "https://archive.org/download/item/part_01_64kb.mp3"
    private val wifi = StreamConditions(NetworkKind.WIFI, mobileDataAllowed = false)
    private val mobile = StreamConditions(NetworkKind.MOBILE_DATA, mobileDataAllowed = false)
    private val mobileAllowed = StreamConditions(NetworkKind.MOBILE_DATA, mobileDataAllowed = true)
    private val none = StreamConditions(NetworkKind.NONE, mobileDataAllowed = true)

    @Test fun aPartOnThePhoneAlwaysPlaysFromItsFileWhateverTheNetwork() {
        for (c in listOf(wifi, mobile, mobileAllowed, none, null)) {
            assertEquals(PartPlay.ON_PHONE, StreamRule.decide(onPhone = true, address = url, conditions = c))
            assertEquals(PartPlay.ON_PHONE, StreamRule.decide(onPhone = true, address = null, conditions = c))
        }
    }

    @Test fun onWifiAPartNotOnThePhoneIsStreamed() {
        assertEquals(PartPlay.STREAMED, StreamRule.decide(onPhone = false, address = url, conditions = wifi))
    }

    @Test fun onMobileDataAPartIsStreamedOnlyOnceThePersonAllowedMobileDataForTheRecording() {
        assertEquals(PartPlay.WAITS_FOR_WIFI, StreamRule.decide(onPhone = false, address = url, conditions = mobile))
        assertEquals(PartPlay.STREAMED, StreamRule.decide(onPhone = false, address = url, conditions = mobileAllowed))
    }

    @Test fun withoutANetworkAPartNotOnThePhoneWaitsForOne() {
        assertEquals(PartPlay.WAITS_FOR_NETWORK, StreamRule.decide(onPhone = false, address = url, conditions = none))
    }

    @Test fun aPartWithoutAnAddressOrWithStreamingNotWiredWaitsForItsDownload() {
        assertEquals(PartPlay.WAITS_FOR_DOWNLOAD, StreamRule.decide(onPhone = false, address = null, conditions = wifi))
        assertEquals(PartPlay.WAITS_FOR_DOWNLOAD, StreamRule.decide(onPhone = false, address = "", conditions = wifi))
        assertEquals(PartPlay.WAITS_FOR_DOWNLOAD, StreamRule.decide(onPhone = false, address = url, conditions = null))
    }

    @Test fun theConditionsComeFromTheNetworkAndthePersonsAnswer() {
        assertEquals(NetworkKind.NONE, StreamConditions.of(null, mobileDataAllowed = true).network)
        assertEquals(NetworkKind.NONE, StreamConditions.of(NetworkAccess(blocked = true, metered = false), false).network)
        assertEquals(NetworkKind.WIFI, StreamConditions.of(NetworkAccess(blocked = false, metered = false), false).network)
        // A metered Wi-Fi counts as mobile data, as it does for downloads (NetworkRule).
        assertEquals(NetworkKind.MOBILE_DATA, StreamConditions.of(NetworkAccess(blocked = false, metered = true), false).network)
        assertTrue(StreamConditions.of(NetworkAccess(blocked = false, metered = true), true).mobileDataAllowed)
    }

    @Test fun readAlongNeedsTheCheckedFileNeverAStream() {
        assertTrue(StreamRule.readsAlong(PartPlay.ON_PHONE, linked = true))
        assertFalse(StreamRule.readsAlong(PartPlay.ON_PHONE, linked = false))
        for (p in PartPlay.entries.filter { it != PartPlay.ON_PHONE }) assertFalse(StreamRule.readsAlong(p, linked = true))
    }

    @Test fun aPreparedRecordingsStreamedPartIsDownloadedSoThatReadAlongCanStart() {
        assertTrue(StreamRule.downloadsWhileStreaming(prepared = true, PartPlay.STREAMED))
        assertFalse(StreamRule.downloadsWhileStreaming(prepared = false, PartPlay.STREAMED))
        for (p in PartPlay.entries.filter { it != PartPlay.STREAMED }) assertFalse(StreamRule.downloadsWhileStreaming(prepared = true, p))
    }

    @Test fun aRefusalIsNotAskedAgainButABusyOrSlowArchiveIs() {
        for (code in listOf(400, 403, 404, 410, 416)) assertTrue("$code", StreamRetry.isFinal(code))
        for (code in listOf(408, 429, 500, 502, 503, 504, 200, 206, 302)) assertFalse("$code", StreamRetry.isFinal(code))
    }

    @Test fun anArchiveAddressIsAlwaysAskedOverHttps() {
        assertEquals("https://archive.org/download/a/b.mp3", StreamAddress.of("http://archive.org/download/a/b.mp3"))
        assertEquals("https://www.archive.org/download/a/b.mp3", StreamAddress.of("http://www.archive.org/download/a/b.mp3"))
        assertEquals("https://ia800300.us.archive.org/1/items/a/b.mp3", StreamAddress.of("HTTP://ia800300.us.archive.org/1/items/a/b.mp3"))
        assertEquals("https://archive.org/download/a/b.mp3", StreamAddress.of("https://archive.org/download/a/b.mp3"))
        // Not the Archive's: as given (Android refuses plain HTTP, so it does not stream).
        assertEquals("http://example.org/b.mp3", StreamAddress.of("http://example.org/b.mp3"))
        assertEquals("http://notarchive.org/b.mp3", StreamAddress.of("http://notarchive.org/b.mp3"))
        assertNull(StreamAddress.of(""))
        assertNull(StreamAddress.of("   "))
        assertNull(StreamAddress.of(null))
    }

    @Test fun aPlainHttpArchiveAddressIsDownloadedOverHttpsAsItIsStreamed() {
        // Android refuses plain HTTP in a release build; the download must ask what streaming asks.
        val plain = "http://archive.org/download/a/b.mp3"
        val info = io.github.andrepaim.libretto.recordings.RecordingInfo(
            "70009", "T", emptyList(), emptyList(),
            listOf(io.github.andrepaim.libretto.recordings.PartInfo("b.mp3", null, plain, 1_000)),
        )
        val audioOnly = io.github.andrepaim.libretto.download.DownloadTarget.of(info)
        assertNull(audioOnly.refusal)
        assertEquals(StreamAddress.of(plain), audioOnly.files.single().url)
        val pack = io.github.andrepaim.libretto.download.Fixtures.pack()
        val list = io.github.andrepaim.libretto.download.RecordingList.parse(
            io.github.andrepaim.libretto.download.Fixtures.recordingJson(listOf(plain, "http://ia800.us.archive.org/x/c.mp3")),
        )
        assertEquals(
            listOf("https://archive.org/download/a/b.mp3", "https://ia800.us.archive.org/x/c.mp3"),
            io.github.andrepaim.libretto.download.DownloadTarget.prepared(pack, list).files.map { it.url },
        )
    }

    @Test fun anAddressThatIsNotAWebAddressIsNeverStreamed() {
        // Review round 1, area A, finding 14. PartSources gives every scheme but http and https to
        // the player's local-file source; only web addresses may come from the catalog.
        for (u in listOf("file:///data/data/io.github.andrepaim.libretto/files/x.mp3", "content://some.provider/x", "asset:///x.mp3", "/sdcard/x.mp3")) {
            assertNull(u, StreamAddress.of(u))
        }
        assertEquals("https://archive.org/download/a/b.mp3", StreamAddress.of("http://archive.org/download/a/b.mp3"))
        assertEquals("https://example.org/b.mp3", StreamAddress.of("https://example.org/b.mp3"))
        // Nor downloaded: the download refuses the recording before any request (issue #56).
        val info = io.github.andrepaim.libretto.recordings.RecordingInfo(
            "70009", "T", emptyList(), emptyList(),
            listOf(io.github.andrepaim.libretto.recordings.PartInfo("x.mp3", null, "file:///data/x.mp3", 1_000)),
        )
        assertEquals(
            io.github.andrepaim.libretto.data.DownloadProblem.NoList("the address of a part is not a web address"),
            io.github.andrepaim.libretto.download.DownloadTarget.of(info).refusal,
        )
        // And the transfer itself never hands one to the HTTP client.
        val target = io.github.andrepaim.libretto.download.DownloadTarget("70009", listOf(io.github.andrepaim.libretto.download.TargetFile(0, "x.mp3", "content://p/x", null, null)))
        val e = runCatching {
            kotlinx.coroutines.runBlocking {
                io.github.andrepaim.libretto.download.FileTransfer(io.github.andrepaim.libretto.download.LibrettoHttp.client("test"))
                    .fetch(target, 0, io.github.andrepaim.libretto.download.AudioStore(java.io.File("never-written")))
            }
        }.exceptionOrNull()
        assertTrue("refused as a download failure: $e", e is io.github.andrepaim.libretto.download.DownloadFailure.Unavailable)
    }
}
