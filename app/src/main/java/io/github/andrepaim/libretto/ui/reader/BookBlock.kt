package io.github.andrepaim.libretto.ui.reader

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import io.github.andrepaim.libretto.R
import io.github.andrepaim.libretto.ui.characters.CharacterLinks
import io.github.andrepaim.libretto.ui.characters.LocalCharacters
import io.github.andrepaim.libretto.ui.characters.characterUnderlines
import io.github.andrepaim.libretto.reader.BlockDisplay
import io.github.andrepaim.libretto.reader.LitView
import io.github.andrepaim.libretto.reader.ReaderText
import io.github.andrepaim.libretto.ui.companion.nameAt
import io.github.andrepaim.libretto.ui.companion.nameIn
import io.github.andrepaim.libretto.ui.theme.Libretto
import io.github.andrepaim.libretto.ui.theme.LibrettoColors
import io.github.andrepaim.libretto.ui.theme.ReadingType
import libretto.core.BlockKind
import libretto.core.Gap
import libretto.core.PositionRules

/** For the instrumented tests: the sentence lit in a block's text, or −1. */
val LitSentenceKey = SemanticsPropertyKey<Int>("LitSentence")
var SemanticsPropertyReceiver.litSentence by LitSentenceKey

/** For the instrumented tests: the sentence a block marks with the margin bar of P13, or −1. */
val PlaceBarKey = SemanticsPropertyKey<Int>("PlaceBar")
var SemanticsPropertyReceiver.placeBar by PlaceBarKey

/**
 * Where each block's text is, for follow, the reading line and P8's distances: its text layout
 * and its coordinates, kept while the block is composed. Plain maps, not snapshot state: they are
 * written during layout and read by effects, and reading them must not recompose anything.
 */
class BlockGeometry {
    val layouts = HashMap<Int, TextLayoutResult>()
    val coordinates = HashMap<Int, LayoutCoordinates>()
    val displays = HashMap<Int, BlockDisplay>()

    fun forget(block: Int) {
        layouts.remove(block)
        coordinates.remove(block)
        displays.remove(block)
    }

    /** The top of [sentence]'s first line and the bottom of its last, in [block]'s text, or null. */
    fun span(block: Int, range: IntRange): Pair<Float, Float>? {
        val layout = layouts[block] ?: return null
        val d = displays[block] ?: return null
        val r = d.toDisplay(range)
        if (r.isEmpty()) return null
        val end = (r.last).coerceAtMost(layout.layoutInput.text.length - 1).coerceAtLeast(r.first)
        return layout.getLineTop(layout.getLineForOffset(r.first)) to layout.getLineBottom(layout.getLineForOffset(end))
    }
}

/** The reading styles of the four block kinds (design/README.md, "Reader"; libretto.css `.book`). */
private fun blockStyle(text: ReaderText, block: Int, c: LibrettoColors): TextStyle {
    val base = ReadingType.book.copy(color = c.readText, hyphens = Hyphens.Auto, lineBreak = LineBreak.Paragraph)
    return when (text.kind(block)) {
        BlockKind.HEADING -> ReadingType.chapterTitle.copy(color = c.readText, lineBreak = LineBreak.Heading)
        BlockKind.PARAGRAPH -> if (text.indentFirstLine(block)) base.copy(textIndent = TextIndent(firstLine = 1.4.em)) else base
        BlockKind.VERSE -> base.copy(hyphens = Hyphens.None)
        BlockKind.OTHER -> base.copy(color = c.readMuted, fontSize = base.fontSize * 0.82f, lineHeight = base.fontSize * 0.82f * 1.5f)
    }
}

/**
 * One block of the book: a heading, a paragraph, verse or other text, with the lit band behind
 * the sentence being spoken, the place mark, the "Not read aloud" label and the marker of P19.
 *
 * It reads [lit] through a derived state, so a change of the lit sentence recomposes only the
 * blocks whose own lit sentence changed (at most two: the one it leaves and the one it enters);
 * the band's fade is read while drawing and costs no recomposition at all.
 */
@Composable
internal fun BookBlock(
    text: ReaderText,
    block: Int,
    lit: State<LitView>,
    place: PlaceMarkView?,
    geometry: BlockGeometry,
    onTap: (Int) -> Unit,
    onLongPress: (Int) -> Unit,
    /** Before [onLongPress]: the name under the finger, or null (the companion's "Who is this?"). */
    onLongPressName: (String?) -> Unit = {},
    /** Destination of a view-only jump. Never replaces the spoken sentence or saved place. */
    browsing: Int? = null,
) {
    val c = Libretto.colors
    val display = remember(text, block) { text.display(block) }
    val characters = LocalCharacters.current
    val links = remember(text, block, characters) {
        CharacterLinks(characters, display.text).apply {
            if (characters != null && text.kind(block) != BlockKind.HEADING) for (s in text.sentenceIds(block)) {
                text.sentenceRange(s)?.let { add(s, display.toDisplay(it)) }
            }
        }
    }
    val currentLinks by rememberUpdatedState(links)
    val litHere by remember(text, block) { derivedStateOf { lit.value.sentence?.takeIf { text.blockOf(it) == block } } }
    val markerHere by remember(text, block) {
        derivedStateOf { lit.value.let { v -> v.markerBefore?.takeIf { text.blockOf(it) == block }?.let { v.gap } } }
    }
    val placeHere = place?.takeIf { text.blockOf(it.sentence) == block }
    val bar = placeHere?.takeIf { it.kind == PositionRules.PlaceMark.MARGIN_BAR }
    val kind = text.kind(block)
    val style = remember(text, block, c) { blockStyle(text, block, c) }
    val destination = browsing?.takeIf { text.blockOf(it) == block }
    val annotated = remember(display, litHere, destination, c) { annotate(text, block, display, litHere, destination, c) }
    val layout = remember(text, block) { mutableStateOf<TextLayoutResult?>(null) }
    // The band fades in over 180 ms (design/README.md, "Read-along"): a new one for each sentence lit here.
    val fade = remember(litHere) { Animatable(0f) }
    LaunchedEffect(fade) { fade.animateTo(1f, tween(180)) }
    val tap by rememberUpdatedState(onTap)
    val press by rememberUpdatedState(onLongPress)
    val pressName by rememberUpdatedState(onLongPressName)
    val density = androidx.compose.ui.platform.LocalDensity.current
    val barX = with(density) { -14.dp.toPx() }
    val barWidth = with(density) { 3.dp.toPx() }
    // TalkBack: each sentence of the block as actions of its own: play from it (where it is timed) and its menu,
    // which offers "Who is this?" for the sentence's name, as a long-press on that name would (#168).
    val sentenceActions = text.sentenceIds(block).flatMap { s ->
        val sentence = text.sentenceRange(s)?.let { display.toDisplay(it) }?.takeIf { !it.isEmpty() }
            ?.let { display.text.substring(it.first.coerceAtLeast(0), (it.last + 1).coerceAtMost(display.text.length)) }
            ?: return@flatMap emptyList()
        val words = openingWords(sentence)
        listOfNotNull(
            text.timeOf(s)?.let { CustomAccessibilityAction(stringResource(R.string.a11y_play_from, words)) { tap(s); true } },
            CustomAccessibilityAction(stringResource(R.string.a11y_options_for, words)) { pressName(nameIn(sentence)); press(s); true },
        )
    }

    Column(
        Modifier
            .fillMaxWidth()
            .padding(
                top = when {
                    kind == BlockKind.HEADING -> if (block == 0) 8.dp else 28.dp
                    kind == BlockKind.VERSE || kind == BlockKind.OTHER -> 8.dp
                    else -> 0.dp
                },
                bottom = when (kind) {
                    BlockKind.HEADING -> 18.dp
                    BlockKind.VERSE, BlockKind.OTHER -> 8.dp
                    else -> 0.dp
                },
            )
            .drawBehind {
                // P13, P29: the "Your place" bar in the margin, beside the whole block.
                if (bar != null) {
                    drawRoundRect(c.place, topLeft = Offset(barX, 4f), size = Size(barWidth, size.height - 8f), cornerRadius = CornerRadius(barWidth / 2))
                }
            },
    ) {
        if (markerHere != null) Marker(markerHere!!)
        if (text.startsUnreadRun(block)) {
            Text(stringResource(R.string.not_read_aloud).uppercase(), style = ReadingType.sectionLabel, color = c.readMuted, modifier = Modifier.padding(bottom = 2.dp))
        }
        Text(
            annotated,
            style = style,
            onTextLayout = {
                layout.value = it
                geometry.layouts[block] = it
                geometry.displays[block] = display
            },
            modifier = Modifier
                .fillMaxWidth()
                .then(if (kind == BlockKind.VERSE) Modifier.padding(start = 16.dp) else Modifier)
                .then(if (kind == BlockKind.OTHER) Modifier.drawBehind { drawRect(c.divider, topLeft = Offset.Zero, size = Size(barWidth, size.height)) }.padding(start = 12.dp) else Modifier)
                .onPlaced { geometry.coordinates[block] = it }
                .testTag("block-$block")
                .semantics {
                    litSentence = litHere ?: -1
                    placeBar = bar?.sentence ?: -1
                    customActions = links.actions() + sentenceActions
                }
                .drawBehind {
                    val l = layout.value ?: return@drawBehind
                    litHere?.let { s -> text.sentenceRange(s)?.let { band(l, display.toDisplay(it), c.litBg.copy(alpha = c.litBg.alpha * fade.value)) } }
                    bar?.let { b -> text.sentenceRange(b.sentence)?.let { underline(l, display.toDisplay(it), c.place) } }
                }
                .characterUnderlines(links, c.accent) { layout.value }
                .pointerInput(text, block) {
                    detectTapGestures(
                        onTap = { at ->
                            if (!currentLinks.tap(layout.value, at)) sentenceAt(text, block, display, layout.value, at)?.let(tap)
                        },
                        onLongPress = { at ->
                            sentenceAt(text, block, display, layout.value, at)?.let {
                                pressName(layout.value?.let { l -> nameAt(display.text, l.getOffsetForPosition(at)) })
                                press(it)
                            }
                        },
                    )
                },
        )
    }
}

/** The first [count] words of [sentence], with "…" when there are more: how TalkBack names a sentence or phrase. */
internal fun openingWords(sentence: String, count: Int = 6): String {
    val words = sentence.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    return if (words.size <= count) words.joinToString(" ") else words.take(count).joinToString(" ") + "…"
}

/** The sentence under the finger, from the text layout and the sentences' offsets. */
private fun sentenceAt(text: ReaderText, block: Int, display: BlockDisplay, layout: TextLayoutResult?, at: Offset): Int? {
    val l = layout ?: return null
    if (at.y < 0f || at.y > l.size.height) return null
    return text.sentenceAt(block, display.toSource(l.getOffsetForPosition(at)))
}

private fun annotate(text: ReaderText, block: Int, display: BlockDisplay, lit: Int?, destination: Int?, c: LibrettoColors): AnnotatedString = buildAnnotatedString {
    append(display.text)
    if (display.numberLength > 0) {
        // "CHAPTER" and its number over the title: interface type, small, spaced, muted.
        addStyle(ReadingType.chapterNumber.toSpanStyle().copy(color = c.readMuted), 0, display.numberLength)
    }
    for (s in text.sentenceIds(block)) {
        val r = text.sentenceRange(s)?.let { display.toDisplay(it) } ?: continue
        if (r.isEmpty()) continue
        when {
            s == lit -> addStyle(SpanStyle(color = c.litText), r.first, r.last + 1)
            s == destination -> addStyle(SpanStyle(background = c.accentContainer, color = c.onAccentContainer), r.first, r.last + 1)
            text.neverReadAloud(s) -> addStyle(SpanStyle(color = c.readMuted), r.first, r.last + 1)
        }
    }
}

/** The lit band: a rounded rectangle behind each line of [range] (design/README.md: drawn from the TextLayoutResult). */
private fun DrawScope.band(layout: TextLayoutResult, range: IntRange, color: Color) {
    val n = layout.layoutInput.text.length
    if (range.isEmpty() || n == 0) return
    val first = range.first.coerceIn(0, n - 1)
    val last = range.last.coerceIn(first, n - 1)
    val padX = 0.14f * layout.layoutInput.style.fontSize.toPx()
    val inset = 1.dp.toPx()
    val radius = CornerRadius(4.dp.toPx())
    val firstLine = layout.getLineForOffset(first)
    val lastLine = layout.getLineForOffset(last)
    for (line in firstLine..lastLine) {
        val lineStart = layout.getLineStart(line)
        val lineEnd = layout.getLineEnd(line, visibleEnd = true)
        val from = maxOf(first, lineStart)
        val to = minOf(last, lineEnd - 1)
        if (to < from) continue
        val left = layout.getBoundingBox(from).left
        val right = layout.getBoundingBox(to).right
        val top = layout.getLineTop(line) + inset
        val bottom = layout.getLineBottom(line) - inset
        drawRoundRect(color, topLeft = Offset(minOf(left, right) - padX, top), size = Size(kotlin.math.abs(right - left) + 2 * padX, bottom - top), cornerRadius = radius)
    }
}

/** The place's underline where text and audio are not linked (libretto.css `.s.place`). */
private fun DrawScope.underline(layout: TextLayoutResult, range: IntRange, color: Color) {
    val n = layout.layoutInput.text.length
    if (range.isEmpty() || n == 0) return
    val first = range.first.coerceIn(0, n - 1)
    val last = range.last.coerceIn(first, n - 1)
    val stroke = 1.5.dp.toPx()
    val below = 5.dp.toPx()
    for (line in layout.getLineForOffset(first)..layout.getLineForOffset(last)) {
        val from = maxOf(first, layout.getLineStart(line))
        val to = minOf(last, layout.getLineEnd(line, visibleEnd = true) - 1)
        if (to < from) continue
        val y = layout.getLineBaseline(line) + below
        drawLine(color, Offset(layout.getBoundingBox(from).left, y), Offset(layout.getBoundingBox(to).right, y), stroke)
    }
}

/** P19: the thin marker where the audio is while it plays something that is not in the text. */
@Composable
private fun Marker(gap: Gap) {
    val c = Libretto.colors
    val label = stringResource(
        when (gap) {
            Gap.NOTICE -> R.string.marker_notice
            Gap.CLOSING -> R.string.marker_closing
            Gap.NOT_IN_TEXT -> R.string.marker_not_in_text
        },
    )
    Row(
        Modifier.fillMaxWidth().heightIn(min = 40.dp).padding(vertical = 4.dp).testTag("marker"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        HorizontalDivider(Modifier.weight(1f), color = c.accent)
        Text(label, style = androidx.compose.material3.MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold), color = c.accent)
        HorizontalDivider(Modifier.weight(1f), color = c.accent)
    }
}
