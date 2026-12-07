package io.github.andrepaim.libretto.transcripts

import android.content.pm.ServiceInfo
import io.github.andrepaim.libretto.speech.SpeechModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The transcript service's foreground type: processing media on Android 15 and later, a transfer while the model downloads. */
class TranscriptServiceTypeTest {
    private val recognising = WorkPhase.Recognising("90001", "Book", 40)
    private val model = WorkPhase.Model(SpeechModel.TINY, 1_000)

    @Test fun recognitionIsMediaProcessingOnAndroid15AndDataSyncBefore() {
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING, TranscriptService.typeFor(recognising, sdk = 35))
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING, TranscriptService.typeFor(WorkPhase.Idle, sdk = 36))
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC, TranscriptService.typeFor(recognising, sdk = 34))
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC, TranscriptService.typeFor(WorkPhase.Idle, sdk = 29))
    }

    @Test fun theModelsDownloadIsDataSyncEverywhere() {
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC, TranscriptService.typeFor(model, sdk = 35))
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC, TranscriptService.typeFor(model, sdk = 29))
    }

    // Issue #95: a refused change of type was tried again at every update (once a second), each
    // time logged, and the notification was never updated for that phase.
    @Test fun aRefusedChangeOfTypeIsTriedOnceAndThePhaseIsStillShown() {
        val types = ForegroundTypes(sdk = 35)
        assertEquals(ForegroundTypes.Step.PROMOTE, types.next(recognising))
        types.granted(ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING)
        assertEquals(ForegroundTypes.Step.NOTIFY, types.next(recognising))
        // The model must download: dataSync is asked for, and Android refuses (its daily time is used up).
        assertEquals(ForegroundTypes.Step.PROMOTE, types.next(model))
        val refusal = types.refused(ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        assertTrue("the first refusal is logged", refusal.log)
        assertTrue("the work goes on under the old type, and the phase is shown", refusal.stayInForeground)
        // Every later update of that phase only updates the notification; nothing more is logged.
        assertEquals(ForegroundTypes.Step.NOTIFY, types.next(WorkPhase.Model(SpeechModel.TINY, 2_000)))
        assertFalse(types.refused(ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC).log)
        assertEquals(ForegroundTypes.Step.NOTIFY, types.next(recognising))
    }

    @Test fun aRefusedFirstStartLeavesTheServiceOutOfTheForeground() {
        val types = ForegroundTypes(sdk = 35)
        val refusal = types.refused(ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING)
        assertTrue(refusal.log)
        assertFalse("never in the foreground: the start is given up", refusal.stayInForeground)
    }
}
