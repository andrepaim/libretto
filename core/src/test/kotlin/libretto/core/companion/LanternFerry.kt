package libretto.core.companion

import libretto.core.transcript.AudioIdentity
import libretto.core.transcript.PartTranscript
import libretto.core.transcript.Phrase
import libretto.core.transcript.RecordingTranscript
import libretto.core.transcript.SpeechModel
import libretto.core.transcript.TranscriptPlace

/**
 * An invented recording, *The Lantern Ferry*, in four parts, as the phone's recogniser might
 * transcribe it: each part opens with the LibriVox notice read aloud and a `[MUSIC]` tag, and has a
 * `[BLANK_AUDIO]` and a line heard twice. Two invented names are first planted in each part; the
 * tests check that none of them reaches a request before the place where it was heard.
 *
 * Phrase `i` of a part runs from `4000 i` to `4000 i + 3000` ms (a pause of 2 s after every tenth),
 * so a place can fall inside a phrase or in the pause after it.
 */
object LanternFerry {
    const val RECORDING = "70001"
    val titles = listOf("Chapter One: The Lantern", "Chapter Two: The Toll", "Chapter Three: The Flood", "Chapter Four: The Far Bank")
    val base = SpeechModel("base", "b".repeat(64))
    val tiny = SpeechModel("tiny", "c".repeat(64))

    /** Invented word -> (part, phrase) where it is first heard. */
    val facts: Map<String, Pair<Int, Int>> = linkedMapOf(
        "brindlecove" to (0 to 8), "quillamore" to (0 to 20),
        "ostrevane" to (1 to 7), "pellinwick" to (1 to 19),
        "zandrethil" to (2 to 9), "morrowgate" to (2 to 22),
        "vexholm" to (3 to 12), "carradune" to (3 to 24),
    )

    private val filler = listOf(
        "The river ran brown under the bridge that morning.",
        "Nobody on the bank said a word about the weather.",
        "A cart went by with a load of cabbages and a dog asleep on top.",
        "The bell of the chapel rang twice and then stopped.",
        "Somewhere upstream a mill wheel was turning slowly.",
        "The light on the water was thin and grey.",
        "She counted the coins in her pocket again.",
        "The rope creaked against the post.",
    )

    private val planted = mapOf(
        "brindlecove" to "The ferryman was called Tobias Brindlecove, and he never slept.",
        "quillamore" to "A heron named Quillamore watched them from the reeds.",
        "ostrevane" to "At the toll house a clerk called Ostrevane wrote down every name.",
        "pellinwick" to "Pellinwick, the toll keeper's son, ran off with the ledger.",
        "zandrethil" to "The flood carried away the house of old Zandrethil.",
        "morrowgate" to "Brindlecove steered the ferry towards the town of Morrowgate.",
        "vexholm" to "On the far bank stood the tower of Vexholm.",
        "carradune" to "There, at last, Brindlecove met his sister Carradune.",
    )

    /** What part [part] says, phrase by phrase, as the recogniser wrote it (artefacts and all). */
    fun texts(part: Int): List<String> {
        val number = listOf("one", "two", "three", "four")[part]
        val out = ArrayList<String>()
        out += "Chapter $number of The Lantern Ferry. This is a LibriVox recording. All LibriVox recordings are in the public domain."
        out += "For more information or to volunteer, please visit librivox.org."
        out += "Read by Anna Field."
        out += "[MUSIC]"
        out += "${titles[part]}."
        while (out.size < 30) {
            val i = out.size
            val fact = facts.entries.firstOrNull { it.value == (part to i) }?.key
            out += when {
                fact != null -> planted.getValue(fact)
                i == 13 -> "[BLANK_AUDIO]"
                // A name heard before, again, in a later part: who is this? has something to find.
                i == 15 && part > 0 -> "Brindlecove remembered the heron."
                else -> "${filler[(i + part) % filler.size]} Line ${part + 1}.$i."
            }
            // The recogniser's loop: the line heard twice.
            if (i == 17) out += out.last()
        }
        out += "End of chapter $number."
        return out
    }

    fun phrases(part: Int, upTo: Int = Int.MAX_VALUE): List<Phrase> =
        texts(part).take(upTo).mapIndexed { i, t -> Phrase(start(i), start(i) + 3000, t) }

    fun start(i: Int): Long = 4000L * i + 2000L * (i / 10)
    fun end(i: Int): Long = start(i) + 3000
    fun length(part: Int): Long = end(texts(part).size - 1) + 1000

    fun audio(part: Int, variant: Int = 0) = AudioIdentity(1_000_000L + part, "%040x".format(part + 1 + 100 * variant))

    /** Part [part]'s transcript: complete, or with its first [upTo] phrases heard. */
    fun part(part: Int, upTo: Int? = null, model: SpeechModel = base, audio: AudioIdentity = audio(part)): PartTranscript {
        val ps = phrases(part, upTo ?: Int.MAX_VALUE)
        val complete = upTo == null
        val through = if (complete) length(part) else ps.lastOrNull()?.endMs ?: 0
        return PartTranscript(RECORDING, part, "lantern_${part + 1}.mp3", audio, if (complete) length(part) else null, model, "en", null, through, complete, ps)
    }

    /** The recording's transcript from [parts] (by default every part, complete). */
    fun transcript(parts: List<PartTranscript> = (0..3).map { part(it) }): RecordingTranscript =
        RecordingTranscript.of(RECORDING, 4, parts) { null }

    fun cut(t: RecordingTranscript, part: Int, ms: Long): BookSoFar = BookSoFar.cut(t, TranscriptPlace(part, ms), titles::getOrNull)!!

    /** Whether phrase [i] of [part] ended at or before the place ([placePart], [ms]): it was heard. */
    fun heard(part: Int, i: Int, placePart: Int, ms: Long) = part < placePart || (part == placePart && end(i) <= ms)

    /** The facts not yet heard at the place. */
    fun laterThan(placePart: Int, ms: Long): List<String> = facts.filter { (_, at) -> !heard(at.first, at.second, placePart, ms) }.keys.sorted()

    /** Places to try in part [part]: in the middle of each phrase, a millisecond before its end, at its end, and in the pause after it. */
    fun places(part: Int): List<Long> = texts(part).indices.flatMap { i -> listOf((start(i) + end(i)) / 2, end(i) - 1, end(i), end(i) + 500) }
}
