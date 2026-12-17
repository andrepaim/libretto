package io.github.andrepaim.libretto.ui.characters

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import libretto.core.companion.BookCharacter

/** Offsets are in the displayed paragraph, including the spaces between transcript phrases. */
internal class CharacterLinks(private val characters: Characters?, private val text: String) {
    private class Link(val range: IntRange, val person: BookCharacter, val row: Int)
    private val links = mutableListOf<Link>()

    fun add(row: Int, range: IntRange) {
        val index = characters?.index ?: return
        if (row > index.through || range.isEmpty() || index.people.isEmpty()) return
        for (link in index.links(row, text.substring(range))) {
            val span = (range.first + link.range.first)..(range.first + link.range.last)
            links += Link(span, link.person, row)
        }
    }

    private fun open(link: Link) = characters?.open?.invoke(link.person, link.row)

    fun actions() = links.distinctBy { it.person.name }.map { link ->
        CustomAccessibilityAction("Who is " + link.person.name + "?") { open(link); true }
    }

    /** The nearest cursor can be on either side of a glyph, or far away in a blank margin. */
    fun tap(layout: TextLayoutResult?, at: Offset): Boolean {
        if (layout == null || links.isEmpty()) return false
        val cursor = layout.getOffsetForPosition(at)
        val link = links.firstOrNull { link ->
            (cursor in link.range && layout.getBoundingBox(cursor).contains(at)) ||
                (cursor - 1 in link.range && layout.getBoundingBox(cursor - 1).contains(at))
        } ?: return false
        open(link)
        return true
    }

    val hasLinks get() = links.isNotEmpty()

    fun draw(scope: DrawScope, color: Color, result: TextLayoutResult) {
        with(scope) {
            val dots = PathEffect.dashPathEffect(floatArrayOf(0.5.dp.toPx(), 3.dp.toPx()))
            for (link in links) {
                val first = result.getLineForOffset(link.range.first)
                val last = result.getLineForOffset(link.range.last)
                for (line in first..last) {
                    val start = maxOf(result.getLineStart(line), link.range.first)
                    val end = minOf(result.getLineEnd(line, visibleEnd = true), link.range.last + 1)
                    if (end <= start) continue
                    val a = result.getBoundingBox(start)
                    val b = result.getBoundingBox(end - 1)
                    val y = result.getLineBaseline(line) + 3.dp.toPx()
                    drawLine(color, Offset(minOf(a.left, b.left), y), Offset(maxOf(a.right, b.right), y),
                        strokeWidth = 1.25.dp.toPx(), cap = StrokeCap.Round, pathEffect = dots)
                }
            }
        }
    }
}

internal fun Modifier.characterUnderlines(links: CharacterLinks, color: Color, layout: () -> TextLayoutResult?): Modifier {
    if (!links.hasLinks) return this
    return drawWithContent {
        drawContent()
        layout()?.let { links.draw(this, color, it) }
    }
}
