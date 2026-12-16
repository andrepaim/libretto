package io.github.andrepaim.libretto.ui.companion

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.andrepaim.libretto.R
import io.github.andrepaim.libretto.companion.Answer
import io.github.andrepaim.libretto.companion.Feature
import io.github.andrepaim.libretto.ui.components.IconBtn
import io.github.andrepaim.libretto.ui.components.TextAction
import io.github.andrepaim.libretto.ui.components.TopBar
import io.github.andrepaim.libretto.ui.theme.Libretto

/** The answer pages (co-2, co-3): over the screen they were opened from, which they cover and silence. */
@Composable
internal fun CompanionPageView(page: CompanionPage, ui: CompanionUiState, vm: CompanionViewModel) {
    val c = Libretto.colors
    val browser = rememberBrowser()
    val actions = AnswerActions(vm::tryAgain, { vm.reconnect(browser) }, { vm.manageUsage(browser) }, vm::movePlaceHere)
    Column(
        Modifier.fillMaxSize().background(c.bg)
            // The screen underneath gets no touch through the page.
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
            .testTag("companion-page"),
    ) {
        val title = stringResource(if (page is CompanionPage.StorySoFar) R.string.feature_story else R.string.feature_ask)
        TopBar(
            title = title,
            subtitle = ui.companion?.bookTitle,
            small = true,
            navigation = { IconBtn(R.drawable.ic_back, stringResource(R.string.back), vm::closePage) },
        )
        when (page) {
            is CompanionPage.StorySoFar -> StorySoFar(page, ui.heldAudio, vm, actions, Modifier.weight(1f))
            is CompanionPage.Ask -> Ask(page, ui.heldAudio, vm, { turn -> if (turn.mine == null) actions else AnswerActions({ vm.retry(turn) }, { vm.reconnect(browser, turn) }, actions.manageUsage, actions.movePlaceHere) }, Modifier.weight(1f))
        }
    }
}

@Composable
private fun StorySoFar(page: CompanionPage.StorySoFar, held: Boolean, vm: CompanionViewModel, actions: AnswerActions, modifier: Modifier) {
    val c = Libretto.colors
    Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 24.dp)) {
        page.limit?.let { LimitLine(it, Modifier.padding(top = 4.dp)) }
        HeldAudioLine(held)
        AnswerBody(page.answer, actions, Modifier.padding(horizontal = 20.dp)) { done ->
            CompanionButton(
                stringResource(R.string.report_this_answer), ButtonKind.Neutral, { vm.report(done.ref, Feature.STORY_SO_FAR) },
                Modifier.padding(top = 8.dp), icon = R.drawable.ic_flag,
            )
        }
        Text(stringResource(R.string.recaps_kept), style = MaterialTheme.typography.bodySmall, color = c.muted, modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp))
    }
}

/** co-3: the conversation, the last answer perhaps still arriving, and the composer. */
@Composable
private fun Ask(page: CompanionPage.Ask, held: Boolean, vm: CompanionViewModel, actions: (Turn) -> AnswerActions, modifier: Modifier) {
    val c = Libretto.colors
    val list = rememberLazyListState()
    val inFlight = page.turns.any { it.answer.inFlight }
    val last = page.turns.lastOrNull()?.answer
    // The newest question and its answer stay in view as they grow.
    LaunchedEffect(page.turns.size, (last as? Answer.Arriving)?.text?.length, last?.javaClass) {
        if (page.turns.isNotEmpty()) list.animateScrollToItem(page.turns.size)
    }
    val maxBubble = with(LocalDensity.current) { (LocalWindowInfo.current.containerSize.width * 0.85f).toDp() }
    Column(modifier.fillMaxWidth().imePadding()) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("conversation"), state = list) {
            item(key = "limit") {
                Column(Modifier.padding(top = 4.dp)) {
                    page.limit?.let { LimitLine(it) }
                    HeldAudioLine(held)
                    if (page.turns.isEmpty()) {
                        Text(stringResource(R.string.ask_empty), style = MaterialTheme.typography.bodyMedium, color = c.muted, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
                    }
                }
            }
            items(page.turns.size) { i ->
                val turn = page.turns[i]
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                        Text(
                            turn.question,
                            style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp),
                            color = c.onAccentContainer,
                            modifier = Modifier.widthIn(max = maxBubble).padding(vertical = 6.dp)
                                .background(c.accentContainer, RoundedCornerShape(18.dp, 18.dp, 6.dp, 18.dp))
                                .padding(horizontal = 14.dp, vertical = 10.dp)
                                .testTag("bubble-me"),
                        )
                    }
                    Column(
                        Modifier.widthIn(max = maxBubble).padding(vertical = 6.dp)
                            .background(c.s1, RoundedCornerShape(18.dp, 18.dp, 18.dp, 6.dp))
                            .padding(horizontal = 14.dp, vertical = 10.dp)
                            .testTag("bubble-ai"),
                    ) {
                        // Its own Try again: the question it is under.
                        if (turn.answer == Answer.PastYourPlace) {
                            // Playback moved back during the pause before sending.
                            Text(stringResource(R.string.bookmark_past_place), color = c.muted)
                        } else AnswerBody(turn.answer, actions(turn), style = AnswerType.copy(fontSize = 16.sp, lineHeight = 23.2.sp)) { done ->
                            Row(Modifier.padding(top = 4.dp)) { TextAction(stringResource(R.string.co_report), { vm.report(done.ref, Feature.ASK) }) }
                        }
                    }
                }
            }
        }
        page.bookmark?.let { mark ->
            Column(
                Modifier.fillMaxWidth().background(c.s1).padding(horizontal = 20.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(stringResource(R.string.bookmark_passage), style = MaterialTheme.typography.labelMedium, color = c.accent)
                if (page.bookmarkBlocked) {
                    Text(stringResource(R.string.bookmark_past_place), style = MaterialTheme.typography.bodyMedium,
                        color = c.muted, modifier = Modifier.testTag("bookmark-past-place"))
                } else {
                    Text(mark.text, style = MaterialTheme.typography.bodyMedium, color = c.text, maxLines = 3,
                        overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("bookmark-passage"))
                }
            }
        }
        Composer(page.draft, canSend = !page.bookmarkBlocked && !inFlight && page.draft.isNotBlank(), onDraft = vm::setDraft, onSend = vm::send)
    }
}

@Composable
private fun Composer(draft: String, canSend: Boolean, onDraft: (String) -> Unit, onSend: () -> Unit) {
    val c = Libretto.colors
    Row(
        Modifier.fillMaxWidth().background(c.s1).navigationBarsPadding().padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        TextField(
            value = draft,
            onValueChange = onDraft,
            placeholder = { Text(stringResource(R.string.ask_hint), color = c.muted) },
            modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("composer"),
            shape = RoundedCornerShape(24.dp),
            maxLines = 4,
            textStyle = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp, color = c.text),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { if (canSend) onSend() }),
            colors = TextFieldDefaults.colors(
                focusedContainerColor = c.s3, unfocusedContainerColor = c.s3,
                focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                cursorColor = c.accent, focusedTextColor = c.text, unfocusedTextColor = c.text,
            ),
        )
        // Left out while there is nothing to send or an answer is arriving (no disabled controls).
        if (canSend) {
            androidx.compose.material3.IconButton(
                onClick = onSend,
                modifier = Modifier.size(48.dp).testTag("send"),
                colors = androidx.compose.material3.IconButtonDefaults.iconButtonColors(containerColor = c.accentContainer, contentColor = c.onAccentContainer),
            ) {
                io.github.andrepaim.libretto.ui.components.SpriteIcon(R.drawable.ic_send, stringResource(R.string.co_send))
            }
        }
    }
}
