package io.github.andrepaim.libretto.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import io.github.andrepaim.libretto.ui.book.BookScreen
import io.github.andrepaim.libretto.ui.book.BookUiState
import io.github.andrepaim.libretto.ui.book.PrimaryAction
import io.github.andrepaim.libretto.ui.book.BookViewModel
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
import io.github.andrepaim.libretto.ui.player.LibraryPlayerViewModel
import io.github.andrepaim.libretto.ui.player.PlayerScreen
import io.github.andrepaim.libretto.ui.player.PlayerViewModel
import io.github.andrepaim.libretto.ui.player.SwitchRecordingSheet
import io.github.andrepaim.libretto.ui.reader.ReaderScreen
import io.github.andrepaim.libretto.ui.reader.ReaderViewModel
import io.github.andrepaim.libretto.ui.search.SearchScreen
import io.github.andrepaim.libretto.ui.search.SearchViewModel
import io.github.andrepaim.libretto.ui.shelves.HomeLibrary
import io.github.andrepaim.libretto.ui.shelves.OpenedMiniPlayer
import io.github.andrepaim.libretto.ui.shelves.ShelvesViewModel
import io.github.andrepaim.libretto.ui.theme.LibrettoTheme
import io.github.andrepaim.libretto.ui.work.WorkActions
import io.github.andrepaim.libretto.ui.work.WorkScreen
import io.github.andrepaim.libretto.ui.work.WorkViewModel

/**
 * The screens and the way between them: Home, Search and My books under the bottom bar; the work
 * page, the build's book page, the player and the reader over them. The back stack, the work
 * shown and the lists' places survive rotation and process death.
 *
 * Two things play: the build's own book through the app's player, and a made-up recording of the
 * library through its stand-in ([io.github.andrepaim.libretto.library.Library.standIn]) until the
 * library is joined. [libraryInFront] says which one Home, My books and the player show: the one
 * opened last. Starting one pauses the other.
 */
@Composable
fun LibrettoApp(container: AppContainer) {
    val factory = viewModelFactory {
        initializer { HomeViewModel(container.books, container.player, container.positions) }
        initializer { BookViewModel(container.books, container.player, container.positions) }
        initializer { PlayerViewModel(container.books, container.player, container.positions) }
        initializer { ReaderViewModel(container.books, container.player, container.positions, followVoice = container.settings.followVoice) }
        // The companion is asked for only when the person first opens it.
        initializer { CompanionViewModel({ container.companion }) }
        initializer { SearchViewModel(container.catalog) }
        initializer { WorkViewModel(container.catalog, container.library) }
        initializer { MyBooksViewModel(container.library) }
        initializer { ShelvesViewModel(container.catalog, container.library) }
        initializer { LibraryPlayerViewModel(container.catalog, container.library) }
    }
    val home: HomeViewModel = viewModel(factory = factory)
    val book: BookViewModel = viewModel(factory = factory)
    val player: PlayerViewModel = viewModel(factory = factory)
    val reader: ReaderViewModel = viewModel(factory = factory)
    val companion: CompanionViewModel = viewModel(factory = factory)
    val search: SearchViewModel = viewModel(factory = factory)
    val work: WorkViewModel = viewModel(factory = factory)
    val myBooks: MyBooksViewModel = viewModel(factory = factory)
    val shelves: ShelvesViewModel = viewModel(factory = factory)
    val libraryPlayer: LibraryPlayerViewModel = viewModel(factory = factory)

    var saved by rememberSaveable { mutableStateOf(BackStack().save()) }
    var workId by rememberSaveable { mutableStateOf<String?>(null) }
    var libraryInFront by rememberSaveable { mutableStateOf(false) }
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

    // Which of the two players is in front; starting one pauses the other.
    fun bookInFront() {
        libraryInFront = false
        container.library.standIn?.pause()
    }
    fun libraryNowInFront() {
        libraryInFront = true
        if (container.player.state.value.isPlaying) container.player.pause()
    }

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

    val shelvesState = shelves.state.collectAsStateWithLifecycle().value
    val opened = shelvesState.opened?.takeIf { libraryInFront }
    val homeState = home.state.collectAsStateWithLifecycle().value
    val bottomBar = @Composable { NavBar(stack.tab, ::tab) }
    val miniPlayer = @Composable {
        val bookMini = (homeState as? HomeUiState.Ready)?.mini
        when {
            opened != null -> OpenedMiniPlayer(opened, { open(Screen.Player) }, shelves::togglePlay)
            bookMini != null -> MiniPlayerBar((homeState as HomeUiState.Ready).book, bookMini, { bookInFront(); open(Screen.Player) }, { bookInFront(); home.togglePlay() }, navigationBars = false)
        }
    }

    LibrettoTheme(dark = dark) {
        CompanionHost(companion, onOpenReader = { open(Screen.Reader) }) {
        AnimatedContent(targetState = stack.current, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "screen") { screen ->
            when (screen) {
                Screen.Home -> HomeScreen(
                    state = homeState,
                    onOpenBook = { open(Screen.Book) },
                    onResume = { bookInFront(); home.resume(); open(Screen.Player) },
                    onRead = { open(Screen.Reader) },
                    onOpenPlayer = { bookInFront(); open(Screen.Player) },
                    onTogglePlay = { bookInFront(); home.togglePlay() },
                    onDismissTrouble = home::dismissTrouble,
                    onPause = home::pause,
                    library = HomeLibrary(
                        shelves = shelvesState.shelves,
                        opened = opened,
                        onOpenWork = { openWork(it.id) },
                        onSeeAll = { search.show(it.seeAll); tab(Screen.Search) },
                        onResumeOpened = {
                            libraryNowInFront()
                            if (opened?.isPlaying != true) shelves.togglePlay()
                            open(Screen.Player)
                        },
                        onPauseOpened = { container.library.standIn?.pause() },
                        onOpenPlayer = { open(Screen.Player) },
                        onToggleOpened = shelves::togglePlay,
                        onOpenOpenedWork = { opened?.let { openWork(it.entry.work.id) } },
                        bottomBar = bottomBar,
                    ),
                    list = homeList,
                )
                Screen.Search -> SearchScreen(
                    state = search.state.collectAsStateWithLifecycle().value,
                    actions = search.actions,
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
                )
                Screen.Work -> WorkScreen(
                    state = work.state.collectAsStateWithLifecycle().value,
                    actions = WorkActions(
                        onBack = ::back,
                        onSearch = { tab(Screen.Search) },
                        onSelect = work::select,
                        onPrimary = {
                            if (work.primary()) {
                                libraryNowInFront()
                                open(Screen.Player)
                            }
                        },
                        onAction = work::act,
                        onChoose = {
                            work.choose(it)
                            libraryNowInFront()
                            open(Screen.Player)
                        },
                        onDismissChooser = work::dismissChooser,
                    ),
                    labelsInCatalog = labelsInCatalog(search.state.collectAsStateWithLifecycle().value.choices),
                )
                Screen.Book -> BookScreen(
                    state = book.state.collectAsStateWithLifecycle().value,
                    onBack = ::back,
                    onPrimary = {
                        // Play and Resume open the player; Download stays on the book page.
                        val opensPlayer = (book.state.value as? BookUiState.Ready)?.primary != PrimaryAction.DOWNLOAD
                        if (opensPlayer) bookInFront()
                        book.primary()
                        if (opensPlayer) open(Screen.Player)
                    },
                    onRead = { open(Screen.Reader) },
                    onAction = book::act,
                )
                Screen.Player -> {
                    val libraryState = libraryPlayer.state.collectAsStateWithLifecycle().value
                    if (libraryInFront && libraryState != null) {
                        PlayerScreen(
                            state = libraryState,
                            onBack = ::back,
                            onTogglePlay = { libraryNowInFront(); libraryPlayer.togglePlay() },
                            onBack15 = { libraryPlayer.back15() },
                            onForward30 = { libraryPlayer.forward30() },
                            onSeek = { libraryPlayer.seekToFraction(it) },
                            // A made-up recording has no text in this build.
                            onReadAlong = null,
                            actions = libraryPlayer.actions,
                            onSwitch = libraryPlayer::openSwitch,
                        )
                        libraryPlayer.switch.collectAsStateWithLifecycle().value?.let {
                            SwitchRecordingSheet(it, libraryPlayer::switchTo, libraryPlayer::choose, libraryPlayer::closeSwitch)
                        }
                    } else {
                        PlayerScreen(
                            state = player.state.collectAsStateWithLifecycle().value,
                            onBack = ::back,
                            onTogglePlay = player::togglePlay,
                            onBack15 = player::back15,
                            onForward30 = player::forward30,
                            onSeek = player::seekToFraction,
                            onReadAlong = { open(Screen.Reader) },
                            actions = player.actions,
                            onCompanion = { companion.open(Origin.PLAYER) },
                        )
                    }
                }
                Screen.Reader -> ReaderScreen(
                    state = reader.state.collectAsStateWithLifecycle().value,
                    lit = reader.lit.collectAsStateWithLifecycle(),
                    actions = reader,
                    onBack = ::back,
                    settings = container.settings,
                    onOpenPlayer = { open(Screen.Player) },
                    onOpenBook = { open(Screen.Book) },
                    companion = ReaderCompanion.of(companion),
                )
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
