package libretto.core

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class PositionCodecTest {
    private val full = Position(
        recording = "100",
        audio = AudioPlace("100", 1, "b".repeat(40), 12_345),
        text = TextPlace(World.E, 6, Quote("before “quoted” 😀", "Curiouser and\ncuriouser", "after\\back"), ChapterRef("Chapter II", 1)),
        lastSet = LastSet(Which.TEXT, SetBy.READING, 1_700_000_000_000),
        changedAt = 1_700_000_000_001,
        memory = mapOf("200" to AudioPlace("200", 0, "c".repeat(40), 7), "300" to AudioPlace("300", 3, "d".repeat(40), 0)),
        views = mapOf(ViewKey.Edition(World.E) to ViewPlace(9, 5), ViewKey.Transcript("300", 1, "e".repeat(40)) to ViewPlace(2, 6)),
        lostText = TextPlace(World.E2, 3, Quote("", "", ""), null),
    )

    private fun refused(s: String, reason: PositionCodec.Reason) {
        when (val d = PositionCodec.decode(s)) {
            is PositionCodec.Decoded.Ok -> fail("accepted: $s")
            is PositionCodec.Decoded.Refused -> {
                assertEquals(s, reason, d.reason)
                assertTrue(d.message.isNotEmpty())
            }
        }
    }

    @Test
    fun aPositionRoundTrips() {
        for (p in listOf(full, Position(), Position(recording = "1"), full.copy(text = full.text!!.copy(chapter = ChapterRef("X", null))))) {
            val s = PositionCodec.encode(p)
            assertEquals(PositionCodec.Decoded.Ok(p), PositionCodec.decode(s))
            assertEquals(s, PositionCodec.encode((PositionCodec.decode(s) as PositionCodec.Decoded.Ok).position))
        }
    }

    @Test
    fun aChaptersNumberIsStoredAndAPlaceStoredWithoutOneIsStillRead() {
        val numbered = full.copy(text = full.text!!.copy(chapter = ChapterRef("Chapter II", 1, 1)))
        val s = PositionCodec.encode(numbered)
        assertTrue(s, s.contains("\"chapter\":{\"title\":\"Chapter II\",\"level\":1,\"number\":1}"))
        assertEquals(PositionCodec.Decoded.Ok(numbered), PositionCodec.decode(s))
        // Stored before chapters had numbers: read, with no number.
        val old = s.replace(",\"number\":1", "")
        assertEquals(PositionCodec.Decoded.Ok(full), PositionCodec.decode(old))
        refused(s.replace("\"number\":1", "\"number\":-1"), PositionCodec.Reason.DAMAGED)
        refused(s.replace("\"number\":1", "\"number\":\"1\""), PositionCodec.Reason.DAMAGED)
    }

    @Test
    fun theStoredFormIsStableAndSaysItsVersion() {
        val s = PositionCodec.encode(Position(recording = "100", audio = AudioPlace("100", 0, "a".repeat(40), 5)))
        assertEquals(
            "{\"libretto_position\":1,\"recording\":\"100\",\"audio\":{\"recording\":\"100\",\"file\":0,\"sha1\":\"${"a".repeat(40)}\",\"ms\":5}," +
                "\"text\":null,\"last_set\":null,\"changed_at\":null,\"memory\":[],\"views\":[],\"lost_text\":null}",
            s,
        )
    }

    @Test
    fun anOlderNewerOrForeignValueIsRefused() {
        val s = PositionCodec.encode(full)
        refused(s.replace("\"libretto_position\":1", "\"libretto_position\":0"), PositionCodec.Reason.UNKNOWN_VERSION)
        refused(s.replace("\"libretto_position\":1", "\"libretto_position\":2"), PositionCodec.Reason.UNKNOWN_VERSION)
        refused(s.replace("\"libretto_position\":1", "\"libretto_position\":\"1\""), PositionCodec.Reason.UNKNOWN_VERSION)
        refused(s.replace("\"libretto_position\":1,", ""), PositionCodec.Reason.NOT_A_POSITION)
        refused("[1]", PositionCodec.Reason.NOT_A_POSITION)
        refused("", PositionCodec.Reason.NOT_JSON)
        refused("{\"libretto_position\":1", PositionCodec.Reason.NOT_JSON)
    }

    @Test
    fun aDamagedValueIsRefusedNotHalfRead() {
        val s = PositionCodec.encode(full)
        for (bad in listOf(
            s.replace("\"ms\":12345", "\"ms\":-1"),
            s.replace("\"ms\":12345", "\"ms\":1.5"),
            s.replace("\"file\":1", "\"file\":\"1\""),
            s.replace("\"sha1\":\"${"b".repeat(40)}\"", "\"sha1\":\"B\""),
            s.replace("\"which\":\"text\"", "\"which\":\"book\""),
            s.replace("\"by\":\"reading\"", "\"by\":null"),
            s.replace(",\"lost_text\":", ",\"lost\":"),
            s.replace("\"sentence\":6", "\"sentence\":-6"),
            s.replace("\"text_sha256\":\"${"e".repeat(64)}\"", "\"text_sha256\":\"e\""),
            s.replace("\"recording\":\"300\"", "\"recording\":\"200\""), // two memories of one recording
            s.replace(Regex("\"memory\":\\[.*?],\"views\""), "\"memory\":{},\"views\""),
            s.replace("\"opening\":", "\"opening_words\":"),
        )) refused(bad, PositionCodec.Reason.DAMAGED)
    }

    @Test
    fun noTruncationOrFlippedByteEverCrashesOrIsHalfRead() {
        val s = PositionCodec.encode(full)
        for (n in s.indices) {
            val d = PositionCodec.decode(s.substring(0, n))
            assertTrue("prefix $n accepted", d is PositionCodec.Decoded.Refused)
        }
        val random = Random(20261201)
        repeat(3_000) {
            val chars = s.toCharArray()
            val i = random.nextInt(chars.size)
            chars[i] = "{}[]\":,0123456789abcxyz-. \\".random(random)
            when (val d = PositionCodec.decode(String(chars))) {
                is PositionCodec.Decoded.Ok -> assertEquals(d.position, (PositionCodec.decode(PositionCodec.encode(d.position)) as PositionCodec.Decoded.Ok).position)
                is PositionCodec.Decoded.Refused -> {}
            }
        }
    }
}
