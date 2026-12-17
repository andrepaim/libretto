package libretto.core.companion

import libretto.core.AudioPlace
import libretto.core.Book
import libretto.core.CompanionLimit
import libretto.core.Position
import libretto.core.PositionRules
import libretto.core.TextPlace
import libretto.core.transcript.RecordingTranscript
import libretto.core.transcript.TranscriptPlace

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
     * recording has a transcript), and nothing of it is heard yet: no part up to the place has a
     * transcript, or no phrase in them ended before the place (or every one was left out as an
     * artefact), or the audio place is not in this recording. Also what [CompanionLimits.of]
     * gives when told there is a transcript without being given it.
     * [Availability.Off.otherText] offers the text place, if there is one.
     */
    NO_TRANSCRIPT_YET,
}

/**
 * The words every companion sheet shows for its limit: the chapter of the sentence at the place
 * and that sentence's opening words. [english] writes them as the mockups do; the app may word
 * them from its own strings. For a book cut from a transcript, [chapter] is the part's title (or
 * "Part 3" when it has none) and [opening] the opening words of the last phrase heard that is sent.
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
     * The view place is never the limit: it is not even read. Where the transcript would be the
     * limit this is off ([OffReason.NO_TRANSCRIPT_YET]): give the transcript itself to the other [of].
     */
    fun of(position: Position, book: Book, hasTranscript: Boolean = false, useTextPlace: Boolean = false): Availability =
        cut(decide(position, book, null, hasTranscript, useTextPlace), book, { null })

    /**
     * P36 for [position] in [book] with the current recording's [transcript] (null: none is on the
     * phone): where the transcript up to the audio place is the limit, the transcript is cut at
     * the audio place ([BookSoFar.cut]); [partTitle] names the parts. A transcript with no part
     * transcribed counts as none. Otherwise as the other [of].
     */
    fun of(position: Position, book: Book, transcript: RecordingTranscript?, partTitle: (Int) -> String?, useTextPlace: Boolean = false): Availability =
        cut(decide(position, book, transcript, null, useTextPlace), book, partTitle)

    /** As the first [of], without cutting the book: what the sheets show of the limit. Cheap enough for every saved place. */
    fun where(position: Position, book: Book, hasTranscript: Boolean = false, useTextPlace: Boolean = false): LimitNow =
        name(decide(position, book, null, hasTranscript, useTextPlace), book, { null })

    /** As the second [of], without cutting the book or the transcript: what the sheets show of the limit. */
    fun where(position: Position, book: Book, transcript: RecordingTranscript?, partTitle: (Int) -> String?, useTextPlace: Boolean = false): LimitNow =
        name(decide(position, book, transcript, null, useTextPlace), book, partTitle)

    internal fun heardThrough(position: Position, book: Book, transcript: RecordingTranscript): TranscriptPlace? =
        (decide(position, book, transcript, null, false) as? Decision.HeardAt)?.place

    /** Where P36 puts the limit, before anything is cut: [of] cuts there, [where] names it. */
    private sealed class Decision {
        data class TextAt(val place: TextPlace, val otherAudio: AudioPlace?) : Decision()
        data class HeardAt(val transcript: RecordingTranscript, val place: TranscriptPlace, val otherText: TextPlace?) : Decision()
        data class Off(val reason: OffReason, val otherText: TextPlace? = null) : Decision()
    }

    /** [transcript] given: the second [of]; otherwise the first, with [hasTranscript]. */
    private fun decide(position: Position, book: Book, transcript: RecordingTranscript?, hasTranscript: Boolean?, useTextPlace: Boolean): Decision {
        val t = transcript?.takeIf { r -> (0 until r.partCount).any { r.part(it) != null } }
        return when (val l = PositionRules.companionLimit(position, book, hasTranscript ?: (t != null))) {
            CompanionLimit.Off -> Decision.Off(OffReason.NO_PLACE)
            is CompanionLimit.Text -> Decision.TextAt(l.place, l.otherAudio)
            is CompanionLimit.TranscriptUpTo -> {
                if (useTextPlace && l.otherText != null) return Decision.TextAt(l.otherText, l.place)
                if (hasTranscript != null) return Decision.Off(OffReason.NO_TRANSCRIPT_YET, l.otherText)
                val a = l.place
                // P24: a place saved in audio the part no longer has is not trusted at the millisecond (as Play does);
                // nor one saved in other audio than the part's transcript was made from.
                fun differs(sha: String?) = a.sha1.isNotEmpty() && !sha.isNullOrEmpty() && sha != a.sha1
                val ms = if (differs(book.sha1Of(a.file)) || differs(t?.part(a.file)?.audio?.sha1)) 0L else a.ms
                if (t != null && a.recording == t.recording) Decision.HeardAt(t, TranscriptPlace(a.file, ms), l.otherText)
                else Decision.Off(OffReason.NO_TRANSCRIPT_YET, l.otherText)
            }
        }
    }

    private fun cut(d: Decision, book: Book, partTitle: (Int) -> String?): Availability = when (d) {
        is Decision.Off -> Availability.Off(d.reason, d.otherText)
        is Decision.HeardAt -> BookSoFar.cut(d.transcript, d.place, partTitle)?.let { Availability.On(it) }
            ?: Availability.Off(OffReason.NO_TRANSCRIPT_YET, d.otherText)
        is Decision.TextAt -> {
            val e = book.edition
            when {
                e == null -> Availability.Off(OffReason.NO_TEXT)
                d.place.edition != e.version -> Availability.Off(OffReason.OTHER_EDITION)
                else -> BookSoFar.cut(e, d.place)?.let { Availability.On(it, d.otherAudio) } ?: Availability.Off(OffReason.PLACE_NOT_IN_TEXT)
            }
        }
    }

    private fun name(d: Decision, book: Book, partTitle: (Int) -> String?): LimitNow = when (d) {
        is Decision.Off -> LimitNow.Off(d.reason)
        is Decision.HeardAt -> BookSoFar.heardLabel(d.transcript, d.place, partTitle)?.let { LimitNow.Heard(d.place, it.first, it.second) }
            ?: LimitNow.Off(OffReason.NO_TRANSCRIPT_YET)
        is Decision.TextAt -> {
            val e = book.edition
            when {
                e == null -> LimitNow.Off(OffReason.NO_TEXT)
                d.place.edition != e.version -> LimitNow.Off(OffReason.OTHER_EDITION)
                else -> BookSoFar.textLabel(e, d.place)?.let { LimitNow.Text(d.place.sentence, it) } ?: LimitNow.Off(OffReason.PLACE_NOT_IN_TEXT)
            }
        }
    }
}

/**
 * The limit as [CompanionLimits.where] names it, with no book cut: the same label (and, for a
 * transcript, the same place heard and missing parts) as the [BookSoFar] that
 * [CompanionLimits.of] would cut there, or the same reason it is off.
 */
sealed class LimitNow {
    data class Text(val sentence: Int, val label: LimitLabel) : LimitNow()
    data class Heard(val place: TranscriptPlace, val label: LimitLabel, val missing: List<MissingPart>) : LimitNow()
    data class Off(val reason: OffReason) : LimitNow()
}
