// Copied from DistillPod's app/src/main/java/dev/distillpod/android/ai/AiGateway.kt at commit
// 8b204f715d3d175b49089420c0f31e17b79effee (GPL-3.0-only). Changes: the package; the saved model is
// read from AiSettingsFile instead of DistillPod's DataStore settings; an account that offers no text
// model throws AccountEntitlementDenied; every failure reaches the caller as one AiFailure.
package io.github.andrepaim.libretto.ai

import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call

/** A finished answer and the model that wrote it. */
data class AiText(val text: String, val model: String)

/**
 * One request to the AI, on the person's own ChatGPT account.
 *
 * [complete] suspends until the whole answer is in, calling [onDelta] with each piece as it arrives
 * (on a background thread). A failure throws [AiFailure], whose [AiFailure.problem] says which; a
 * cancelled caller cancels the request. Nothing is sent before the caller asks.
 */
interface AiGateway { suspend fun complete(instructions: String, input: String, onDelta: (String) -> Unit = {}): AiText }

/**
 * The saved model while the account still offers it, otherwise the first available one, so a retired model, a plan change
 * or a preference synced from another device never blocks AI. The portable preference itself is left unchanged.
 */
fun resolveAiModel(saved: String, catalog: List<String>): String? = saved.takeIf { it.isNotBlank() && it in catalog } ?: catalog.firstOrNull()

class ChatGptGateway internal constructor(
    private val auth: AuthSession, private val selectedModel: suspend () -> String,
    private val provider: SubscriptionProvider = SubscriptionProvider(), private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) : AiGateway {
    constructor(auth: AuthSession, settings: AiSettingsFile) : this(auth, { withContext(Dispatchers.IO) { settings.model() } })
    companion object {
        private val executor = Executors.newCachedThreadPool { Thread(it, "libretto-ai").apply { isDaemon = true } }
        /** Long enough to avoid a catalog request before every completion, short enough to follow plan changes. */
        const val CATALOG_TTL_MS = 5 * 60_000L
    }
    private class Catalog(val token: String, val models: List<String>, val fetchedAt: Long)
    private val catalog = AtomicReference<Catalog?>()
    /** Keyed by access token, so another account or a renewed token fetches its own catalog. */
    private fun models(token: String, register: (Call) -> Unit): List<String> {
        catalog.get()?.takeIf { it.token == token && clock() - it.fetchedAt in 0 until CATALOG_TTL_MS }?.let { return it.models }
        return provider.models(token, register).also { catalog.set(Catalog(token, it, clock())) }
    }
    override suspend fun complete(instructions: String, input: String, onDelta: (String) -> Unit): AiText {
        val selected = try { selectedModel() } catch (error: Exception) { if (error is kotlinx.coroutines.CancellationException) throw error; throw AiFailure.of(error) }
        return suspendCancellableCoroutine { continuation ->
            val active = AtomicReference<Call?>()
            executor.submit {
                try {
                    if (!continuation.isActive) return@submit
                    val register: (Call) -> Unit = { active.set(it); if (!continuation.isActive) it.cancel() }
                    val models = auth.withAccessToken { models(it, register) }
                    val model = resolveAiModel(selected, models) ?: throw AccountEntitlementDenied()
                    if (!continuation.isActive) return@submit
                    val result = AiText(auth.withAccessToken { provider.respond(it, model, instructions, input, register, onDelta) }, model)
                    if (continuation.isActive) continuation.resume(result)
                } catch (error: Exception) {
                    // A rejected request may mean entitlements changed: the next request reads a fresh catalog.
                    catalog.set(null)
                    if (continuation.isActive) continuation.resumeWithException(AiFailure.of(error))
                }
            }
            continuation.invokeOnCancellation { active.get()?.cancel() }
        }
    }
}
