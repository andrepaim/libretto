package io.github.andrepaim.libretto.playback

import io.github.andrepaim.libretto.data.AudioFile
import libretto.core.PackReader
import libretto.core.PackResult
import libretto.core.Timeline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The recording the player gets: where files are, which are linked, their skips and the chapter ends. */
class RecordingTest {
    private val resources = File(requireNotNull(javaClass.classLoader!!.getResource("pack")).toURI())
    private val pack = (PackReader.read(File(resources, "90001.edition-pack.json").readText()) as PackResult.Valid).pack
    private val timeline = Timeline(pack)
    private val files = pack.recording.files.map {
        AudioFile(it.name, if (it.index == 0) "Chapter One" else null, it.size, it.sha1, it.durationMs)
    }

    @Test fun aPartIsOnThePhoneStreamedFromItsAddressOrWaitingForItsDownload() {
        val withUrls = files.mapIndexed { i, f -> f.copy(url = "https://example.invalid/$i.mp3") }
        // Without streaming conditions (the tests' and first builds' containers) nothing streams.
        val waiting = Recording.of("90001", "The Lantern", null, withUrls, timeline, locate = { i, _ -> if (i == 0) File("/books/0.mp3") else null })
        assertEquals(listOf(PartSource.OnPhone("/books/0.mp3"), PartSource.Waiting), waiting.files.map { it.source })
        assertEquals(listOf(PartPlay.ON_PHONE, PartPlay.WAITS_FOR_DOWNLOAD), waiting.files.map { it.play })
        // On Wi-Fi a part not on the phone streams (StreamRule); a streamed part is never linked and skips nothing.
        val wifi = StreamConditions(NetworkKind.WIFI, mobileDataAllowed = false)
        val streamed = Recording.of("90001", "The Lantern", null, withUrls, timeline, locate = { i, _ -> if (i == 0) File("/books/0.mp3") else null }, streaming = wifi)
        assertEquals(listOf(PartSource.OnPhone("/books/0.mp3"), PartSource.Stream("https://example.invalid/1.mp3")), streamed.files.map { it.source })
        assertEquals(listOf(PartPlay.ON_PHONE, PartPlay.STREAMED), streamed.files.map { it.play })
        assertFalse(streamed.files[1].linked)
        assertEquals(emptyList<SkipRange>(), streamed.files[1].skips)
        // On mobile data without the person's answer, and with no network, it waits, saying for what.
        val mobile = Recording.of("90001", "The Lantern", null, withUrls, timeline, locate = { _, _ -> null }, streaming = StreamConditions(NetworkKind.MOBILE_DATA, false))
        assertEquals(listOf(PartSource.Waiting, PartSource.Waiting), mobile.files.map { it.source })
        assertEquals(listOf(PartPlay.WAITS_FOR_WIFI, PartPlay.WAITS_FOR_WIFI), mobile.files.map { it.play })
        val offline = Recording.of("90001", "The Lantern", null, withUrls, timeline, locate = { _, _ -> null }, streaming = StreamConditions(NetworkKind.NONE, true))
        assertEquals(listOf(PartPlay.WAITS_FOR_NETWORK, PartPlay.WAITS_FOR_NETWORK), offline.files.map { it.play })
        // A part without an address waits for its download, whatever the network.
        val noUrl = Recording.of("90001", "The Lantern", null, files, timeline, locate = { _, _ -> null }, streaming = wifi)
        assertEquals(listOf(PartPlay.WAITS_FOR_DOWNLOAD, PartPlay.WAITS_FOR_DOWNLOAD), noUrl.files.map { it.play })
        // A plain-HTTP Archive address is streamed over HTTPS.
        val http = Recording.of("90001", "The Lantern", null, files.map { it.copy(url = "http://archive.org/download/x/${it.name}") }, timeline, locate = { _, _ -> null }, streaming = wifi)
        assertEquals("https://archive.org/download/x/${files[0].name}", http.files[0].streamUrl)
    }

    @Test fun fromTheInstalledBookAPartNotOnThePhoneStreamsWhenTheConditionsAllow() {
        val installed = (io.github.andrepaim.libretto.data.BundledPack.load(object : io.github.andrepaim.libretto.data.PackFiles {
            override fun list() = resources.list()!!.toList()
            override fun read(name: String) = File(resources, name).takeIf { it.isFile }?.readText()
        }) as io.github.andrepaim.libretto.data.BookState.Ready).installed!!
        val sha = pack.recording.files.map { it.sha1 }
        val onPhone = listOf(libretto.core.LocalFile(sha[0], 1_200_000), null)
        val r = Recording.of(installed, onPhone, { i -> "/audio/$i.mp3" }, StreamConditions(NetworkKind.WIFI, false))
        assertEquals(listOf(PartPlay.ON_PHONE, PartPlay.STREAMED), r.files.map { it.play })
        assertEquals(listOf(true, false), r.files.map { it.linked })
        assertTrue(r.files[1].streamUrl!!.startsWith("https://"))
        assertEquals(StreamAddress.of(installed.info.files[1].url), r.files[1].streamUrl)
    }

    @Test fun aFileReplacedAtTheSamePathByOtherBytesIsAnotherSource() {
        // Issue #120: a changed part (audio only, P23) replaced by its verified download keeps its
        // path; the player tells sources apart, so the bytes must be part of the source.
        val changed = Recording.of("90001", "The Lantern", null, files, timeline, locate = { _, _ -> File("/books/0.mp3") }, linked = { false }, onPhoneSha1 = { "0".repeat(40) })
        val verified = Recording.of("90001", "The Lantern", null, files, timeline, locate = { _, _ -> File("/books/0.mp3") }, onPhoneSha1 = { files[it].sha1 })
        assertTrue(verified.files[0].linked)
        assertFalse(changed.files[0].linked)
        assertTrue(changed.files[0].source != verified.files[0].source)
        // The same bytes are the same source: nothing is opened again for nothing.
        val again = Recording.of("90001", "The Lantern", null, files, timeline, locate = { _, _ -> File("/books/0.mp3") }, onPhoneSha1 = { files[it].sha1 })
        assertEquals(verified.files[0].source, again.files[0].source)
    }

    @Test fun aFileOnThePhoneWithTimingsIsLinkedAndCarriesItsSkips() {
        val r = Recording.of("90001", "The Lantern", "Ada Example", files, timeline, locate = { i, _ -> File("/books/$i.mp3") })
        assertEquals("/books/0.mp3", r.files[0].path)
        assertTrue(r.files[0].linked)
        assertEquals(listOf(SkipRange(0, 18_000, "notice")), r.files[0].skips)
        assertEquals(listOf(SkipRange(0, 12_000, "notice")), r.files[1].skips)
        assertEquals(listOf("Chapter One", "Part 2"), r.files.map { it.title })
        assertEquals(listOf(FilePoint(0, 26_000), FilePoint(0, 150_000)), r.chapterEnds)
        assertEquals(245_000L, r.clock.totalMs)
    }

    @Test fun aFileNotOnThePhoneOrNotCheckedIsNotLinkedAndSkipsNothing() {
        val r = Recording.of("90001", "The Lantern", null, files, timeline,
            locate = { i, _ -> if (i == 0) null else File("/books/$i.mp3") }, linked = { it != 1 })
        assertNull(r.files[0].path)
        assertFalse(r.files[0].linked)
        assertEquals(emptyList<SkipRange>(), r.files[0].skips)
        assertFalse(r.files[1].linked)
        assertEquals(emptyList<SkipRange>(), r.files[1].skips)
    }

    @Test fun aFileWhoseChecksumIsNotThePacksIsNotLinked() {
        val changed = files.mapIndexed { i, f -> if (i == 1) f.copy(sha1 = "0".repeat(40)) else f }
        val r = Recording.of("90001", "The Lantern", null, changed, timeline, locate = { i, _ -> File("/books/$i.mp3") })
        assertTrue(r.files[0].linked)
        assertFalse(r.files[1].linked)
    }

    @Test fun fromTheInstalledBookAFileIsLinkedOnlyWhenItsBytesOnThePhoneAreThePacks() {
        val installed = (io.github.andrepaim.libretto.data.BundledPack.load(object : io.github.andrepaim.libretto.data.PackFiles {
            override fun list() = resources.list()!!.toList()
            override fun read(name: String) = File(resources, name).takeIf { it.isFile }?.readText()
        }) as io.github.andrepaim.libretto.data.BookState.Ready).installed!!
        val sha = pack.recording.files.map { it.sha1 }
        // Part 1 checked; part 2 on the phone with other bytes (P23: it plays, as audio only); nothing else.
        val onPhone = listOf(libretto.core.LocalFile(sha[0], 1_200_000), libretto.core.LocalFile("0".repeat(40), 800_000))
        val r = Recording.of(installed, onPhone) { i -> "/audio/$i.mp3" }
        assertEquals("90001", r.id)
        assertEquals("The Lantern", r.title)
        assertEquals(listOf("/audio/0.mp3", "/audio/1.mp3"), r.files.map { it.path })
        assertEquals(listOf(true, false), r.files.map { it.linked })
        assertEquals(listOf(SkipRange(0, 18_000, "notice")), r.files[0].skips)
        assertEquals(emptyList<SkipRange>(), r.files[1].skips)
        assertEquals(listOf("Chapter One", "Chapter Two"), r.files.map { it.title })

        // Nothing on the phone: no file to play, nothing linked, whatever the downloader's paths say.
        val none = Recording.of(installed, emptyList()) { i -> "/audio/$i.mp3" }
        assertEquals(listOf(null, null), none.files.map { it.path })
        assertEquals(listOf(false, false), none.files.map { it.linked })
    }

    @Test fun withoutAPreparedEditionTheChapterEndsAreTheFilesEnds() {
        val r = Recording.of("90001", "The Lantern", null, files, null, locate = { i, _ -> File("/books/$i.mp3") })
        assertFalse(r.files[0].linked)
        assertEquals(FilePoint(0, 150_000), r.chapterStops.after(FilePoint(0, 30_000)))
        assertEquals(FilePoint(1, 95_000), r.chapterStops.after(FilePoint(1, 0)))
    }
}
