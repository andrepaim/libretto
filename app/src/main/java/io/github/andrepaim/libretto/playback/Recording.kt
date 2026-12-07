package io.github.andrepaim.libretto.playback

import io.github.andrepaim.libretto.data.AudioFile
import io.github.andrepaim.libretto.data.InstalledBook
import libretto.core.LocalFile
import libretto.core.Timeline
import java.io.File

/**
 * What the player needs of the recording: its files in listening order with where each is on the
 * phone, the checked skips of the linked ones, and the chapter ends for the sleep timer. The
 * labels are what the notification and the lock screen show.
 */
data class Recording(
    /** Stable across launches: LibriVox's identifier. Part of every media item's id. */
    val id: String,
    val title: String,
    val author: String?,
    val files: List<RecordingFile>,
    /** Where chapters end ([ChapterEnds.of]); empty means every file's end. */
    val chapterEnds: List<FilePoint> = emptyList(),
) {
    val clock: RecordingClock by lazy { RecordingClock(files.map { it.durationMs }) }
    val chapterStops: ChapterStops by lazy {
        if (chapterEnds.isEmpty()) ChapterStops.fileEnds(clock) else ChapterStops(chapterEnds, clock)
    }

    companion object {
        /**
         * The recording of [files] (the book's, as the screens have them). [locate] says where file
         * i is on the phone, or null when it is not there. A file is linked (position rules, "Words
         * used") when it is on the phone, [linked] says its checksum matched the pack's, and the
         * pack has timings for it; only then do its checked skips apply (P20). [timeline] is null
         * for a recording without a prepared edition: nothing is skipped and the files' ends are the
         * chapter ends.
         */
        fun of(
            id: String,
            title: String,
            author: String?,
            files: List<AudioFile>,
            timeline: Timeline?,
            locate: (index: Int, file: AudioFile) -> File?,
            linked: (index: Int) -> Boolean = { true },
            /**
             * What the network and the person allow now ([StreamRule]): a part that is not on the
             * phone is streamed from its address, or waits saying for what. Null: nothing streams,
             * every such part waits for its download (the tests' and first builds' containers).
             */
            streaming: StreamConditions? = null,
            /**
             * The checksum of the bytes of part i's file on the phone, when known: a file replaced
             * at the same path by other bytes is then another source, which the player opens again.
             */
            onPhoneSha1: (index: Int) -> String? = { null },
        ): Recording {
            val playable = files.mapIndexed { i, f ->
                val path = locate(i, f)?.absolutePath
                val address = StreamAddress.of(f.url)
                val play = StreamRule.decide(onPhone = path != null, address = address, conditions = streaming)
                val isLinked = path != null && timeline != null && timeline.hasTiming(i) && timeline.sha1Of(i) == f.sha1 && linked(i)
                RecordingFile(
                    path = path,
                    pathSha1 = if (path != null) onPhoneSha1(i) else null,
                    title = f.title ?: "Part ${i + 1}",
                    sha1 = f.sha1,
                    durationMs = f.durationMs,
                    linked = isLinked,
                    skips = if (isLinked) timeline!!.skipsOf(i).map { SkipRange(it.startMs, it.endMs, it.kind) } else emptyList(),
                    streamUrl = address.takeIf { play == PartPlay.STREAMED },
                    waits = if (play.waits) play else PartPlay.WAITS_FOR_DOWNLOAD,
                )
            }
            val ends = timeline?.let { ChapterEnds.of(it.pack, it) } ?: emptyList()
            return Recording(id, title, author, playable, ends)
        }

        /**
         * The recording of the installed [book] as the phone has it: [onPhone] is what the
         * downloader found (each finished file's checksum and size, null where none is), and
         * [pathOf] where part i's finished file is. A file plays when it is on the phone, and is
         * linked only when its bytes have the pack's checksum (`InstalledBook.linked`); a file whose
         * bytes differ plays as audio only (P23).
         */
        fun of(book: InstalledBook, onPhone: List<LocalFile?>, pathOf: (Int) -> String?): Recording = of(book, onPhone, pathOf, null)

        /** As above, with what the network and the person allow now ([StreamRule]); null: nothing streams. */
        fun of(book: InstalledBook, onPhone: List<LocalFile?>, pathOf: (Int) -> String?, streaming: StreamConditions?): Recording {
            val linked = book.linked(onPhone)
            // A part not on the phone is streamed, and its place is saved with the streamed bytes' checksum.
            val files = book.files.mapIndexed { i, f -> if (onPhone.getOrNull(i) == null) f.copy(sha1 = book.streamSha1(i)) else f }
            return of(
                book.recording, book.title, book.author, files, book.timeline,
                locate = { i, _ -> if (onPhone.getOrNull(i) != null) pathOf(i)?.let(::File) else null },
                linked = { it in linked },
                streaming = streaming,
                onPhoneSha1 = { i -> onPhone.getOrNull(i)?.sha1 },
            )
        }
    }
}

data class RecordingFile(
    /** The local file, or null when it is not on the phone (P21). */
    val path: String?,
    /** LibriVox's section title, or "Part n": the current part on the notification. */
    val title: String,
    val sha1: String,
    /** The pack's length of the file; seeking by an amount crosses files by these. */
    val durationMs: Long,
    /** Linked: on the phone, checked against the pack, with timings. Skips apply only here. */
    val linked: Boolean,
    /** The checked skips of the file, in time order; empty when it is not linked. */
    val skips: List<SkipRange>,
    /** The address it is played from while it is not on the phone, when it is streamed; null: it waits. */
    val streamUrl: String? = null,
    /** What it waits for when it is neither on the phone nor streamed: one of the [PartPlay.waits] values. */
    val waits: PartPlay = PartPlay.WAITS_FOR_DOWNLOAD,
    /** The checksum of [path]'s bytes, when known: part of the source's identity ([PartSource.OnPhone]). */
    val pathSha1: String? = null,
) {
    /** Where the player takes this part from now. */
    val source: PartSource get() = path?.let { PartSource.OnPhone(it, pathSha1) } ?: streamUrl?.let { PartSource.Stream(it) } ?: PartSource.Waiting

    /** How it is played now, as the screens are told ([PartPlay]). */
    val play: PartPlay get() = when {
        path != null -> PartPlay.ON_PHONE
        streamUrl != null -> PartPlay.STREAMED
        else -> waits
    }
}

/**
 * Where a part of the recording is played from. A part that is [Waiting] keeps its place in the
 * playlist as silence ([MissingPart]) and is never opened; it plays once its download is checked.
 * A [Stream]ed part is never linked: read-along needs the downloaded bytes' checksum (P21, P22).
 */
sealed interface PartSource {
    /**
     * On the phone: its file, and the checksum of its bytes when known. A file replaced at the same
     * path by other bytes (a changed part replaced by its verified download) is another source.
     */
    data class OnPhone(val path: String, val sha1: String? = null) : PartSource

    /** Played straight from its address ([StreamRule]), as audio only. */
    data class Stream(val url: String) : PartSource

    /** Not on the phone and not streamed now: waiting for its download, a network or Wi-Fi ([RecordingFile.waits]). */
    data object Waiting : PartSource
}
