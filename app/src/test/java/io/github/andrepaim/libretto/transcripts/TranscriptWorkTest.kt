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
import io.github.andrepaim.libretto.speech.SpeechModels
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import libretto.core.transcript.AudioIdentity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Ignore
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors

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
        val work = TranscriptWork(scope, models, settings, { net.value }, net, { starts++; allowed }, File(tmp.root, "transcripts"), io = dispatcher, compute = dispatcher)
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

    // Issue #89. The service's loop over the real work, its starts delivered by the test as
    // Android would deliver them on the service's thread.
    @Test fun aStartDeliveredAsTheServicesLoopEndsIsServedByIt() = runTest {
        val r = rig(this)
        r.recording("90001", 1)
        r.recording("90002", 1)
        val w1 = watch(r, "90001")
        val w2 = watch(r, "90002")
        r.queue.make("90001")
        advanceUntilIdle()
        assertEquals(1, r.starts)
        var lastStart = 1 // the first start, delivered: its onStartCommand launched the loop
        val stops = ArrayList<Int>()
        // The loop's continuation after its first pass, on the service's thread, comes late.
        val late = CompletableDeferred<Unit>()
        var passes = 0
        val loop = launch {
            serveUntilStopped({ r.work.serve(); if (passes++ == 0) late.await() }, { lastStart }, { id -> stops += id; true })
        }
        advanceUntilIdle()
        assertEquals(WholeState.Done, r.made("90001").value.whole)
        assertFalse(r.work.isServing)
        // Work arrives as the first pass ends: the work asks Android for a start, and Android
        // delivers it (onStartCommand) before the loop's continuation: the loop is still active,
        // so the delivery launches none.
        r.queue.make("90002")
        advanceUntilIdle()
        assertEquals(2, r.starts)
        lastStart = 2
        late.complete(Unit)
        advanceUntilIdle()
        assertTrue(loop.isCompleted)
        assertEquals("the start delivered meanwhile is served, then the service stops", WholeState.Done, r.made("90002").value.whole)
        assertEquals(listOf(2), stops)
        // And later work starts the service again: nothing is left thinking a start is under way.
        r.recording("90003", 1)
        r.queue.make("90003")
        advanceUntilIdle()
        assertEquals(3, r.starts)
        w1.cancel()
        w2.cancel()
        r.scope.cancel()
    }

    @Test fun aLoopWithNoStartDeliveredMeanwhileStopsAfterOnePass() = runTest {
        var passes = 0
        val stops = ArrayList<Int>()
        serveUntilStopped({ passes++ }, { 7 }, { id -> stops += id; false })
        assertEquals(1, passes)
        // stopSelfResult false (a start still to come): the loop ends all the same, for that start's delivery to serve.
        assertEquals(listOf(7), stops)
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

    @Test fun aModelDownloadStartedOnWifiStopsWhenOnlyMobileDataIsLeft() = runTest {
        // The fake's download goes on whatever the network, as FileTransfer's does: a connection
        // broken by the loss of Wi-Fi is retried after two seconds over the default network.
        val r = rig(this, modelOnPhone = false)
        r.recording("90001", 1)
        val w = watch(r, "90001")
        r.queue.make("90001")
        advanceUntilIdle()
        val serving = launch { r.work.serve() }
        testScheduler.advanceTimeBy(150)
        testScheduler.runCurrent()
        assertTrue(r.work.download.value is ModelDownload.Running)
        // Wi-Fi goes; mobile data was not allowed for the model.
        r.net.value = mobile
        advanceUntilIdle()
        assertFalse("the model is not fetched over mobile data", "tiny" in r.models.present)
        assertEquals(ModelDownload.Waiting(SpeechModel.TINY, forWifi = true), r.work.download.value)
        assertTrue("the partial file is kept", (r.models.partial["tiny"] ?: 0) > 0)
        // Wi-Fi comes back: the download goes on from its partial file, and the transcript is made.
        r.net.value = wifi
        advanceUntilIdle()
        r.work.serve()
        advanceUntilIdle()
        assertTrue("tiny" in r.models.present)
        assertEquals(WholeState.Done, r.made("90001").value.whole)
        serving.cancel()
        w.cancel()
        r.scope.cancel()
    }

    @Test fun theNotificationsCancelDuringAModelDownloadKeepsAMadeRecordingQueued() = runTest {
        val r = rig(this)
        r.recording("90001", 1)
        val w = watch(r, "90001")
        r.queue.make("90001")
        advanceUntilIdle()
        r.work.serve()
        advanceUntilIdle()
        assertEquals(WholeState.Done, r.made("90001").value.whole)
        // Another model is chosen, and a second recording needs it: it is downloaded.
        r.settings.setSpeechModel("base")
        r.recording("90002", 1)
        r.queue.make("90002")
        advanceUntilIdle()
        val serving = launch { r.work.serve() }
        testScheduler.advanceTimeBy(150)
        testScheduler.runCurrent()
        assertTrue(r.work.download.value is ModelDownload.Running)
        r.work.cancelRunning()
        advanceUntilIdle()
        assertEquals("the made recording stays queued, for audio that comes later", listOf("90001"), r.queue.queued.value)
        assertFalse("base" in r.models.present)
        serving.cancel()
        w.cancel()
        r.scope.cancel()
    }

    @Test fun cancellingTheOnlyRecordingThatNeedsTheModelStopsItsDownload() = runTest {
        val r = rig(this)
        r.recording("90001", 1)
        r.queue.make("90001")
        advanceUntilIdle()
        r.work.serve()
        advanceUntilIdle()
        r.settings.setSpeechModel("base")
        r.recording("90002", 1)
        r.queue.make("90002")
        advanceUntilIdle()
        val serving = launch { r.work.serve() }
        testScheduler.advanceTimeBy(150)
        testScheduler.runCurrent()
        assertTrue(r.work.download.value is ModelDownload.Running)
        // Cancelled from its own page: the made recording still waits in the queue, but needs no model.
        r.queue.cancel("90002")
        advanceUntilIdle()
        assertTrue(serving.isCompleted)
        assertFalse("the download stopped, keeping its partial file", "base" in r.models.present)
        assertEquals(ModelDownload.None, r.work.download.value)
        r.scope.cancel()
    }

    @Test fun aModelThatCannotBeReadForItsCheckDoesNotThrowOutOfServe() = runTest {
        val r = rig(this, modelOnPhone = false)
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        // The model downloads, but reading it back for its SHA-256 fails: PhoneSpeechModels.download
        // then throws the IOException itself (see PhoneSpeechModelsTest), not a SpeechModelFailure.
        val models = object : SpeechModels by r.models {
            override suspend fun download(model: SpeechModel, mayGoOn: () -> Boolean, progress: (Long) -> Unit): File = throw IOException("I/O error")
        }
        val work = TranscriptWork(scope, models, r.settings, { r.net.value }, r.net, { true }, File(tmp.root, "transcripts"), io = dispatcher, compute = dispatcher)
        val queue = TranscriptQueue(File(tmp.root, "other/queue.json"), TranscriptStore(File(tmp.root, "other"), dispatcher), r.audio, r.recogniser, work.gate, scope, dispatcher, work)
        work.attach(queue)
        r.recording("90001", 1)
        queue.make("90001")
        advanceUntilIdle()
        try {
            work.serve()
        } catch (e: IOException) {
            fail("serve() threw $e: in the service's coroutine that is an uncaught exception, which ends the process")
        }
        advanceUntilIdle()
        assertEquals(listOf("90001"), queue.queued.value)
        // The failure is shown, and waits for Try again.
        assertEquals(ModelDownload.Failed(SpeechModel.TINY, SpeechModelFailure.Kind.STORAGE), work.download.value)
        scope.cancel()
        r.scope.cancel()
    }

    // Issue #90: the model's download relied on the network callback alone; FileTransfer's retry
    // after a broken connection asked nothing (PhoneSpeechModels passed no mayGoOn). Here the
    // callback never comes (its registration failed); the fake asks mayGoOn at each step, as
    // FileTransfer does before each retry.
    @Test fun aModelDownloadWithNoNetworkCallbackStillStopsOnMobileData() = runTest {
        val r = rig(this, modelOnPhone = false)
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        var now: NetworkAccess? = wifi
        val silent = kotlinx.coroutines.flow.flow<NetworkAccess?> { kotlinx.coroutines.awaitCancellation() }
        val work = TranscriptWork(scope, r.models, r.settings, { now }, silent, { true }, File(tmp.root, "transcripts"), io = dispatcher, compute = dispatcher)
        val queue = TranscriptQueue(File(tmp.root, "other/queue.json"), TranscriptStore(File(tmp.root, "other"), dispatcher), r.audio, r.recogniser, work.gate, scope, dispatcher, work)
        work.attach(queue)
        r.recording("90001", 1)
        queue.make("90001")
        advanceUntilIdle()
        val serving = launch { work.serve() }
        testScheduler.advanceTimeBy(150)
        testScheduler.runCurrent()
        assertTrue(work.download.value is ModelDownload.Running)
        // Wi-Fi goes; the phone is on mobile data, which the model may not use.
        now = mobile
        advanceUntilIdle()
        assertFalse("the model is not fetched over mobile data", "tiny" in r.models.present)
        assertEquals(ModelDownload.Waiting(SpeechModel.TINY, forWifi = true), work.download.value)
        assertTrue("the partial file is kept", (r.models.partial["tiny"] ?: 0) > 0)
        serving.cancel()
        scope.cancel()
        r.scope.cancel()
    }

    // Issue #94: the download's watch looked again only when the queue's list of recordings
    // changed. Deleting the audio left the list as it was, so the model went on downloading for a
    // recording that could not use it, and the notification's Cancel, finding no recording waiting
    // for the model, did nothing.
    @Test fun deletingTheAudioThatWaitedForTheModelStopsItsDownload() = runTest {
        val r = rig(this, modelOnPhone = false)
        r.recording("90001", 1)
        val w = watch(r, "90001")
        r.queue.make("90001")
        advanceUntilIdle()
        val serving = launch { r.work.serve() }
        testScheduler.advanceTimeBy(150)
        testScheduler.runCurrent()
        assertTrue(r.work.download.value is ModelDownload.Running)
        // The person deletes the book's audio: nothing can use the model now.
        val file = File(tmp.root, "audio/90001/0.mp3")
        r.audio.set("90001", 0, null)
        advanceUntilIdle()
        assertTrue(serving.isCompleted)
        assertEquals(ModelDownload.None, r.work.download.value)
        assertFalse("the download stopped, keeping its partial file", "tiny" in r.models.present)
        assertTrue((r.models.partial["tiny"] ?: 0) > 0)
        // The notification's Cancel, pressed now, changes nothing; the recording waits for its audio.
        r.work.cancelRunning()
        advanceUntilIdle()
        assertEquals(listOf("90001"), r.queue.queued.value)
        assertEquals(WholeState.Queued(Wait.DOWNLOAD), r.made("90001").value.whole)
        // The audio comes back: the download goes on from its partial file, and the transcript is made.
        r.audio.set("90001", 0, AudioOnPhone(file, AudioIdentity(file.length(), null)))
        advanceUntilIdle()
        r.work.serve()
        advanceUntilIdle()
        assertTrue("tiny" in r.models.present)
        assertEquals(WholeState.Done, r.made("90001").value.whole)
        w.cancel()
        r.scope.cancel()
    }

    // Round 2, area C, finding 12: the queue's check of the model fails once (a storage error), the
    // queue waits for a model, and the work's own second check finds it ready but does not wake it.
    @Test fun aModelThatPassesItsSecondCheckIsUsedAtOnce() = runTest {
        val r = rig(this)
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        var checks = 0
        val models = object : SpeechModels by r.models {
            override suspend fun ready(model: SpeechModel): File? {
                if (checks++ == 0) throw SpeechModelFailure(SpeechModelFailure.Kind.STORAGE, "the model's file could not be read for its check: I/O error")
                return r.models.ready(model)
            }
        }
        val work = TranscriptWork(scope, models, r.settings, { r.net.value }, r.net, { true }, File(tmp.root, "transcripts"), io = dispatcher, compute = dispatcher)
        val queue = TranscriptQueue(File(tmp.root, "other/queue.json"), TranscriptStore(File(tmp.root, "other"), dispatcher), r.audio, r.recogniser, work.gate, scope, dispatcher, work)
        work.attach(queue)
        r.recording("90001", 1)
        val status = queue.status("90001")
        val w = launch { status.collect {} }
        queue.make("90001")
        advanceUntilIdle()
        work.serve()
        advanceUntilIdle()
        assertTrue("the model was checked again and found ready", checks >= 2)
        assertEquals(ModelDownload.None, work.download.value)
        assertEquals("the transcript is made by the same service run", WholeState.Done, status.value.whole)
        w.cancel()
        scope.cancel()
        r.scope.cancel()
    }

    @Test fun serveDoesNotRecogniseOrKeepWindowsOnTheThreadThatCallsIt() = runBlocking {
        // TranscriptService calls serve() on Dispatchers.Main.immediate: here a thread named "main".
        val main = Executors.newSingleThreadExecutor { Thread(it, "main") }.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val settings = InMemorySettings()
        val models = FakeSpeechModels().apply { present += "tiny" }
        settings.setSpeechModel("tiny")
        val audio = FakeTranscriptAudio()
        val threads = java.util.Collections.synchronizedSet(HashSet<String>())
        val recogniser = object : PartRecogniser {
            override suspend fun recognise(request: RecognitionRequest, onWindow: suspend (RecognisedWindow) -> Unit, onProgress: (Long) -> Unit): Long? {
                threads += Thread.currentThread().name
                for (end in listOf(1_000L, 2_000L)) {
                    onWindow(RecognisedWindow(emptyList(), end, 2_000))
                    threads += Thread.currentThread().name
                }
                return 2_000
            }
        }
        val net = MutableStateFlow<NetworkAccess?>(wifi)
        val woken = CompletableDeferred<Unit>()
        val work = TranscriptWork(scope, models, settings, { net.value }, net, { woken.complete(Unit); true }, File(tmp.root, "transcripts"))
        val queue = TranscriptQueue(File(tmp.root, "transcripts/queue.json"), TranscriptStore(File(tmp.root, "transcripts"), Dispatchers.IO), audio, recogniser, work.gate, scope, Dispatchers.IO, work)
        work.attach(queue)
        val info = RecordingInfo("90001", "Book", listOf("Author"), emptyList(), listOf(PartInfo("0.mp3", null, "https://archive.test/0", 2_000)), language = "English")
        val f = File(tmp.root, "audio/90001/0.mp3").apply { parentFile.mkdirs(); writeText("audio") }
        audio.put(info, listOf(AudioOnPhone(f, AudioIdentity(f.length(), null))))
        queue.make("90001")
        // The queue asks for the service once the part is known; the "service" then serves on its main thread.
        withTimeout(10_000) { woken.await() }
        withContext(main) { work.serve() }
        assertTrue("recognition ran", threads.isNotEmpty())
        assertFalse("nothing of it ran on the main thread: $threads", threads.any { it.startsWith("main") })
        scope.cancel()
        main.close()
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
