package io.github.andrepaim.libretto.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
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
import io.github.andrepaim.libretto.ui.book.BookScreen
import io.github.andrepaim.libretto.ui.book.BookUiState
import io.github.andrepaim.libretto.ui.book.PrimaryAction
import io.github.andrepaim.libretto.ui.book.BookViewModel
import io.github.andrepaim.libretto.ui.companion.CompanionHost
import io.github.andrepaim.libretto.ui.companion.CompanionViewModel
import io.github.andrepaim.libretto.ui.companion.Origin
import io.github.andrepaim.libretto.ui.companion.ReaderCompanion
import io.github.andrepaim.libretto.ui.home.HomeScreen
import io.github.andrepaim.libretto.ui.home.HomeViewModel
import io.github.andrepaim.libretto.ui.nav.BackStack
import io.github.andrepaim.libretto.ui.nav.Screen
import io.github.andrepaim.libretto.ui.player.PlayerScreen
import io.github.andrepaim.libretto.ui.player.PlayerViewModel
import io.github.andrepaim.libretto.ui.reader.ReaderScreen
import io.github.andrepaim.libretto.ui.reader.ReaderViewModel
import io.github.andrepaim.libretto.ui.theme.LibrettoTheme

/** The four screens and the way between them. The back stack survives rotation and process death. */
@Composable
fun LibrettoApp(container: AppContainer) {
    val factory = viewModelFactory {
        initializer { HomeViewModel(container.books, container.player, container.positions) }
        initializer { BookViewModel(container.books, container.player, container.positions) }
        initializer { PlayerViewModel(container.books, container.player, container.positions) }
        initializer { ReaderViewModel(container.books, container.player, container.positions, followVoice = container.settings.followVoice) }
        // The companion is asked for only when the person first opens it.
        initializer { CompanionViewModel({ container.companion }) }
    }
    val home: HomeViewModel = viewModel(factory = factory)
    val book: BookViewModel = viewModel(factory = factory)
    val player: PlayerViewModel = viewModel(factory = factory)
    val reader: ReaderViewModel = viewModel(factory = factory)
    val companion: CompanionViewModel = viewModel(factory = factory)

    var saved by rememberSaveable { mutableStateOf(BackStack().save()) }
    val stack = BackStack.restore(saved)
    fun open(screen: Screen) {
        saved = BackStack.restore(saved).also { it.open(screen) }.save()
    }
    fun back() {
        saved = BackStack.restore(saved).also { it.back() }.save()
    }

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

    LibrettoTheme(dark = dark) {
        CompanionHost(companion, onOpenReader = { open(Screen.Reader) }) {
        AnimatedContent(targetState = stack.current, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "screen") { screen ->
            when (screen) {
                Screen.Home -> HomeScreen(
                    state = home.state.collectAsStateWithLifecycle().value,
                    onOpenBook = { open(Screen.Book) },
                    onResume = { home.resume(); open(Screen.Player) },
                    onRead = { open(Screen.Reader) },
                    onOpenPlayer = { open(Screen.Player) },
                    onTogglePlay = home::togglePlay,
                    onDismissTrouble = home::dismissTrouble,
                    onPause = home::pause,
                )
                Screen.Book -> BookScreen(
                    state = book.state.collectAsStateWithLifecycle().value,
                    onBack = ::back,
                    onPrimary = {
                        // Play and Resume open the player; Download stays on the book page.
                        val opensPlayer = (book.state.value as? BookUiState.Ready)?.primary != PrimaryAction.DOWNLOAD
                        book.primary()
                        if (opensPlayer) open(Screen.Player)
                    },
                    onRead = { open(Screen.Reader) },
                    onAction = book::act,
                )
                Screen.Player -> PlayerScreen(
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
