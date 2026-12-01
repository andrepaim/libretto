package io.github.andrepaim.libretto

import android.content.Context
import io.github.andrepaim.libretto.data.AssetPackFiles
import io.github.andrepaim.libretto.data.BookRepository
import io.github.andrepaim.libretto.data.BookState
import io.github.andrepaim.libretto.data.BundledBookRepository
import io.github.andrepaim.libretto.data.PackFiles
import io.github.andrepaim.libretto.data.Player
import io.github.andrepaim.libretto.data.PositionStore
import io.github.andrepaim.libretto.fake.FakePlayer
import io.github.andrepaim.libretto.fake.InMemoryPositionStore
import io.github.andrepaim.libretto.fake.SimulatedDownloads
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * What the screens are fed by. One per process, made by [LibrettoApplication]; a test may set
 * its own before the activity starts. The next step replaces the fakes here and nowhere else.
 */
interface AppContainer {
    val books: BookRepository
    val player: Player
    val positions: PositionStore
}

class DefaultAppContainer(
    packFiles: PackFiles,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    override val positions: PositionStore = InMemoryPositionStore(),
    override val player: Player = FakePlayer(),
    downloads: SimulatedDownloads = SimulatedDownloads(scope),
    io: CoroutineDispatcher = Dispatchers.IO,
) : AppContainer {
    override val books: BookRepository = BundledBookRepository(packFiles, downloads, scope, io)

    init {
        // Once the book is known, the player gets its files, at the stored place if there is one.
        scope.launch {
            val book = books.book.filterIsInstance<BookState.Ready>().first().book
            player.load(book.files, positions.position.value?.audio)
        }
    }

    companion object {
        fun forApp(context: Context) = DefaultAppContainer(AssetPackFiles(context.assets))
    }
}
