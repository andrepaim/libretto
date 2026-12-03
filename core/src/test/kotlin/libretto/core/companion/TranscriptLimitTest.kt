package libretto.core.companion

import libretto.core.AudioFileState
import libretto.core.AudioPlace
import libretto.core.Book
import libretto.core.LastSet
import libretto.core.Position
import libretto.core.SetBy
import libretto.core.Which
import libretto.core.transcript.TranscriptPlace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** P36 for a recording with no text: the transcript up to the audio place. */
class TranscriptLimitTest {
    private val book = Book(LanternFerry.RECORDING, (0..3).map { AudioFileState(LanternFerry.audio(it).sha1, downloaded = true) })

    private fun at(part: Int, ms: Long) = Position(
        recording = LanternFerry.RECORDING,
        audio = AudioPlace(LanternFerry.RECORDING, part, LanternFerry.audio(part).sha1!!, ms),
        lastSet = LastSet(Which.AUDIO, SetBy.LISTENING, 1),
    )

    private fun of(p: Position, t: libretto.core.transcript.RecordingTranscript?) = CompanionLimits.of(p, book, t, LanternFerry.titles::getOrNull)

    @Test fun theLimitIsTheTranscriptCutAtTheAudioPlace() {
        val on = of(at(2, LanternFerry.end(9)), LanternFerry.transcript()) as Availability.On
        assertEquals(TranscriptPlace(2, LanternFerry.end(9)), on.book.heard)
        assertTrue(on.book.isTranscript)
        assertEquals("Chapter Three: The Flood", on.book.label.chapter)
    }

    @Test fun withoutATranscriptOrAPlaceTheCompanionIsOff() {
        // No transcript at all: neither a text nor a transcript (P36).
        assertEquals(Availability.Off(OffReason.NO_PLACE), of(at(2, 1000), null))
        assertEquals(Availability.Off(OffReason.NO_PLACE), of(at(2, 1000), LanternFerry.transcript(emptyList())))
        // No place yet.
        assertEquals(Availability.Off(OffReason.NO_PLACE), of(Position(recording = LanternFerry.RECORDING), LanternFerry.transcript()))
        // A transcript, but nothing in it heard up to the place.
        assertEquals(Availability.Off(OffReason.NO_TRANSCRIPT_YET), of(at(1, 5000), LanternFerry.transcript(listOf(LanternFerry.part(3)))))
        assertEquals(Availability.Off(OffReason.NO_TRANSCRIPT_YET), of(at(0, 1000), LanternFerry.transcript()))
        // An audio place of another recording is no place in this one.
        val elsewhere = at(1, 5000).copy(audio = AudioPlace("other", 1, "", 5000))
        assertEquals(Availability.Off(OffReason.NO_TRANSCRIPT_YET), of(elsewhere, LanternFerry.transcript()))
    }
}
