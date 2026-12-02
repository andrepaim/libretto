package io.github.andrepaim.libretto

import android.content.Context
import android.util.Log
import io.github.andrepaim.libretto.data.AssetPackFiles
import io.github.andrepaim.libretto.data.BookRepository
import io.github.andrepaim.libretto.data.BookState
import io.github.andrepaim.libretto.data.BundledBookRepository
import io.github.andrepaim.libretto.data.Downloads
import io.github.andrepaim.libretto.data.FilePositionStore
import io.github.andrepaim.libretto.data.PackFiles
import io.github.andrepaim.libretto.data.Player
import io.github.andrepaim.libretto.data.PositionStore
import io.github.andrepaim.libretto.data.SavePoints
import io.github.andrepaim.libretto.data.SavingPlayer
import io.github.andrepaim.libretto.fake.FakePlayer
import io.github.andrepaim.libretto.fake.InMemoryPositionStore
import io.github.andrepaim.libretto.fake.SimulatedDownloads
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import libretto.core.PositionRules
import java.io.File

/**
 * What the screens are fed by. One per process, made by [LibrettoApplication]; a test may set
 * its own before the activity starts. The real download and player replace the fakes here and
 * nowhere else.
 */
interface AppContainer {
    val books: BookRepository
    /** The player the screens use; its pause, seeks and part changes are save points (P4). */
    val player: Player
    val positions: PositionStore
    /** Every save point of P4 in one place; the activity calls it when the app goes to the background. */
    val savePoints: SavePoints
}

class DefaultAppContainer(
    packFiles: PackFiles,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    override val positions: PositionStore = InMemoryPositionStore(),
    player: Player = FakePlayer(),
    downloads: Downloads = SimulatedDownloads(scope),
    io: CoroutineDispatcher = Dispatchers.IO,
    clock: () -> Long = System::currentTimeMillis,
) : AppContainer {
    override val books: BundledBookRepository = BundledBookRepository(packFiles, downloads, scope, io)
    private val saving = SavingPlayer(player, positions, books, scope, clock)
    override val player: Player = saving
    override val savePoints: SavePoints = saving

    init {
        // Once the book and the stored place are known (P16): nothing plays; the text place follows
        // the audio place if its file is linked; the player waits, paused, at the audio place.
        scope.launch {
            val book = books.book.filterIsInstance<BookState.Ready>().first().book
            positions.loaded.first { it }
            val rules = books.rulesBook.filterNotNull().first()
            var place = positions.position.value
            if (place != null) {
                val reopened = PositionRules.reopen(place, rules).position
                if (reopened != place) positions.save(reopened)
                place = reopened
            }
            val start = place?.audio?.takeIf { it.recording == book.librivoxId && it.file in book.files.indices }
            player.load(book.files, start)
        }
    }

    companion object {
        const val POSITION_FILE = "position.json"

        fun forApp(context: Context): DefaultAppContainer {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            val positions = FilePositionStore(File(context.filesDir, POSITION_FILE), Dispatchers.IO, scope, report = { Log.w("Libretto", it) })
            return DefaultAppContainer(AssetPackFiles(context.assets), scope, positions)
        }
    }
}
