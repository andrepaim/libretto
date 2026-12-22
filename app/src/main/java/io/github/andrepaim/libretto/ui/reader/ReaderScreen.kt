package io.github.andrepaim.libretto.ui.reader

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Density
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import io.github.andrepaim.libretto.data.ReaderTextSize
import io.github.andrepaim.libretto.data.Settings
import io.github.andrepaim.libretto.data.ThemeChoice
import io.github.andrepaim.libretto.fake.InMemorySettings
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import io.github.andrepaim.libretto.R
import io.github.andrepaim.libretto.data.DownloadState
import io.github.andrepaim.libretto.reader.Follow
import io.github.andrepaim.libretto.reader.LitView
import io.github.andrepaim.libretto.reader.ReaderText
import io.github.andrepaim.libretto.reader.ReadingLine
import io.github.andrepaim.libretto.reader.VisibleBlock
import io.github.andrepaim.libretto.ui.Format
import io.github.andrepaim.libretto.ui.noticeWords
import io.github.andrepaim.libretto.ui.text
import io.github.andrepaim.libretto.ui.components.IconBtn
import io.github.andrepaim.libretto.ui.components.PlayButton
import io.github.andrepaim.libretto.ui.components.ProgressLine
import io.github.andrepaim.libretto.ui.components.SkipButton
import io.github.andrepaim.libretto.ui.components.SpriteIcon
import io.github.andrepaim.libretto.ui.companion.CompanionSentenceRows
import io.github.andrepaim.libretto.ui.companion.CompanionSpark
import io.github.andrepaim.libretto.ui.companion.ReaderCompanion
import io.github.andrepaim.libretto.ui.theme.Libretto
import io.github.andrepaim.libretto.ui.theme.ReadingType
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.map
import libretto.core.Pill

/**
 * The reader (design/mockups/screens/reader.html and read-along.html): the book's text in one
 * scrolling column, laid out lazily block by block, between the chapter's top bar and the dock.
 *
 * The column is a [LazyColumn] of the text's blocks: only the blocks on screen (and the next one
 * or two) are composed and measured, so a whole novel costs what a screenful costs, and a jump to
 * a far chapter measures nothing in between. The lit sentence arrives as [lit], apart from
 * [state], and is read inside each block, so a new sentence redraws the one or two blocks it
 * touches, not the screen.
 */
@Composable
fun ReaderScreen(
    state: ReaderUiState,
    lit: State<LitView>,
    actions: ReaderActions,
    onBack: () -> Unit,
    /** The text sheet's choices (reader.html, "Text size and theme"), kept across restarts. */
    settings: Settings = remember { InMemorySettings() },
    /** The "More" menu's way to the player and to the book page; an item without one is not shown. */
    onOpenPlayer: (() -> Unit)? = null,
    onOpenBook: (() -> Unit)? = null,
    /** The companion's ✦ in the dock and its rows in the long-press menu (ui/companion); none without it. */
    companion: ReaderCompanion? = null,
    onBookmarks: (() -> Unit)? = null,
    onBookmarkSentence: ((Int) -> Unit)? = null,
    onCharacters: (() -> Unit)? = null,
) {
    val c = Libretto.colors
    // The name under the last long-press, for the companion's "Who is this?" (ui/companion).
    var pressedName by remember { mutableStateOf<String?>(null) }
    val ready = state as? ReaderUiState.Ready
    val listState = rememberLazyListState()
    val geometry = remember { BlockGeometry() }
    val list = remember { arrayOfNulls<LayoutCoordinates>(1) }
    var sheet by rememberSaveable { mutableStateOf<ReaderSheet?>(null) }
    // Libretto's size for the book's text, on top of the phone's font size.
    val phone = LocalDensity.current
    val step by settings.readerTextSize.collectAsState()
    val bookDensity = remember(phone, step) { Density(phone.density, phone.fontScale * ReaderTextSize.scale(step)) }

    DisposableEffect(Unit) {
        actions.opened()
        onDispose { actions.left() }
    }
    // P14: home, the screen going off and the app going away also leave the reader.
    var stopped by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { stopped = true; actions.left() }
    LifecycleEventEffect(Lifecycle.Event.ON_START) {
        if (stopped) { stopped = false; actions.opened() }
    }

    Column(Modifier.fillMaxSize().background(c.readBg).testTag("reader")) {
        val text = ready?.text
        val banner = ready != null && ready.readAlong != ReadAlongMode.LINKED
        val offset = if (banner) 1 else 0
        val visibleBlocks by remember(listState, offset) {
            derivedStateOf {
                val first = (listState.firstVisibleItemIndex - offset).coerceAtLeast(0)
                val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: first
                first..(last - offset).coerceAtLeast(first)
            }
        }
        val current = if (text != null) {
            val block = text.chapterBarBlock(visibleBlocks, ready.browsing, lit.value.sentence, ready.place?.sentence, ready.following)
            val chapter = text.chapterOf(block)
            remember(text, chapter) { text.contents.indexOfFirst { it.chapter.id == chapter?.id } }
        } else -1
        AnimatedVisibility(visible = ready?.controlsVisible != false) {
            Column {
                ReaderTopBar(
                    title = ready?.bookTitle,
                    onBack = onBack,
                    onSearch = if (text != null) actions::openSearch else null,
                    onBookmarks = onBookmarks,
                    onTextSheet = { sheet = ReaderSheet.TEXT },
                    onMore = { sheet = ReaderSheet.MORE },
                )
                if (text != null && text.contents.isNotEmpty()) ChapterBar(text, current, actions)
            }
        }
        if (ready == null) return@Column
        Box(Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize()
                    .then(if (ready.isPlaying && text != null) Modifier.keepScreenOn() else Modifier)
                    .onPlaced { list[0] = it }.testTag("reader-text"),
                contentPadding = PaddingValues(start = 22.dp, end = 22.dp, top = 4.dp, bottom = 24.dp),
            ) {
                if (banner) item(key = "banner") { Banner(ready) }
                if (text != null) {
                    items(count = text.blockCount, key = { text.blockId(it) }, contentType = { text.kind(it) }) { block ->
                        DisposableEffect(block) { onDispose { geometry.forget(block) } }
                        CompositionLocalProvider(LocalDensity provides bookDensity) {
                            BookBlock(text, block, lit, ready.place, geometry, actions::tap, actions::longPress, onLongPressName = { pressedName = it }, browsing = ready.browsing)
                        }
                    }
                }
            }
            Floating(ready, actions, Modifier.align(Alignment.BottomCenter))
        }
        AnimatedVisibility(visible = ready.controlsVisible) { Dock(ready, actions, companion) }

        if (text != null) {
            ViewEffects(ready, text, lit, listState, geometry, list, offset, actions)
            ready.menu?.let { menu ->
                SentenceSheet(menu, actions) {
                    if (onBookmarkSentence != null) {
                        SheetRow(R.drawable.ic_pin, "Bookmark passage", null, Modifier.testTag("reader-bookmark-sentence")) {
                            actions.dismissMenu()
                            onBookmarkSentence(menu.sentence)
                        }
                    }
                    companion?.let { CompanionSentenceRows(menu, pressedName, actions, it) }
                }
            }
            if (ready.contentsOpen) ContentsSheet(text, ready, current, actions)
            if (ready.searchOpen) PassageSearchSheet(text, actions)
        }
        when (sheet) {
            ReaderSheet.TEXT -> TextSheet(settings) { sheet = null }
            ReaderSheet.HIGHLIGHTS -> if (text != null) {
                HighlightsSheet(text, ready, onClose = { sheet = null }) { sentence ->
                    sheet = null
                    actions.browseSentence(sentence)
                }
            }
            ReaderSheet.MORE -> MoreSheet(
                onHighlights = if (text?.edition?.included?.highlights.isNullOrEmpty()) null
                    else ({ sheet = ReaderSheet.HIGHLIGHTS }),
                onContents = if (text != null && text.contents.isNotEmpty()) actions::openContents else null,
                onCharacters = onCharacters,
                onOpenPlayer = onOpenPlayer,
                onOpenBook = onOpenBook,
            ) { sheet = null }
            null -> Unit
        }
    }
}

private enum class ReaderSheet { TEXT, MORE, HIGHLIGHTS }

/** Where a block's text and a sentence in it are in the list's viewport, from the layouts the blocks keep. */
private class Placer(val text: ReaderText, val listState: LazyListState, val geometry: BlockGeometry, val list: Array<LayoutCoordinates?>, val offset: Int) {
    val viewport: Float get() = listState.layoutInfo.viewportSize.height.toFloat()

    /** The top of [block]'s text in the viewport, for a block the list placed in its last layout (a block kept for later has stale coordinates). */
    fun blockTop(block: Int): Float? {
        if (listState.layoutInfo.visibleItemsInfo.none { it.index == block + offset }) return null
        val l = list[0]?.takeIf { it.isAttached } ?: return null
        val t = geometry.coordinates[block]?.takeIf { it.isAttached } ?: return null
        return l.localPositionOf(t, Offset.Zero).y
    }

    fun visible(): List<VisibleBlock> = listState.layoutInfo.visibleItemsInfo.mapNotNull { item ->
        val b = item.index - offset
        if (b < 0) return@mapNotNull null
        val top = blockTop(b) ?: return@mapNotNull null
        val h = geometry.layouts[b]?.size?.height?.toFloat() ?: return@mapNotNull null
        VisibleBlock(b, top, h)
    }

    /** The span of [sentence] in the viewport, or null when its block is not laid out. */
    fun sentence(sentence: Int): Pair<Float, Float>? {
        val b = text.blockOf(sentence)
        if (b < 0) return null
        val top = blockTop(b) ?: return null
        val range = text.sentenceRange(sentence) ?: return null
        val (a, z) = geometry.span(b, range) ?: return null
        return top + a to top + z
    }

    fun lineTop(block: Int, sentence: Int): Float? {
        val range = text.sentenceRange(sentence) ?: return null
        return geometry.span(block, range)?.first
    }

    /** Brings [sentence] to [y] of the viewport: a glide when it is near, a jump when it is not composed. */
    suspend fun bring(sentence: Int, y: (Float) -> Float, animate: Boolean) {
        var span = sentence(sentence)
        if (span == null) {
            val b = text.blockOf(sentence)
            if (b < 0) return
            listState.scrollToItem(b + offset)
            // The jumped-to block's text layout and place can come a frame after the list's own
            // layout. Without them the block stayed at the top with the sentence wherever it fell
            // in it (at the largest text, the bottom edge) until the next sentence lit.
            for (frame in 0 until JUMP_FRAMES) {
                awaitLayout()
                span = sentence(sentence)
                if (span != null) break
            }
            listState.scrollBy((span ?: return).first - y(viewport))
            return
        }
        val delta = span.first - y(viewport)
        if (kotlin.math.abs(delta) < 1f) return
        if (animate) listState.animateScrollBy(delta, tween(Follow.GLIDE_MS)) else listState.scrollBy(delta)
    }
}

/** How many frames a jump waits for the block it jumped to. */
private const val JUMP_FRAMES = 10

/**
 * Waits until a frame has been laid out: a frame callback runs before that frame's layout, so the
 * second one comes after the layout that a scroll or a first composition asked for.
 */
private suspend fun awaitLayout() {
    withFrameNanos { }
    withFrameNanos { }
}

/** Follow, the scroll requests, a scroll by hand, and what the view tells the view model. */
@Composable
private fun ViewEffects(
    ready: ReaderUiState.Ready,
    text: ReaderText,
    lit: State<LitView>,
    listState: LazyListState,
    geometry: BlockGeometry,
    list: Array<LayoutCoordinates?>,
    offset: Int,
    actions: ReaderActions,
) {
    val placer = remember(text, offset) { Placer(text, listState, geometry, list, offset) }

    // P8: a drag by the person, and nothing else, is a scroll by hand.
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.filterIsInstance<DragInteraction.Start>().collect { actions.scrolledByHand() }
    }

    // The view model's moves of the view: opening (P14), the contents (P9), the pills (P8, P15).
    val request = ready.scroll
    LaunchedEffect(request?.serial, placer) {
        val r = request ?: return@LaunchedEffect
        awaitLayout() // the first layout of a newly opened reader
        val y: (Float) -> Float = if (r.target.anchor == Anchor.TOP_THIRD) Follow::bandTop else { _ -> 1f }
        try {
            placer.bring(r.target.sentence, y, animate = placer.sentence(r.target.sentence) != null)
        } catch (e: kotlinx.coroutines.CancellationException) {
            // A scroll by hand cancels the move; it is over all the same, so that follow is not held back.
            if (!isActive) throw e
        }
        actions.scrollDone(r.serial)
    }

    // P15: follow the lit sentence, moving only when it leaves the reading band. While a move of
    // the view is pending (the reader opening at the lit sentence) it waits: two scrolls at once
    // cancel each other, and one cancelled half way left the sentence at the bottom edge.
    val sentence = lit.value.sentence
    val moving = request != null
    LaunchedEffect(ready.following, sentence, placer, moving) {
        if (!ready.following || sentence == null || moving) return@LaunchedEffect
        withFrameNanos { }
        while (true) {
            val span = placer.sentence(sentence)
            if (span == null) {
                placer.bring(sentence, Follow::bandTop, animate = false)
                return@LaunchedEffect
            }
            val (top, bottom) = span
            val h = placer.viewport
            val tall = bottom - top > h * 2f / 3f
            val spoken = if (!tall) 0f else spokenFraction(text, sentence, actions)
            val d = Follow.scrollBy(h, top, bottom, spoken)
            if (d != null) listState.animateScrollBy(d, if (tall) tween(Follow.TALL_STEP_MS.toInt(), easing = LinearEasing) else tween(Follow.GLIDE_MS))
            if (!tall) return@LaunchedEffect
            delay(Follow.TALL_STEP_MS)
        }
    }

    // What the view shows, for the reading line (P13, P14), the pill and "Move my place here" (P8).
    val place = ready.place?.sentence
    LaunchedEffect(placer, place) {
        snapshotFlow { listState.layoutInfo }
            .map {
                val visible = placer.visible()
                val h = placer.viewport
                val reading = ReadingLine.find(visible, text, placer::lineTop)
                val onScreen = place != null && placer.sentence(place)?.let { (a, z) -> ReadingLine.onScreen(a, z, h) } == true
                val away = ReadingLine.screensAway(place?.let { text.blockOf(it) }?.takeIf { it >= 0 } ?: 0, visible, h)
                ReaderViewport(reading, onScreen, away)
            }
            .distinctUntilChanged()
            .collect { actions.viewMoved(it) }
    }
}

/** How much of [sentence] has been spoken, 0 to 1, by the playhead now. */
private fun spokenFraction(text: ReaderText, sentence: Int, actions: ReaderActions): Float {
    val t = text.timeOf(sentence) ?: return 0f
    val head = actions.playheadNow() ?: return 0f
    if (head.file != t.file || t.endMs <= t.startMs) return 0f
    return ((head.ms - t.startMs).toFloat() / (t.endMs - t.startMs)).coerceIn(0f, 1f)
}

@Composable
private fun ReaderTopBar(
    title: String?,
    onBack: () -> Unit,
    onSearch: (() -> Unit)?,
    onBookmarks: (() -> Unit)?,
    onTextSheet: () -> Unit,
    onMore: () -> Unit,
) {
    val c = Libretto.colors
    Row(
        Modifier.fillMaxWidth().background(c.readBg).statusBarsPadding().heightIn(min = 52.dp).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconBtn(R.drawable.ic_back, stringResource(R.string.back), onBack)
        Text(title.orEmpty(), style = MaterialTheme.typography.titleSmall, color = c.text,
            maxLines = if (Libretto.largeText) 2 else 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (onSearch != null) IconBtn(R.drawable.ic_search, "Search this book", onSearch, Modifier.testTag("reader-search"))
        if (onBookmarks != null) IconBtn(R.drawable.ic_pin, "Bookmarks", onBookmarks, Modifier.testTag("reader-bookmarks"))
        IconBtn(R.drawable.ic_textsize, stringResource(R.string.text_size), onTextSheet)
        IconBtn(R.drawable.ic_more, stringResource(R.string.more), onMore)
    }
}

/** The line at the top of the text when read-along is not on: waiting for the download (P21), or no timings. */
@Composable
private fun Banner(state: ReaderUiState.Ready) {
    val c = Libretto.colors
    // The playing part's bytes when the download says them (P21: "3.1 of 15.6 MB"), else the whole recording's.
    val whole = state.download as? DownloadState.Downloading
    val part = state.part?.takeIf { whole != null && it.sizeBytes > 0 }
    val download = whole?.let { if (part != null) it.copy(bytesDone = part.bytesOnPhone, bytesTotal = part.sizeBytes) else it }
    val words = when (state.readAlong) {
        ReadAlongMode.WAITING ->
            if (download != null) stringResource(R.string.reader_waiting_progress, Format.bytesOf(download.bytesDone, download.bytesTotal))
            else stringResource(R.string.reader_waiting)
        ReadAlongMode.UNTIMED_PART -> stringResource(R.string.reader_untimed_part)
        ReadAlongMode.NO_TIMINGS -> stringResource(R.string.reader_no_timings)
        ReadAlongMode.NO_TEXT -> stringResource(R.string.reader_no_text)
        ReadAlongMode.LINKED -> return
    }
    Row(
        Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 12.dp).background(c.s2, RoundedCornerShape(12.dp)).padding(horizontal = 12.dp, vertical = 10.dp).testTag("banner"),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SpriteIcon(if (state.readAlong == ReadAlongMode.WAITING) R.drawable.ic_download else R.drawable.ic_info, null, size = 18.dp, tint = c.accent)
        Column(Modifier.weight(1f)) {
            Text(words, style = MaterialTheme.typography.bodySmall, color = c.text)
            if (download != null && state.readAlong == ReadAlongMode.WAITING) {
                Format.fractionOf(download.bytesDone, download.bytesTotal)?.let { ProgressLine(it, Modifier.padding(top = 6.dp)) }
            }
        }
    }
}

/** The pill (P8, P15) and the Undo chip (P10, P12, P13), floating just above the dock. */
@Composable
private fun Floating(state: ReaderUiState.Ready, actions: ReaderActions, modifier: Modifier) {
    val c = Libretto.colors
    Column(modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // P27: the text of the book was updated; where the place is now, or where it was.
        state.notice?.let(::noticeWords)?.let { words ->
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).background(c.inverse, RoundedCornerShape(12.dp)).padding(start = 16.dp, end = 4.dp).testTag("reader-notice"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(words.text(), style = MaterialTheme.typography.bodyMedium, color = c.onInverse, modifier = Modifier.weight(1f).padding(vertical = 6.dp))
                TextButton(onClick = actions::dismissNotice, modifier = Modifier.heightIn(min = 48.dp), colors = ButtonDefaults.textButtonColors(contentColor = c.inverseAccent)) {
                    Text(stringResource(R.string.ok), style = MaterialTheme.typography.labelLarge)
                }
            }
        }
        state.chip?.let { chip ->
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).background(c.inverse, RoundedCornerShape(12.dp)).padding(start = 16.dp, end = 4.dp).testTag("chip"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(chipWords(chip.chip), style = MaterialTheme.typography.bodyMedium, color = c.onInverse, modifier = Modifier.weight(1f).padding(vertical = 6.dp))
                if (chip.undo) {
                    TextButton(onClick = actions::undo, modifier = Modifier.heightIn(min = 48.dp), colors = ButtonDefaults.textButtonColors(contentColor = c.inverseAccent)) {
                        Text(stringResource(R.string.undo), style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
        state.pill?.let { pill ->
            val voice = pill == Pill.BACK_TO_THE_VOICE
            Box(
                Modifier.heightIn(min = 48.dp)
                    .background(if (voice) c.accentContainer else c.s3, RoundedCornerShape(24.dp))
                    .clickable(role = Role.Button, onClick = if (voice) actions::backToTheVoice else actions::backToYourPlace)
                    .padding(horizontal = 16.dp)
                    .testTag("pill"),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    if (voice && state.browsing != null) "Return to listening position"
                    else stringResource(if (voice) R.string.back_to_the_voice else R.string.back_to_your_place),
                    style = MaterialTheme.typography.labelLarge,
                    color = if (voice) c.onAccentContainer else c.text,
                    modifier = Modifier.padding(vertical = 12.dp),
                )
            }
        }
    }
}

@Composable
private fun chipWords(chip: ReaderChip): String = when (chip) {
    is ReaderChip.Moved -> when {
        chip.fromPart != null && chip.fromMs != null -> stringResource(R.string.moved_from_part, chip.fromPart, Format.clock(chip.fromMs))
        chip.fromChapter != null -> stringResource(R.string.moved_from_chapter, chip.fromChapter)
        else -> stringResource(R.string.moved)
    }
    is ReaderChip.PlaceMarked -> chip.chapter?.let { stringResource(R.string.your_place_is, it) } ?: stringResource(R.string.your_place_marked)
}

/** The reading dock: progress in the part, where the audio is, Move my place here, and the transport. */
@Composable
private fun Dock(state: ReaderUiState.Ready, actions: ReaderActions, companion: ReaderCompanion?) {
    val c = Libretto.colors
    val linked = state.readAlong == ReadAlongMode.LINKED
    Box(Modifier.fillMaxWidth().background(c.s1).testTag("dock")) {
        ProgressLine(if (state.partDurationMs > 0) state.positionMs.toFloat() / state.partDurationMs else 0f)
        Column(Modifier.navigationBarsPadding().padding(start = 8.dp, end = 8.dp, bottom = 4.dp)) {
            if (state.offerMoveHere) {
                TextButton(onClick = actions::moveMyPlaceHere, modifier = Modifier.align(Alignment.CenterHorizontally).heightIn(min = 48.dp), colors = ButtonDefaults.textButtonColors(contentColor = c.accent)) {
                    SpriteIcon(R.drawable.ic_pin, null, size = 18.dp)
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.move_my_place_here), style = MaterialTheme.typography.labelLarge)
                }
            }
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 10.dp, top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val part = stringResource(R.string.reader_part, state.partNumber)
                val at = if (state.isPlaying) stringResource(R.string.reader_at_of, Format.clock(state.positionMs), Format.clock(state.partDurationMs))
                else stringResource(R.string.reader_paused_at, Format.clock(state.positionMs))
                val audioOnly = state.readAlong == ReadAlongMode.WAITING
                FlowRow(
                    Modifier.weight(1f).padding(end = if (companion == null) 10.dp else 0.dp, top = 4.dp, bottom = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        buildAnnotatedString {
                            withStyle(SpanStyle(color = c.text, fontWeight = FontWeight.SemiBold)) { append(part) }
                            append(" · $at")
                            if (audioOnly) append(" · " + stringResource(R.string.reader_audio_only))
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = c.muted,
                        modifier = Modifier.padding(end = 8.dp),
                    )
                    state.bookTimeLeftMs?.let {
                        Text(
                            stringResource(R.string.book_time_left, Format.clock(it)),
                            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                            color = c.accent,
                        )
                    }
                }
                if (companion != null) CompanionSpark(companion.open)
            }
            Row(
                Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = if (linked) Arrangement.SpaceBetween else Arrangement.spacedBy(28.dp, Alignment.CenterHorizontally),
            ) {
                SkipButton(forward = false, onClick = actions::back15)
                if (linked) IconBtn(R.drawable.ic_prev_s, stringResource(R.string.previous_sentence), actions::previousSentence)
                PlayButton(state.isPlaying, actions::togglePlay)
                if (linked) IconBtn(R.drawable.ic_next_s, stringResource(R.string.next_sentence), actions::nextSentence)
                SkipButton(forward = true, onClick = actions::forward30)
            }
        }
    }
}

/** P13: the long-press menu on a sentence. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SentenceSheet(menu: SentenceMenu, actions: ReaderActions, more: @Composable () -> Unit = {}) {
    val c = Libretto.colors
    ModalBottomSheet(onDismissRequest = actions::dismissMenu, containerColor = c.s2) {
        Text(
            "“" + menu.opening + "”",
            style = ReadingType.quote.copy(fontSize = MaterialTheme.typography.titleSmall.fontSize, lineHeight = MaterialTheme.typography.titleSmall.lineHeight),
            color = c.text,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
        )
        Column(Modifier.padding(bottom = 16.dp).navigationBarsPadding()) {
            for (a in menu.actions) {
                when (a) {
                    SentenceAction.PLAY_FROM_HERE -> SheetRow(R.drawable.ic_play, stringResource(R.string.play_from_here), null) { actions.playFrom(menu.sentence) }
                    SentenceAction.MARK_MY_PLACE -> SheetRow(R.drawable.ic_pin, stringResource(R.string.mark_my_place_here), stringResource(R.string.without_playing)) { actions.markPlace(menu.sentence) }
                }
            }
            more()
        }
    }
}

/**
 * The text sheet (reader.html, "Text size and theme"; design/README.md): Size, added to the phone's
 * font size; Theme, the phone's or light or dark; and "Follow the voice". No font, margin or
 * spacing pickers in version 1.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TextSheet(settings: Settings, onClose: () -> Unit) {
    val c = Libretto.colors
    val step by settings.readerTextSize.collectAsState()
    val theme by settings.theme.collectAsState()
    val follow by settings.followVoice.collectAsState()
    val highlight by settings.highlightCharacters.collectAsState()
    val phoneScale = LocalDensity.current.fontScale
    ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = c.s2, modifier = Modifier.testTag("text-sheet")) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp).navigationBarsPadding()) {
            Text(stringResource(R.string.text_sheet_title), style = MaterialTheme.typography.titleMedium, color = c.text, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
            Column(Modifier.padding(horizontal = 20.dp)) {
                val size = stringResource(R.string.text_sheet_size)
                Text(size, style = MaterialTheme.typography.bodySmall, color = c.muted)
                Slider(
                    value = step.toFloat(),
                    onValueChange = { settings.setReaderTextSize(kotlin.math.round(it).toInt()) },
                    valueRange = 0f..ReaderTextSize.STEPS.lastIndex.toFloat(),
                    steps = ReaderTextSize.STEPS.size - 2,
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = size }.testTag("text-size"),
                )
                Text(
                    stringResource(
                        when {
                            phoneScale >= 1.95f -> R.string.text_sheet_size_phone_largest
                            kotlin.math.abs(phoneScale - 1f) < 0.01f -> R.string.text_sheet_size_phone_default
                            else -> R.string.text_sheet_size_phone
                        },
                    ),
                    style = MaterialTheme.typography.bodySmall, color = c.muted,
                )
            }
            Text(stringResource(R.string.text_sheet_theme).uppercase(), style = ReadingType.sectionLabel, color = c.muted, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 4.dp))
            FlowRow(Modifier.padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((choice, words) in listOf(ThemeChoice.SYSTEM to R.string.theme_system, ThemeChoice.LIGHT to R.string.theme_light, ThemeChoice.DARK to R.string.theme_dark)) {
                    FilterChip(selected = theme == choice, onClick = { settings.setTheme(choice) }, label = { Text(stringResource(words)) })
                }
            }
            Text(stringResource(R.string.text_sheet_read_along).uppercase(), style = ReadingType.sectionLabel, color = c.muted, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 4.dp))
            ReadingSwitch(stringResource(R.string.follow_the_voice), stringResource(R.string.follow_the_voice_sub),
                follow, "follow-the-voice", settings::setFollowVoice)
            ReadingSwitch(stringResource(R.string.highlight_characters), stringResource(R.string.highlight_characters_sub),
                highlight, "highlight-characters", settings::setHighlightCharacters)
        }
    }
}

@Composable
private fun ReadingSwitch(title: String, sub: String, on: Boolean, tag: String, change: (Boolean) -> Unit) {
    val c = Libretto.colors
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .toggleable(value = on, role = Role.Switch, onValueChange = change)
            .padding(horizontal = 20.dp, vertical = 8.dp).testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = c.text)
            Text(sub, style = MaterialTheme.typography.bodySmall, color = c.muted)
        }
        Switch(checked = on, onCheckedChange = null)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MoreSheet(onContents: (() -> Unit)?, onOpenPlayer: (() -> Unit)?, onOpenBook: (() -> Unit)?, onCharacters: (() -> Unit)? = null, onHighlights: (() -> Unit)? = null, onClose: () -> Unit) {
    val c = Libretto.colors
    ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = c.s2, modifier = Modifier.testTag("more-sheet")) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp).navigationBarsPadding()) {
            onHighlights?.let {
                SheetRow(R.drawable.ic_book, "Notable passages", "Selections up to your place", Modifier.testTag("reader-highlights")) {
                    onClose()
                    it()
                }
            }
            onCharacters?.let { SheetRow(R.drawable.ic_person, stringResource(R.string.characters), "Who you’ve met so far") { onClose(); it() } }
            onContents?.let { SheetRow(R.drawable.ic_contents, stringResource(R.string.contents), null) { onClose(); it() } }
            onOpenPlayer?.let { SheetRow(R.drawable.ic_play, stringResource(R.string.now_playing), null) { onClose(); it() } }
            onOpenBook?.let { SheetRow(R.drawable.ic_info, stringResource(R.string.about_this_book), null) { onClose(); it() } }
        }
    }
}

@Composable
internal fun SheetRow(icon: Int, title: String, sub: String?, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val c = Libretto.colors
    Row(
        modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        SpriteIcon(icon, null, tint = c.muted)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = c.text)
            if (sub != null) Text(sub, style = MaterialTheme.typography.bodySmall, color = c.muted)
        }
    }
}
