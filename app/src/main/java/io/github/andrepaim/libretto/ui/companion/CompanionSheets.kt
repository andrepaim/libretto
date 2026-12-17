@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package io.github.andrepaim.libretto.ui.companion

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.andrepaim.libretto.R
import io.github.andrepaim.libretto.companion.Feature
import io.github.andrepaim.libretto.companion.Limit
import io.github.andrepaim.libretto.companion.NoPlace
import io.github.andrepaim.libretto.companion.ReportReason
import io.github.andrepaim.libretto.ui.components.Chip
import io.github.andrepaim.libretto.ui.components.TextAction
import io.github.andrepaim.libretto.ui.theme.Libretto

/**
 * The companion's bottom sheets (design/mockups/screens/companion.html): the sheet from ✦ in all
 * its states, Who is this?, Explain this passage, and the report. A report of an answer on a sheet
 * takes that sheet's place until it is done; a report of an answer on a page has a sheet of its own.
 */
@Composable
internal fun CompanionSheets(ui: CompanionUiState, vm: CompanionViewModel, onOpenReader: () -> Unit) {
    val sheet = ui.sheet
    val report = ui.report
    if (sheet == null && report == null) return
    val c = Libretto.colors
    val browser = rememberBrowser()
    ModalBottomSheet(
        onDismissRequest = { vm.closeReport(); vm.closeSheet() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = c.s2,
        contentColor = c.text,
    ) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 20.dp).navigationBarsPadding().testTag("companion-sheet")) {
            val actions = AnswerActions(vm::tryAgain, { vm.reconnect(browser) }, { vm.manageUsage(browser) }, vm::movePlaceHere)
            when {
                report != null -> ReportContent(report, vm)
                sheet is CompanionSheet.Menu -> MenuSheet(sheet, vm, onOpenReader, browser)
                sheet is CompanionSheet.WhoIs -> WhoIsSheet(sheet, ui.heldAudio, vm, actions)
                sheet is CompanionSheet.Explain -> ExplainSheet(sheet, ui.heldAudio, vm, actions)
            }
        }
    }
}

@Composable
private fun MenuSheet(sheet: CompanionSheet.Menu, vm: CompanionViewModel, onOpenReader: () -> Unit, browser: (String) -> Unit) {
    when (val m = sheet.content) {
        is MenuContent.Features -> FeaturesContent(m, sheet.from, vm, onOpenReader, browser)
        is MenuContent.Consent -> ConsentContent(m.sent, vm, browser)
        MenuContent.Checking -> CheckingContent()
        MenuContent.SigningIn -> SigningInContent(vm)
        is MenuContent.Off -> OffContent(m.why, vm)
        MenuContent.Reconnect -> ReconnectContent(vm, browser)
        is MenuContent.NoPlace -> NoPlaceContent(m.why)
    }
}

/** co-1: the limit, the four features, the promise and the account. */
@Composable
private fun FeaturesContent(m: MenuContent.Features, from: Origin, vm: CompanionViewModel, onOpenReader: () -> Unit, browser: (String) -> Unit) {
    val c = Libretto.colors
    // In the reader the person long-presses the text; from the player these lead to it.
    val toText = { vm.closeSheet(); if (from == Origin.PLAYER) onOpenReader() }
    SheetTitle(stringResource(R.string.companion))
    LimitLine(m.limit)
    Group(
        listOf(
            { FeatureRow(R.drawable.ic_history, stringResource(R.string.feature_story), stringResource(R.string.feature_story_sub), vm::openStorySoFar) },
            { FeatureRow(R.drawable.ic_chat, stringResource(R.string.feature_ask), stringResource(R.string.feature_ask_sub)) { vm.openAsk() } },
            { FeatureRow(R.drawable.ic_person, stringResource(R.string.feature_who), stringResource(R.string.feature_who_sub), toText) },
            { FeatureRow(R.drawable.ic_explain, stringResource(R.string.feature_explain), stringResource(R.string.feature_explain_sub), toText) },
        ),
    )
    Fine(stringResource(R.string.companion_promise), Modifier.padding(top = 6.dp))
    FlowRow(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalArrangement = Arrangement.Center, itemVerticalAlignment = Alignment.CenterVertically) {
        if (m.account.usingPlan) {
            // OpenAI's wording (phase0-desk-checks.md section 2): "Using ChatGPT plan" with "Manage usage".
            Text(stringResource(R.string.companion_plan), style = MaterialTheme.typography.bodySmall, color = c.muted, modifier = Modifier.padding(horizontal = 12.dp))
            TextAction(stringResource(R.string.co_manage_usage), { vm.manageUsage(browser) })
        } else {
            Text(stringResource(R.string.companion_account), style = MaterialTheme.typography.bodySmall, color = c.muted, modifier = Modifier.padding(horizontal = 12.dp))
        }
        TextAction(stringResource(R.string.co_sign_out), vm::signOut)
    }
}

/** co-6: Libretto's own consent, before ChatGPT's sign-in. */
@Composable
private fun ConsentContent(sent: Sent, vm: CompanionViewModel, browser: (String) -> Unit) {
    SheetTitle(stringResource(R.string.consent_title))
    Fine(stringResource(R.string.consent_sends), Modifier.padding(bottom = 4.dp))
    // What is really sent: the book's text, or for a recording followed from its transcript, that transcript.
    val (text, sub) = when (sent) {
        Sent.BOOK_TEXT -> R.string.consent_text to R.string.consent_text_sub
        Sent.TRANSCRIPT -> R.string.consent_transcript to R.string.consent_transcript_sub
    }
    Group(
        listOf(
            { FeatureRow(if (sent == Sent.TRANSCRIPT) R.drawable.ic_wave else R.drawable.ic_book, stringResource(text), stringResource(sub), null) },
            { FeatureRow(R.drawable.ic_chat, stringResource(R.string.consent_asks), stringResource(R.string.consent_asks_sub), null) },
        ),
    )
    Fine(stringResource(R.string.consent_nothing_else), Modifier.padding(top = 6.dp))
    // OpenAI: "Distinguish ChatGPT plan usage from your app's own subscription or charges".
    Fine(stringResource(R.string.consent_no_charge))
    Column(Modifier.padding(horizontal = 20.dp).padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        CompanionButton(stringResource(R.string.continue_with_chatgpt), ButtonKind.Filled, { vm.continueWithChatGpt(browser) }, Modifier.fillMaxWidth())
        CompanionButton(stringResource(R.string.co_not_now), ButtonKind.Text, vm::notNow, Modifier.fillMaxWidth())
    }
}

@Composable
private fun SigningInContent(vm: CompanionViewModel) {
    val c = Libretto.colors
    SheetTitle(stringResource(R.string.signing_in))
    Row(Modifier.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        CircularProgressIndicator(Modifier.padding(4.dp), color = c.accent, strokeWidth = 3.dp)
        Text(stringResource(R.string.signing_in_body), style = MaterialTheme.typography.bodyMedium, color = c.muted, modifier = Modifier.weight(1f))
    }
    Row(Modifier.padding(horizontal = 8.dp, vertical = 8.dp)) { TextAction(stringResource(R.string.co_cancel), vm::cancelSignIn) }
}

/** The stored connection being read, for a moment after the companion is first opened. */
@Composable
private fun CheckingContent() {
    val c = Libretto.colors
    SheetTitle(stringResource(R.string.companion))
    Row(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        CircularProgressIndicator(Modifier.padding(4.dp), color = c.accent, strokeWidth = 3.dp)
        Text(stringResource(R.string.checking_sign_in), style = MaterialTheme.typography.bodyMedium, color = c.muted, modifier = Modifier.weight(1f))
    }
}

/** co-7: after "Not now", or a sign-in that did not finish. */
@Composable
private fun OffContent(why: OffWhy, vm: CompanionViewModel) {
    val c = Libretto.colors
    SheetTitle(stringResource(R.string.companion))
    Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringResource(R.string.companion_off), style = AnswerType, color = c.text)
        val cause = when (why) {
            OffWhy.NOT_NOW -> null
            OffWhy.DECLINED -> R.string.off_declined
            OffWhy.NO_ACCESS -> R.string.off_no_access
            OffWhy.NO_NETWORK -> R.string.off_no_network
            OffWhy.SERVICE_BUSY -> R.string.off_busy
            OffWhy.FAILED -> R.string.off_failed
        }
        if (cause != null) Text(stringResource(cause), style = MaterialTheme.typography.bodyMedium, color = c.text)
        Text(stringResource(R.string.companion_off_body), style = MaterialTheme.typography.bodySmall, color = c.muted)
        CompanionButton(stringResource(R.string.co_sign_in), ButtonKind.Tonal, vm::signInAgain, Modifier.padding(top = 6.dp))
    }
}

@Composable
private fun ReconnectContent(vm: CompanionViewModel, browser: (String) -> Unit) {
    val c = Libretto.colors
    SheetTitle(stringResource(R.string.companion))
    Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringResource(R.string.reconnect_title), style = AnswerType, color = c.text)
        Text(stringResource(R.string.reconnect_body), style = MaterialTheme.typography.bodySmall, color = c.muted)
        CompanionButton(stringResource(R.string.continue_with_chatgpt), ButtonKind.Filled, { vm.continueWithChatGpt(browser) }, Modifier.padding(top = 6.dp).fillMaxWidth())
    }
    Row(Modifier.padding(horizontal = 8.dp)) { TextAction(stringResource(R.string.co_sign_out), vm::signOut) }
}

/** co-8, P36: off where the place is not known. */
@Composable
private fun NoPlaceContent(why: NoPlace) {
    val c = Libretto.colors
    SheetTitle(stringResource(R.string.companion))
    Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringResource(R.string.no_place_title), style = AnswerType, color = c.text)
        Text(
            stringResource(
                when (why) {
                    NoPlace.NOT_STARTED -> R.string.no_place_not_started
                    NoPlace.NO_TEXT -> R.string.no_place_no_text
                    NoPlace.NOT_IN_THIS_TEXT -> R.string.no_place_not_in_text
                    NoPlace.TRANSCRIPT_NOT_SUPPORTED -> R.string.no_place_transcript
                },
            ),
            style = MaterialTheme.typography.bodySmall,
            color = c.muted,
        )
    }
}

/** co-4: who a name is, so far. */
@Composable
private fun WhoIsSheet(sheet: CompanionSheet.WhoIs, held: Boolean, vm: CompanionViewModel, actions: AnswerActions) {
    val person = sheet.character
    if (person != null) {
        Row(Modifier.fillMaxWidth().padding(end = 12.dp).testTag("character-card"), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                SheetTitle(person.name)
                if (person.aliases.isNotEmpty()) Fine("Also known as " + person.aliases.joinToString(", "))
            }
            TextAction("Close", vm::closeSheet, Modifier.testTag("character-close"))
        }
        Fine("First mention")
        Quote(person.excerpt, Modifier.padding(horizontal = 20.dp))
        if (sheet.localOnly) {
            HeldAudioLine(held)
            CompanionButton("Ask ChatGPT about this character", ButtonKind.Tonal, vm::tryAgain,
                Modifier.padding(horizontal = 20.dp, vertical = 12.dp), icon = R.drawable.ic_spark)
            return
        }
    } else SheetTitle(sheet.name)
    sheet.limit?.let { LimitLine(it, words = soFarWords(it)) }
    HeldAudioLine(held)
    AnswerBody(sheet.answer, actions, Modifier.padding(horizontal = 20.dp)) { done ->
        FlowRow(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            CompanionButton(stringResource(R.string.co_ask_more), ButtonKind.Tonal, vm::askMore, icon = R.drawable.ic_chat)
            CompanionButton(stringResource(R.string.co_report), ButtonKind.Neutral, { vm.report(done.ref, Feature.WHO_IS) }, icon = R.drawable.ic_flag)
        }
    }
}

/** "So far, up to Chapter II" (the mockup's words for Who is this?), or the whole limit where there is no chapter. */
@Composable
private fun soFarWords(limit: Limit): String =
    (limit as? Limit.TextPlace)?.chapter?.let { stringResource(R.string.limit_so_far, it) } ?: limitWords(limit)

/** co-5: the passage, its explanation, English or the phone's language. */
@Composable
private fun ExplainSheet(sheet: CompanionSheet.Explain, held: Boolean, vm: CompanionViewModel, actions: AnswerActions) {
    SheetTitle(stringResource(R.string.feature_explain))
    sheet.limit?.let { LimitLine(it) }
    HeldAudioLine(held)
    Quote(sheet.passage, Modifier.padding(horizontal = 20.dp).padding(bottom = 12.dp))
    AnswerBody(sheet.answer, actions, Modifier.padding(horizontal = 20.dp))
    if (sheet.languages.size > 1 && sheet.answer !is io.github.andrepaim.libretto.companion.Answer.PastYourPlace) {
        FlowRow(Modifier.padding(horizontal = 16.dp, vertical = 4.dp).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (tag in sheet.languages) {
                Chip(languageName(tag), on = tag == sheet.language, onClick = { vm.chooseLanguage(tag) }, modifier = Modifier.testTag("language-$tag"))
            }
        }
    }
    val done = sheet.answer as? io.github.andrepaim.libretto.companion.Answer.Done
    if (done != null) {
        Row(Modifier.padding(horizontal = 20.dp).padding(top = 8.dp)) {
            CompanionButton(stringResource(R.string.co_report), ButtonKind.Neutral, { vm.report(done.ref, Feature.EXPLAIN) }, icon = R.drawable.ic_flag)
        }
    }
}

/** Report this answer: what is wrong, a note; kept on the phone, and said to be. */
@Composable
private fun ReportContent(report: ReportSheet, vm: CompanionViewModel) {
    val c = Libretto.colors
    if (report.saved == ReportSaved.KEPT) {
        SheetTitle(stringResource(R.string.report_saved))
        Text(stringResource(R.string.report_saved_body), style = MaterialTheme.typography.bodyMedium, color = c.muted, modifier = Modifier.padding(horizontal = 20.dp))
        Row(Modifier.padding(horizontal = 20.dp).padding(top = 12.dp)) { CompanionButton(stringResource(R.string.co_done), ButtonKind.Tonal, vm::closeReport) }
        return
    }
    SheetTitle(stringResource(R.string.report_this_answer))
    Fine(stringResource(R.string.report_what), Modifier.padding(bottom = 4.dp))
    Column(Modifier.selectableGroup()) {
        for ((reason, words) in listOf(
            ReportReason.GIVES_AWAY_LATER to R.string.report_later,
            ReportReason.WRONG to R.string.report_wrong,
            ReportReason.OFFENSIVE to R.string.report_offensive,
            ReportReason.OTHER to R.string.report_other,
        )) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .selectable(selected = report.reason == reason, role = Role.RadioButton) { vm.chooseReason(reason) }
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = report.reason == reason, onClick = null, colors = RadioButtonDefaults.colors(selectedColor = c.accent, unselectedColor = c.outline))
                Text(stringResource(words), style = MaterialTheme.typography.bodyLarge, color = c.text, modifier = Modifier.padding(start = 12.dp))
            }
        }
    }
    OutlinedTextField(
        value = report.note,
        onValueChange = vm::setNote,
        label = { Text(stringResource(R.string.report_note)) },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp).testTag("report-note"),
        minLines = 2,
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = c.accent, unfocusedBorderColor = c.outline, focusedLabelColor = c.accent, unfocusedLabelColor = c.muted,
            cursorColor = c.accent, focusedTextColor = c.text, unfocusedTextColor = c.text,
        ),
    )
    Fine(stringResource(R.string.report_kept_here))
    if (report.saved == ReportSaved.NOT_KEPT) {
        Text(stringResource(R.string.report_not_saved), style = MaterialTheme.typography.bodyMedium, color = c.error, modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
    }
    // Saving needs a reason: until one is chosen the button is left out (palette.md: no disabled controls).
    if (report.reason != null) {
        Row(Modifier.padding(horizontal = 20.dp).padding(top = 8.dp)) {
            CompanionButton(
                stringResource(if (report.saved == ReportSaved.NOT_KEPT) R.string.co_try_again else R.string.report_save),
                ButtonKind.Filled, vm::saveReport, Modifier.fillMaxWidth(),
            )
        }
    }
}
