package io.github.andrepaim.libretto.reader

import io.github.andrepaim.libretto.data.PlayerState
import io.github.andrepaim.libretto.data.RulesBook
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * The lit sentence over time. Every state the player reports (position, speed, pause, a seek, a
 * new file) is taken with the moment it arrived, and from then on the tracker wakes exactly when
 * [LitSchedule] says the lit sentence next changes, without waiting for the player to report
 * again; the next report corrects it. So the highlight changes within a frame of a sentence's
 * start however seldom the player reports, and it changes only then: [view] emits once per
 * change of what is lit, not per tick.
 *
 * [clock] is monotonic, in milliseconds (`SystemClock.elapsedRealtime` in the app, the test
 * scheduler's virtual time in the tests); the waits are coroutine delays on [scope].
 */
class LitTracker(
    scope: CoroutineScope,
    private val clock: () -> Long,
    book: Flow<RulesBook?>,
    player: Flow<PlayerState>,
) {
    private val _view = MutableStateFlow(LitView())
    val view: StateFlow<LitView> = _view.asStateFlow()

    @Volatile private var latest: Pair<RulesBook?, PlayerSample>? = null

    init {
        scope.launch {
            combine(book, player.map { PlayerSample(it, stamp(it)) }) { b, s -> b to s }.collectLatest { (b, s) ->
                latest = b to s
                while (true) {
                    val step = LitSchedule.step(b, s, clock())
                    _view.value = step.view
                    val wake = step.wakeAt ?: break
                    delay((wake - clock()).coerceAtLeast(1))
                }
            }
        }
    }

    /**
     * When the reported position was true: the player's own stamp ([PlayerState.positionAtMs], on
     * the same clock as [clock] in the app), so a late report does not delay the highlight; else
     * the moment it arrived.
     */
    private fun stamp(s: PlayerState): Long {
        val now = clock()
        return if (s.positionAtMs > 0) s.positionAtMs.coerceAtMost(now) else now
    }

    /** Where the audio is now, by the last report and the clock; null before the first report. */
    fun playheadNow(): Playhead? = latest?.second?.takeIf { it.state.loaded }?.playheadAt(clock())
}
