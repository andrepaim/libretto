package io.github.andrepaim.libretto.ui.library

import io.github.andrepaim.libretto.library.AudioOnPhone
import io.github.andrepaim.libretto.library.AudioProblem
import io.github.andrepaim.libretto.library.HomeShelf
import io.github.andrepaim.libretto.library.Label
import io.github.andrepaim.libretto.library.Offers
import io.github.andrepaim.libretto.library.RecordingSummary
import io.github.andrepaim.libretto.library.ShelfEntry
import io.github.andrepaim.libretto.library.ShelfKind
import io.github.andrepaim.libretto.library.WorkSummary
import io.github.andrepaim.libretto.ui.Format

/**
 * The lines of the catalog's and the shelf's screens, as the mockups write them. English only for
 * now, like [Format]; the single words and headings are string resources.
 */
object LibraryWords {
    fun label(label: Label): String = when (label) {
        Label.READ_ALONG_READY -> "Read-along ready"
        Label.TEXT_AVAILABLE -> "Text available"
        Label.TRANSCRIPT -> "Transcript"
        Label.AUDIO_ONLY -> "Audio only"
    }

    /** "Dostoevsky · 2 recordings · from 1 h 24 min"; "Dostoevsky · 1 recording · 1 h 52 min". */
    fun resultLine(w: WorkSummary): String {
        val count = if (w.recordingCount == 1) "1 recording" else "${w.recordingCount} recordings"
        val length = if (w.recordingCount == 1 || w.shortestMs == w.longestMs) Format.length(w.shortestMs) else "from " + Format.length(w.shortestMs)
        return listOfNotNull(w.authorShort ?: w.author, count, length).joinToString(" · ")
    }

    /** "Reader A"; "Reader A and Reader B"; "Reader F and others" for a collaborative recording. */
    fun readersName(r: RecordingSummary): String = when (r.readers.size) {
        0 -> "LibriVox volunteers"
        1 -> r.readers[0]
        2 -> "${r.readers[0]} and ${r.readers[1]}"
        else -> "${r.readers[0]} and others"
    }

    /** "1 h 31 min · 4 parts · one reader · most listened". */
    fun recordingLine(r: RecordingSummary): String = listOfNotNull(
        Format.length(r.durationMs),
        if (r.partCount == 1) "1 part" else "${r.partCount} parts",
        if (r.oneReader) "one reader" else "several readers",
        "most listened".takeIf { r.mostListened },
    ).joinToString(" · ")

    /**
     * The one plain line under a label that could mislead (design/README.md, "Book page"); none
     * for read-along ready, which says what it is.
     */
    fun offerNote(o: Offers): String? = when {
        o.readAlong -> null
        o.text && o.transcript -> "The book’s text can be read, and a transcript follows the voice. The text does not follow this voice."
        o.transcript -> "No linked text. A transcript made from the audio follows the voice, with a transcript’s mistakes."
        o.text -> "The book’s text can be read by eye. It does not follow this voice."
        else -> "Listening only: no text or transcript yet."
    }

    /** "On this phone · 41 MB", "Streams · 2 of 12 parts downloaded", "Downloading part 3 of 12 · 9.6 of 41 MB". */
    fun audioLine(audio: AudioOnPhone, bytesOnPhone: Long): String = when (audio) {
        AudioOnPhone.Checking -> "Looking at what is on this phone"
        AudioOnPhone.Streams -> "Not downloaded · streams"
        // A size only when it is known (#164): parts of unknown size can leave it at 0 or below.
        is AudioOnPhone.AskMobileData -> "On mobile data: download " + when {
            audio.bytesLeft > 0 -> Format.megabytes(audio.bytesLeft)
            audio.partsDone > 0 || bytesOnPhone > 0 || audio.bytesLeft < 0 -> "the rest of this book"
            else -> "this book"
        } + " now?" + partsDone(audio.partsDone, audio.partCount)
        AudioOnPhone.Downloaded -> "On this phone · " + Format.megabytes(bytesOnPhone)
        is AudioOnPhone.Downloading -> "Downloading part ${(audio.partsDone + 1).coerceAtMost(audio.partCount)} of ${audio.partCount} · " +
            (if (Format.fractionOf(audio.bytesDone, audio.bytesTotal) != null) "${mb(audio.bytesDone)} of ${Format.megabytes(audio.bytesTotal)}" else Format.megabytes(audio.bytesDone))
        is AudioOnPhone.Waiting -> (if (audio.forWifi) "Waiting for Wi-Fi" else "Waiting for a connection") + partsDone(audio.partsDone, audio.partCount)
        is AudioOnPhone.Paused -> if (audio.partsDone == 0) "Not downloaded · streams" else "Streams" + partsDone(audio.partsDone, audio.partCount)
        is AudioOnPhone.Failed -> "Download stopped: " + problem(audio.problem) + partsDone(audio.partsDone, audio.partCount)
    }

    /**
     * The audio line of a shelf entry: [audioLine], unless its parts cannot stream (no longer in
     * the catalog, or their addresses not known); then it says what plays and what cannot.
     */
    fun audioLine(e: ShelfEntry): String {
        if (e.canStream) return audioLine(e.audio, e.bytesOnPhone)
        val done = when (val a = e.audio) {
            is AudioOnPhone.Paused -> a.partsDone to a.partCount
            is AudioOnPhone.Failed -> a.partsDone to a.partCount
            is AudioOnPhone.Downloading -> a.partsDone to a.partCount
            is AudioOnPhone.Waiting -> a.partsDone to a.partCount
            is AudioOnPhone.AskMobileData -> a.partsDone to a.partCount
            else -> null
        }
        val some = done != null && done.first > 0
        val what = when {
            e.audio == AudioOnPhone.Downloaded || e.audio == AudioOnPhone.Checking -> audioLine(e.audio, e.bytesOnPhone)
            some && !e.listed -> "${done!!.first} of ${done.second} parts on this phone; the others cannot play"
            some -> "${done!!.first} of ${done.second} parts on this phone; where the others are is not known"
            !e.listed -> "not downloaded, so it cannot play"
            else -> "Not downloaded · where its files are is not known, so it cannot stream"
        }
        return if (!e.listed) "No longer in the catalog · $what" else what
    }

    fun problem(p: AudioProblem): String = when (p) {
        AudioProblem.CONNECTION -> "the connection broke"
        AudioProblem.NO_SPACE -> "the phone is full"
        AudioProblem.GONE -> "the archive no longer has this recording"
        AudioProblem.NO_ADDRESS -> "where its files are is not known"
        AudioProblem.NOT_THE_AUDIO -> "the archive's file is not the one the read-along was made from"
        AudioProblem.OTHER -> "something went wrong"
    }

    private fun partsDone(done: Int, count: Int) = if (done == 0) "" else " · $done of $count parts downloaded"

    /** "9.6" or "41": the number of [Format.megabytes] without its unit. */
    private fun mb(bytes: Long): String = Format.megabytes(bytes).removeSuffix(" MB")

    /** "Part 1 · 1:41"; the part's LibriVox title when it has one ("Letter 2 · 4:10"). */
    fun listening(entry: ShelfEntry): String? = entry.listening?.let { (it.partTitle ?: "Part ${it.part}") + " · " + Format.clock(it.ms) }

    /**
     * My books' place lines: one line where there is one place ("Reader A · Part 1 · 1:41 · 1 h 29
     * min left"), two where the text and the audio are separate places (P2).
     */
    fun placeLines(entry: ShelfEntry): List<String> {
        val who = readersName(entry.recording)
        val heard = listening(entry)
        return when {
            entry.finished -> listOf("$who · finished")
            heard != null && entry.reading != null -> listOf("Listening: $who · $heard", "Reading: ${entry.reading}")
            heard != null -> listOf("$who · $heard · ${Format.length(entry.leftMs)} left")
            entry.reading != null -> listOf("Reading: ${entry.reading}")
            else -> listOf("$who · not started")
        }
    }

    fun shelfTitle(s: HomeShelf): String = when (s.kind) {
        ShelfKind.READ_ALONG_READY -> "Read-along ready"
        ShelfKind.DOWNLOADABLE -> "Available for read-along"
        ShelfKind.SHORT_READS -> "Short reads under 2 hours"
        ShelfKind.POPULAR -> "Explore audiobooks"
        ShelfKind.AUTHOR -> "By ${s.name}"
        ShelfKind.GENRE -> s.name ?: "Genre"
        ShelfKind.LANGUAGE -> "In ${s.name}"
    }

    /** What a tile says under its title: the length on the short reads, the author elsewhere. */
    fun tileLine(kind: ShelfKind, w: WorkSummary): String? = if (kind == ShelfKind.SHORT_READS) Format.length(w.shortestMs) else w.authorShort ?: w.author
}
