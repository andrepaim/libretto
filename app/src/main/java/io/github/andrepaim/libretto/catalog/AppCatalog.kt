package io.github.andrepaim.libretto.catalog

import android.content.res.AssetManager
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import libretto.core.catalog.Catalog
import libretto.core.catalog.CatalogKeeper
import libretto.core.catalog.TakeInResult
import java.io.FileNotFoundException
import java.io.InputStream

/** The catalogs that come inside the app (gradle/build-logic, `bundleCatalog`). */
interface BundledCatalogs {
    /** The bundled catalog [name], or null when this build has none of that name. */
    fun open(name: String): InputStream?

    companion object {
        /** The small catalog of the prepared recordings. */
        const val PREPARED = "prepared.json"

        /** The catalog of every recording, for alpha 3, until a catalog is published. */
        const val ALL = "all.json"
    }
}

/** The app's assets, `catalog/<name>`. */
class AssetCatalogs(private val assets: AssetManager) : BundledCatalogs {
    override fun open(name: String): InputStream? = try {
        assets.open("catalog/$name")
    } catch (e: FileNotFoundException) {
        null
    }
}

sealed class CatalogStatus {
    object Starting : CatalogStatus()

    /** A catalog is being taken in in the background; the one in [AppCatalog.catalog] stays in use. */
    object TakingIn : CatalogStatus()

    object Ready : CatalogStatus()

    /** The last take-in or refresh failed; the catalog in use did not change. */
    data class Failed(val message: String) : CatalogStatus()
}

/**
 * The catalog the screens search: the one kept in [keeper], published in [catalog] as soon as it is
 * open, and replaced there in one step when a newer one has been taken in.
 *
 * [start] opens the kept catalog; on the first launch it first takes in the small bundled catalog
 * (a few kilobytes, so books show at once), then, in the background on [background] at the lowest
 * thread priority, the bundled catalog of every recording, if the build has one and it is not
 * already in use (only its first bytes are read to tell). Nothing here runs on the main thread.
 */
class AppCatalog(
    private val keeper: CatalogKeeper,
    private val bundled: BundledCatalogs,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val background: CoroutineDispatcher = Dispatchers.IO,
) {
    private val current = MutableStateFlow<Catalog?>(null)
    private val state = MutableStateFlow<CatalogStatus>(CatalogStatus.Starting)

    val catalog: StateFlow<Catalog?> = current.asStateFlow()
    val status: StateFlow<CatalogStatus> = state.asStateFlow()

    private fun has(name: String) = bundled.open(name)?.use { true } == true

    fun start(): Job = scope.launch(io) {
        var opened = keeper.open()
        if (opened == null && has(BundledCatalogs.PREPARED)) {
            val r = keeper.takeIn { bundled.open(BundledCatalogs.PREPARED)!! }
            if (r is TakeInResult.Taken) opened = r.catalog
        }
        current.value = opened
        val all = bundled.open(BundledCatalogs.ALL)
        if (all == null) {
            state.value = CatalogStatus.Ready
            return@launch
        }
        // The first open is the keeper's peek at the header; it is read whole only when it is needed.
        var first: InputStream? = all
        state.value = CatalogStatus.TakingIn
        val r = withContext(background) {
            lowPriority {
                keeper.takeIn { first?.also { first = null } ?: bundled.open(BundledCatalogs.ALL)!! }
            }
        }
        first?.close()
        state.value = settle(r)
    }

    /** Downloads, verifies and switches to the catalog at [url]; a failed refresh changes nothing. Nothing calls it yet. */
    suspend fun refresh(refresher: CatalogRefresher, url: String): RefreshResult {
        state.value = CatalogStatus.TakingIn
        val r = withContext(background) { lowPriority { refresher.refreshTaking(url) } }
        state.value = settle(r)
        return RefreshResult.of(r)
    }

    private fun settle(r: TakeInResult): CatalogStatus = when (r) {
        is TakeInResult.Taken -> { current.value = r.catalog; CatalogStatus.Ready }
        is TakeInResult.Unchanged -> CatalogStatus.Ready
        is TakeInResult.Refused -> CatalogStatus.Failed("The catalog was refused: ${r.problems.take(3).joinToString { it.message }}")
        is TakeInResult.Failed -> CatalogStatus.Failed(r.message)
    }

    private inline fun <T> lowPriority(block: () -> T): T {
        val thread = Thread.currentThread()
        val before = thread.priority
        thread.priority = Thread.MIN_PRIORITY
        try {
            return block()
        } finally {
            thread.priority = before
        }
    }
}
