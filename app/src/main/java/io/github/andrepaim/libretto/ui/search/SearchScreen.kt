@file:OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)

package io.github.andrepaim.libretto.ui.search

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import io.github.andrepaim.libretto.R
import io.github.andrepaim.libretto.library.CatalogSource
import io.github.andrepaim.libretto.library.CatalogState
import io.github.andrepaim.libretto.library.Filters
import io.github.andrepaim.libretto.library.LengthBucket
import io.github.andrepaim.libretto.library.Refresh
import io.github.andrepaim.libretto.library.RefreshProblem
import io.github.andrepaim.libretto.library.WorkSummary
import io.github.andrepaim.libretto.ui.components.ActionButton
import io.github.andrepaim.libretto.ui.components.ActionKind
import io.github.andrepaim.libretto.ui.components.IconBtn
import io.github.andrepaim.libretto.ui.components.NoticeCard
import io.github.andrepaim.libretto.ui.components.SpriteIcon
import io.github.andrepaim.libretto.ui.components.TextAction
import io.github.andrepaim.libretto.ui.components.TopBar
import io.github.andrepaim.libretto.ui.components.outlined
import io.github.andrepaim.libretto.ui.library.ResultRow
import io.github.andrepaim.libretto.ui.theme.Libretto
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** What Search can ask for. */
class SearchActions(
    val onText: (String) -> Unit = {},
    val onClear: () -> Unit = {},
    val onChip: (QuickChip) -> Unit = {},
    val onOpenSheet: () -> Unit = {},
    val onPending: (Filters) -> Unit = {},
    val onApply: () -> Unit = {},
    val onCloseSheet: () -> Unit = {},
    val onClearFilters: () -> Unit = {},
    val onRefresh: () -> Unit = {},
)

/**
 * Search (design/mockups/screens/search.html): the field, the chips and the filter sheet, the
 * results with their labels, and the empty, searching and no-result states. Under the list, which
 * catalog the phone searched and its refresh. [list] is kept by the caller, so the place in the
 * list survives a visit to a work.
 */
@Composable
fun SearchScreen(
    state: SearchUiState,
    actions: SearchActions,
    onOpenWork: (WorkSummary) -> Unit,
    list: LazyListState = rememberLazyListState(),
    bottomBar: @Composable () -> Unit = {},
    newIds: Set<String> = emptySet(),
) {
    val c = Libretto.colors
    Column(Modifier.fillMaxSize().background(c.bg).testTag("search")) {
        TopBar(title = stringResource(R.string.search_title))
        SearchField(state.text, actions.onText, actions.onClear)
        Chips(state, actions)
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list) {
            when (val r = state.results) {
                Results.Empty -> item {
                    NoticeCard(stringResource(R.string.search_empty_title), stringResource(R.string.search_empty_body), Modifier.padding(16.dp, 8.dp).testTag("search-empty"))
                }
                is Results.Searching -> {
                    item { Searching() }
                    items(r.previous, key = { it.id }) { ResultRow(it, { onOpenWork(it) }, fresh = it.availableIds.any(newIds::contains)) }
                }
                is Results.Found -> {
                    item { Count(r.total) }
                    items(r.works, key = { it.id }) { ResultRow(it, { onOpenWork(it) }, fresh = it.availableIds.any(newIds::contains)) }
                    item {
                        Text(
                            stringResource(R.string.searched_offline),
                            style = MaterialTheme.typography.bodySmall, color = c.muted,
                            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp),
                        )
                    }
                }
                Results.NoResult -> item {
                    Column(Modifier.padding(16.dp, 8.dp).testTag("no-results")) {
                        NoticeCard(
                            stringResource(R.string.no_results_title),
                            when (NoResultWords.of(state.text, state.filters)) {
                                NoResultWords.FILTERS -> stringResource(R.string.no_results_filters)
                                NoResultWords.WORDS -> stringResource(R.string.no_results_words, state.text.trim())
                                NoResultWords.WORDS_AND_FILTERS -> stringResource(R.string.no_results_body, state.text.trim())
                            },
                        )
                        if (!state.filters.isEmpty) TextAction(stringResource(R.string.clear_filters), actions.onClearFilters, Modifier.padding(top = 4.dp))
                    }
                }
            }
            item { CatalogLine(state.catalog, actions.onRefresh) }
            item { Spacer(Modifier.height(16.dp)) }
        }
        bottomBar()
    }
    val sheet = state.sheet
    if (sheet != null) FilterSheetView(state, sheet, actions)
}

@Composable
private fun SearchField(text: String, onText: (String) -> Unit, onClear: () -> Unit) {
    val c = Libretto.colors
    val focus = LocalFocusManager.current
    val label = stringResource(R.string.search_field)
    Row(
        Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 8.dp).fillMaxWidth().heightIn(min = 56.dp)
            .clip(RoundedCornerShape(28.dp)).background(c.s2).padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SpriteIcon(R.drawable.ic_search, null, tint = c.muted)
        Box(Modifier.weight(1f).padding(vertical = 4.dp)) {
            BasicTextField(
                value = text,
                onValueChange = onText,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = c.text),
                cursorBrush = SolidColor(c.accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = label }.testTag("search-field"),
                decorationBox = { inner ->
                    // 48 dp to touch at every text size; the hint inside the field, under the text.
                    Box(Modifier.fillMaxWidth().heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) {
                        if (text.isEmpty()) Text(label, style = MaterialTheme.typography.bodyLarge, color = c.muted)
                        inner()
                    }
                },
            )
        }
        if (text.isNotEmpty()) IconBtn(R.drawable.ic_close, stringResource(R.string.clear), onClear)
    }
}

/** A filter chip (`.chip`): an outline, or filled when on; 48 dp to touch. */
@Composable
fun FilterChip(text: String, on: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, icon: Int? = null) {
    val c = Libretto.colors
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).padding(vertical = 4.dp).clip(shape)
            .then(if (on) Modifier.background(c.accentContainer) else Modifier.outlined(c.outline, 12.dp))
            .semantics { selected = on }
            .clickable(role = Role.Checkbox, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
    ) {
        if (icon != null) SpriteIcon(icon, null, size = 18.dp, tint = if (on) c.onAccentContainer else c.text)
        Text(text, style = MaterialTheme.typography.labelLarge, color = if (on) c.onAccentContainer else c.text)
    }
}

/** The chips under the field: a row that scrolls, or that wraps at the largest text so no word is cut. */
@Composable
private fun ChipRow(content: @Composable RowScope.() -> Unit) {
    val m = Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("chips")
    if (Libretto.largeText) {
        FlowRow(m, horizontalArrangement = Arrangement.spacedBy(8.dp)) { content() }
    } else {
        Row(m.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) { content() }
    }
}

@Composable
private fun Chips(state: SearchUiState, actions: SearchActions) {
    ChipRow {
        val n = state.filters.count
        FilterChip(
            if (n == 0) stringResource(R.string.filters) else stringResource(R.string.filters_n, n),
            on = false, onClick = actions.onOpenSheet, icon = R.drawable.ic_filter, modifier = Modifier.testTag("chip-filters"),
        )
        for (chip in state.chips) {
            val text = when (val k = chip.chip) {
                is QuickChip.Language -> k.name
                QuickChip.ReadAlong -> stringResource(R.string.read_along_ready_chip)
                QuickChip.Short -> stringResource(R.string.length_under_2)
            }
            FilterChip(text, chip.on, { actions.onChip(chip.chip) })
        }
    }
}

@Composable
private fun Searching() {
    Text(
        stringResource(R.string.searching),
        style = MaterialTheme.typography.bodySmall, color = Libretto.colors.muted,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).testTag("searching"),
    )
}

@Composable
private fun Count(n: Int) {
    Text(
        pluralStringResource(R.plurals.results_count, n, n),
        style = MaterialTheme.typography.bodySmall, color = Libretto.colors.muted,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

/** Which catalog was searched: the one that came with the app, or a full one and its date; its refresh. */
@Composable
fun CatalogLine(state: CatalogState, onRefresh: () -> Unit) {
    val c = Libretto.colors
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 16.dp).testTag("catalog-state")) {
        val what = when (val s = state.source) {
            CatalogSource.Bundled -> pluralStringResource(R.plurals.catalog_bundled, state.works, state.works)
            is CatalogSource.Full -> pluralStringResource(R.plurals.catalog_full, state.works, state.works, date(s.builtOn))
            CatalogSource.None -> stringResource(R.string.catalog_none)
        }
        Text(what, style = MaterialTheme.typography.bodySmall, color = c.muted)
        val note = catalogNote(state)
        val why = (state.refresh as? Refresh.Failed)?.let { r ->
            stringResource(
                when {
                    // The catalog that came with the app: neither a connection nor a server is involved.
                    !state.refreshable -> R.string.refresh_unreadable
                    r.reason == RefreshProblem.NO_NETWORK -> R.string.refresh_no_network
                    r.reason == RefreshProblem.SERVICE -> R.string.refresh_service
                    else -> R.string.refresh_damaged
                },
            )
        }
        note.text?.let { t ->
            Text(
                if (note.error) stringResource(t, why ?: "") else stringResource(t),
                style = MaterialTheme.typography.bodySmall,
                color = if (note.error) c.error else c.muted,
                modifier = Modifier.padding(top = 4.dp, bottom = if (note.action == null) 8.dp else 0.dp),
            )
        }
        note.action?.let { TextAction(stringResource(it), onRefresh) }
    }
}

/** "1 December 2026" from "2026-12-01". */
private fun date(iso: String): String =
    runCatching { LocalDate.parse(iso).format(DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.ENGLISH)) }.getOrDefault(iso)

@Composable
fun lengthName(b: LengthBucket): String = stringResource(
    when (b) {
        LengthBucket.UNDER_2_H -> R.string.length_under_2
        LengthBucket.FROM_2_TO_5_H -> R.string.length_2_5
        LengthBucket.FROM_5_TO_10_H -> R.string.length_5_10
        LengthBucket.OVER_10_H -> R.string.length_over_10
    },
)

/** What "Nothing found" says: the words, the filters, or both; it speaks of filters only when some are set. */
internal enum class NoResultWords {
    FILTERS, WORDS, WORDS_AND_FILTERS;

    companion object {
        fun of(text: String, filters: Filters): NoResultWords = when {
            text.isBlank() -> FILTERS
            filters.isEmpty -> WORDS
            else -> WORDS_AND_FILTERS
        }
    }
}

/**
 * The chips of one of the sheet's long lists (the catalog has 49 languages and many genres): the
 * mockup's few, the most common first, then the one chosen if it is further down, and [more] when
 * the rest are hidden behind a More chip; every choice once the person asked for more.
 */
internal data class SheetChips<T>(val shown: List<T>, val more: Boolean) {
    companion object {
        /** As many as the mockup's sheet shows. */
        const val FEW = 5

        fun <T> of(choices: List<T>, chosen: T?, expanded: Boolean): SheetChips<T> {
            // One more than the few takes the room of a More chip: then all are shown.
            if (expanded || choices.size <= FEW + 1) return SheetChips(choices, more = false)
            val few = choices.take(FEW)
            val shown = if (chosen != null && chosen !in few && chosen in choices) few + chosen else few
            return SheetChips(shown, more = true)
        }
    }
}

/** The mockup's "Filters" sheet: every filter, and one filled button that says what it will show. */
@Composable
private fun FilterSheetView(state: SearchUiState, sheet: FilterSheet, actions: SearchActions) {
    val c = Libretto.colors
    val f = sheet.pending
    val choices = state.choices
    var allLanguages by rememberSaveable { mutableStateOf(false) }
    var allGenres by rememberSaveable { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = actions.onCloseSheet, containerColor = c.s2) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 24.dp).testTag("filter-sheet")) {
            Text(stringResource(R.string.filters), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 20.dp))
            Section(stringResource(R.string.filter_language))
            val languages = SheetChips.of(choices.languages, choices.languages.firstOrNull { it.code == f.language }, allLanguages)
            FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (l in languages.shown) FilterChip(l.name, f.language == l.code, { actions.onPending(f.copy(language = if (f.language == l.code) null else l.code)) })
                if (languages.more) FilterChip(stringResource(R.string.filter_more_languages), false, { allLanguages = true }, Modifier.testTag("more-languages"))
                FilterChip(stringResource(R.string.filter_any), f.language == null, { actions.onPending(f.copy(language = null)) })
            }
            Section(stringResource(R.string.filter_length))
            FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (b in choices.lengths) FilterChip(lengthName(b), f.length == b, { actions.onPending(f.copy(length = if (f.length == b) null else b)) })
            }
            if (choices.genres.isNotEmpty()) {
                Section(stringResource(R.string.filter_genre))
                val genres = SheetChips.of(choices.genres, f.genre, allGenres)
                FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (g in genres.shown) FilterChip(g, f.genre == g, { actions.onPending(f.copy(genre = if (f.genre == g) null else g)) })
                    if (genres.more) FilterChip(stringResource(R.string.filter_more_genres), false, { allGenres = true }, Modifier.testTag("more-genres"))
                }
            }
            if (choices.readAlong || choices.transcripts || choices.downloadable || f.downloadable) {
                Section(stringResource(R.string.filter_offers))
                Column(Modifier.padding(horizontal = 16.dp).clip(RoundedCornerShape(16.dp)).background(c.s1)) {
                    if (choices.readAlong) SwitchRow(R.drawable.ic_check, stringResource(R.string.filter_read_along), stringResource(R.string.filter_read_along_sub), f.readAlongOnly) {
                        actions.onPending(f.copy(readAlongOnly = it, downloadable = f.downloadable && !it))
                    }
                    if (choices.downloadable || f.downloadable) SwitchRow(R.drawable.ic_book, "Available for read-along", "A synchronized text is available to download.", f.downloadable) {
                        actions.onPending(f.copy(downloadable = it, readAlongOnly = f.readAlongOnly && !it))
                    }
                    // "Has a transcript" only when some recording has one: none has in Phase 4's catalog.
                    if (choices.transcripts) SwitchRow(R.drawable.ic_wave, stringResource(R.string.filter_transcript), stringResource(R.string.filter_transcript_sub), f.transcriptOnly) {
                        actions.onPending(f.copy(transcriptOnly = it))
                    }
                }
            }
            val count = sheet.count
            val label = when {
                count == null -> stringResource(R.string.counting)
                count == 0 -> stringResource(R.string.show_no_results)
                else -> pluralStringResource(R.plurals.show_results, count, count)
            }
            Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp)) {
                ActionButton(label, null, ActionKind.Filled, actions.onApply, Modifier.fillMaxWidth().testTag("apply-filters"), enabled = count != null && count > 0)
                if (!f.isEmpty) TextAction(stringResource(R.string.clear_filters), { actions.onPending(Filters()) }, Modifier.align(Alignment.CenterHorizontally))
            }
        }
    }
}

@Composable
private fun Section(text: String) {
    Text(
        text, style = MaterialTheme.typography.titleSmall, color = Libretto.colors.muted,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 4.dp),
    )
}

@Composable
private fun SwitchRow(icon: Int, title: String, sub: String, on: Boolean, onChange: (Boolean) -> Unit) {
    val c = Libretto.colors
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Switch) { onChange(!on) }.padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.clip(RoundedCornerShape(12.dp)).background(c.accentContainer).padding(8.dp)) { SpriteIcon(icon, null, size = 20.dp, tint = c.onAccentContainer) }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(sub, style = MaterialTheme.typography.bodySmall, color = c.muted)
        }
        Switch(checked = on, onCheckedChange = null, colors = SwitchDefaults.colors(checkedTrackColor = c.accent, checkedThumbColor = c.onAccent))
    }
}
