package io.github.andrepaim.libretto.companion

import libretto.core.AudioPlace
import libretto.core.ChapterRef
import libretto.core.EditionVersion
import libretto.core.LastSet
import libretto.core.Position
import libretto.core.Quote
import libretto.core.SetBy
import libretto.core.TextPlace
import libretto.core.Which
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The stand-in's limit, from the stored text place: what the sheets name until the engine computes P36. */
class CompanionPlaceTest {
    private val edition = EditionVersion("c".repeat(64), "0.3.0")
    private fun at(opening: String, chapter: String? = "II", e: EditionVersion = edition) = Position(
        recording = "11117",
        audio = AudioPlace("11117", 0, "a".repeat(40), 101_000),
        text = TextPlace(e, 12, Quote("", opening, ""), chapter?.let { ChapterRef(it, 2) }),
        lastSet = LastSet(Which.AUDIO, SetBy.LISTENING, 0),
    )

    @Test fun theTextPlaceIsTheLimit() {
        assertEquals(Limit.TextPlace(12, "II", "‘A capital idea!’ he said"), CompanionPlace.limitOf(at("‘A capital idea!’ he said"), edition))
        assertEquals(Limit.TextPlace(12, null, "‘A capital idea!’"), CompanionPlace.limitOf(at("‘A capital idea!’", chapter = null), edition))
    }

    @Test fun aLongOpeningIsShortened() {
        assertEquals(
            "On the thirteenth of January of…",
            (CompanionPlace.limitOf(at("On the thirteenth of January of this present year"), edition) as Limit.TextPlace).opening,
        )
    }

    @Test fun noTextPlaceInThisEditionIsNoLimit() {
        assertNull(CompanionPlace.limitOf(null, edition))
        assertNull(CompanionPlace.limitOf(at("Hello"), null))
        assertNull(CompanionPlace.limitOf(at("Hello", e = EditionVersion("d".repeat(64), "0.3.0")), edition))
        assertNull(CompanionPlace.limitOf(at("Hello").copy(text = null), edition))
    }
}
