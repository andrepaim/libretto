package libretto.core.transcript

import libretto.core.transcript.TranscriptFixtures.MODEL
import libretto.core.transcript.TranscriptFixtures.SHA1_A
import libretto.core.transcript.TranscriptFixtures.p
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the recogniser delivers, window by window, made into a valid transcript: the recogniser
 * may be loose (overlaps at a window's edge, phrases past it, spaces, blanks); the file never is.
 */
class TranscriptWindowsTest {
    private fun begin() = PartTranscript.begin("90001", 0, "a.mp3", AudioIdentity(10, SHA1_A), MODEL, "en")

    @Test fun windowsAreAppendedAndTheEndIsMarked() {
        val t = begin()
            .withWindow(listOf(p(0, 900, " One. "), p(1000, 1800, "Two.")), throughMs = 2000, durationMs = 5000)
            .withWindow(listOf(p(2100, 3000, "Three.")), throughMs = 4000)
        assertEquals(listOf("One.", "Two.", "Three."), t.phrases.map { it.text })
        assertEquals(4000, t.throughMs)
        assertEquals(5000L, t.durationMs)
        assertFalse(t.complete)
        val done = t.finished(durationMs = null)
        assertTrue(done.complete)
        assertEquals(5000, done.throughMs)
    }

    @Test fun overlapsAtAWindowEdgeAreTrimmedAndRepeatsDropped() {
        val t = begin()
            .withWindow(listOf(p(0, 900, "One."), p(800, 1500, "Two."), p(1400, 1450, "again")), throughMs = 2000)
            // The next window starts a little early and hears "Two." again.
            .withWindow(listOf(p(900, 1500, "Two."), p(1450, 2600, "Three.")), throughMs = 3000)
        assertEquals(listOf(p(0, 900, "One."), p(900, 1500, "Two."), p(1500, 2600, "Three.")), t.phrases)
    }

    @Test fun blanksAreDroppedAndPhrasesPastTheWindowAreCut() {
        val t = begin().withWindow(
            listOf(p(0, 100, "   "), p(200, 100, "Backwards."), p(300, 2500, "Long."), p(2100, 2200, "Beyond.")),
            throughMs = 2000,
        )
        // A phrase that ends before it starts is given no length; one past the window is cut at its end.
        assertEquals(listOf(p(200, 200, "Backwards."), p(300, 2000, "Long.")), t.phrases)
    }

    @Test fun aWindowNeverTakesRecognitionBack() {
        val t = begin().withWindow(listOf(p(0, 900, "One.")), throughMs = 2000).withWindow(emptyList(), throughMs = 1000)
        assertEquals(2000, t.throughMs)
    }

    @Test fun nothingPassesTheEndOfTheAudio() {
        val t = begin().withWindow(listOf(p(0, 900, "One."), p(950, 1300, "Two.")), throughMs = 1500, durationMs = 1000)
        assertEquals(1000, t.throughMs)
        assertEquals(p(950, 1000, "Two."), t.phrases.last())
        val done = begin().withWindow(listOf(p(0, 900, "One."), p(950, 1300, "Two.")), throughMs = 1500).finished(durationMs = 1000)
        assertEquals(1000, done.throughMs)
        assertEquals(1000, done.phrases.last().endMs)
    }

    @Test fun aLengthThatALaterWindowPassesWasAGuessAndCutsNothing() {
        // The file's header said 3 s; the audio goes on (issue #73).
        val t = begin()
            .withWindow(listOf(p(0, 900, "One.")), throughMs = 2000, durationMs = 3000)
            .withWindow(listOf(p(2100, 2900, "Two."), p(3500, 4000, "Three.")), throughMs = 5000)
        assertEquals(listOf("One.", "Two.", "Three."), t.phrases.map { it.text })
        assertEquals(5000, t.throughMs)
        assertEquals(null, t.durationMs)
        val done = t.withWindow(listOf(p(5200, 5800, "Four.")), throughMs = 6000, durationMs = 6000).finished(6000)
        assertTrue(done.complete)
        assertEquals(listOf("One.", "Two.", "Three.", "Four."), done.phrases.map { it.text })
        assertEquals(6000L, done.durationMs)
    }

    @Test fun resumingFromTheCheckpointGivesWhatOneRunGives() {
        val all = listOf(p(0, 900, "One."), p(1000, 1900, "Two."), p(2000, 2900, "Three."), p(3000, 3900, "Four."))
        val oneRun = begin().withWindow(all.take(2), 2000, 4000).withWindow(all.drop(2), 4000).finished(4000)
        val saved = TranscriptJson.encode(begin().withWindow(all.take(2), 2000, 4000))
        val back = (TranscriptJson.decode(saved) as TranscriptJson.Decoded.Ok).transcript
        assertEquals(2000, back.throughMs)
        val resumed = back.withWindow(all.drop(2), 4000).finished(4000)
        assertEquals(oneRun, resumed)
    }

    @Test fun theDetectedLanguageIsKept() {
        val t = PartTranscript.begin("90001", 0, "a.mp3", AudioIdentity(10, SHA1_A), MODEL, null)
            .withWindow(listOf(p(0, 10, "Hallo.")), 100, detected = "de")
        assertEquals("de", t.detected)
        assertEquals(null, t.language)
    }

    @Test fun percentDone() {
        val t = begin().withWindow(emptyList(), 2500, 10_000)
        assertEquals(25, t.percent())
        // Without a measured length, the part's stated length is used; without either, nothing is known.
        assertEquals(50, begin().withWindow(emptyList(), 2500).percent(fallbackDurationMs = 5000))
        assertEquals(0, begin().withWindow(emptyList(), 2500).percent())
        assertEquals(100, t.finished(null).percent())
    }
}
