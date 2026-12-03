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

        /** The catalog of every recording as JSON: what a build without core's store tool carries. */
        const val ALL = "all.json"

        /**
         * The catalog of every recording as the phone's own store, made by the build on the desktop
         * (docs/formats.md section 16, "Made beforehand"), and its manifest. Alpha 3 carries these
         * until a catalog is published; taking them in is a verified copy of one file.
         */
        const val STORE = "all.lbcat"
        const val STORE_MANIFEST = "all.lbcat.json"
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
 * (a few kilobytes, so books show at once), then, in the background on [background], the bundled
 * catalog of every recording, if the build has one and it is not already in use (the same content,
 * not only the same copy: a catalog rebuilt with a correction replaces the kept one): the store the
 * build made, copied and verified (only its manifest is read to tell), or else the JSON, read and
 * indexed at the lowest thread priority (it is hashed, not parsed, to tell). Nothing here runs on the
 * main thread. The end of each take-in is told to [report] in one line, with how long it took and
 * the catalog then in use (the app writes it to the log, where a first launch can be timed).
 */
class AppCatalog(
    private val keeper: CatalogKeeper,
    private val bundled: BundledCatalogs,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val background: CoroutineDispatcher = Dispatchers.IO,
    private val report: (String) -> Unit = {},
) {
    private val current = MutableStateFlow<Catalog?>(null)
    private val state = MutableStateFlow<CatalogStatus>(CatalogStatus.Starting)

    val catalog: StateFlow<Catalog?> = current.asStateFlow()
    val status: StateFlow<CatalogStatus> = state.asStateFlow()

    private fun has(name: String) = bundled.open(name)?.use { true } == true

    fun start(): Job = scope.launch(io) {
        var opened = keeper.open()
        if (opened == null && has(BundledCatalogs.PREPARED)) {
            val t = System.nanoTime()
            val r = keeper.takeIn { bundled.open(BundledCatalogs.PREPARED)!! }
            if (r is TakeInResult.Taken) opened = r.catalog
            tell("the small catalog", r, t, opened)
        }
        current.value = opened
        if (has(BundledCatalogs.STORE_MANIFEST)) {
            state.value = CatalogStatus.TakingIn
            // A copy, checked: seconds, and mostly waiting on the disk, so at the normal priority.
            val t = System.nanoTime()
            val r = withContext(background) {
                keeper.takeInStore(
                    { bundled.open(BundledCatalogs.STORE_MANIFEST) ?: throw FileNotFoundException(BundledCatalogs.STORE_MANIFEST) },
                    { bundled.open(BundledCatalogs.STORE) ?: throw FileNotFoundException(BundledCatalogs.STORE) },
                )
            }
            state.value = settle(r)
            tell("the store", r, t, current.value)
            return@launch
        }
        val all = bundled.open(BundledCatalogs.ALL)
        if (all == null) {
            state.value = CatalogStatus.Ready
            return@launch
        }
        // The first open is the keeper's peek at the header; it is read whole only when it is needed.
        var first: InputStream? = all
        state.value = CatalogStatus.TakingIn
        val t = System.nanoTime()
        val r = withContext(background) {
            lowPriority {
                keeper.takeIn { first?.also { first = null } ?: bundled.open(BundledCatalogs.ALL)!! }
            }
        }
        first?.close()
        state.value = settle(r)
        tell("the JSON catalog", r, t, current.value)
    }

    /** One line for the log: which take-in ended, how, after how long, and the catalog in use. */
    private fun tell(what: String, r: TakeInResult, started: Long, inUse: Catalog?) {
        val how = when (r) {
            is TakeInResult.Taken -> "taken in"
            is TakeInResult.Unchanged -> "unchanged (${r.reason})"
            is TakeInResult.Refused -> "refused (${r.problems.take(3).joinToString { it.message }})"
            is TakeInResult.Failed -> "failed (${r.message})"
        }
        val ms = (System.nanoTime() - started) / 1_000_000
        val use = inUse?.header?.let { "${it.selection.value} of ${it.catalogDate}, ${it.recordings} recordings" } ?: "none"
        report("Catalog: $what $how in $ms ms; in use: $use")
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
