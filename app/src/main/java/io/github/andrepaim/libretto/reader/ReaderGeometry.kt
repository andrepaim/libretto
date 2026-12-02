package io.github.andrepaim.libretto.reader

import kotlin.math.abs

/** A block on screen: its index, where the top of its text is in the viewport (px, 0 at the top) and its height. */
data class VisibleBlock(val index: Int, val top: Float, val height: Float)

/**
 * Follow (P15, design/README.md "Read-along"): the page stays still while the lit sentence moves
 * down through the upper two thirds; when it leaves that band, the page glides to put it back at
 * the top third. A sentence taller than the band scrolls through at the pace it is spoken, its
 * spoken point kept at the top third. Positions are in px of the viewport, 0 at its top.
 */
object Follow {
    /** How long the glide takes, and the steady step for a tall sentence. */
    const val GLIDE_MS = 350
    const val TALL_STEP_MS = 250L

    fun bandTop(viewport: Float) = viewport / 3f

    /**
     * How far to scroll (positive: the text moves up) to follow the sentence spanning [top] to
     * [bottom], of which [spoken] (0 to 1) has been spoken; null when the page stays still.
     */
    fun scrollBy(viewport: Float, top: Float, bottom: Float, spoken: Float = 0f): Float? {
        val lower = viewport * 2f / 3f
        val height = bottom - top
        val delta = if (height > lower) {
            top + spoken.coerceIn(0f, 1f) * height - bandTop(viewport)
        } else {
            if (top >= 0f && bottom <= lower) return null
            top - bandTop(viewport)
        }
        return if (abs(delta) < 1f) null else delta
    }
}

/** The reading line (position-rules.md, "Words used") and the distances P8 needs, from the blocks on screen. */
object ReadingLine {
    /**
     * The first sentence whose first line lies wholly below the top of the viewport: [lineTop]
     * gives the top of a sentence's first line inside its block's text, or null when the block is
     * not laid out yet.
     */
    fun find(visible: List<VisibleBlock>, text: ReaderText, lineTop: (block: Int, sentence: Int) -> Float?): Int? {
        for (b in visible) {
            for (s in text.sentenceIds(b.index)) {
                val y = lineTop(b.index, s) ?: break
                if (b.top + y >= -0.5f) return s
            }
        }
        return null
    }

    /**
     * How many screens away block [target] is from the viewport (0 when any of it is on screen),
     * for P8's "more than one screen away". Blocks off screen are not measured, so they are taken
     * to be as tall as the blocks on screen, on average.
     */
    fun screensAway(target: Int, visible: List<VisibleBlock>, viewport: Float): Double {
        if (visible.isEmpty() || viewport <= 0f) return 0.0
        val first = visible.first()
        val last = visible.last()
        if (target in first.index..last.index) return 0.0
        val average = visible.sumOf { it.height.toDouble() } / visible.size
        val px = if (target > last.index) {
            (last.top + last.height - viewport).coerceAtLeast(0f) + (target - last.index - 1) * average
        } else {
            (first.index - target) * average - first.top.coerceAtMost(0f)
        }
        return px / viewport
    }

    /** Any of the span [top] to [bottom] is inside the viewport. */
    fun onScreen(top: Float, bottom: Float, viewport: Float) = bottom > 0f && top < viewport
}
