package io.github.andrepaim.libretto.ui.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.andrepaim.libretto.library.Catalog
import io.github.andrepaim.libretto.library.CatalogSource
import io.github.andrepaim.libretto.library.CatalogState
import io.github.andrepaim.libretto.library.FilterChoices
import io.github.andrepaim.libretto.library.Filters
import io.github.andrepaim.libretto.library.LengthBucket
import io.github.andrepaim.libretto.library.SearchQuery
import io.github.andrepaim.libretto.library.WorkSummary
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the list under the field shows. */
sealed interface Results {
    /** Nothing typed and no filter: the screen says what search does. */
    data object Empty : Results

    /** A search is under way; [previous] stays on the screen meanwhile, so nothing jumps. */
    data class Searching(val previous: List<WorkSummary>) : Results

    data class Found(val works: List<WorkSummary>) : Results

    data object NoResult : Results
}

/** A chip of the row under the field (search.html): a quick choice of one filter. */
sealed interface QuickChip {
    /** The language chosen, or the catalog's first language to choose. */
    data class Language(val code: String, val name: String) : QuickChip
    data object ReadAlong : QuickChip
    data object Short : QuickChip
}

data class ChipState(val chip: QuickChip, val on: Boolean)

/** The filter sheet: the filters it would apply, and how many works they would show (null while counting). */
data class FilterSheet(val pending: Filters, val count: Int?)

data class SearchUiState(
    val text: String = "",
    val filters: Filters = Filters(),
    val everything: Boolean = false,
    val results: Results = Results.Empty,
    val chips: List<ChipState> = emptyList(),
    val choices: FilterChoices = FilterChoices(),
    val catalog: CatalogState = CatalogState(CatalogSource.Bundled, 0, 0),
    val sheet: FilterSheet? = null,
) {
    val query: SearchQuery get() = SearchQuery(text, filters, everything)
}

/**
 * Search (design/mockups/screens/search.html): one field over title, author and description,
 * searched on the phone after a short pause in typing, each search cancelled by the next; filter
 * chips and the sheet. The text and filters live here, so they are kept when the person opens a
 * work and comes back.
 */
@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
class SearchViewModel(private val catalog: Catalog) : ViewModel() {
    private val input = MutableStateFlow(SearchUiState())
    private var counting: Job? = null

    init {
        viewModelScope.launch {
            input.distinctUntilChanged { a, b -> a.query == b.query }.collectLatest { s ->
                val query = s.query
                if (query.isBlank) {
                    input.update { it.copy(results = Results.Empty) }
                    return@collectLatest
                }
                // A pause in typing before searching; a new letter cancels this one.
                delay(DEBOUNCE_MS)
                input.update { it.copy(results = Results.Searching(found(it.results))) }
                val works = catalog.search(query)
                input.update { if (it.query == query) it.copy(results = if (works.isEmpty()) Results.NoResult else Results.Found(works)) else it }
            }
        }
    }

    val state: StateFlow<SearchUiState> = combine(input, catalog.choices, catalog.state) { s, choices, cat ->
        s.copy(choices = choices, catalog = cat, chips = chips(s.filters, choices))
    }.stateIn(viewModelScope, SharingStarted.Eagerly, input.value.copy(choices = catalog.choices.value, catalog = catalog.state.value, chips = chips(Filters(), catalog.choices.value)))

    fun setText(text: String) = input.update { it.copy(text = text, everything = false) }

    fun clear() = input.update { it.copy(text = "", everything = false) }

    /** A shelf's "See all": its search, in place of what was there. */
    fun show(query: SearchQuery) = input.update { it.copy(text = query.text, filters = query.filters, everything = query.everything, sheet = null) }

    fun toggle(chip: QuickChip) = input.update { s ->
        val f = s.filters
        val next = when (chip) {
            is QuickChip.Language -> f.copy(language = if (f.language == chip.code) null else chip.code)
            QuickChip.ReadAlong -> f.copy(readAlongOnly = !f.readAlongOnly)
            QuickChip.Short -> f.copy(length = if (f.length == LengthBucket.UNDER_2_H) null else LengthBucket.UNDER_2_H)
        }
        s.copy(filters = next)
    }

    fun clearFilters() = input.update { it.copy(filters = Filters()) }

    /** What the screen calls. */
    val actions: SearchActions by lazy {
        SearchActions(
            onText = ::setText, onClear = ::clear, onChip = ::toggle, onOpenSheet = ::openSheet, onPending = ::setPending,
            onApply = ::applySheet, onCloseSheet = ::closeSheet, onClearFilters = ::clearFilters, onRefresh = ::refreshCatalog,
        )
    }

    fun openSheet() {
        input.update { it.copy(sheet = FilterSheet(it.filters, null)) }
        count()
    }

    fun setPending(filters: Filters) {
        input.update { it.copy(sheet = it.sheet?.copy(pending = filters, count = null)) }
        count()
    }

    fun applySheet() = input.update { s -> s.sheet?.let { s.copy(filters = it.pending, sheet = null) } ?: s }

    fun closeSheet() {
        counting?.cancel()
        input.update { it.copy(sheet = null) }
    }

    fun refreshCatalog() = catalog.refresh()

    /** "Show 2 results": what the sheet's filters would find with the text as it is. */
    private fun count() {
        counting?.cancel()
        val s = input.value
        val pending = s.sheet?.pending ?: return
        counting = viewModelScope.launch {
            val q = SearchQuery(s.text, pending, s.everything)
            val n = if (q.isBlank) 0 else catalog.search(q).size
            input.update { it.copy(sheet = it.sheet?.takeIf { sheet -> sheet.pending == pending }?.copy(count = n) ?: it.sheet) }
        }
    }

    private fun found(r: Results): List<WorkSummary> = when (r) {
        is Results.Found -> r.works
        is Results.Searching -> r.previous
        else -> emptyList()
    }

    companion object {
        const val DEBOUNCE_MS = 200L

        fun chips(f: Filters, choices: FilterChoices): List<ChipState> = buildList {
            val language = choices.languages.firstOrNull { it.code == f.language } ?: choices.languages.firstOrNull()
            if (language != null) add(ChipState(QuickChip.Language(language.code, language.name), f.language == language.code))
            if (choices.readAlong) add(ChipState(QuickChip.ReadAlong, f.readAlongOnly))
            add(ChipState(QuickChip.Short, f.length == LengthBucket.UNDER_2_H))
        }
    }
}
