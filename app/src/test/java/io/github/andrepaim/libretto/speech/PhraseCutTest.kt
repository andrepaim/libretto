package io.github.andrepaim.libretto.speech

import org.junit.Assert.assertEquals
import org.junit.Test

/** Where one window's phrases end and the next window starts. */
class PhraseCutTest {
    private val rules = SpeechWindows(firstMs = 30_000, nextMs = 120_000, minAdvanceMs = 5_000, silentOverlapMs = 2_000)

    private fun p(start: Long, end: Long, text: String = "w$start") = SpeechPhrase(start, end, text)

    @Test
    fun `the last phrase of a window that did not reach the end is heard again in the next`() {
        val cut = PhraseCut.cut(listOf(p(0, 4_000), p(4_000, 9_000), p(9_000, 30_000, "cut short")), startMs = 60_000, lengthMs = 30_000, ended = false, rules)
        assertEquals(listOf(p(60_000, 64_000, "w0"), p(64_000, 69_000, "w4000")), cut.phrases)
        assertEquals(69_000, cut.nextMs)
    }

    @Test
    fun `the window that reached the end keeps everything, up to the end of the audio`() {
        val cut = PhraseCut.cut(listOf(p(0, 4_000), p(4_000, 12_000)), startMs = 100_000, lengthMs = 10_500, ended = true, rules)
        assertEquals(listOf(p(100_000, 104_000, "w0"), p(104_000, 110_500, "w4000")), cut.phrases)
        assertEquals(110_500, cut.nextMs)
    }

    @Test
    fun `a last phrase that starts too close to the window's start is kept, so the work moves on`() {
        val cut = PhraseCut.cut(listOf(p(1_000, 30_000, "one long phrase")), startMs = 0, lengthMs = 30_000, ended = false, rules)
        assertEquals(listOf(p(1_000, 30_000, "one long phrase")), cut.phrases)
        assertEquals(30_000, cut.nextMs)
    }

    @Test
    fun `a window with no phrase moves on, hearing its last seconds again`() {
        val cut = PhraseCut.cut(emptyList(), startMs = 0, lengthMs = 120_000, ended = false, rules)
        assertEquals(emptyList<SpeechPhrase>(), cut.phrases)
        assertEquals(118_000, cut.nextMs)
    }

    @Test
    fun `blank phrases are dropped and text is trimmed`() {
        val cut = PhraseCut.cut(listOf(p(0, 1_000, "  "), p(1_000, 2_000, " Hello there. ")), startMs = 0, lengthMs = 5_000, ended = true, rules)
        assertEquals(listOf(p(1_000, 2_000, "Hello there.")), cut.phrases)
    }

    @Test
    fun `times are kept inside the window and never go back`() {
        val cut = PhraseCut.cut(
            listOf(p(0, 3_000, "a"), p(2_900, 2_950, "b"), p(5_000, 99_000, "c")),
            startMs = 10_000, lengthMs = 20_000, ended = true, rules,
        )
        assertEquals(listOf(p(10_000, 13_000, "a"), p(13_000, 13_000, "b"), p(15_000, 30_000, "c")), cut.phrases)
    }

    @Test
    fun `a kept phrase never runs past the start of the next window`() {
        val cut = PhraseCut.cut(listOf(p(0, 8_000, "a"), p(7_500, 30_000, "b")), startMs = 0, lengthMs = 30_000, ended = false, rules)
        assertEquals(listOf(p(0, 8_000, "a")), cut.phrases)
        assertEquals(8_000, cut.nextMs)
    }
}
