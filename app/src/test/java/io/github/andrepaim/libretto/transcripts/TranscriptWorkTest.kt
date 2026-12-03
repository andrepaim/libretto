package io.github.andrepaim.libretto.transcripts

import io.github.andrepaim.libretto.download.NetworkAccess
import io.github.andrepaim.libretto.fake.FakePartRecogniser
import io.github.andrepaim.libretto.fake.FakeSpeechModels
import io.github.andrepaim.libretto.fake.FakeTranscriptAudio
import io.github.andrepaim.libretto.fake.InMemorySettings
import io.github.andrepaim.libretto.recordings.PartInfo
import io.github.andrepaim.libretto.recordings.RecordingInfo
import io.github.andrepaim.libretto.speech.SpeechModel
import io.github.andrepaim.libretto.speech.SpeechModelFailure
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import libretto.core.transcript.AudioIdentity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The service's decisions, without Android: when it is started and when it stops, a wake that
 * comes while it serves, a refused start, Android's time limit, and the speech model's download
 * with the network rule. Each part is four seconds, recognised in windows of a second.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TranscriptWorkTest {
    @get:Rule val tmp = TemporaryFolder()

    private val wifi = NetworkAccess(blocked = false, metered = false)
    private val mobile = NetworkAccess(blocked = false, metered = true)

    private inner class Rig(test: TestScope, startsAllowed: Boolean = true, modelOnPhone: Boolean = true) {
        val dispatcher = StandardTestDispatcher(test.testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val settings = InMemorySettings()
        val models = FakeSpeechModels(stepBytes = 20_000_000, stepDelayMs = 100)
        val net = MutableStateFlow<NetworkAccess?>(wifi)
        var starts = 0
        var allowed = startsAllowed
        val audio = FakeTranscriptAudio()
        val recogniser = FakePartRecogniser(lengthOf = { 4_000 })
        val work = TranscriptWork(scope, models, settings, { net.value }, net, { starts++; allowed }, File(tmp.root, "transcripts"), io = dispatcher)
        val store = TranscriptStore(File(tmp.root, "transcripts"), dispatcher)
        val queue = TranscriptQueue(File(tmp.root, "transcripts/queue.json"), store, audio, recogniser, work.gate, scope, dispatcher, work)

        init {
            work.attach(queue)
            if (modelOnPhone) models.present += "tiny"
            settings.setSpeechModel("tiny")
        }

        fun recording(id: String, parts: Int) {
            val info = RecordingInfo(id, "Book $id", listOf("Author"), emptyList(), (0 until parts).map { PartInfo("$it.mp3", null, "https://archive.test/$it", 4_000) }, language = "English")
            audio.put(info, (0 until parts).map { p ->
                val f = File(tmp.root, "audio/$id/$p.mp3").apply { parentFile.mkdirs(); writeText("audio $id $p") }
                AudioOnPhone(f, AudioIdentity(f.length(), null))
            })
        }

        fun made(id: String) = queue.status(id)
    }

    private fun rig(test: TestScope, startsAllowed: Boolean = true, modelOnPhone: Boolean = true) = Rig(test, startsAllowed, modelOnPhone)

    private fun TestScope.watch(r: Rig, id: String) = launch { r.made(id).collect {} }

    @Test fun aWakeStartsTheServiceOnceAndServeRunsTheQueueToItsEnd() = runTest {
        val r = rig(this)
        r.recording("90001", 2)
        val w = watch(r, "90001")
        r.queue.make("90001")
        advanceUntilIdle()
        assertEquals(1, r.starts)
        // Further wakes before the service serves do not start it again.
        r.work.wake()
        r.work.wake()
        assertEquals(1, r.starts)
        r.work.serve()
        advanceUntilIdle()
        assertEquals(WholeState.Done, r.made("90001").value.whole)
        assertFalse(r.work.isServing)
        // Work that arrives after the service stopped starts it again.
        r.recording("90002", 1)
        r.queue.make("90002")
        advanceUntilIdle()
        assertEquals(2, r.starts)
        w.cancel()
        r.scope.cancel()
    }

    @Test fun aWakeWhileServingIsServedBeforeServeReturns() = runTest {
        val r = rig(this)
        r.recording("90001", 1)
        r.recording("90002", 1)
        val w = watch(r, "90002")
        val hold = CompletableDeferred<Unit>()
        r.recogniser.gate = { req, ms -> if (req.audio.parentFile.name == "90001" && ms == 2_000L) hold.await() }
        r.queue.make("90001")
        advanceUntilIdle()
        val serving = launch { r.work.serve() }
        advanceUntilIdle()
        assertTrue(r.work.isServing)
        r.queue.make("90002")
        advanceUntilIdle()
        assertEquals("no second service while one serves", 1, r.starts)
        hold.complete(Unit)
        advanceUntilIdle()
        assertTrue(serving.isCompleted)
        assertEquals(listOf("90001", "90002"), r.recogniser.requests.map { it.audio.parentFile.name }.distinct())
        assertEquals(WholeState.Done, r.made("90002").value.whole)
        w.cancel()
        r.scope.cancel()
    }

    @Test fun aRefusedStartIsServedInThisProcess() = runTest {
        val r = rig(this, startsAllowed = false)
        r.recording("90001", 1)
        val w = watch(r, "90001")
        r.queue.make("90001")
        advanceUntilIdle()
        assertEquals(1, r.starts)
        assertEquals(WholeState.Done, r.made("90001").value.whole)
        w.cancel()
        r.scope.cancel()
    }

    @Test fun atAndroidsTimeLimitTheWorkStopsAtAWindowAndGoesOnWhenTheAppIsOpened() = runTest {
        val r = rig(this)
        r.recording("90001", 1)
        val w = watch(r, "90001")
        val hold = CompletableDeferred<Unit>()
        r.recogniser.gate = { _, ms -> if (ms == 2_000L && !hold.isCompleted) hold.await() }
        r.queue.make("90001")
        advanceUntilIdle()
        val serving = launch { r.work.serve() }
        advanceUntilIdle()
        // The service's onTimeout: the work is held, the serve cancelled.
        r.work.timedOut()
        serving.cancel()
        advanceUntilIdle()
        assertFalse(r.work.isServing)
        val kept = r.store.get("90001", 0)!!
        assertEquals("the windows made before the limit are kept", 2_000L, kept.throughMs)
        val startsBefore = r.starts
        r.queue.wake()
        advanceUntilIdle()
        assertEquals("nothing starts while Android's limit holds", startsBefore, r.starts)
        assertTrue(r.work.isHeld)
        // The person opens the app.
        hold.complete(Unit)
        r.work.appInFront()
        advanceUntilIdle()
        assertEquals(startsBefore + 1, r.starts)
        r.work.serve()
        advanceUntilIdle()
        assertEquals(WholeState.Done, r.made("90001").value.whole)
        assertEquals(listOf(0L, 2_000L), r.recogniser.requests.map { it.startMs })
        w.cancel()
        r.scope.cancel()
    }

    @Test fun theChosenModelIsDownloadedOnWifiAndThenTheTranscriptIsMade() = runTest {
        val r = rig(this, modelOnPhone = false)
        r.recording("90001", 1)
        val w = watch(r, "90001")
        val phases = ArrayList<WorkPhase>()
        val p = launch { r.work.phase.collect { phases += it } }
        r.queue.make("90001")
        advanceUntilIdle()
        r.work.serve()
        advanceUntilIdle()
        assertEquals(listOf("tiny"), r.models.downloads)
        assertEquals(WholeState.Done, r.made("90001").value.whole)
        assertEquals(ModelDownload.None, r.work.download.value)
        assertTrue(phases.any { it is WorkPhase.Model })
        assertTrue(phases.any { it is WorkPhase.Recognising && it.recording == "90001" })
        assertEquals(WorkPhase.Idle, phases.last())
        p.cancel()
        w.cancel()
        r.scope.cancel()
    }

    @Test fun onMobileDataTheModelWaitsForWifiUnlessAllowed() = runTest {
        val r = rig(this, modelOnPhone = false)
        r.net.value = mobile
        r.recording("90001", 1)
        val w = watch(r, "90001")
        r.queue.make("90001")
        advanceUntilIdle()
        r.work.serve()
        advanceUntilIdle()
        assertEquals(ModelDownload.Waiting(SpeechModel.TINY, forWifi = true), r.work.download.value)
        assertEquals(WholeState.Queued(Wait.MODEL), r.made("90001").value.whole)
        assertEquals(emptyList<String>(), r.models.downloads)
        assertFalse(r.work.isServing)
        // Wi-Fi comes back: the service is started again and the download goes on.
        val before = r.starts
        r.net.value = wifi
        advanceUntilIdle()
        assertEquals(before + 1, r.starts)
        r.work.serve()
        advanceUntilIdle()
        assertEquals(WholeState.Done, r.made("90001").value.whole)
        w.cancel()
        r.scope.cancel()
    }

    @Test fun useMobileDataLetsTheModelDownloadThere() = runTest {
        val r = rig(this, modelOnPhone = false)
        r.net.value = mobile
        r.recording("90001", 1)
        val w = watch(r, "90001")
        r.queue.make("90001")
        advanceUntilIdle()
        r.work.serve()
        advanceUntilIdle()
        assertTrue(r.work.download.value is ModelDownload.Waiting)
        r.work.useMobileData()
        advanceUntilIdle()
        assertTrue(r.settings.speechModelMobileData.value)
        r.work.serve()
        advanceUntilIdle()
        assertEquals(WholeState.Done, r.made("90001").value.whole)
        w.cancel()
        r.scope.cancel()
    }

    @Test fun aFailedDownloadWaitsForTryAgain() = runTest {
        val r = rig(this, modelOnPhone = false)
        r.models.failure = SpeechModelFailure.Kind.UNAVAILABLE
        r.recording("90001", 1)
        val w = watch(r, "90001")
        r.queue.make("90001")
        advanceUntilIdle()
        r.work.serve()
        advanceUntilIdle()
        assertEquals(ModelDownload.Failed(SpeechModel.TINY, SpeechModelFailure.Kind.UNAVAILABLE), r.work.download.value)
        // Serving again without "Try again" does not download again.
        r.work.serve()
        advanceUntilIdle()
        assertEquals(1, r.models.downloads.size)
        r.models.failure = null
        r.work.retryDownload()
        advanceUntilIdle()
        r.work.serve()
        advanceUntilIdle()
        assertEquals(WholeState.Done, r.made("90001").value.whole)
        w.cancel()
        r.scope.cancel()
    }

    @Test fun aConnectionLostWithTheNetworkWaitsForItAndGoesOnFromThePartialFile() = runTest {
        val r = rig(this, modelOnPhone = false)
        r.recording("90002", 1)
        val w = watch(r, "90002")
        r.models.partial["tiny"] = 40_000_000
        r.models.failure = SpeechModelFailure.Kind.NETWORK
        r.queue.make("90002")
        advanceUntilIdle()
        val serving = launch { r.work.serve() }
        testScheduler.runCurrent()
        assertEquals(ModelDownload.Running(SpeechModel.TINY, 40_000_000), r.work.download.value)
        // The network goes while the download is under way: it fails, and waits for a network.
        r.net.value = null
        advanceUntilIdle()
        assertTrue(serving.isCompleted)
        assertEquals(ModelDownload.Waiting(SpeechModel.TINY, forWifi = false), r.work.download.value)
        r.models.failure = null
        val before = r.starts
        r.net.value = wifi
        advanceUntilIdle()
        assertEquals(before + 1, r.starts)
        r.work.serve()
        advanceUntilIdle()
        assertEquals(WholeState.Done, r.made("90002").value.whole)
        w.cancel()
        r.scope.cancel()
    }

    @Test fun cancellingTheOnlyTranscriptStopsTheModelsDownloadAndKeepsThePartialFile() = runTest {
        val r = rig(this, modelOnPhone = false)
        r.recording("90001", 1)
        r.queue.make("90001")
        advanceUntilIdle()
        val serving = launch { r.work.serve() }
        testScheduler.advanceTimeBy(250)
        testScheduler.runCurrent()
        assertTrue(r.work.download.value is ModelDownload.Running)
        r.queue.cancel("90001")
        advanceUntilIdle()
        assertTrue(serving.isCompleted)
        assertEquals(ModelDownload.None, r.work.download.value)
        assertTrue((r.models.partial["tiny"] ?: 0) > 0)
        assertFalse("tiny" in r.models.present)
        r.scope.cancel()
    }

    @Test fun deletingTheChosenModelForgetsTheChoice() = runTest {
        val r = rig(this)
        advanceUntilIdle()
        assertEquals(SpeechModel.TINY, r.work.chosen.value)
        r.work.delete(SpeechModel.TINY)
        advanceUntilIdle()
        assertNull(r.work.chosen.value)
        assertFalse("tiny" in r.models.present)
        assertTrue(r.work.models.value.none { it.state is io.github.andrepaim.libretto.speech.SpeechModelState.Present })
        r.scope.cancel()
    }

    @Test fun theNotificationsCancelStopsTheRecordingBeingMade() = runTest {
        val r = rig(this)
        r.recording("90001", 1)
        val w = watch(r, "90001")
        val hold = CompletableDeferred<Unit>()
        r.recogniser.gate = { _, ms -> if (ms == 1_000L) hold.await() }
        r.queue.make("90001")
        advanceUntilIdle()
        val serving = launch { r.work.serve() }
        advanceUntilIdle()
        r.work.cancelRunning()
        advanceUntilIdle()
        assertTrue(serving.isCompleted)
        assertFalse(r.made("90001").value.requested)
        assertEquals(WholeState.Partly(25), r.made("90001").value.whole)
        w.cancel()
        r.scope.cancel()
    }
}
