package io.github.andrepaim.libretto.fake

import io.github.andrepaim.libretto.transcripts.TranscriptProgress
import io.github.andrepaim.libretto.transcripts.Wait
import io.github.andrepaim.libretto.transcripts.WholeState
import org.junit.Assert.assertEquals
import org.junit.Test

/** The screens' stand-in for transcripts: what is set is what is shown, and what is asked is recorded. */
class FakeTranscriptsTest {
    @Test fun setAndAsked() {
        val t = FakeTranscripts()
        assertEquals(WholeState.None, t.status("90001").value.whole)
        t.make("90001")
        assertEquals(WholeState.Queued(Wait.TURN), t.status("90001").value.whole)
        t.set(TranscriptProgress("90001", percent = 40, whole = WholeState.Running(1, 40), requested = true, known = true))
        t.cancel("90001")
        assertEquals(WholeState.Partly(40), t.status("90001").value.whole)
        t.remove("90001")
        assertEquals(WholeState.None, t.status("90001").value.whole)
        t.listening("90001", 2)
        assertEquals("90001" to 2, t.listeningAt)
        assertEquals(listOf("make 90001", "cancel 90001", "remove 90001"), t.asked)
    }
}
