package io.github.andrepaim.libretto.ui

import io.github.andrepaim.libretto.ui.components.LocalCovers
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import io.github.andrepaim.libretto.data.BookState
import io.github.andrepaim.libretto.library.StartAt
import io.github.andrepaim.libretto.ui.characters.CharactersScreen
import io.github.andrepaim.libretto.ui.characters.LocalCharacters
import io.github.andrepaim.libretto.ui.characters.rememberCharacters
import io.github.andrepaim.libretto.ui.bookmarks.BookmarkTarget
import io.github.andrepaim.libretto.ui.bookmarks.BookmarksSheet
import kotlinx.coroutines.delay
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import io.github.andrepaim.libretto.data.ThemeChoice
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.andrepaim.libretto.AppContainer
import io.github.andrepaim.libretto.library.Label
import io.github.andrepaim.libretto.ui.companion.CompanionHost
import io.github.andrepaim.libretto.ui.companion.CompanionViewModel
import io.github.andrepaim.libretto.ui.companion.Origin
import io.github.andrepaim.libretto.ui.companion.ReaderCompanion
import io.github.andrepaim.libretto.ui.home.HomeScreen
import io.github.andrepaim.libretto.ui.home.HomeUiState
import io.github.andrepaim.libretto.ui.home.HomeViewModel
import io.github.andrepaim.libretto.ui.home.MiniPlayerBar
import io.github.andrepaim.libretto.ui.library.NavBar
import io.github.andrepaim.libretto.ui.mybooks.MyBooksScreen
import io.github.andrepaim.libretto.ui.mybooks.MyBooksViewModel
import io.github.andrepaim.libretto.ui.nav.BackStack
import io.github.andrepaim.libretto.ui.nav.Screen
import io.github.andrepaim.libretto.ui.player.PlayerScreen
import io.github.andrepaim.libretto.ui.player.PlayerUiState
import io.github.andrepaim.libretto.ui.player.PlayerViewModel
import io.github.andrepaim.libretto.ui.player.SwitchRecordingSheet
import io.github.andrepaim.libretto.ui.player.SwitchRecordingViewModel
import io.github.andrepaim.libretto.ui.reader.ReaderScreen
import io.github.andrepaim.libretto.ui.reader.ReaderViewModel
import io.github.andrepaim.libretto.ui.search.SearchScreen
import io.github.andrepaim.libretto.ui.search.SearchViewModel
import io.github.andrepaim.libretto.ui.shelves.HomeLibrary
import io.github.andrepaim.libretto.ui.shelves.ShelvesViewModel
import io.github.andrepaim.libretto.ui.theme.LibrettoTheme
import io.github.andrepaim.libretto.ui.work.WorkActions
import io.github.andrepaim.libretto.ui.work.WorkScreen
import io.github.andrepaim.libretto.ui.work.WorkViewModel
import io.github.andrepaim.libretto.ui.transcript.MakeTranscriptHost
import io.github.andrepaim.libretto.ui.transcript.MakeTranscriptViewModel
import io.github.andrepaim.libretto.ui.transcript.TranscriptCompanion
import io.github.andrepaim.libretto.ui.transcript.TranscriptScreen
import io.github.andrepaim.libretto.ui.transcript.TranscriptStatus
import io.github.andrepaim.libretto.ui.transcript.TranscriptUi
import io.github.andrepaim.libretto.ui.transcript.TranscriptViewModel
import io.github.andrepaim.libretto.ui.transcript.statusOf
import io.github.andrepaim.libretto.ui.player.PlayerTranscript
import io.github.andrepaim.libretto.ui.mybooks.SpeechStorage

private data class BookmarkRequest(val id: String, val target: BookmarkTarget?)

/** Retain the captured passage across rotation, even if playback advances during a note. */
private class BookNavigation : androidx.lifecycle.ViewModel() {
    val undo = mutableStateOf<AudioReturn?>(null)
    val bookmarks = mutableStateOf<BookmarkRequest?>(null)
}

internal val LocalWifiOnly = androidx.compose.runtime.compositionLocalOf { false }

/**
 * The screens and the way between them: Home, Search and My books under the bottom bar; the work
 * page (the one book page, the build's own recording among the others of its work), the player
 * and the reader over them. The back stack, the work shown and the lists' places survive rotation
 * and process death.
 *
 * One recording is open in the player at a time, whatever it is (`AppContainer.library`'s
 * `opened`): Home's Continue card, the mini player, the player and the reader are about it.
 */
@Composable
fun LibrettoApp(container: AppContainer) {
    val factory = viewModelFactory {
        initializer { BookNavigation() }
        initializer { HomeViewModel(container.books, container.player, container.positions) }
        initializer { PlayerViewModel(container.books, container.player, container.positions) }
        initializer { ReaderViewModel(container.books, container.player, container.positions, followVoice = container.settings.followVoice) }
        // The companion is asked for only when the person first opens it; its answers pause the player's book.
        initializer { CompanionViewModel({ container.companion }, player = { container.player }) }
        initializer { SearchViewModel(container.catalog) }
        initializer { WorkViewModel(container.catalog, container.library) }
        initializer { MyBooksViewModel(container.library) }
        initializer { ShelvesViewModel(container.catalog, container.library) }
        initializer { SwitchRecordingViewModel(container.catalog, container.library) }
        initializer { TranscriptViewModel(container.transcripts, container.books, container.player, container.settings.followVoice, container.positions) }
        initializer { MakeTranscriptViewModel(container.transcripts, container.speech, download = { container.library.download(it) }) }
    }
    val home: HomeViewModel = viewModel(factory = factory)
    val player: PlayerViewModel = viewModel(factory = factory)
    val reader: ReaderViewModel = viewModel(factory = factory)
    val companion: CompanionViewModel = viewModel(factory = factory)
    val search: SearchViewModel = viewModel(factory = factory)
    val work: WorkViewModel = viewModel(factory = factory)
    val myBooks: MyBooksViewModel = viewModel(factory = factory)
    val shelves: ShelvesViewModel = viewModel(factory = factory)
    val switcher: SwitchRecordingViewModel = viewModel(factory = factory)
    val transcriptPage: TranscriptViewModel = viewModel(factory = factory)
    val make: MakeTranscriptViewModel = viewModel(factory = factory)
    val transcripts = androidx.compose.runtime.remember(make) { TranscriptUi.of(make) }

    var saved by rememberSaveable { mutableStateOf(BackStack().save()) }
    var workId by rememberSaveable { mutableStateOf<String?>(null) }
    val stack = BackStack.restore(saved)
    fun open(screen: Screen) {
        saved = BackStack.restore(saved).also { it.open(screen) }.save()
    }
    fun tab(screen: Screen) {
        saved = BackStack.restore(saved).also { it.tab(screen) }.save()
    }
    fun back() {
        saved = BackStack.restore(saved).also { it.back() }.save()
    }
    fun openWork(id: String) {
        workId = id
        work.show(id)
        open(Screen.Work)
    }
    // After a rotation or process death, the work page shows the work it showed.
    LaunchedEffect(workId) { workId?.let(work::show) }

    // The lists keep their places when the person goes into a book and comes back.
    val homeList = rememberLazyListState()
    val searchList = rememberLazyListState()
    val myBooksList = rememberLazyListState()

    BackHandler(enabled = stack.entries.size > 1) { back() }

    // The text sheet's Theme (reader.html): the phone's, or light or dark whatever the phone says.
    val theme by container.settings.theme.collectAsStateWithLifecycle()
    val dark = when (theme) {
        ThemeChoice.SYSTEM -> isSystemInDarkTheme()
        ThemeChoice.LIGHT -> false
        ThemeChoice.DARK -> true
    }
    val view = LocalView.current
    SideEffect {
        // The bars' icons follow the app's theme, not only the phone's.
        val window = (view.context as? android.app.Activity)?.window ?: return@SideEffect
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }

    val settings = container.settings
    val seen = settings.seen.collectAsStateWithLifecycle().value
    val packs = container.bookPacks
    val offers = packs?.offers?.collectAsStateWithLifecycle()?.value.orEmpty()
    val newIds = offers.values.filter { it.isNew(seen) }.mapTo(mutableSetOf()) { it.id }
    val shelvesState = shelves.state.collectAsStateWithLifecycle().value
    // The open recording's book page: the work page of its work, as the catalog groups it now.
    fun openBook() {
        shelvesState.opened?.work?.id?.let(::openWork)
    }
    val homeState = home.state.collectAsStateWithLifecycle().value
    val bottomBar = @Composable { NavBar(stack.tab, ::tab) }
    val miniPlayer = @Composable {
        val mini = (homeState as? HomeUiState.Ready)?.mini
        if (mini != null) MiniPlayerBar((homeState as HomeUiState.Ready).book, mini, { open(Screen.Player) }, home::togglePlay, navigationBars = false)
    }

    // From the player, the companion's passages lead to the text: the reader, or for a recording without read-along, its transcript.
    val playerReadsAlong = (player.state.collectAsStateWithLifecycle().value as? PlayerUiState.Ready)?.readsAlong != false

    val ask = rememberNotificationAsk()
    val navigation: BookNavigation = viewModel(factory = factory)
    var undo by navigation.undo
    LaunchedEffect(undo, stack.current) {
        if (undo != null && stack.current == Screen.Player) delay(12_000)
        undo = null
    }
    var bookmarks by navigation.bookmarks
    fun showBookmarks(sentence: Int? = null, fromReader: Boolean = false) {
        val rules = container.books.rulesBook.value ?: return
        val head = container.player.state.value
        val target = if (fromReader) sentence?.let { BookmarkTarget.reading(rules, it) }
            else if (head.loaded) BookmarkTarget.listening(rules, head.fileIndex, head.positionMs) else null
        bookmarks = BookmarkRequest(rules.recording, target)
    }

    val characters = rememberCharacters(container, stack.current, companion, reader::markPlace, transcriptPage::moveHereToAsk)
    LibrettoTheme(dark = dark) {
        androidx.compose.runtime.CompositionLocalProvider(
            LocalCovers provides container.covers,
            LocalWifiOnly provides settings.wifiOnly.collectAsStateWithLifecycle().value,
            LocalCharacters provides characters,
        ) {
        CompanionHost(companion, onOpenReader = { open(if (playerReadsAlong) Screen.Reader else Screen.Transcript) }) {
        MakeTranscriptHost(make)
        bookmarks?.let { request ->
            val book = container.books.book.collectAsStateWithLifecycle().value as? BookState.Ready
            val rules = container.books.rulesBook.collectAsStateWithLifecycle().value
            if (book == null || rules == null || book.book.librivoxId != request.id || rules.recording != request.id) {
                LaunchedEffect(request) { bookmarks = null }
            } else {
                BookmarksSheet(book.book, rules, request.target,
                    onRead = { reader.browseSentence(it); open(Screen.Reader) },
                    onPlay = { place ->
                        ask {
                            undo = AudioReturn.capture(container, place.recording)
                            container.player.jumpTo(place.file, place.ms, play = true)
                            open(Screen.Player)
                        }
                    },
                    onAsk = { id ->
                        book.installed?.pack?.text?.included?.sentenceText(id)?.let { companion.askBookmark(id, it) }
                    },
                    onClose = { bookmarks = null },
                )
            }
        }
        AnimatedContent(targetState = stack.current, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "screen") { screen ->
            when (screen) {
                Screen.Characters -> {
                    val book = container.books.book.collectAsStateWithLifecycle().value as? BookState.Ready
                    CharactersScreen(book?.book?.title, ::back)
                }
                Screen.Settings -> io.github.andrepaim.libretto.ui.settings.SettingsScreen(
                    container, ::back,
                    onManage = {
                        myBooks.select(io.github.andrepaim.libretto.ui.mybooks.MyBooksTab.DOWNLOADED)
                        myBooks.setFilter(null)
                        open(Screen.MyBooks)
                    },
                )
                Screen.Home -> HomeScreen(
                    onSettings = { open(Screen.Settings) },
                    state = homeState,
                    onOpenBook = ::openBook,
                    onResume = { home.resume(); open(Screen.Player) },
                    onRead = { open(Screen.Reader) },
                    onOpenPlayer = { open(Screen.Player) },
                    onTogglePlay = home::togglePlay,
                    onDismissTrouble = home::dismissTrouble,
                    onPause = home::pause,
                    library = HomeLibrary(
                        shelves = shelvesState.shelves,
                        newIds = newIds,
                        continuing = shelvesState.continuing,
                        onContinue = {
                            openWork(it.work.id)
                            work.select(it.recording.id)
                        },
                        myBooks = {
                            myBooks.select(io.github.andrepaim.libretto.ui.mybooks.MyBooksTab.IN_PROGRESS)
                            myBooks.setFilter(null)
                            tab(Screen.MyBooks)
                        },
                        sync = packs?.sync?.collectAsStateWithLifecycle()?.value,
                        lastSync = packs?.lastSync?.collectAsStateWithLifecycle()?.value ?: 0L,
                        refresh = { packs?.refresh(settings, manual = true) },
                        explore = { search.show(io.github.andrepaim.libretto.library.SearchQuery(everything = true)); tab(Screen.Search) },
                        onOpenWork = { openWork(it.id) },
                        onSeeAll = { search.show(it.seeAll); tab(Screen.Search) },
                        bottomBar = bottomBar,
                    ),
                    list = homeList,
                    transcripts = transcripts,
                )
                Screen.Search -> SearchScreen(
                    state = search.state.collectAsStateWithLifecycle().value,
                    actions = search.actions,
                    newIds = newIds,
                    onOpenWork = { openWork(it.id) },
                    list = searchList,
                    bottomBar = bottomBar,
                )
                Screen.MyBooks -> MyBooksScreen(
                    state = myBooks.state.collectAsStateWithLifecycle().value,
                    onTab = myBooks::select,
                    onFilter = myBooks::setFilter,
                    onOpen = { openWork(it.entry.work.id) },
                    onAction = myBooks::act,
                    list = myBooksList,
                    miniPlayer = miniPlayer,
                    bottomBar = bottomBar,
                    transcripts = transcripts,
                    speech = SpeechStorage(
                        container.speech.models.collectAsStateWithLifecycle().value,
                        container.speech.transcriptBytes.collectAsStateWithLifecycle().value,
                        container.speech::delete,
                        container.speech::refresh,
                    ),
                )
                Screen.Work -> WorkScreen(
                    state = work.state.collectAsStateWithLifecycle().value,
                    packs = packs,
                    recordings = container.recordings,
                    actions = WorkActions(
                        onChapter = { recording, summary, file, ms ->
                            work.select(recording.id)
                            undo = AudioReturn.capture(container, recording.id)
                            container.library.open(recording, summary, StartAt.Part(file + 1, ms), play = true)
                            open(Screen.Player)
                        },
                        onSeen = settings::markSeen,
                        onComplete = { id ->
                            work.select(id)
                            container.downloadPack(id, complete = true)
                        },
                        onDownloadPack = { id ->
                            work.select(id)
                            container.downloadPack(id)
                        },
                        onBack = ::back,
                        onSearch = { tab(Screen.Search) },
                        onSelect = work::select,
                        onPrimary = { if (work.primary()) open(Screen.Player) },
                        onRead = { if (work.read()) open(Screen.Reader) },
                        onAction = work::act,
                        onChoose = {
                            work.choose(it)
                            open(Screen.Player)
                        },
                        onDismissChooser = work::dismissChooser,
                    ),
                    labelsInCatalog = labelsInCatalog(search.state.collectAsStateWithLifecycle().value.choices),
                    transcripts = transcripts,
                )
                Screen.Player -> {
                    val canSwitch = switcher.canSwitch.collectAsStateWithLifecycle().value
                    val state = player.state.collectAsStateWithLifecycle().value.let { if (it is PlayerUiState.Ready) it.copy(canSwitch = canSwitch, listed = shelvesState.opened?.takeIf { e -> e.recording.id == it.book.librivoxId }?.listed != false) else it }
                    val readsAlong = (state as? PlayerUiState.Ready)?.readsAlong != false
                    val ready = state as? PlayerUiState.Ready
                    // A recording without read-along: its transcript, made on the phone.
                    val transcript = if (ready == null || readsAlong) null else PlayerTranscript(
                        status = transcripts.statusOf(ready.book.librivoxId),
                        onOpen = { open(Screen.Transcript) },
                        onAction = { a -> make.act(ready.book.librivoxId, a, TranscriptStatus.audioReady(ready.download)) },
                        onCompanion = { companion.open(Origin.PLAYER) },
                        canMakeAgain = TranscriptStatus.canMakeAgain(shelvesState.opened?.takeIf { e -> e.recording.id == ready.book.librivoxId }),
                    )
                    PlayerScreen(
                        state = state,
                        onBack = ::back,
                        onTogglePlay = player::togglePlay,
                        onBack15 = player::back15,
                        onForward30 = player::forward30,
                        onSeek = player::seekToFraction,
                        onReadAlong = { open(Screen.Reader) }.takeIf { readsAlong },
                        actions = player.actions.copy(
                            onBeforeJump = { undo = ready?.let { AudioReturn.capture(container, it.book.librivoxId) } },
                            onBookmarks = { showBookmarks() },
                            onCharacters = if (ready?.readsAlong == true || transcript?.status?.hasText == true) {
                                { open(Screen.Characters) }
                            } else null,
                            onSearch = if (ready?.readsAlong == true) {
                                { reader.openSearch(); open(Screen.Reader) }
                            } else null,
                        ),
                        undo = {
                            undo?.takeIf { it.place.recording == ready?.book?.librivoxId }?.let { previous ->
                                ReturnBar(previous, { undo = null; previous.restore(container) }, { undo = null })
                            }
                        },
                        onCompanion = { companion.open(Origin.PLAYER) }.takeIf { readsAlong },
                        onSwitch = switcher::openSwitch,
                        transcript = transcript,
                    )
                    switcher.switch.collectAsStateWithLifecycle().value?.let {
                        SwitchRecordingSheet(it, switcher::switchTo, switcher::choose, switcher::closeSwitch)
                    }
                }
                Screen.Reader -> ReaderScreen(
                    state = reader.state.collectAsStateWithLifecycle().value,
                    lit = reader.lit.collectAsStateWithLifecycle(),
                    actions = reader,
                    onBack = ::back,
                    settings = container.settings,
                    onCharacters = { open(Screen.Characters) },
                    onOpenPlayer = { open(Screen.Player) },
                    onOpenBook = ::openBook,
                    companion = ReaderCompanion.of(companion),
                    onBookmarks = { showBookmarks(reader.visibleSentence(), fromReader = true) },
                    onBookmarkSentence = { showBookmarks(it, fromReader = true) },
                )
                Screen.Transcript -> TranscriptScreen(
                    state = transcriptPage.state.collectAsStateWithLifecycle().value,
                    lit = transcriptPage.lit.collectAsStateWithLifecycle(),
                    vm = transcriptPage,
                    onBack = ::back,
                    settings = container.settings,
                    onCharacters = { open(Screen.Characters) },
                    onOpenPlayer = { open(Screen.Player) },
                    onOpenBook = ::openBook,
                    companion = TranscriptCompanion(
                        open = { companion.open(Origin.READER) },
                        whoIs = companion::whoIsInPhrase,
                        explain = companion::explainPhrase,
                    ),
                )
            }
        }
        }
        }
    }
}

/** The labels the ⓘ sheet explains: those the catalog uses (none says "Transcript" while no recording has one). */
private fun labelsInCatalog(choices: io.github.andrepaim.libretto.library.FilterChoices): List<Label> = buildList {
    if (choices.readAlong) add(Label.READ_ALONG_READY)
    if (choices.texts) add(Label.TEXT_AVAILABLE)
    if (choices.transcripts) add(Label.TRANSCRIPT)
    add(Label.AUDIO_ONLY)
}
