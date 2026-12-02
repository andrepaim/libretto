package libretto.core.companion

import libretto.core.AudioPlace
import libretto.core.Book
import libretto.core.CompanionLimit
import libretto.core.Position
import libretto.core.PositionRules
import libretto.core.TextPlace

/**
 * Whether the companion works at the current place (position-rules.md P36), and if it does, the
 * book cut at that place. The cut is made here, first, so everything the companion later sends
 * starts from a [BookSoFar] and nothing else.
 */
sealed class Availability {
    /**
     * The companion stops at [book]'s limit. [otherAudio]: P2's other place, when the text place
     * leads and an audio place exists too, for the sheet's link to it (P36 "Screen").
     */
    data class On(val book: BookSoFar, val otherAudio: AudioPlace? = null) : Availability()

    /** The companion is off, for [reason]. [otherText]: a text place the person may choose instead. */
    data class Off(val reason: OffReason, val otherText: TextPlace? = null) : Availability()
}

enum class OffReason {
    /** Neither a text place nor a transcript: "The companion needs a place in the text. This recording has none yet." */
    NO_PLACE,

    /** There is a text place, but the edition's text is not on the phone. */
    NO_TEXT,

    /** The text place is in another edition than the one installed (an update not yet carried over, P27). */
    OTHER_EDITION,

    /** The text place names a sentence the installed text does not include. */
    PLACE_NOT_IN_TEXT,

    /**
     * P36 makes the transcript up to the audio place the limit (the audio place leads and the
     * recording has a transcript). Core has no transcript text to cut yet, so the companion is
     * off there; [Availability.Off.otherText] offers the text place, if there is one.
     */
    TRANSCRIPT_NOT_SUPPORTED,
}

/**
 * The words every companion sheet shows for its limit: the chapter of the sentence at the place
 * and that sentence's opening words. [english] writes them as the mockups do; the app may word
 * them from its own strings.
 */
data class LimitLabel(val chapter: String?, val opening: String) {
    /** "Up to your place: Chapter II, ‘Curiouser and curiouser!’". */
    fun english(): String = if (chapter == null) "Up to your place: ‘$opening’" else "Up to your place: $chapter, ‘$opening’"
}

object CompanionLimits {
    /**
     * P36 for [position] in [book] (the current recording, its timing map and the installed
     * edition). [hasTranscript]: the current recording has a transcript. [useTextPlace]: the
     * person chose "Use where you read instead" while the transcript would be the limit.
     *
     * With a timing map the limit is the text place (P1); without one, the leading place (P2).
     * The view place is never the limit: it is not even read.
     */
    fun of(position: Position, book: Book, hasTranscript: Boolean = false, useTextPlace: Boolean = false): Availability =
        when (val l = PositionRules.companionLimit(position, book, hasTranscript)) {
            CompanionLimit.Off -> Availability.Off(OffReason.NO_PLACE)
            is CompanionLimit.Text -> cut(l.place, book, l.otherAudio)
            is CompanionLimit.TranscriptUpTo ->
                if (useTextPlace && l.otherText != null) cut(l.otherText, book, l.place)
                else Availability.Off(OffReason.TRANSCRIPT_NOT_SUPPORTED, l.otherText)
        }

    private fun cut(t: TextPlace, book: Book, other: AudioPlace?): Availability {
        val e = book.edition ?: return Availability.Off(OffReason.NO_TEXT)
        if (t.edition != e.version) return Availability.Off(OffReason.OTHER_EDITION)
        val cut = BookSoFar.cut(e, t) ?: return Availability.Off(OffReason.PLACE_NOT_IN_TEXT)
        return Availability.On(cut, other)
    }
}
