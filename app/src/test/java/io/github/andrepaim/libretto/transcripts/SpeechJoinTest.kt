package io.github.andrepaim.libretto.transcripts

import io.github.andrepaim.libretto.fake.FakeRecogniser
import io.github.andrepaim.libretto.fake.FakeSpeechModels
import io.github.andrepaim.libretto.speech.SpeechFailure
import io.github.andrepaim.libretto.speech.SpeechModel
import io.github.andrepaim.libretto.speech.SpeechPhrase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Ignore
import org.junit.Test
import java.io.File
import java.io.IOException
import libretto.core.transcript.AudioIdentity
import libretto.core.transcript.PartTranscript
import libretto.core.transcript.SpeechModel as KeptModel

/** The speech code joined to the queue's seams: windows, tags, lengths, failures, and which model is ready. */
class SpeechJoinTest {
    private val tiny = ReadyModel(KeptModel("tiny", SpeechModel.TINY.sha256), File("/fake/speech/models/ggml-tiny.bin"))
    private fun request(start: Long = 0, language: String? = "en") = RecognitionRequest(File("/fake/0.mp3"), tiny, language, start)

    @Test fun windowsArriveWithTheirEndsAsCheckpointsAndTheFileLengthAtTheEnd() = runBlocking {
        val speech = FakeRecogniser(durationMs = 300_000, phraseMs = 4_000, windowMs = 120_000)
        val windows = ArrayList<RecognisedWindow>()
        val progress = ArrayList<Long>()
        val length = SpeechPartRecogniser(speech).recognise(request(), { windows += it }) { progress += it }
        assertEquals(300_000L, length)
        assertEquals(listOf(120_000L, 240_000L, 300_000L), windows.map { it.throughMs })
        // The header's length while it is ahead; the end as decoded on the last window.
        assertEquals(listOf<Long?>(300_000, 300_000, 300_000), windows.map { it.durationMs })
        assertEquals(speech.scripted().map { it.text }, windows.flatMap { it.phrases }.map { it.text })
        assertEquals(300_000L, progress.last())
        // The request is the speech code's: the model's file, the language, the start.
        val asked = speech.requests.single()
        assertEquals(tiny.file, asked.model)
        assertEquals("en", asked.language)
        assertEquals(0L, asked.startMs)
    }

    @Test fun aResumedRunStartsWhereTheLastWindowEnded() = runBlocking {
        val speech = FakeRecogniser(durationMs = 300_000, windowMs = 120_000)
        val windows = ArrayList<RecognisedWindow>()
        SpeechPartRecogniser(speech).recognise(request(start = 120_000, language = null), { windows += it })
        assertEquals(120_000L, speech.requests.single().startMs)
        assertNull(speech.requests.single().language)
        assertTrue(windows.flatMap { it.phrases }.all { it.startMs >= 120_000 })
    }

    @Test fun aHeaderThatSaysLessThanWasHeardIsNotGivenAsTheLength() = runBlocking {
        // A window past what the header says: its length is not known until the end.
        val speech = FakeRecogniser(durationMs = 300_000, windowMs = 120_000)
        speech.script = { listOf(SpeechPhrase(1_000, 2_000, "One.")) }
        val inner = object : io.github.andrepaim.libretto.speech.Recogniser by speech {
            override suspend fun recognise(
                request: io.github.andrepaim.libretto.speech.SpeechRequest,
                onProgress: (io.github.andrepaim.libretto.speech.SpeechProgress) -> Unit,
                onWindow: suspend (io.github.andrepaim.libretto.speech.SpeechWindow) -> Unit,
            ) = speech.recognise(request, onProgress) { w -> onWindow(w.copy(durationMs = 100_000)) }
        }
        val windows = ArrayList<RecognisedWindow>()
        SpeechPartRecogniser(inner).recognise(request(), { windows += it })
        assertEquals(listOf<Long?>(null, null, 300_000), windows.map { it.durationMs })
    }

    @Ignore("issue pending: a header length shorter than the audio drops phrases from a finished part")
    @Test fun aHeaderShorterThanTheAudioLosesNoPhraseOnceSavedAsTheQueueSavesIt() = runBlocking {
        // A 300-second part whose header says 60 seconds (a VBR MP3 without a Xing header), heard
        // in 30-second windows: the first windows end before the header's end, the later ones after it.
        val speech = FakeRecogniser(durationMs = 300_000, phraseMs = 4_000, windowMs = 30_000)
        val inner = object : io.github.andrepaim.libretto.speech.Recogniser by speech {
            override suspend fun recognise(
                request: io.github.andrepaim.libretto.speech.SpeechRequest,
                onProgress: (io.github.andrepaim.libretto.speech.SpeechProgress) -> Unit,
                onWindow: suspend (io.github.andrepaim.libretto.speech.SpeechWindow) -> Unit,
            ) = speech.recognise(request, onProgress) { w -> onWindow(w.copy(durationMs = 60_000)) }
        }
        // Each window kept, then the end, exactly as TranscriptQueue.runPart keeps them.
        var t = PartTranscript.begin("90001", 0, "0.mp3", AudioIdentity(null, null), tiny.model, "en")
        val length = SpeechPartRecogniser(inner).recognise(request(), { w -> t = t.withWindow(w.phrases, w.throughMs, w.durationMs, w.detectedLanguage) })
        t = t.finished(length)
        assertTrue(t.complete)
        assertEquals(300_000L, t.durationMs)
        assertEquals(speech.scripted().map { it.text }, t.phrases.map { it.text })
    }

    @Test fun theRecognisersTagsAndEmptyPhrasesAreNotKept() = runBlocking {
        val speech = FakeRecogniser(durationMs = 20_000, windowMs = 120_000)
        speech.script = {
            listOf(
                SpeechPhrase(0, 1_000, "[BLANK_AUDIO]"),
                SpeechPhrase(1_000, 3_000, "[MUSIC] Chapter one."),
                SpeechPhrase(3_000, 4_000, "(upbeat music)"),
                SpeechPhrase(4_000, 6_000, "The ferry left at dawn."),
            )
        }
        val windows = ArrayList<RecognisedWindow>()
        SpeechPartRecogniser(speech).recognise(request(), { windows += it })
        assertEquals(listOf("Chapter one.", "The ferry left at dawn."), windows.flatMap { it.phrases }.map { it.text })
        assertEquals(listOf(1_000L, 4_000L), windows.flatMap { it.phrases }.map { it.startMs })
    }

    @Test fun eachSpeechFailureBecomesTheQueuesKind() = runBlocking {
        val expected = mapOf(
            SpeechFailure.Kind.AUDIO to RecognitionFailure.Kind.DAMAGED_AUDIO,
            SpeechFailure.Kind.MODEL to RecognitionFailure.Kind.NO_MODEL,
            SpeechFailure.Kind.LANGUAGE to RecognitionFailure.Kind.RECOGNISER,
            SpeechFailure.Kind.RECOGNITION to RecognitionFailure.Kind.RECOGNISER,
        )
        for ((speechKind, queueKind) in expected) {
            val speech = FakeRecogniser(durationMs = 300_000, windowMs = 120_000, failure = speechKind, failAfterWindows = 1)
            val windows = ArrayList<RecognisedWindow>()
            try {
                SpeechPartRecogniser(speech).recognise(request(), { windows += it })
                fail("$speechKind did not fail")
            } catch (e: RecognitionFailure) {
                assertEquals(speechKind.name, queueKind, e.kind)
                assertTrue(e.cause is SpeechFailure)
            }
            // What came before the failure was delivered.
            assertEquals(1, windows.size)
        }
    }

    @Test fun noRoomToKeepAWindowPassesThroughUnchanged() = runBlocking {
        val speech = FakeRecogniser(durationMs = 300_000, windowMs = 120_000)
        val full = IOException("no space left")
        try {
            SpeechPartRecogniser(speech).recognise(request(), { throw full })
            fail("no failure")
        } catch (e: IOException) {
            assertSame(full, e)
        }
    }

    @Test fun cancellingStopsTheRecognition() = runBlocking {
        val speech = FakeRecogniser(durationMs = 3_000_000, windowMs = 120_000, windowDelayMs = 50)
        val windows = ArrayList<RecognisedWindow>()
        val job = async(Dispatchers.Default) { SpeechPartRecogniser(speech).recognise(request(), { windows += it }) }
        delay(120)
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
        try {
            job.await()
            fail("not cancelled")
        } catch (_: CancellationException) {
        }
        assertTrue(windows.size < 25)
    }

    @Test fun theGateGivesTheChosenModelOnlyWhenItIsOnThePhone() = runBlocking {
        val models = FakeSpeechModels()
        var chosen: String? = "base"
        val gate = ChosenModelGate(models) { chosen }
        assertNull(gate.ready())
        // Another model on the phone does not stand in for the one chosen.
        models.present += "tiny"
        assertNull(gate.ready())
        models.present += "base"
        val ready = gate.ready()!!
        assertEquals(KeptModel("base", SpeechModel.BASE.sha256), ready.model)
        assertEquals(models.file(SpeechModel.BASE), ready.file)
        // A damaged file is not a model.
        models.damaged += "base"
        assertNull(gate.ready())
        // None chosen yet (a model taken in from a file): any model on the phone, Tiny first.
        chosen = null
        assertEquals("tiny", gate.ready()!!.model.name)
        models.present.clear()
        assertNull(gate.ready())
    }
}
