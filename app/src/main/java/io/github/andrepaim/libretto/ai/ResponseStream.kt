// Copied from DistillPod's app/src/main/java/dev/distillpod/android/ResponseStream.kt at commit
// 8b204f715d3d175b49089420c0f31e17b79effee (GPL-3.0-only). Changes: the package; a reply that failed
// or broke off throws AiResponseFailed, a subtype of the IllegalStateException thrown before; a
// refusal, or a completed reply with no text, throws AiDeclined instead of giving an empty answer
// (review round 1, issue 70).
package io.github.andrepaim.libretto.ai
import org.json.JSONObject

/** The reply failed on the service's side, or ended before it was complete. */
class AiResponseFailed(message: String = "Response did not complete") : IllegalStateException(message)

/** The model refused, or completed without writing anything: there is no answer to show or keep. */
class AiDeclined : IllegalStateException("The model declined to answer")

class ResponseStream {
    private val text = StringBuilder()
    private var completed = false
    private var failed = false
    private var refused = false
    fun accept(data: String) {
        check(!failed) { "Response failed" }
        val event = JSONObject(data)
        when(event.optString("type")) {
            "response.output_text.delta" -> { check(!completed); text.append(event.getString("delta")); require(text.length <= 128000) { "Response exceeds the supported size" } }
            "response.refusal.delta", "response.refusal.done" -> refused = true
            "response.completed" -> {
                check(event.getJSONObject("response").getString("status") == "completed")
                completed = true
            }
            "response.failed", "response.incomplete", "error" -> {
                failed = true
                val code = event.optJSONObject("response")?.optJSONObject("error")?.optString("code")
                    ?: event.optJSONObject("error")?.optString("code") ?: event.optString("code")
                if (code in listOf("subscription_sharing_usage_limit_exceeded", "subscription_sharing_usage_unavailable", "insufficient_quota")) throw QuotaExceeded()
                if (code == "rate_limit_exceeded") throw AiRateLimited()
                throw AiResponseFailed()
            }
        }
    }
    fun result(): String {
        if (!completed || failed) throw AiResponseFailed("Response stream interrupted")
        if (refused || text.isBlank()) throw AiDeclined()
        return text.toString()
    }
}
