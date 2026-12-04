package libretto.core

import libretto.core.PositionRules as R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Ignore
import org.junit.Test

/**
 * A recording that plays as audio only, from a catalog that does not know every file's checksum:
 * a streamed file whose checksum is not known is placed with an empty one, which the stored form
 * keeps and the rules do not take for a changed file (P24).
 */
class UnknownChecksumTest {
    private val now = 5_000L

    /** Recording "500", no timing map, no text: file 0 not on the phone and its checksum unknown, file 1 downloaded. */
    private fun book(file0: String? = null, downloaded0: Boolean = false) =
        Book("500", listOf(AudioFileState(file0, downloaded0), AudioFileState("1".repeat(40), true)))

    @Test
    fun listeningToAFileOfUnknownChecksumPlacesItWithAnEmptyOne() {
        val o = R.listen(Position(), book(), 0, 12_000, now, Playback(playing = true))
        assertEquals(AudioPlace("500", 0, "", 12_000), o.position.audio)
        assertNull(o.position.text)
    }

    @Test
    fun anEmptyChecksumIsStoredAndReadBack() {
        val p = Position(recording = "500", audio = AudioPlace("500", 0, "", 12_000), lastSet = LastSet(Which.AUDIO, SetBy.LISTENING, 1))
        val s = PositionCodec.encode(p)
        assertEquals(PositionCodec.Decoded.Ok(p), PositionCodec.decode(s))
        // Anything else that is not 40 hex digits is still refused.
        assertEquals(PositionCodec.Reason.DAMAGED, (PositionCodec.decode(s.replace("\"sha1\":\"\"", "\"sha1\":\"abc\"")) as PositionCodec.Decoded.Refused).reason)
    }

    @Test
    fun aPlaceOfUnknownChecksumIsNotTakenForAChangedFile() {
        val p = Position(recording = "500", audio = AudioPlace("500", 0, "", 12_000), lastSet = LastSet(Which.AUDIO, SetBy.LISTENING, 1))
        // The file has been downloaded since, and its checksum is now known: the millisecond is kept.
        val downloaded = book(file0 = "2".repeat(40), downloaded0 = true)
        val o = R.play(p, downloaded, now, Playback(playing = false))
        assertEquals(PlayCommand.PlayFrom(AudioPlace("500", 0, "", 12_000)), o.play)
        assertNull(o.notice)
        assertEquals(p, R.audioFileChanged(p, downloaded, now).position)
    }

    @Test
    fun aKnownChecksumThatDiffersStillStartsTheFileAgain() {
        val p = Position(recording = "500", audio = AudioPlace("500", 1, "3".repeat(40), 12_000), lastSet = LastSet(Which.AUDIO, SetBy.LISTENING, 1))
        val o = R.play(p, book(), now, Playback(playing = false))
        assertEquals(PlayCommand.PlayFrom(AudioPlace("500", 1, "1".repeat(40), 0)), o.play)
        assertEquals(Notice.FileChanged(fromText = false), o.notice)
    }

    // --- Codex review, round 1 (area D): faults shown, not yet fixed -------------------------

    @Test
    fun aPartAddedAfterThePackWasMadeIsPlacedWithAnEmptyChecksum() {
        // R1's timing map knows two files; the recording now lists a third, streamed, of
        // unknown checksum (a part added to the recording after the pack was made).
        val grown = Book("100", World.book1().files + AudioFileState(null, false), World.r1, World.textE)
        val o = R.listen(Position(), grown, 2, 12_000, now, Playback(playing = true))
        assertEquals(AudioPlace("100", 2, "", 12_000), o.position.audio)
        // A part the map knows, streamed with no known checksum: not given the prepared file's.
        val unknown = Book("100", listOf(World.book1().files[0], AudioFileState(null, false)), World.r1, World.textE)
        assertEquals(AudioPlace("100", 1, "", 9_000), R.listen(Position(), unknown, 1, 9_000, now, Playback(playing = true)).position.audio)
    }
}
