package io.github.andrepaim.libretto.fake

import io.github.andrepaim.libretto.speech.SpeechFailure
import io.github.andrepaim.libretto.speech.SpeechModel
import io.github.andrepaim.libretto.speech.SpeechModelFailure
import io.github.andrepaim.libretto.speech.SpeechModelState
import io.github.andrepaim.libretto.speech.SpeechPhrase
import io.github.andrepaim.libretto.speech.SpeechProgress
import io.github.andrepaim.libretto.speech.SpeechRequest
import io.github.andrepaim.libretto.speech.SpeechWindow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/** The speech stand-ins keep the real ones' contract, so the queue's and the screens' tests can lean on them. */
class FakeSpeechTest {
    private val request = SpeechRequest(File("/fake/part.mp3"), File("/fake/ggml-tiny.bin"), "en")

    @Test
    fun `the fake recogniser gives each phrase once, in chained windows, the last marked`() = runBlocking {
        val r = FakeRecogniser(durationMs = 300_000, phraseMs = 4_000, windowMs = 120_000)
        val windows = mutableListOf<SpeechWindow>()
        val progress = mutableListOf<SpeechProgress>()
        val done = r.recognise(request, onProgress = { progress += it }) { windows += it }
        assertEquals(listOf(0L to 120_000L, 120_000L to 240_000L, 240_000L to 300_000L), windows.map { it.startMs to it.endMs })
        assertEquals(listOf(false, false, true), windows.map { it.last })
        assertEquals(r.scripted(), windows.flatMap { it.phrases })
        assertEquals(75, done.phrases)
        assertEquals(300_000, progress.last().doneMs)
        assertEquals(listOf(request), r.requests)
    }

    @Test
    fun `the fake recogniser resumes from a start and follows a script`() = runBlocking {
        val r = FakeRecogniser(durationMs = 20_000, windowMs = 10_000)
        r.script = { listOf(SpeechPhrase(1_000, 2_000, "a"), SpeechPhrase(12_000, 15_000, "b")) }
        val windows = mutableListOf<SpeechWindow>()
        r.recognise(request.copy(startMs = 10_000)) { windows += it }
        assertEquals(listOf(SpeechWindow(10_000, 20_000, listOf(SpeechPhrase(12_000, 15_000, "b")), last = true, durationMs = 20_000)), windows)
    }

    @Test
    fun `the fake recogniser fails when told, after the windows given`() = runBlocking {
        val r = FakeRecogniser(durationMs = 600_000, failure = SpeechFailure.Kind.AUDIO, failAfterWindows = 2)
        val windows = mutableListOf<SpeechWindow>()
        try {
            r.recognise(request) { windows += it }
            fail()
        } catch (e: SpeechFailure) {
            assertEquals(SpeechFailure.Kind.AUDIO, e.kind)
        }
        assertEquals(2, windows.size)
    }

    @Test
    fun `the fake recogniser can be cancelled between windows`() = runBlocking {
        val r = FakeRecogniser(durationMs = 3_600_000, windowDelayMs = 50)
        val windows = mutableListOf<SpeechWindow>()
        val job = async(Dispatchers.Default) { r.recognise(request) { windows += it } }
        withTimeout(5_000) { while (windows.isEmpty()) delay(5) }
        withTimeout(1_000) { job.cancelAndJoin() }
        assertTrue(windows.size < 30)
    }

    @Test
    fun `the fake models download, resume after a cancellation, fail when told, and delete`() = runBlocking {
        val m = FakeSpeechModels(stepBytes = 10_000_000, stepDelayMs = 5)
        assertEquals(SpeechModelState.Absent, m.state(SpeechModel.TINY))
        val job = async(Dispatchers.Default) { m.download(SpeechModel.TINY) }
        withTimeout(5_000) { while (m.state(SpeechModel.TINY) !is SpeechModelState.Partial) delay(1) }
        job.cancelAndJoin()
        val partial = m.state(SpeechModel.TINY) as SpeechModelState.Partial
        val seen = mutableListOf<Long>()
        val f = m.download(SpeechModel.TINY) { seen += it }
        assertTrue(seen.first() > partial.bytes)
        assertEquals(SpeechModel.TINY.bytes, seen.last())
        assertEquals(SpeechModelState.Present(f), m.state(SpeechModel.TINY))
        assertEquals(f, m.ready(SpeechModel.TINY))

        m.failure = SpeechModelFailure.Kind.NETWORK
        try {
            m.download(SpeechModel.BASE)
            fail()
        } catch (e: SpeechModelFailure) {
            assertTrue(e.retryable)
        }
        m.delete(SpeechModel.TINY)
        assertEquals(SpeechModelState.Absent, m.state(SpeechModel.TINY))
        m.failure = null
        m.damaged += "base"
        assertTrue(m.state(SpeechModel.BASE) is SpeechModelState.Damaged)
        m.takeIn(SpeechModel.BASE, File("/fake/ggml-base.bin"))
        assertTrue(m.state(SpeechModel.BASE) is SpeechModelState.Present)
        assertEquals(listOf("tiny", "base"), m.models.map { it.id })
    }
}
