package io.github.andrepaim.libretto.ui.library

import io.github.andrepaim.libretto.fake.FakeCatalog
import io.github.andrepaim.libretto.library.AudioOnPhone
import io.github.andrepaim.libretto.library.AudioProblem
import io.github.andrepaim.libretto.library.HomeShelf
import io.github.andrepaim.libretto.library.ListeningPlace
import io.github.andrepaim.libretto.library.Offers
import io.github.andrepaim.libretto.library.SearchQuery
import io.github.andrepaim.libretto.library.ShelfEntry
import io.github.andrepaim.libretto.library.ShelfKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The lines of the search results, work page and My books, written as the mockups write them. */
class LibraryWordsTest {
    private fun work(id: String) = FakeCatalog.WORKS.first { it.id == "w-$id" }

    @Test fun aResultSaysTheAuthorTheRecordingsAndTheShortest() {
        assertEquals("Dostoevsky · 2 recordings · from 1 h 24 min", LibraryWords.resultLine(work("crocodile").summary))
        assertEquals("Dostoevsky · 1 recording · 1 h 52 min", LibraryWords.resultLine(work("white-nights").summary))
    }

    @Test fun aRecordingSaysItsLengthPartsAndReaders() {
        val croc = work("crocodile").recordings
        assertEquals("1 h 31 min · 4 parts · one reader · most listened", LibraryWords.recordingLine(croc[0]))
        assertEquals("1 h 24 min · 4 parts · one reader", LibraryWords.recordingLine(croc[1]))
        assertEquals("8 h 2 min · 24 parts · several readers", LibraryWords.recordingLine(work("frankenstein").recordings[2]))
        assertEquals("45 min · 1 part · one reader", LibraryWords.recordingLine(work("yellow-wallpaper").recordings[0]))
    }

    @Test fun aRecordingsNameIsItsReaderOrItsReaders() {
        assertEquals("Reader A", LibraryWords.readersName(work("crocodile").recordings[0]))
        assertEquals("Reader F and others", LibraryWords.readersName(work("frankenstein").recordings[2]))
    }

    @Test fun aLabelThatCouldMisleadSaysInOneLineWhatYouGet() {
        assertEquals("The book’s text can be read, and a transcript follows the voice. The text does not follow this voice.", LibraryWords.offerNote(Offers(text = true, transcript = true)))
        assertEquals("No linked text. A transcript made from the audio follows the voice, with a transcript’s mistakes.", LibraryWords.offerNote(Offers(transcript = true)))
        assertEquals("Listening only: no text or transcript yet.", LibraryWords.offerNote(Offers()))
        assertNull(LibraryWords.offerNote(Offers(readAlong = true)))
    }

    @Test fun theAudioOnThePhoneIsSaidPlainly() {
        assertEquals("Not downloaded · streams", LibraryWords.audioLine(AudioOnPhone.Streams, 0))
        assertEquals("On this phone · 41 MB", LibraryWords.audioLine(AudioOnPhone.Downloaded, 41_000_000))
        assertEquals("Streams · 2 of 12 parts downloaded", LibraryWords.audioLine(AudioOnPhone.Paused(2, 12, 0, 0), 0))
        assertEquals("Streams · 1 of 12 parts downloaded", LibraryWords.audioLine(AudioOnPhone.Paused(1, 12, 0, 0), 0))
        assertEquals("Not downloaded · streams", LibraryWords.audioLine(AudioOnPhone.Paused(0, 12, 0, 0), 0))
        assertEquals("Downloading part 3 of 12 · 9.6 of 41 MB", LibraryWords.audioLine(AudioOnPhone.Downloading(2, 12, 9_600_000, 41_000_000), 0))
        assertEquals("Waiting for Wi-Fi · 2 of 12 parts downloaded", LibraryWords.audioLine(AudioOnPhone.Waiting(true, 2, 12, 0, 0), 0))
        assertEquals("Download stopped: the phone is full · 12 of 136 parts downloaded", LibraryWords.audioLine(AudioOnPhone.Failed(AudioProblem.NO_SPACE, true, 12, 136), 0))
    }

    @Test fun aPlaceIsThePartAndTimeAndTheTimeLeft() {
        val croc = work("crocodile")
        val entry = ShelfEntry(croc.recordings[0], croc.summary, AudioOnPhone.Downloaded, 0, ListeningPlace(1, "Part 1", 101_000), bookPositionMs = 101_000)
        assertEquals(listOf("Reader A · Part 1 · 1:41 · 1 h 29 min left"), LibraryWords.placeLines(entry))
        val frank = work("frankenstein")
        val two = ShelfEntry(frank.recordings[0], frank.summary, AudioOnPhone.Streams, 0, ListeningPlace(2, "Letter 2", 250_000), reading = "Letter 2")
        assertEquals(listOf("Listening: Reader D · Letter 2 · 4:10", "Reading: Letter 2"), LibraryWords.placeLines(two))
        val added = ShelfEntry(frank.recordings[1], frank.summary, AudioOnPhone.Streams, 0, null)
        assertEquals(listOf("Reader E · not started"), LibraryWords.placeLines(added))
        assertEquals(listOf("Reader E · finished"), LibraryWords.placeLines(added.copy(finished = true, listening = ListeningPlace(29, null, 1))))
    }

    @Test fun shelvesAreNamedAsThePlanNamesThem() {
        fun name(kind: ShelfKind, n: String? = null) = LibraryWords.shelfTitle(HomeShelf(kind, n, emptyList(), SearchQuery()))
        assertEquals("Read-along ready", name(ShelfKind.READ_ALONG_READY))
        assertEquals("Short reads under 2 hours", name(ShelfKind.SHORT_READS))
        assertEquals("Explore audiobooks", name(ShelfKind.POPULAR))
        assertEquals("By Fyodor Dostoevsky", name(ShelfKind.AUTHOR, "Fyodor Dostoevsky"))
        assertEquals("Gothic", name(ShelfKind.GENRE, "Gothic"))
        assertEquals("In German", name(ShelfKind.LANGUAGE, "German"))
    }

    /**
     * #164: a part whose size the catalog does not give counts all its bytes on the phone as done
     * (#58), while the total counts only the sizes known, so the bytes left can come out at 0 or
     * below. The mobile-data question then names no size.
     */
    @Test fun theMobileDataQuestionQuotesNoSizeItDoesNotKnow() {
        val d = io.github.andrepaim.libretto.download.BookDownload(
            files = listOf(
                io.github.andrepaim.libretto.download.FileDownload(0, "one.mp3", 0, 5_000_000, io.github.andrepaim.libretto.data.PartStatus.PARTLY),
                io.github.andrepaim.libretto.download.FileDownload(1, "two.mp3", 0, 0, io.github.andrepaim.libretto.data.PartStatus.NOT_DOWNLOADED),
            ),
            checking = false,
            network = io.github.andrepaim.libretto.download.NetworkDecision.ASK_MOBILE_DATA,
        )
        val asked = d.toState() as io.github.andrepaim.libretto.data.DownloadState.AskMobileData
        val line = LibraryWords.audioLine(AudioOnPhone.AskMobileData(asked.bytesLeft, asked.filesDone, asked.fileCount), d.bytesOnPhone)
        assertEquals("On mobile data: download the rest of this book now?", line)
        // Nothing on the phone and no size known.
        assertEquals("On mobile data: download this book now?", LibraryWords.audioLine(AudioOnPhone.AskMobileData(0, 0, 3), 0))
        // A size known: as before.
        assertEquals("On mobile data: download 41 MB now? · 2 of 12 parts downloaded", LibraryWords.audioLine(AudioOnPhone.AskMobileData(41_000_000, 2, 12), 9_000_000))
        assertEquals("On mobile data: download the rest of this book now? · 2 of 12 parts downloaded", LibraryWords.audioLine(AudioOnPhone.AskMobileData(-1, 2, 12), 9_000_000))
    }
}
