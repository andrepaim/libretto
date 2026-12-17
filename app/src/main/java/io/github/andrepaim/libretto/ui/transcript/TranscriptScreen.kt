@file:OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)

package io.github.andrepaim.libretto.ui.transcript

import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.github.andrepaim.libretto.R
import io.github.andrepaim.libretto.ui.characters.CharacterLinks
import io.github.andrepaim.libretto.ui.characters.LocalCharacters
import io.github.andrepaim.libretto.ui.characters.characterUnderlines
import io.github.andrepaim.libretto.data.ReaderTextSize
import io.github.andrepaim.libretto.data.Settings
import io.github.andrepaim.libretto.ui.Format
import io.github.andrepaim.libretto.ui.companion.CompanionSpark
import io.github.andrepaim.libretto.ui.companion.nameAt
import io.github.andrepaim.libretto.ui.companion.nameIn
import io.github.andrepaim.libretto.ui.components.IconBtn
import io.github.andrepaim.libretto.ui.components.PlayButton
import io.github.andrepaim.libretto.ui.components.ProgressLine
import io.github.andrepaim.libretto.ui.components.SkipButton
import io.github.andrepaim.libretto.ui.components.SpriteIcon
import io.github.andrepaim.libretto.ui.reader.MoreSheet
import io.github.andrepaim.libretto.ui.reader.SheetRow
import io.github.andrepaim.libretto.ui.reader.TextSheet
import io.github.andrepaim.libretto.ui.theme.Libretto
import io.github.andrepaim.libretto.ui.theme.ReadingType
import kotlinx.coroutines.flow.filterIsInstance
import libretto.core.transcript.PhraseRef
import libretto.core.companion.PhraseIds
import androidx.compose.runtime.rememberUpdatedState

/** The index of the phrase being spoken in a paragraph, for the tests and as the screen reader's state. */
val LitPhrase = androidx.compose.ui.semantics.SemanticsPropertyKey<Int>("LitPhrase")
private var androidx.compose.ui.semantics.SemanticsPropertyReceiver.litPhrase by LitPhrase

/** What the transcript page offers of the companion: ✦ in the dock and two rows in the long-press menu. */
class TranscriptCompanion(
    val open: () -> Unit,
    val whoIs: (phrase: PhraseRef, name: String, move: () -> Unit) -> Unit,
    val explain: (phrase: PhraseRef, passage: String, move: () -> Unit) -> Unit,
)

/** Where each paragraph composed now is laid out, for following the phrase spoken; a paragraph scrolled away is forgotten. */
private class ParaGeometry {
    val layouts = HashMap<String, TextLayoutResult>()
}

/** A paragraph's text and where each of its phrases is in it. */
private class ParaText(val text: String, val ranges: List<Pair<Int, IntRange>>) {
    fun phraseAt(offset: Int): Int? = ranges.firstOrNull { offset in it.second }?.first ?: ranges.lastOrNull { it.second.first <= offset }?.first
    fun range(index: Int): IntRange? = ranges.firstOrNull { it.first == index }?.second
}

private fun paraText(p: TranscriptItem.Para): ParaText {
    val sb = StringBuilder()
    val ranges = ArrayList<Pair<Int, IntRange>>()
    for ((i, ph) in p.phrases.withIndex()) {
        if (i > 0) sb.append(' ')
        val start = sb.length
        sb.append(ph.text)
        ranges += ph.index to (start until sb.length)
    }
    return ParaText(sb.toString(), ranges)
}

/**
 * The transcript page: the open recording's transcript, part by part, in the reader's type and
 * colours, between a top bar (the part at the top of the page, the text sheet, More) and the
 * reader's dock (where the audio is, the companion's ✦, the transport). The phrase being spoken is
 * lit and followed; a drag stops following and "Back to the voice" returns; a tap on a phrase
 * plays from it, with Undo (P7, P12); a long-press opens Play from here and the companion's rows.
 */
@Composable
fun TranscriptScreen(
    state: TranscriptUiState,
    lit: State<PhraseRef?>,
    vm: TranscriptViewModel,
    onBack: () -> Unit,
    settings: Settings,
    onOpenPlayer: (() -> Unit)? = null,
    onOpenBook: (() -> Unit)? = null,
    companion: TranscriptCompanion? = null,
    onCharacters: (() -> Unit)? = null,
) {
    val c = Libretto.colors
    val listState = rememberLazyListState()
    val geometry = remember { ParaGeometry() }
    var sheet by rememberSaveable { mutableStateOf<String?>(null) }
    var pressedName by remember { mutableStateOf<String?>(null) }
    val phone = LocalDensity.current
    val step by settings.readerTextSize.collectAsState()
    val textDensity = remember(phone, step) { Density(phone.density, phone.fontScale * ReaderTextSize.scale(step)) }
    DisposableEffect(Unit) {
        vm.opened()
        onDispose { }
    }
    val ready = state as? TranscriptUiState.Ready
    Column(Modifier.fillMaxSize().background(c.readBg).testTag("transcript")) {
        val items = ready?.items.orEmpty()
        val top by remember(items) {
            derivedStateOf { items.getOrNull((listState.firstVisibleItemIndex - 1).coerceAtLeast(0))?.part }
        }
        val headings = remember(items) { items.filterIsInstance<TranscriptItem.Heading>().associateBy { it.part } }
        val partTitle = top?.let { p -> headings[p]?.title ?: stringResource(R.string.part_n, p + 1) }
        TopBar(
            title = partTitle ?: ready?.bookTitle ?: stringResource(R.string.transcript_title),
            subtitle = ready?.bookTitle?.takeIf { partTitle != null },
            onBack = onBack,
            onTextSheet = { sheet = "text" },
            onMore = { sheet = "more" },
        )
        if (ready == null) return@Column
        val empty = ready.empty
        Box(Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize()
                    .then(if (ready.isPlaying && !empty) Modifier.keepScreenOn() else Modifier)
                    .testTag("transcript-text"),
                contentPadding = PaddingValues(start = 22.dp, end = 22.dp, top = 4.dp, bottom = 24.dp),
            ) {
                item(key = "note") { Note(empty) }
                itemsIndexed(items, key = { _, it -> it.key }, contentType = { _, it -> it.javaClass }) { _, item ->
                    CompositionLocalProvider(LocalDensity provides textDensity) {
                        when (item) {
                            is TranscriptItem.Heading -> Heading(item)
                            is TranscriptItem.Gap -> GapLine(item)
                            is TranscriptItem.Para -> Paragraph(item, lit, geometry, vm, onName = { pressedName = it })
                        }
                    }
                }
            }
            Column(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                ready.chip?.let { Chip(it, vm::undo) }
                if (ready.pill) Pill(vm::backToTheVoice, Modifier)
            }
        }
        Dock(ready, vm, companion)
        Follow(ready, items, lit, listState, geometry, vm)
        ready.menu?.let { menu -> PhraseSheet(menu, pressedName, vm, companion) }
        when (sheet) {
            "text" -> TextSheet(settings) { sheet = null }
            "more" -> MoreSheet(onContents = null, onOpenPlayer = onOpenPlayer, onOpenBook = onOpenBook, onCharacters = onCharacters) { sheet = null }
        }
    }
}

@Composable
private fun TopBar(title: String, subtitle: String?, onBack: () -> Unit, onTextSheet: () -> Unit, onMore: () -> Unit) {
    val c = Libretto.colors
    val large = Libretto.largeText
    Row(
        Modifier.fillMaxWidth().background(c.readBg).statusBarsPadding().heightIn(min = 64.dp).padding(4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        IconBtn(R.drawable.ic_back, stringResource(R.string.back), onBack)
        Column(Modifier.weight(1f).heightIn(min = 48.dp).padding(horizontal = 4.dp), verticalArrangement = Arrangement.Center) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = c.text, maxLines = if (large) 2 else 1, overflow = TextOverflow.Ellipsis)
            if (subtitle != null && !large) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconBtn(R.drawable.ic_textsize, stringResource(R.string.text_size), onTextSheet)
        IconBtn(R.drawable.ic_more, stringResource(R.string.more), onMore)
    }
}

/** The line at the top: what this text is, and that nothing is made yet when nothing is. */
@Composable
private fun Note(empty: Boolean) {
    val c = Libretto.colors
    Row(
        Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 12.dp).background(c.s2, RoundedCornerShape(12.dp)).padding(horizontal = 12.dp, vertical = 10.dp).testTag("transcript-note"),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SpriteIcon(R.drawable.ic_wave, null, size = 18.dp, tint = c.accent)
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.transcript_page_note), style = MaterialTheme.typography.bodySmall, color = c.text)
            if (empty) Text(stringResource(R.string.transcript_empty), style = MaterialTheme.typography.bodySmall, color = c.muted, modifier = Modifier.padding(top = 4.dp).testTag("transcript-empty"))
        }
    }
}

@Composable
private fun Heading(item: TranscriptItem.Heading) {
    val c = Libretto.colors
    Column(Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 10.dp).semantics(mergeDescendants = true) { heading() }.testTag("heading-${item.part}")) {
        Text(stringResource(R.string.part_n, item.part + 1).uppercase(), style = ReadingType.chapterNumber, color = c.readMuted)
        item.title?.let { Text(it, style = ReadingType.chapterTitle, color = c.readText, modifier = Modifier.padding(top = 4.dp)) }
    }
}

@Composable
private fun GapLine(item: TranscriptItem.Gap) {
    val c = Libretto.colors
    val words = StatusWords.gap(item.part, item.gap, rememberWords())
    Row(
        Modifier.fillMaxWidth().padding(vertical = 8.dp).background(c.s1, RoundedCornerShape(12.dp)).padding(horizontal = 12.dp, vertical = 10.dp).testTag("gap-${item.part}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SpriteIcon(R.drawable.ic_wave, null, size = 16.dp, tint = c.readMuted)
        Text(words, style = MaterialTheme.typography.bodySmall, color = c.readMuted)
    }
}

@Composable
private fun Paragraph(item: TranscriptItem.Para, lit: State<PhraseRef?>, geometry: ParaGeometry, vm: TranscriptViewModel, onName: (String?) -> Unit) {
    val c = Libretto.colors
    val text = remember(item) { paraText(item) }
    val characters = LocalCharacters.current
    val links = remember(item, characters) {
        CharacterLinks(characters, text.text).apply {
            for ((i, range) in text.ranges) {
                if (PhraseIds.fits(item.part, i)) add(PhraseIds.of(item.part, i), range)
            }
        }
    }
    val currentLinks by rememberUpdatedState(links)
    // Only the paragraph that holds the phrase spoken is drawn again when it moves on.
    val mine by remember(item) { derivedStateOf { lit.value?.takeIf { it.part == item.part }?.index?.takeIf { text.range(it) != null } } }
    val shown: AnnotatedString = remember(text, mine, c) {
        buildAnnotatedString {
            append(text.text)
            mine?.let { i -> text.range(i)?.let { r -> addStyle(SpanStyle(background = c.litBg, color = c.litText), r.first, r.last + 1) } }
        }
    }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    fun phraseAt(o: androidx.compose.ui.geometry.Offset): Pair<Int, Int>? {
        val l = layout ?: return null
        val offset = l.getOffsetForPosition(o)
        return text.phraseAt(offset)?.let { it to offset }
    }
    // Its layout is kept while it is composed, and dropped when it scrolls away.
    DisposableEffect(item.key) { onDispose { geometry.layouts.remove(item.key) } }
    val first = item.phrases.first().index
    // TalkBack: each phrase as actions of its own, as a tap and a long-press on it would be; its menu
    // offers "Who is this?" for the phrase's name, as a long-press on that name would (#168).
    val phraseActions = item.phrases.flatMap { ph ->
        val ref = PhraseRef(item.part, ph.index)
        val words = io.github.andrepaim.libretto.ui.reader.openingWords(ph.text)
        listOf(
            androidx.compose.ui.semantics.CustomAccessibilityAction(stringResource(R.string.a11y_play_from, words)) { vm.tap(ref); true },
            androidx.compose.ui.semantics.CustomAccessibilityAction(stringResource(R.string.a11y_options_for, words)) { onName(nameIn(ph.text)); vm.longPress(ref); true },
        )
    }
    Text(
        shown,
        style = ReadingType.book.copy(color = c.readText),
        onTextLayout = { layout = it; geometry.layouts[item.key] = it },
        modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)
            .semantics {
                mine?.let { litPhrase = it }
                onClick { vm.tap(PhraseRef(item.part, first)); true }
                // Never the name of an earlier long-press (#168): this paragraph's first phrase's own.
                onLongClick { onName(nameIn(item.phrases.first().text)); vm.longPress(PhraseRef(item.part, first)); true }
                customActions = links.actions() + phraseActions
            }
            .characterUnderlines(links, c.accent) { layout }
            .pointerInput(item) {
                detectTapGestures(
                    onTap = { o ->
                        if (!currentLinks.tap(layout, o)) phraseAt(o)?.let { (i, _) -> vm.tap(PhraseRef(item.part, i)) }
                    },
                    onLongPress = { o ->
                        phraseAt(o)?.let { (i, offset) ->
                            onName(nameAt(text.text, offset))
                            vm.longPress(PhraseRef(item.part, i))
                        }
                    },
                )
            }
            .testTag("para-${item.part}-$first"),
    )
}

@Composable
private fun Pill(onClick: () -> Unit, modifier: Modifier) {
    val c = Libretto.colors
    Box(
        modifier.padding(12.dp).heightIn(min = 48.dp).background(c.accentContainer, RoundedCornerShape(24.dp))
            .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 16.dp).testTag("pill"),
        contentAlignment = Alignment.Center,
    ) {
        Text(stringResource(R.string.back_to_the_voice), style = MaterialTheme.typography.labelLarge, color = c.onAccentContainer, modifier = Modifier.padding(vertical = 12.dp))
    }
}

/** P7's chip, as the reader's (P10): "Moved from Part 1, 1:41", with Undo (P12) for five seconds. */
@Composable
private fun Chip(chip: TranscriptChip, onUndo: () -> Unit) {
    val c = Libretto.colors
    Row(
        Modifier.padding(top = 12.dp).fillMaxWidth().heightIn(min = 48.dp).background(c.inverse, RoundedCornerShape(12.dp)).padding(start = 16.dp, end = 4.dp).testTag("chip"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val words = if (chip.fromPart != null && chip.fromMs != null) stringResource(R.string.moved_from_part, chip.fromPart, Format.clock(chip.fromMs)) else stringResource(R.string.moved)
        Text(words, style = MaterialTheme.typography.bodyMedium, color = c.onInverse, modifier = Modifier.weight(1f).padding(vertical = 6.dp))
        if (chip.undo) {
            androidx.compose.material3.TextButton(
                onClick = onUndo,
                modifier = Modifier.heightIn(min = 48.dp).testTag("chip-undo"),
                colors = androidx.compose.material3.ButtonDefaults.textButtonColors(contentColor = c.inverseAccent),
            ) {
                Text(stringResource(R.string.undo), style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

/** The reader's dock: progress in the part, where the audio is, the companion's ✦, the transport. */
@Composable
private fun Dock(state: TranscriptUiState.Ready, vm: TranscriptViewModel, companion: TranscriptCompanion?) {
    val c = Libretto.colors
    Box(Modifier.fillMaxWidth().background(c.s1).testTag("dock")) {
        ProgressLine(if (state.partDurationMs > 0) state.positionMs.toFloat() / state.partDurationMs else 0f)
        Column(Modifier.navigationBarsPadding().padding(start = 8.dp, end = 8.dp, bottom = 4.dp)) {
            FlowRow(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 10.dp, top = 4.dp),
                verticalArrangement = Arrangement.Center,
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                val part = stringResource(R.string.reader_part, state.partNumber)
                val at = if (state.isPlaying) stringResource(R.string.reader_at_of, Format.clock(state.positionMs), Format.clock(state.partDurationMs))
                else stringResource(R.string.reader_paused_at, Format.clock(state.positionMs))
                Text(
                    buildAnnotatedString {
                        withStyle(SpanStyle(color = c.text, fontWeight = FontWeight.SemiBold)) { append(part) }
                        append(" · $at")
                    },
                    style = MaterialTheme.typography.bodySmall, color = c.muted,
                    modifier = Modifier.weight(1f).padding(vertical = 4.dp),
                )
                if (companion != null) CompanionSpark(companion.open)
            }
            Row(
                Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(28.dp, Alignment.CenterHorizontally),
            ) {
                SkipButton(forward = false, onClick = vm::back15)
                PlayButton(state.isPlaying, vm::togglePlay)
                SkipButton(forward = true, onClick = vm::forward30)
            }
        }
    }
}

/**
 * Following the phrase spoken: when it leaves the reading band (the top sixth to two thirds of
 * the page), the page glides to put it a third of the way down; when it is far, the page jumps.
 * A drag by the person, and nothing else, stops following. "Back to the voice" and opening the
 * page bring the phrase into view whatever the band says.
 */
@Composable
private fun Follow(state: TranscriptUiState.Ready, items: List<TranscriptItem>, lit: State<PhraseRef?>, listState: LazyListState, geometry: ParaGeometry, vm: TranscriptViewModel) {
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.filterIsInstance<DragInteraction.Start>().collect { vm.scrolledByHand() }
    }
    // The list's index of each phrase's paragraph (the note is the first row).
    val where = remember(items) {
        val m = HashMap<Int, MutableList<Pair<IntRange, Int>>>()
        items.forEachIndexed { i, it ->
            if (it is TranscriptItem.Para) m.getOrPut(it.part) { ArrayList() } += (it.phrases.first().index..it.phrases.last().index) to (i + 1)
        }
        m
    }
    fun rowOf(ref: PhraseRef): Pair<Int, String>? {
        val row = where[ref.part]?.firstOrNull { ref.index in it.first }?.second ?: return null
        return row to items[row - 1].key
    }
    suspend fun bring(ref: PhraseRef, force: Boolean) {
        val (row, key) = rowOf(ref) ?: return
        val h = listState.layoutInfo.viewportSize.height.toFloat()
        var info = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == row }
        if (info == null) {
            listState.scrollToItem(row)
            withFrameNanos { }
            withFrameNanos { }
            info = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == row } ?: return
        }
        val layout = geometry.layouts[key]
        val para = items[row - 1] as TranscriptItem.Para
        val range = paraText(para).range(ref.index)
        val lineTop = if (layout != null && range != null && range.first < layout.layoutInput.text.length) layout.getLineTop(layout.getLineForOffset(range.first)) else 0f
        val y = info.offset + lineTop
        if (!force && y >= h / 6 && y <= h * 2 / 3) return
        val delta = y - h / 3
        if (kotlin.math.abs(delta) < 1f) return
        if (kotlin.math.abs(delta) > h * 2) listState.scrollBy(delta) else listState.animateScrollBy(delta, tween(350))
    }
    val ref = lit.value
    LaunchedEffect(state.following, ref, items.size) {
        if (!state.following || ref == null) return@LaunchedEffect
        withFrameNanos { }
        runCatching { bring(ref, force = false) }
    }
    LaunchedEffect(state.scrollSerial) {
        val r = lit.value ?: return@LaunchedEffect
        withFrameNanos { }
        withFrameNanos { }
        runCatching { bring(r, force = true) }
    }
}

/** The long-press menu on a phrase: Play from here, Who is this? when a name was pressed, Explain this passage. */
@Composable
private fun PhraseSheet(menu: PhraseMenu, name: String?, vm: TranscriptViewModel, companion: TranscriptCompanion?) {
    val c = Libretto.colors
    ModalBottomSheet(onDismissRequest = vm::dismissMenu, containerColor = c.s2, modifier = Modifier.testTag("phrase-menu")) {
        Text(
            "“" + menu.text + "”",
            style = ReadingType.quote.copy(fontSize = MaterialTheme.typography.titleSmall.fontSize, lineHeight = MaterialTheme.typography.titleSmall.lineHeight),
            color = c.text, maxLines = 3, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
        )
        Column(Modifier.padding(bottom = 16.dp).navigationBarsPadding()) {
            SheetRow(R.drawable.ic_play, stringResource(R.string.play_from_here), null, Modifier.testTag("menu-play")) { vm.playFrom(menu.phrase) }
            if (companion != null) {
                // A phrase not heard yet: "Move my place here" moves the place to its end, without playing.
                val move = { vm.moveHereToAsk(menu.phrase) }
                if (name != null) {
                    SheetRow(R.drawable.ic_person, stringResource(R.string.feature_who), name, Modifier.testTag("menu-who")) {
                        vm.dismissMenu()
                        companion.whoIs(menu.phrase, name, move)
                    }
                }
                SheetRow(R.drawable.ic_explain, stringResource(R.string.feature_explain), null, Modifier.testTag("menu-explain")) {
                    vm.dismissMenu()
                    companion.explain(menu.phrase, menu.text, move)
                }
            }
        }
    }
}
