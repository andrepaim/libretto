package io.github.andrepaim.libretto.ui.companion

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import io.github.andrepaim.libretto.R
import io.github.andrepaim.libretto.companion.Answer
import io.github.andrepaim.libretto.companion.Limit
import io.github.andrepaim.libretto.companion.Problem
import io.github.andrepaim.libretto.ui.Format
import io.github.andrepaim.libretto.ui.components.SpriteIcon
import io.github.andrepaim.libretto.ui.components.TextAction
import io.github.andrepaim.libretto.ui.theme.Libretto
import io.github.andrepaim.libretto.ui.theme.LibrettoFonts
import java.util.Locale

// The pieces the companion's sheets and pages share, in the mockups' sizes (libretto.css:
// .limit, .answer, .quote, .li, .group, .btn).

/** Answers in the reading serif: 17 sp at a line height of 1.55 (`.answer`). */
internal val AnswerType = TextStyle(fontFamily = LibrettoFonts.Newsreader, fontSize = 17.sp, lineHeight = 26.35.sp)

/** The passage asked about: the serif in italic, 15 sp (`.quote`). */
internal val QuoteType = TextStyle(fontFamily = LibrettoFonts.Newsreader, fontStyle = FontStyle.Italic, fontSize = 15.sp, lineHeight = 22.5.sp)

/** P36's limit as the sheets name it. */
@Composable
internal fun limitWords(limit: Limit): String = when (limit) {
    is Limit.TextPlace ->
        if (limit.chapter != null) stringResource(R.string.limit_place, limit.chapter, limit.opening)
        else stringResource(R.string.limit_place_no_chapter, limit.opening)
    is Limit.Heard -> when {
        limit.title != null && limit.opening != null -> stringResource(R.string.limit_heard_title_opening, limit.title, limit.opening)
        limit.opening != null -> stringResource(R.string.limit_heard_opening, limit.part, limit.opening)
        limit.title != null -> stringResource(R.string.limit_heard_title, limit.title, Format.clock(limit.ms))
        else -> stringResource(R.string.limit_heard, limit.part, Format.clock(limit.ms))
    }
}

/** The limit's line, and under it, for a transcript, the parts before the place it does not have. */
@Composable
internal fun LimitLine(limit: Limit, modifier: Modifier = Modifier, words: String = limitWords(limit)) {
    Column(modifier) {
        LimitLine(words)
        val missing = (limit as? Limit.Heard)?.missing.orEmpty()
        if (missing.isNotEmpty()) Fine(missingWords(missing, answer = false), Modifier.padding(bottom = 8.dp).testTag("limit-missing"))
    }
}

/**
 * "Parts 1 and 2 have no transcript yet, so this answer does not cover them", and for a part
 * transcribed only in part, how far its transcript goes. [answer]: said of an answer made without
 * them; otherwise of the answers to come.
 */
@Composable
internal fun missingWords(missing: List<io.github.andrepaim.libretto.companion.MissingPart>, answer: Boolean): String {
    val none = missing.filter { it.transcribedToMs == null }
    val some = missing.filter { it.transcribedToMs != null }
    val out = ArrayList<String>()
    if (none.isNotEmpty()) {
        val names = partNames(none.map { it.number })
        out += stringResource(
            if (none.size == 1) (if (answer) R.string.missing_one_answer else R.string.missing_one) else (if (answer) R.string.missing_many_answer else R.string.missing_many),
            names,
        )
    }
    for (p in some) {
        out += stringResource(if (answer) R.string.missing_partly_answer else R.string.missing_partly, p.number, Format.clock(p.transcribedToMs ?: 0))
    }
    return out.joinToString(" ")
}

/** "Part 2", "Parts 1 and 2", "Parts 1, 2 and 4". */
private fun partNames(numbers: List<Int>): String = when (numbers.size) {
    1 -> "Part ${numbers[0]}"
    else -> "Parts " + numbers.dropLast(1).joinToString(", ") + " and " + numbers.last()
}

/** The limit at the top of a sheet or an answer (`.limit`): the pin and the words, on a small tile. */
@Composable
internal fun LimitLine(words: String, modifier: Modifier = Modifier) {
    val c = Libretto.colors
    Row(
        modifier.padding(horizontal = 20.dp).padding(bottom = 10.dp).clip(RoundedCornerShape(10.dp)).background(c.s3)
            .padding(horizontal = 10.dp, vertical = 6.dp).testTag("limit"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        SpriteIcon(R.drawable.ic_pin, null, size = 14.dp, tint = c.accent)
        Text(words, style = MaterialTheme.typography.bodySmall, color = c.text)
    }
}

/** A sheet's title (`.sheet h4`). */
@Composable
internal fun SheetTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleMedium,
        color = Libretto.colors.text,
        modifier = Modifier.padding(horizontal = 20.dp).padding(bottom = 8.dp).semantics { heading() },
    )
}

/** Under the limit while the companion has paused the book for this answer. */
@Composable
internal fun HeldAudioLine(held: Boolean) {
    if (held) Fine(stringResource(R.string.answer_held_audio), Modifier.padding(bottom = 4.dp).testTag("held-audio"))
}

/** Small muted text under a sheet's rows (`.fine`). */
@Composable
internal fun Fine(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = Libretto.colors.muted, modifier = modifier.padding(horizontal = 20.dp, vertical = 6.dp))
}

/** A list item of a sheet (`.li`): the icon on its tile, a title and a line under it. Not a button without [onClick]. */
@Composable
internal fun FeatureRow(@DrawableRes icon: Int, title: String, sub: String?, onClick: (() -> Unit)?) {
    val c = Libretto.colors
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(c.accentContainer), contentAlignment = Alignment.Center) {
            SpriteIcon(icon, null, size = 20.dp, tint = c.onAccentContainer)
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = c.text)
            if (sub != null) Text(sub, style = MaterialTheme.typography.bodySmall, color = c.muted)
        }
    }
}

/** Rows on a card (`.group`), with a divider between them. */
@Composable
internal fun Group(rows: List<@Composable () -> Unit>) {
    val c = Libretto.colors
    Column(Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.s1)) {
        rows.forEachIndexed { i, row ->
            if (i > 0) HorizontalDivider(color = c.divider)
            row()
        }
    }
}

enum class ButtonKind { Filled, Tonal, Neutral, Text }

/** The mockups' `.btn`: 48 dp, rounded, filled, tonal, neutral or text. */
@Composable
internal fun CompanionButton(text: String, kind: ButtonKind, onClick: () -> Unit, modifier: Modifier = Modifier, @DrawableRes icon: Int? = null) {
    val c = Libretto.colors
    val colors = when (kind) {
        ButtonKind.Filled -> ButtonDefaults.buttonColors(containerColor = c.accent, contentColor = c.onAccent)
        ButtonKind.Tonal -> ButtonDefaults.buttonColors(containerColor = c.accentContainer, contentColor = c.onAccentContainer)
        ButtonKind.Neutral -> ButtonDefaults.buttonColors(containerColor = c.s3, contentColor = c.text)
        ButtonKind.Text -> ButtonDefaults.buttonColors(containerColor = androidx.compose.ui.graphics.Color.Transparent, contentColor = c.accent)
    }
    Button(
        onClick = onClick,
        modifier = modifier.heightIn(min = 48.dp),
        shape = RoundedCornerShape(24.dp),
        colors = colors,
        contentPadding = PaddingValues(horizontal = if (kind == ButtonKind.Text) 12.dp else 20.dp, vertical = 8.dp),
    ) {
        if (icon != null) {
            SpriteIcon(icon, null, size = 20.dp)
            Spacer(Modifier.width(8.dp))
        }
        Text(text, style = MaterialTheme.typography.labelLarge)
    }
}

/** The ✦ that opens the companion: plain in the reader's dock, on a tonal circle in the player. */
@Composable
fun CompanionSpark(onClick: () -> Unit, modifier: Modifier = Modifier, tonal: Boolean = false) {
    val c = Libretto.colors
    IconButton(
        onClick = onClick,
        modifier = modifier.size(48.dp).testTag("companion-spark"),
        colors = if (tonal) IconButtonDefaults.iconButtonColors(containerColor = c.accentContainer, contentColor = c.onAccentContainer)
        else IconButtonDefaults.iconButtonColors(contentColor = c.text),
    ) {
        SpriteIcon(R.drawable.ic_spark, stringResource(R.string.companion_open))
    }
}

/** An answer's text in the serif, paragraph by paragraph. */
@Composable
internal fun AnswerParagraphs(text: String, modifier: Modifier = Modifier, style: TextStyle = AnswerType) {
    val c = Libretto.colors
    Column(modifier.testTag("answer"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        for (p in text.split("\n").map { it.trim() }.filter { it.isNotEmpty() }) {
            Text(p, style = style, color = c.text)
        }
    }
}

/**
 * An answer in any state: waiting, the partial text as it arrives, the whole text, a problem, or a
 * passage past the place. [done] draws what follows a finished answer (Report…).
 */
@Composable
internal fun AnswerBody(
    answer: Answer,
    actions: AnswerActions,
    modifier: Modifier = Modifier,
    style: TextStyle = AnswerType,
    done: @Composable (Answer.Done) -> Unit = {},
) {
    val c = Libretto.colors
    Column(modifier) {
        when (answer) {
            Answer.Waiting -> Row(
                Modifier.heightIn(min = 48.dp).semantics { liveRegion = LiveRegionMode.Polite }.testTag("answer-waiting"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                CircularProgressIndicator(Modifier.size(18.dp), color = c.accent, strokeWidth = 2.dp)
                Text(stringResource(R.string.answer_waiting), style = MaterialTheme.typography.bodyMedium, color = c.muted)
            }
            is Answer.Preparing -> Row(
                Modifier.heightIn(min = 48.dp).testTag("answer-waiting"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                CircularProgressIndicator(Modifier.size(18.dp), color = c.accent, strokeWidth = 2.dp)
                Text(stringResource(R.string.answer_preparing, answer.done, answer.total), style = MaterialTheme.typography.bodyMedium, color = c.muted)
            }
            is Answer.Arriving -> {
                AnswerParagraphs(answer.text, style = style)
                Row(Modifier.padding(top = 6.dp).testTag("answer-arriving"), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.size(6.dp).clip(CircleShape).background(c.accent))
                    Text(stringResource(R.string.answer_arriving), style = MaterialTheme.typography.bodySmall, color = c.muted)
                }
            }
            is Answer.Done -> {
                AnswerParagraphs(answer.text, style = style)
                // Never shown as complete when the transcript lacks parts before the place.
                if (answer.missing.isNotEmpty()) Fine(missingWords(answer.missing, answer = true), Modifier.padding(top = 8.dp).testTag("answer-missing"))
                done(answer)
            }
            is Answer.Failed -> ProblemBlock(answer.problem, actions)
            Answer.NotInBookYet -> Column(Modifier.testTag("not-yet"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.not_in_book_yet), style = AnswerType, color = c.text)
                Text(stringResource(R.string.not_in_book_yet_body), style = MaterialTheme.typography.bodyMedium, color = c.muted)
            }
            Answer.PastYourPlace -> Column(Modifier.testTag("past-place"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.past_place_title), style = AnswerType, color = c.text)
                Text(stringResource(R.string.past_place_body), style = MaterialTheme.typography.bodyMedium, color = c.muted)
                CompanionButton(stringResource(R.string.move_my_place_here), ButtonKind.Tonal, actions.movePlaceHere, Modifier.padding(top = 6.dp), icon = R.drawable.ic_pin)
            }
        }
    }
}

/**
 * Opens an address in the person's browser, from this screen's activity so that Back returns to
 * Libretto: OpenAI's sign-in page and "Manage usage". Nothing happens on a phone without a browser.
 */
@Composable
internal fun rememberBrowser(): (String) -> Unit {
    val context = LocalContext.current
    return androidx.compose.runtime.remember(context) {
        { url: String ->
            val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, url.toUri()).addCategory(android.content.Intent.CATEGORY_BROWSABLE)
            if (context !is android.app.Activity) intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                context.startActivity(intent)
            } catch (_: android.content.ActivityNotFoundException) {
            }
        }
    }
}

/** What an answer's problem and its passage-past-the-place offer can do. */
internal class AnswerActions(
    val tryAgain: () -> Unit,
    val reconnect: () -> Unit,
    val manageUsage: () -> Unit,
    val movePlaceHere: () -> Unit,
)

/** A problem, named, with what can be done about it; listening and reading are said to be unaffected. */
@Composable
internal fun ProblemBlock(problem: Problem, actions: AnswerActions) {
    val c = Libretto.colors
    val context = LocalContext.current
    val (title, body) = when (problem) {
        is Problem.AllowanceUsedUp -> stringResource(R.string.co_problem_allowance) to (
            problem.resetsAtMs?.let {
                stringResource(
                    R.string.co_problem_allowance_until,
                    android.text.format.DateUtils.formatDateTime(context, it, android.text.format.DateUtils.FORMAT_SHOW_DATE or android.text.format.DateUtils.FORMAT_SHOW_TIME),
                )
            } ?: stringResource(R.string.co_problem_allowance_body)
            )
        Problem.NoNetwork -> stringResource(R.string.co_problem_no_network) to stringResource(R.string.co_problem_no_network_body)
        Problem.ServiceBusy -> stringResource(R.string.co_problem_busy) to stringResource(R.string.co_problem_busy_body)
        Problem.NeedsReconnecting -> stringResource(R.string.co_problem_reconnect) to stringResource(R.string.reconnect_body)
        Problem.NoAccess -> stringResource(R.string.co_problem_no_access) to stringResource(R.string.co_problem_no_access_body)
        Problem.Declined -> stringResource(R.string.co_problem_declined) to stringResource(R.string.co_problem_declined_body)
        Problem.Failed -> stringResource(R.string.co_problem_failed) to stringResource(R.string.co_problem_failed_body)
    }
    Column(Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }.testTag("problem"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = c.text)
        if (body.isNotEmpty()) Text(body, style = MaterialTheme.typography.bodyMedium, color = c.muted)
        Row(Modifier.padding(top = 4.dp)) {
            when (problem) {
                is Problem.AllowanceUsedUp -> TextAction(stringResource(R.string.co_manage_usage), actions.manageUsage)
                // Declined: asked again it may be answered; on the Ask page the question is also back in the field.
                Problem.NoNetwork, Problem.ServiceBusy, Problem.Failed, Problem.Declined -> CompanionButton(stringResource(R.string.co_try_again), ButtonKind.Tonal, actions.tryAgain)
                Problem.NeedsReconnecting -> CompanionButton(stringResource(R.string.continue_with_chatgpt), ButtonKind.Filled, actions.reconnect)
                Problem.NoAccess -> Unit
            }
        }
    }
}

/** The passage asked about (`.quote`): the serif in italic, with the accent's bar beside it. */
@Composable
internal fun Quote(text: String, modifier: Modifier = Modifier) {
    val c = Libretto.colors
    Text(
        text,
        style = QuoteType,
        color = c.text,
        modifier = modifier.drawBehind { drawRect(c.accent, Offset.Zero, Size(3.dp.toPx(), size.height)) }.padding(start = 12.dp, top = 2.dp, bottom = 2.dp),
    )
}

/** A language as it names itself: "English", "Português". */
internal fun languageName(tag: String): String {
    val locale = Locale.forLanguageTag(tag)
    return locale.getDisplayLanguage(locale).replaceFirstChar { it.titlecase(locale) }.ifEmpty { tag }
}
