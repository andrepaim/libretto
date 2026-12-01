package libretto.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The lookups on testdata/pack/valid.json, whose times are:
 *
 * - file 0, a.mp3 (60 s): checked skip 0-4000; sentence 4 at 4500-6000, 5 at 6500-20000, 6 at 20000-30000
 * - file 1, b.mp3 (50 s): checked skip 0-3500; 8 at 3500-5000, 9 at 5200-15000, 10 at 15500-25000,
 *   11 at 25000-27000, 12 at 28000-33000
 * - file 2, notice.mp3 (20 s): checked skip 0-20000, no sentence
 * - never read aloud: 0 to 3 (front matter), 7 (left out by the reader), 13 (after the recording)
 */
class TimelineTest {
    private val t = Timeline(Fixtures.validPack())
    private val all: (Int) -> Boolean = { true }

    @Test
    fun theSentenceLitIsTheOneWhoseSpanHoldsTheTime() {
        assertNull(t.litAt(0, 0))
        assertEquals(4, t.litAt(0, 4_500))
        assertEquals(4, t.litAt(0, 5_999))
        assertNull(t.litAt(0, 6_000))
        assertEquals(5, t.litAt(0, 6_500))
        // Sentence 5 ends where 6 starts: 6 is lit from its first millisecond.
        assertEquals(6, t.litAt(0, 20_000))
        assertNull(t.litAt(0, 30_000))
        assertNull(t.litAt(0, 59_999))
        assertEquals(12, t.litAt(1, 32_999))
        assertNull(t.litAt(2, 100))
        assertNull(t.litAt(7, 100))
    }

    @Test
    fun textOfAudioFollowsTheDefinition() {
        // Audio without text: the first timed sentence that starts after it in that file.
        assertEquals(4, t.textAt(0, 2_000))
        assertEquals(5, t.textAt(0, 6_200))
        // None after it in that file: the first timed sentence of the next file.
        assertEquals(8, t.textAt(0, 40_000))
        assertEquals(8, t.textAt(0, 70_000))
        // None in this file or after: the last timed sentence of the recording.
        assertEquals(12, t.textAt(1, 40_000))
        assertEquals(12, t.textAt(2, 5_000))
        assertEquals(9, t.textAt(1, 5_200))
    }

    @Test
    fun audioOfASentenceFollowsTheDefinition() {
        assertEquals(AudioOf.At(0, 6_500, 5), t.audioOf(5, all))
        assertEquals(AudioOf.At(1, 28_000, 12), t.audioOf(12, all))
        // Never read aloud: the first timed sentence after it in text order.
        assertEquals(AudioOf.At(1, 3_500, 8), t.audioOf(7, all))
        assertEquals(AudioOf.At(0, 4_500, 4), t.audioOf(0, all))
        // Nothing read aloud after it.
        assertEquals(AudioOf.None, t.audioOf(13, all))
        assertEquals(AudioOf.None, t.audioOf(500, all))
        // Conversions hold only inside linked files.
        assertEquals(AudioOf.NotLinked(0, 6_500, 5), t.audioOf(5) { it == 1 })
        assertEquals(AudioOf.NotLinked(1, 3_500, 8), t.audioOf(7) { it == 0 })
    }

    @Test
    fun sentencesInTextOrder() {
        assertEquals(SentenceTime(1, 5_200, 15_000), t.timeOf(9))
        assertNull(t.timeOf(7))
        assertEquals(8, t.firstTimedAfter(7))
        assertEquals(4, t.firstTimedAfter(-1))
        assertNull(t.firstTimedAfter(12))
        assertEquals(12, t.lastTimedBefore(13))
        assertEquals(6, t.lastTimedBefore(8))
        assertNull(t.lastTimedBefore(4))
        assertEquals(8, t.firstSentenceOf(1))
        assertNull(t.firstSentenceOf(2))
        assertEquals(12, t.lastTimedSentence())
    }

    @Test
    fun checkedSkipsAndAudioWithoutText() {
        assertEquals(Skip(0, 4_000, "notice"), t.skipAt(0, 0))
        assertEquals(Skip(0, 4_000, "notice"), t.skipAt(0, 3_999))
        assertNull(t.skipAt(0, 4_000))
        assertEquals(Skip(0, 20_000, "notice"), t.skipAt(2, 19_999))
        assertNull(t.skipAt(1, 40_000))
        assertEquals(Gap.NOTICE, t.gapAt(0, 1_000))
        assertEquals(Gap.NOT_IN_TEXT, t.gapAt(0, 6_200))
        assertNull(t.gapAt(0, 4_600))
    }

    @Test
    fun filesAreFoundByTheirPlaceInTheRecording() {
        assertEquals(3, t.fileCount)
        assertEquals("2".repeat(40), t.sha1Of(1))
        assertEquals(60_000L, t.durationOf(0))
        assertEquals(Fixtures.validPack().text.edition, t.edition)
    }
}
