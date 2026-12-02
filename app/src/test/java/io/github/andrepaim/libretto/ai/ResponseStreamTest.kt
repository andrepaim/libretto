// Copied from DistillPod's app/src/test/java/dev/distillpod/android/ResponseStreamTest.kt at commit
// 8b204f715d3d175b49089420c0f31e17b79effee (GPL-3.0-only). Changes: the package; plain JUnit instead of Robolectric.
package io.github.andrepaim.libretto.ai
import org.junit.Assert.*
import org.junit.Test

class ResponseStreamTest {
    @Test fun `requires completed event and concatenates deltas`() {
        val parser = ResponseStream()
        parser.accept("""{"type":"response.output_text.delta","delta":"hello"}""")
        parser.accept("""{"type":"response.output_text.delta","delta":" world"}""")
        assertThrows(IllegalStateException::class.java) { parser.result() }
        parser.accept("""{"type":"response.completed","response":{"status":"completed"}}""")
        assertEquals("hello world", parser.result())
    }
    @Test fun `failed response never returns partial output`() {
        val parser = ResponseStream()
        parser.accept("""{"type":"response.output_text.delta","delta":"partial"}""")
        assertThrows(IllegalStateException::class.java) { parser.accept("""{"type":"response.failed"}""") }
        assertThrows(IllegalStateException::class.java) { parser.result() }
    }
    @Test fun `structured allowance failures remain quota errors after streaming starts`() {
        listOf("subscription_sharing_usage_limit_exceeded", "subscription_sharing_usage_unavailable").forEach { code ->
            val parser = ResponseStream()
            parser.accept("""{"type":"response.output_text.delta","delta":"partial"}""")
            assertThrows(QuotaExceeded::class.java) { parser.accept("""{"type":"response.failed","response":{"error":{"code":"$code"}}}""") }
            assertThrows(IllegalStateException::class.java) { parser.result() }
        }
    }
}
