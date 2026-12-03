package libretto.core.transcript

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The phone's queue of transcripts to make (docs/formats.md section 17): written, read back, refused when damaged. */
class TranscriptQueueJsonTest {
    private val queue = listOf(
        QueuedRecording("90001", focus = 2, failed = mapOf(3 to PartFailure(FailReason.DAMAGED_AUDIO, "The audio of part 4 cannot be decoded."))),
        QueuedRecording("90002", focus = 0),
    )

    @Test fun roundTrips() {
        val text = TranscriptQueueJson.encode(queue)
        assertEquals(
            "{\"libretto_transcript_queue\":1,\"recordings\":[" +
                "{\"id\":\"90001\",\"focus\":2,\"failed\":[{\"part\":3,\"reason\":\"damaged_audio\",\"message\":\"The audio of part 4 cannot be decoded.\"}]}," +
                "{\"id\":\"90002\",\"focus\":0,\"failed\":[]}]}",
            text,
        )
        assertEquals(queue, (TranscriptQueueJson.decode(text) as TranscriptQueueJson.Decoded.Ok).recordings)
    }

    @Test fun refusesDamage() {
        val good = TranscriptQueueJson.encode(queue)
        val cases = listOf(
            "" to TranscriptReason.NOT_JSON,
            "{}" to TranscriptReason.WRONG_KIND,
            good.replace("\"libretto_transcript_queue\":1", "\"libretto_transcript_queue\":9") to TranscriptReason.UNKNOWN_VERSION,
            good.replace("\"focus\":2", "\"focus\":-2") to TranscriptReason.DAMAGED,
            good.replace("\"id\":\"90002\"", "\"id\":\"90001\"") to TranscriptReason.DAMAGED, // a recording twice
            good.replace("damaged_audio", "gremlins") to TranscriptReason.DAMAGED,
            good.replace("\"part\":3", "\"part\":\"3\"") to TranscriptReason.DAMAGED,
        )
        for ((text, reason) in cases) {
            val r = TranscriptQueueJson.decode(text)
            assertTrue(text, r is TranscriptQueueJson.Decoded.Refused)
            assertEquals(text, reason, (r as TranscriptQueueJson.Decoded.Refused).reason)
        }
    }
}
