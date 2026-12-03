package libretto.core.transcript

import libretto.core.transcript.TranscriptFixtures.SHA1_A
import libretto.core.transcript.TranscriptFixtures.p
import libretto.core.transcript.TranscriptFixtures.part
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The file of one part's transcript (docs/formats.md section 17): written, read back, and refused when damaged. */
class TranscriptJsonTest {
    private val sample = part(
        2,
        listOf(p(0, 1200, "The lamp was lit."), p(1500, 4000, "“Who’s there?” asked Brannoch."), p(4000, 4000, "Ah.")),
        throughMs = 60_000, durationMs = 600_000, complete = false,
    )

    @Test fun roundTrips() {
        val text = TranscriptJson.encode(sample)
        assertTrue(text, text.startsWith("{\"libretto_transcript\":1,"))
        assertEquals(sample, (TranscriptJson.decode(text) as TranscriptJson.Decoded.Ok).transcript)
        assertEquals("the same transcript gives the same text", text, TranscriptJson.encode((TranscriptJson.decode(text) as TranscriptJson.Decoded.Ok).transcript))
    }

    @Test fun unknownsRoundTrip() {
        val t = part(0, listOf(p(10, 20, "One.")), durationMs = null, audio = AudioIdentity(null, null), language = null, complete = true)
            .copy(model = SpeechModel("tiny", null), detected = "de")
        val back = (TranscriptJson.decode(TranscriptJson.encode(t)) as TranscriptJson.Decoded.Ok).transcript
        assertEquals(t, back)
        assertNull(back.durationMs)
        assertNull(back.audio.sha1)
        assertEquals("de", back.detected)
    }

    @Test fun theWrittenFormIsTheDocumentedOne() {
        val t = part(1, listOf(p(0, 900, "Hi.")), throughMs = 1000, durationMs = 2000, complete = false)
        assertEquals(
            "{\"libretto_transcript\":1,\"recording\":\"90001\",\"part\":1,\"name\":\"part1_64kb.mp3\"," +
                "\"audio\":{\"size\":1001,\"sha1\":\"$SHA1_A\"},\"duration_ms\":2000," +
                "\"model\":{\"name\":\"base\",\"sha256\":\"${"c".repeat(64)}\"},\"language\":\"en\",\"detected\":null," +
                "\"through_ms\":1000,\"complete\":false,\"phrases\":[[0,900,\"Hi.\"]]}",
            TranscriptJson.encode(t),
        )
    }

    private fun refused(text: String): TranscriptJson.Decoded.Refused =
        TranscriptJson.decode(text) as? TranscriptJson.Decoded.Refused ?: run { fail("accepted: $text"); throw AssertionError() }

    /** [sample]'s text with [from] replaced by [to] (which must occur in it). */
    private fun damaged(from: String, to: String): String {
        val text = TranscriptJson.encode(sample)
        check(from in text) { "$from is not in $text" }
        return text.replaceFirst(from, to)
    }

    @Test fun refusesWhatIsNotATranscript() {
        assertEquals(TranscriptReason.NOT_JSON, refused("").reason)
        assertEquals(TranscriptReason.NOT_JSON, refused("{\"libretto_transcript\":1,").reason)
        assertEquals(TranscriptReason.NOT_JSON, refused(TranscriptJson.encode(sample) + "x").reason)
        assertEquals(TranscriptReason.WRONG_KIND, refused("[]").reason)
        assertEquals(TranscriptReason.WRONG_KIND, refused("{\"libretto_recaps\":1,\"recaps\":[]}").reason)
        assertEquals(TranscriptReason.UNKNOWN_VERSION, refused(damaged("\"libretto_transcript\":1", "\"libretto_transcript\":2")).reason)
        assertEquals(TranscriptReason.UNKNOWN_VERSION, refused(damaged("\"libretto_transcript\":1", "\"libretto_transcript\":\"1\"")).reason)
    }

    @Test fun refusesDamagedFields() {
        val cases = listOf(
            "\"recording\":\"90001\"" to "\"recording\":\"\"",
            "\"recording\":\"90001\"" to "\"recording\":90001",
            "\"part\":2" to "\"part\":-1",
            "\"part\":2" to "\"part\":2.0",
            "\"name\":\"part2_64kb.mp3\"," to "",
            "\"size\":1002" to "\"size\":-5",
            "\"sha1\":\"$SHA1_A\"" to "\"sha1\":\"${"A".repeat(40)}\"",
            "\"sha1\":\"$SHA1_A\"" to "\"sha1\":\"abc\"",
            "\"duration_ms\":600000" to "\"duration_ms\":-1",
            "\"name\":\"base\"" to "\"name\":\"\"",
            "\"sha256\":\"${"c".repeat(64)}\"" to "\"sha256\":\"c\"",
            "\"language\":\"en\"" to "\"language\":\"English\"",
            "\"through_ms\":60000" to "\"through_ms\":700000", // past the end of the audio
            "\"through_ms\":60000" to "\"through_ms\":3000", // before the end of a phrase
            "\"complete\":false" to "\"complete\":true", // complete, but not through to the end
            "\"complete\":false" to "\"complete\":0",
            "[0,1200,\"The lamp was lit.\"]" to "[0,1200]",
            "[0,1200,\"The lamp was lit.\"]" to "{\"start\":0}",
            "[0,1200,\"The lamp was lit.\"]" to "[1300,1200,\"The lamp was lit.\"]", // ends before it starts
            "[0,1200,\"The lamp was lit.\"]" to "[-1,1200,\"The lamp was lit.\"]",
            "[0,1200,\"The lamp was lit.\"]" to "[0,1600,\"The lamp was lit.\"]", // overlaps the next phrase
            "[0,1200,\"The lamp was lit.\"]" to "[2000,2100,\"The lamp was lit.\"]", // out of order
            "[0,1200,\"The lamp was lit.\"]" to "[0,1200,\"  \"]",
            "[0,1200,\"The lamp was lit.\"]" to "[0,1200,\" The lamp was lit.\"]",
            "[0,1200,\"The lamp was lit.\"]" to "[0,1200.5,\"The lamp was lit.\"]",
            "[0,1200,\"The lamp was lit.\"]" to "[0,1200,null]",
            "\"phrases\":[" to "\"phrases\":{\"x\":[",
        )
        for ((from, to) in cases) {
            val text = damaged(from, to)
            val r = TranscriptJson.decode(text)
            assertTrue("accepted after $from -> $to", r is TranscriptJson.Decoded.Refused)
            r as TranscriptJson.Decoded.Refused
            assertTrue("$from -> $to: ${r.reason}", r.reason == TranscriptReason.DAMAGED || r.reason == TranscriptReason.NOT_JSON)
            assertTrue(r.message, r.message.isNotBlank())
        }
    }

    @Test fun aCompleteTranscriptOfUnknownLengthIsAccepted() {
        val t = part(0, listOf(p(0, 10, "A.")), throughMs = 50, durationMs = null, complete = true)
        assertTrue(TranscriptJson.decode(TranscriptJson.encode(t)) is TranscriptJson.Decoded.Ok)
    }

    @Test fun theTypeRefusesWhatTheReaderRefuses() {
        try {
            part(0, listOf(p(0, 100, "A."), p(50, 200, "B.")))
            fail("an overlap was accepted")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!, "overlap" in e.message!! || "before" in e.message!!)
        }
        try {
            part(0, listOf(p(0, 100, "A.")), throughMs = 50, durationMs = 100, complete = false)
            fail("a phrase past through_ms was accepted")
        } catch (e: IllegalArgumentException) {
        }
    }

    @Test fun anEmptyStartIsValid() {
        val t = PartTranscript.begin("90001", 4, "x.mp3", AudioIdentity(10, SHA1_A), TranscriptFixtures.MODEL, "en")
        assertEquals(0, t.throughMs)
        assertFalse(t.complete)
        assertEquals(t, (TranscriptJson.decode(TranscriptJson.encode(t)) as TranscriptJson.Decoded.Ok).transcript)
    }
}
