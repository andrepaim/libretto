package libretto.core.companion

import libretto.core.AudioFileState
import libretto.core.AudioPlace
import libretto.core.Book
import libretto.core.LastSet
import libretto.core.Position
import libretto.core.SetBy
import libretto.core.Which
import libretto.core.transcript.TranscriptPlace
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * What the sheets show of the limit is worked out without cutting the book ([CompanionLimits.where],
 * [BookSoFar.textLabel], [BookSoFar.heardLabel]); it must be exactly what the cut would say.
 */
class LimitNowTest {
    @Test fun anEditionsLabelIsTheCutsAtEveryPlace() {
        for (s in SaltRoad.sentenceIds) {
            val place = SaltRoad.edition.place(s)
            assertEquals("sentence $s", BookSoFar.cut(SaltRoad.edition, place)!!.label, BookSoFar.textLabel(SaltRoad.edition, place))
        }
    }

    @Test fun aTranscriptsLabelAndMissingPartsAreTheCutsAtEveryPlace() {
        val transcripts = listOf(
            LanternFerry.transcript(),
            LanternFerry.transcript(listOf(LanternFerry.part(0), LanternFerry.part(2, upTo = 12), LanternFerry.part(3))),
            LanternFerry.transcript(listOf(LanternFerry.part(0), LanternFerry.part(1, upTo = 10))),
            LanternFerry.transcript(listOf(LanternFerry.part(3))),
        )
        for ((n, t) in transcripts.withIndex()) for (part in 0..4) for (ms in listOf(0L, 2_999L) + LanternFerry.places(minOf(part, 3))) {
            val place = TranscriptPlace(part, ms)
            val cut = BookSoFar.cut(t, place, LanternFerry.titles::getOrNull)
            val light = BookSoFar.heardLabel(t, place, LanternFerry.titles::getOrNull)
            assertEquals("transcript $n at $place", cut?.let { it.label to it.missing }, light)
        }
    }

    @Test fun whereNamesWhatOfCuts() {
        val book = Book(LanternFerry.RECORDING, (0..3).map { AudioFileState(LanternFerry.audio(it).sha1, downloaded = true) })
        val t = LanternFerry.transcript(listOf(LanternFerry.part(0), LanternFerry.part(2, upTo = 12)))
        for (part in 0..3) for (ms in LanternFerry.places(part).filterIndexed { i, _ -> i % 7 == 0 }) {
            val p = Position(recording = LanternFerry.RECORDING, audio = AudioPlace(LanternFerry.RECORDING, part, LanternFerry.audio(part).sha1!!, ms), lastSet = LastSet(Which.AUDIO, SetBy.LISTENING, 1))
            val expected = when (val a = CompanionLimits.of(p, book, t, LanternFerry.titles::getOrNull)) {
                is Availability.On -> LimitNow.Heard(a.book.heard!!, a.book.label, a.book.missing)
                is Availability.Off -> LimitNow.Off(a.reason)
            }
            assertEquals(expected, CompanionLimits.where(p, book, t, LanternFerry.titles::getOrNull))
        }
        for (s in SaltRoad.sentenceIds) {
            val p = Position(recording = SaltRoad.book.recording, text = SaltRoad.edition.place(s), lastSet = LastSet(Which.TEXT, SetBy.READING, 1))
            val expected = when (val a = CompanionLimits.of(p, SaltRoad.book)) {
                is Availability.On -> LimitNow.Text(a.book.limit, a.book.label)
                is Availability.Off -> LimitNow.Off(a.reason)
            }
            assertEquals(expected, CompanionLimits.where(p, SaltRoad.book))
        }
    }
}
