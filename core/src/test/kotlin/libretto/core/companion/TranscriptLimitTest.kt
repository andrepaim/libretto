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

    /**
     * P24: a place saved in a part's old audio is not trusted at the millisecond once the part has
     * other audio. The transcript of the new audio may not be cut at the old millisecond: the
     * listener has heard none of the new file yet.
     */
    @Test fun aPlaceInAPartsOldAudioDoesNotOpenTheTranscriptOfItsNewAudio() {
        val newAudio = LanternFerry.audio(2, variant = 1)
        val now = Book(LanternFerry.RECORDING, (0..3).map { AudioFileState(if (it == 2) newAudio.sha1 else LanternFerry.audio(it).sha1, downloaded = true) })
        val parts = (0..3).map { if (it == 2) LanternFerry.part(2, audio = newAudio) else LanternFerry.part(it) }
        val t = libretto.core.transcript.RecordingTranscript.of(LanternFerry.RECORDING, 4, parts) { i -> if (i == 2) newAudio else LanternFerry.audio(i) }
        // Twenty-five phrases into part 2's old audio (its checksum is the old one).
        val place = at(2, LanternFerry.end(25))
        assertEquals(LanternFerry.audio(2).sha1, place.audio!!.sha1)
        val on = CompanionLimits.of(place, now, t, LanternFerry.titles::getOrNull) as Availability.On
        val sent = (0 until 40).filter { on.book.contains(PhraseIds.of(2, it)) }
        assertEquals("phrases of the new audio sent at the old audio's millisecond", emptyList<Int>(), sent)
        // As Play would start it: the part again from its beginning; the parts before it stay.
        assertEquals(TranscriptPlace(2, 0), on.book.heard)
        assertTrue(on.book.contains(PhraseIds.of(1, 29)))
        // A place saved while the checksum was not known cannot be shown to have changed: kept (P24).
        val unknown = place.copy(audio = place.audio!!.copy(sha1 = ""))
        assertEquals(TranscriptPlace(2, LanternFerry.end(25)), (CompanionLimits.of(unknown, now, t, LanternFerry.titles::getOrNull) as Availability.On).book.heard)
        // The same audio as saved: the millisecond holds.
        val same = place.copy(audio = place.audio!!.copy(sha1 = newAudio.sha1!!))
        assertTrue((CompanionLimits.of(same, now, t, LanternFerry.titles::getOrNull) as Availability.On).book.contains(PhraseIds.of(2, 25)))
    }

    /**
     * The transcript kept for part 2 was made from its old audio; the listener then heard
     * twenty-five phrases' worth of its new audio, and the new file was removed before its own
     * transcript was made. With no file on the phone and no checksum in the catalog, the part's
     * audio now is unknown, so the old transcript is used again. The place and the transcript name
     * two different audios: the old transcript may not be cut at the new audio's millisecond.
     */
    @Test fun aPlaceInOtherAudioThanTheTranscriptsDoesNotOpenItAtTheMillisecond() {
        val newAudio = LanternFerry.audio(2, variant = 1)
        // Part 2 is not on the phone, and the catalog gives no checksum for it.
        val now = Book(LanternFerry.RECORDING, (0..3).map { if (it == 2) AudioFileState(null, downloaded = false) else AudioFileState(LanternFerry.audio(it).sha1, downloaded = true) })
        val t = libretto.core.transcript.RecordingTranscript.of(LanternFerry.RECORDING, 4, (0..3).map { LanternFerry.part(it) }) { i -> if (i == 2) null else LanternFerry.audio(i) }
        assertTrue("the old audio's transcript is used: nothing says it is not the part's audio now", t.part(2) != null)
        assertEquals(LanternFerry.audio(2).sha1, t.part(2)!!.audio.sha1)
        // Twenty-five phrases into the new audio (its checksum is the new one).
        val place = at(2, LanternFerry.end(25)).let { it.copy(audio = it.audio!!.copy(sha1 = newAudio.sha1!!)) }
        val on = CompanionLimits.of(place, now, t, LanternFerry.titles::getOrNull) as Availability.On
        val sent = (0 until 40).filter { on.book.contains(PhraseIds.of(2, it)) }
        assertEquals("phrases of the old audio's transcript sent at the new audio's millisecond", emptyList<Int>(), sent)
        assertEquals(TranscriptPlace(2, 0), on.book.heard)
        // What the sheets show agrees.
        assertEquals(TranscriptPlace(2, 0), (CompanionLimits.where(place, now, t, LanternFerry.titles::getOrNull) as? LimitNow.Heard)?.place)
        // A place saved in the audio the transcript was made from keeps its millisecond.
        val same = place.copy(audio = place.audio!!.copy(sha1 = LanternFerry.audio(2).sha1!!))
        assertTrue((CompanionLimits.of(same, now, t, LanternFerry.titles::getOrNull) as Availability.On).book.contains(PhraseIds.of(2, 25)))
    }
}
