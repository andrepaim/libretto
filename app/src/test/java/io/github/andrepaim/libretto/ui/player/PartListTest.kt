package io.github.andrepaim.libretto.ui.player

import io.github.andrepaim.libretto.playback.PartPlay
import io.github.andrepaim.libretto.transcripts.PartState
import io.github.andrepaim.libretto.transcripts.Wait
import io.github.andrepaim.libretto.ui.transcript.XmlWords
import libretto.core.transcript.FailReason
import libretto.core.transcript.PartFailure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The player's list of parts: each part with its number, title and length, which one plays, and quietly, its audio and its text. */
class PartListTest {
    private val parts = listOf(
        PlayerPart("Mistress Mary Quite Contrary", 1_084_000, PartPlay.ON_PHONE, readAlong = false),
        PlayerPart("There Is No One Left", 912_000, PartPlay.STREAMED, readAlong = false),
        PlayerPart(null, 600_000, PartPlay.WAITS_FOR_WIFI, readAlong = false),
        PlayerPart("Chapter 04", 60_000, PartPlay.WAITS_FOR_DOWNLOAD, readAlong = false),
        PlayerPart("Chapter 05", 60_000, null, readAlong = false),
    )

    @Test fun eachPartWithItsNumberTitleLengthAudioAndText() {
        val failed = PartState.Failed(PartFailure(FailReason.RECOGNISER, "x"), 0)
        val rows = PartList.rows(parts, current = 1, transcript = listOf(PartState.Done, PartState.Running(40), PartState.Queued(Wait.TURN, 0), failed, PartState.None()))
        assertEquals(listOf(1, 2, 3, 4, 5), rows.map { it.number })
        assertEquals(listOf("Mistress Mary Quite Contrary", "There Is No One Left", null, "Chapter 04", "Chapter 05"), rows.map { it.title })
        assertEquals(listOf(false, true, false, false, false), rows.map { it.current })
        assertEquals(listOf(PartAudio.ON_PHONE, PartAudio.STREAMED, PartAudio.WAITS_FOR_WIFI, PartAudio.WAITS_FOR_DOWNLOAD, null), rows.map { it.audio })
        assertEquals(listOf(PartText.TranscriptReady, PartText.Making(40), PartText.Waiting, PartText.Failed, PartText.None), rows.map { it.text })
    }

    @Test fun aReadAlongRecordingSaysReadAlongWhereItCan() {
        val rows = PartList.rows(parts.mapIndexed { i, p -> p.copy(readAlong = i != 2) }, current = 0, transcript = null)
        assertEquals(listOf(PartText.ReadAlong, PartText.ReadAlong, PartText.None, PartText.ReadAlong, PartText.ReadAlong), rows.map { it.text })
    }

    @Test fun noTranscriptAskedForSaysNothingOfText() {
        val rows = PartList.rows(parts, current = 0, transcript = null)
        assertEquals(List(5) { PartText.None }, rows.map { it.text })
        // Made in part and stopped.
        assertEquals(PartText.Stopped(30), PartList.rows(parts, 0, listOf(PartState.Partly(30))).first().text)
    }

    @Test fun theRowsWords() {
        val rows = PartList.rows(parts, current = 1, transcript = listOf(PartState.Done, PartState.Running(40), PartState.Queued(Wait.TURN, 0), PartState.Failed(PartFailure(FailReason.RECOGNISER, "x"), 0), PartState.None()))
        assertEquals("Mistress Mary Quite Contrary", PartList.title(rows[0], XmlWords))
        assertEquals("Part 3", PartList.title(rows[2], XmlWords))
        assertEquals("18:04 · On this phone · Transcript ready", PartList.sub(rows[0], positionMs = 0, playing = false, XmlWords))
        assertEquals("Your place · 3:12 of 15:12 · Streams · Transcript being made, 40%", PartList.sub(rows[1], positionMs = 192_000, playing = false, XmlWords))
        assertEquals("Now playing · 3:12 of 15:12 · Streams · Transcript being made, 40%", PartList.sub(rows[1], positionMs = 192_000, playing = true, XmlWords))
        assertEquals("10:00 · Waits for Wi-Fi · Transcript waiting", PartList.sub(rows[2], 0, false, XmlWords))
        assertEquals("1:00 · Waits for its download · Transcript failed", PartList.sub(rows[3], 0, false, XmlWords))
        assertEquals("1:00", PartList.sub(rows[4], 0, false, XmlWords))
        val ra = PartList.rows(listOf(parts[0].copy(readAlong = true)), 0, null)
        assertEquals("Your place · 0:00 of 18:04 · On this phone · Read along", PartList.sub(ra[0], 0, false, XmlWords))
    }

    @Test fun aPartWithoutATitleIsNotNamedTwice() {
        // LibriVox's title "Part 3" for part 3 says nothing more than its number.
        val rows = PartList.rows(listOf(PlayerPart("Part 1", 1_000, null, false)), 0, null)
        assertNull(rows[0].title)
    }
}
