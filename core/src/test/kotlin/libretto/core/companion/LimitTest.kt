package libretto.core.companion

import libretto.core.AudioPlace
import libretto.core.Book
import libretto.core.EditionVersion
import libretto.core.LastSet
import libretto.core.Position
import libretto.core.SetBy
import libretto.core.Which
import libretto.core.World
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** P36: where the companion stops, and the words the screens show for it. */
class LimitTest {
    private val e = SaltRoad.edition
    private val chapterTwo = SaltRoad.chapterSentences("CHAPTER II. The Inn at the Crossing")
    private val place = chapterTwo[2] // "The innkeeper was a broad, slow man called Morvagh, …"
    private val audio = AudioPlace("90003", 1, SaltRoad.pack.recording.files[1].sha1, 30_000)

    private fun on(a: Availability): Availability.On = a as? Availability.On ?: error("the companion is off: $a")

    @Test fun withATimingMapTheTextPlaceIsTheLimitAndItsSentenceIsIncluded() {
        val p = Position(recording = "90003", audio = audio, text = e.place(place), lastSet = LastSet(Which.AUDIO, SetBy.LISTENING, 1))
        val book = on(CompanionLimits.of(p, SaltRoad.book)).book
        assertEquals(place, book.limit)
        assertEquals(e.version, book.edition)
        assertTrue(book.contains(place))
        assertTrue(!book.contains(place + 1))
        assertTrue(book.text(chapterTwo.first(), place).endsWith("who remembered every face he had served."))
        assertEquals(LimitLabel("CHAPTER II. The Inn at the Crossing", "The innkeeper was a broad, slow…"), book.label)
        assertEquals("Up to your place: CHAPTER II. The Inn at the Crossing, ‘The innkeeper was a broad, slow…’", book.label.english())
    }

    @Test fun nothingAfterTheLimitCanBeReadFromTheCutBook() {
        val book = SaltRoad.cut(place)
        try {
            book.text(place, place + 1)
            fail("text after the limit was given")
        } catch (expected: IllegalArgumentException) {
        }
        assertNull(book.passage(place + 1, place + 1))
        assertTrue(book.sections().all { it.to <= place })
        assertTrue(book.search("Skellumbrae bridge Morvagh", 10_000).all { it.to <= place })
    }

    @Test fun aShortOpeningIsShownWhole() {
        val heading = chapterTwo.first()
        assertEquals("Up to your place: CHAPTER II. The Inn at the Crossing, ‘CHAPTER II. The Inn at the…’", SaltRoad.cut(heading).label.english())
        val end = SaltRoad.sentenceIds.last()
        assertEquals(LimitLabel("THE SALT ROAD", "THE END"), SaltRoad.cut(end).label)
    }

    @Test fun withNeitherPlaceTheCompanionIsOff() {
        assertEquals(Availability.Off(OffReason.NO_PLACE), CompanionLimits.of(Position(recording = "90003"), SaltRoad.book))
        // Only an audio place and no transcript: there is no place in the text.
        val noMap = Book("90003", SaltRoad.book.files, timeline = null, edition = e)
        assertEquals(Availability.Off(OffReason.NO_PLACE), CompanionLimits.of(Position(recording = "90003", audio = audio), noMap))
    }

    @Test fun withoutATimingMapTheLeadingPlaceDecides() {
        val noMap = Book("90003", SaltRoad.book.files, timeline = null, edition = e)
        // The text place leads: it is the limit, and the audio place is offered beside it.
        val textLeads = Position(recording = "90003", audio = audio, text = e.place(place), lastSet = LastSet(Which.TEXT, SetBy.READING, 2))
        val on = on(CompanionLimits.of(textLeads, noMap))
        assertEquals(place, on.book.limit)
        assertEquals(audio, on.otherAudio)
        // The audio place leads and a transcript exists: the transcript up to the audio place is
        // the limit (P36), which core cannot cut yet, so it is off, offering the text place.
        val audioLeads = textLeads.copy(lastSet = LastSet(Which.AUDIO, SetBy.LISTENING, 3))
        assertEquals(Availability.Off(OffReason.TRANSCRIPT_NOT_SUPPORTED, e.place(place)), CompanionLimits.of(audioLeads, noMap, hasTranscript = true))
        assertEquals(place, on(CompanionLimits.of(audioLeads, noMap, hasTranscript = true, useTextPlace = true)).book.limit)
        // Without a transcript the text place is the limit (P36: "or the text place when there is no transcript").
        assertEquals(place, on(CompanionLimits.of(audioLeads, noMap)).book.limit)
    }

    @Test fun aPlaceTheInstalledTextCannotCutIsOff() {
        // No text on the phone.
        val noText = Book("90003", SaltRoad.book.files, SaltRoad.timeline, edition = null)
        val p = Position(recording = "90003", text = e.place(place), lastSet = LastSet(Which.TEXT, SetBy.READING, 1))
        assertEquals(OffReason.NO_TEXT, (CompanionLimits.of(p, noText) as Availability.Off).reason)
        // A place in another edition (an update not yet carried over, P27).
        val other = p.copy(text = e.place(place).copy(edition = EditionVersion("b".repeat(64), "0.3.0")))
        assertEquals(OffReason.OTHER_EDITION, (CompanionLimits.of(other, SaltRoad.book) as Availability.Off).reason)
        // A sentence the installed text does not include.
        val outside = p.copy(text = e.place(place).copy(sentence = 10_000))
        assertEquals(OffReason.PLACE_NOT_IN_TEXT, (CompanionLimits.of(outside, SaltRoad.book) as Availability.Off).reason)
    }

    @Test fun theWorldEditionCutsToo() {
        // The rules' own small world, with chapters named "Chapter I" and so on.
        val book = BookSoFar.cut(World.textE, World.textE.place(6))!!
        assertEquals(LimitLabel("Chapter II", "Curiouser and curiouser, cried Alice, who…"), book.label)
        assertEquals(listOf("Chapter I", "Chapter II"), book.sections().map { it.title })
    }
}
