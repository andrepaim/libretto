package io.github.andrepaim.libretto.transcripts

import android.content.pm.ServiceInfo
import io.github.andrepaim.libretto.speech.SpeechModel
import org.junit.Assert.assertEquals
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
}
