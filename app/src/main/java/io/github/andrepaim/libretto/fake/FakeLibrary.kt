package io.github.andrepaim.libretto.fake

import io.github.andrepaim.libretto.library.AudioOnPhone
import io.github.andrepaim.libretto.library.AudioProblem
import io.github.andrepaim.libretto.library.Library
import io.github.andrepaim.libretto.library.ListeningPlace
import io.github.andrepaim.libretto.library.RecordingSummary
import io.github.andrepaim.libretto.library.ShelfEntry
import io.github.andrepaim.libretto.library.StartAt
import io.github.andrepaim.libretto.library.Storage
import io.github.andrepaim.libretto.library.WorkSummary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * A made-up shelf over [FakeCatalog]'s recordings, for the tests of the screens: downloads that
 * write nothing and take [stepMs] a part, the total they would take on the phone, and an opened
 * recording that nothing plays. With [seeded], it starts with a recording in each
 * state My books shows (downloaded and in progress, part downloaded, streaming, finished, with two
 * places, audio only, a failed download).
 */
class FakeLibrary(
    private val scope: CoroutineScope,
    seeded: Boolean = false,
    private val stepMs: Long = 1_500,
    private val clock: () -> Long = System::currentTimeMillis,
) : Library {
    class Script {
        /** The next downloads fail with [problem] after this many parts. */
        var failAfterParts: Int? = null
        var problem: AudioProblem = AudioProblem.CONNECTION
    }

    val script = Script()

    private val entries = MutableStateFlow(if (seeded) seed() else emptyList())
    override val shelf: StateFlow<List<ShelfEntry>> = entries.asStateFlow()

    private val _storage = MutableStateFlow(storageOf(entries.value))
    override val storage: StateFlow<Storage> = _storage.asStateFlow()

    private val _opened = MutableStateFlow<String?>(null)
    override val opened: StateFlow<String?> = _opened.asStateFlow()

    private val downloads = mutableMapOf<String, Job>()

    override fun add(recording: RecordingSummary, work: WorkSummary) {
        if (entry(recording.id) != null) return
        edit { it + ShelfEntry(recording, work, AudioOnPhone.Streams, 0, listening = null) }
    }

    override fun remove(recordingId: String) {
        downloads.remove(recordingId)?.cancel()
        if (_opened.value == recordingId) _opened.value = null
        edit { list -> list.filterNot { it.recording.id == recordingId } }
    }

    override fun download(recordingId: String) {
        if (downloads[recordingId]?.isActive == true) return
        val found = entry(recordingId) ?: known(recordingId)?.let { (r, w) -> add(r, w); entry(recordingId) } ?: return
        if (found.audio == AudioOnPhone.Downloaded) return
        val r = found.recording
        val start = partsDone(found.audio)
        downloads[recordingId] = scope.launch {
            val failAt = script.failAfterParts
            for (done in start until r.partCount) {
                change(recordingId) { it.copy(audio = AudioOnPhone.Downloading(done, r.partCount, bytesOf(r, done), r.sizeBytes), bytesOnPhone = bytesOf(r, done)) }
                if (failAt != null && done >= failAt) {
                    val retryable = script.problem != AudioProblem.GONE && script.problem != AudioProblem.OTHER
                    change(recordingId) { it.copy(audio = AudioOnPhone.Failed(script.problem, retryable, done, r.partCount)) }
                    return@launch
                }
                delay(stepMs)
            }
            change(recordingId) { it.copy(audio = AudioOnPhone.Downloaded, bytesOnPhone = r.sizeBytes) }
        }
    }

    override fun pauseDownload(recordingId: String) {
        downloads.remove(recordingId)?.cancel()
        change(recordingId) { e ->
            val done = partsDone(e.audio)
            val r = e.recording
            if (e.audio is AudioOnPhone.Downloading || e.audio is AudioOnPhone.Waiting) e.copy(audio = AudioOnPhone.Paused(done, r.partCount, bytesOf(r, done), r.sizeBytes), bytesOnPhone = bytesOf(r, done))
            else e
        }
    }

    override fun deleteAudio(recordingId: String) {
        downloads.remove(recordingId)?.cancel()
        change(recordingId) { it.copy(audio = AudioOnPhone.Streams, bytesOnPhone = 0) }
    }

    override fun cancelDownload(recordingId: String) = pauseDownload(recordingId)

    /** The answers given to the mobile-data question, in order. */
    val mobileDataAnswers = mutableListOf<Pair<String, Boolean>>()

    override fun answerMobileData(recordingId: String, allow: Boolean) {
        mobileDataAnswers += recordingId to allow
    }

    /** Opens it, in name only: nothing plays a made-up recording. Its place is where it starts. */
    override fun open(recording: RecordingSummary, work: WorkSummary, start: StartAt, play: Boolean) {
        add(recording, work)
        change(recording.id) { e ->
            val place = when (start) {
                StartAt.Resume -> e.listening ?: ListeningPlace(1, recording.partTitles.firstOrNull(), 0)
                is StartAt.Part -> ListeningPlace(start.part, recording.partTitles.getOrNull(start.part - 1), start.ms)
            }
            e.copy(listening = place, bookPositionMs = bookPosition(recording, place), lastOpenedAt = maxOf(clock(), (entries.value.maxOfOrNull { it.lastOpenedAt } ?: 0) + 1), finished = e.finished && start == StartAt.Resume)
        }
        edit { list -> list.sortedByDescending { it.lastOpenedAt } }
        _opened.value = recording.id
    }

    private fun edit(f: (List<ShelfEntry>) -> List<ShelfEntry>) {
        entries.update(f)
        _storage.value = storageOf(entries.value)
    }

    private fun entry(id: String): ShelfEntry? = entries.value.firstOrNull { it.recording.id == id }

    private fun change(id: String, f: (ShelfEntry) -> ShelfEntry) = edit { list -> list.map { if (it.recording.id == id) f(it) else it } }

    private fun known(id: String): Pair<RecordingSummary, WorkSummary>? =
        FakeCatalog.WORKS.firstNotNullOfOrNull { w -> w.recordings.firstOrNull { it.id == id }?.let { it to w.summary } }

    companion object {
        /** The catalog and the prepared editions, besides the audio. */
        const val BASE_BYTES = 3_400_000L
        const val FREE_BYTES = 12_800_000_000L

        private fun storageOf(list: List<ShelfEntry>) = Storage(list.sumOf { it.bytesOnPhone }, FREE_BYTES, catalogBytes = BASE_BYTES)

        private fun partsDone(audio: AudioOnPhone): Int = when (audio) {
            is AudioOnPhone.Downloading -> audio.partsDone
            is AudioOnPhone.Waiting -> audio.partsDone
            is AudioOnPhone.Paused -> audio.partsDone
            is AudioOnPhone.Failed -> audio.partsDone
            is AudioOnPhone.AskMobileData -> audio.partsDone
            else -> 0
        }

        private fun bytesOf(r: RecordingSummary, parts: Int): Long = r.sizeBytes / r.partCount * parts

        fun bookPosition(r: RecordingSummary, place: ListeningPlace): Long = r.partDurationsMs.take(place.part - 1).sum() + place.ms

        private fun pick(work: String, index: Int): Pair<RecordingSummary, WorkSummary> {
            val w = FakeCatalog.WORKS.first { it.id == "w-$work" }
            return w.recordings[index] to w.summary
        }

        private fun seed(): List<ShelfEntry> {
            fun e(work: String, index: Int, audio: AudioOnPhone, listening: ListeningPlace?, reading: String? = null, finished: Boolean = false, openedAt: Long): ShelfEntry {
                val (r, w) = pick(work, index)
                val bytes = when (audio) {
                    AudioOnPhone.Downloaded -> r.sizeBytes
                    is AudioOnPhone.Paused -> bytesOf(r, audio.partsDone)
                    is AudioOnPhone.Failed -> bytesOf(r, audio.partsDone)
                    else -> 0
                }
                val place = listening?.let { it.copy(partTitle = r.partTitles.getOrNull(it.part - 1)) }
                val position = if (finished) r.durationMs else place?.let { bookPosition(r, it) } ?: 0
                return ShelfEntry(r, w, audio, bytes, place, reading, position, finished, openedAt)
            }
            val alice = pick("alice", 0).first
            val moby = pick("moby-dick", 0).first
            return listOf(
                e("crocodile", 0, AudioOnPhone.Downloaded, ListeningPlace(1, null, 101_000), openedAt = 6),
                e("frankenstein", 0, AudioOnPhone.Streams, ListeningPlace(2, null, 250_000), reading = "Letter 2", openedAt = 5),
                e("alice", 0, AudioOnPhone.Paused(2, alice.partCount, bytesOf(alice, 2), alice.sizeBytes), ListeningPlace(2, null, 41_000), openedAt = 4),
                e("pride", 0, AudioOnPhone.Streams, ListeningPlace(3, null, 754_000), openedAt = 3),
                e("christmas-carol", 0, AudioOnPhone.Downloaded, ListeningPlace(5, null, 0), finished = true, openedAt = 2),
                e("moby-dick", 0, AudioOnPhone.Failed(AudioProblem.NO_SPACE, true, 12, moby.partCount), null, openedAt = 1),
                e("dracula", 0, AudioOnPhone.Streams, null, openedAt = 0),
            )
        }
    }
}
