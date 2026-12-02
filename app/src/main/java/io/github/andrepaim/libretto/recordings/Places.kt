package io.github.andrepaim.libretto.recordings

import io.github.andrepaim.libretto.data.FilePositionStore
import io.github.andrepaim.libretto.data.PositionStore
import io.github.andrepaim.libretto.download.AudioStore
import io.github.andrepaim.libretto.fake.InMemoryPositionStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * The stored place of each recording, by LibriVox id: one core `Position` per recording (not per
 * work: the catalog's grouping of works can change between rebuilds, a LibriVox id cannot). Each
 * store is made on first use and kept for the process.
 */
fun interface PositionStores {
    fun of(recording: String): PositionStore
}

/** In memory; [initial] are the places to start with. For the tests and the stand-in container. */
class InMemoryPositionStores(initial: Map<String, PositionStore> = emptyMap()) : PositionStores {
    private val stores = ConcurrentHashMap(initial)
    override fun of(recording: String): PositionStore = stores.getOrPut(recording) { InMemoryPositionStore() }
}

/**
 * `dir/<librivox id>.json`, each a [FilePositionStore]: read once when first asked for, written
 * atomically, a damaged one set aside as `<id>.json.refused`.
 */
class FilePositionStores(
    private val dir: File,
    private val io: CoroutineDispatcher,
    private val scope: CoroutineScope,
    private val report: (String) -> Unit,
) : PositionStores {
    private val stores = ConcurrentHashMap<String, PositionStore>()

    override fun of(recording: String): PositionStore =
        stores.getOrPut(recording) { FilePositionStore(fileOf(dir, recording), io, scope, report) }

    companion object {
        fun fileOf(dir: File, recording: String) = File(dir, AudioStore.safe(recording) + ".json")
    }
}
