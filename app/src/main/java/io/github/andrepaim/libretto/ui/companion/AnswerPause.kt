package io.github.andrepaim.libretto.ui.companion

import io.github.andrepaim.libretto.data.Player
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * The book paused while the companion answers (the owner's decision of 3 December 2026).
 *
 * [hold] is called as a request starts, before the companion's feature is called: if the book is
 * playing it is paused at once, an ordinary [Player.pause] (a save point), so the answer's limit is
 * the place where it stopped. [release] is called when the person leaves the answer: the book plays
 * again through [Player.play], as any Play does, but only if it was this that paused it and the
 * person has not pressed Play since (the screen, the lock screen, a headset); a Pause after that
 * Play stands too. A chain of answers holds once and releases once.
 *
 * [player] is asked for only when a request starts: someone who never asks the companion
 * anything never reaches the player from here. [held] says whether a resume is due.
 */
internal class AnswerPause(
    private val player: () -> Player?,
    private val scope: CoroutineScope,
    private val held: (Boolean) -> Unit,
) {
    /** Follows the player from the first request until the answer is left. */
    private var watching: Job? = null

    /** This paused the book and plays it again when the answer is left. */
    private var resume = false
        set(v) {
            if (field != v) held(v)
            field = v
        }

    /**
     * The player has reported itself paused since this paused it: from now on, playing is the
     * person's doing. (A player may report the playing state a moment after the pause was asked.)
     */
    private var seenPaused = false

    fun hold() {
        val p = player() ?: return
        if (watching == null) {
            watching = scope.launch {
                p.state.collect { s ->
                    if (!s.isPlaying) {
                        seenPaused = true
                    } else if (seenPaused) {
                        seenPaused = false
                        resume = false
                    }
                }
            }
        }
        if (p.state.value.isPlaying) {
            seenPaused = false
            p.pause()
            resume = true
        }
    }

    fun release() {
        watching?.cancel()
        watching = null
        if (!resume) return
        resume = false
        val p = player() ?: return
        // Playing already (a Play not seen yet): a second Play would only ask the rules again.
        if (!p.state.value.isPlaying) p.play()
    }
}
