package libretto.core.transcript

/**
 * What whisper.cpp writes that is not speech, and is neither shown nor kept: its tags in square
 * brackets (`[BLANK_AUDIO]`, `[MUSIC]`, `[ Silence ]`), a phrase that is only a described sound in
 * round brackets or stars (`(upbeat music)`, `*laughs*`), music signs (`♪`), its speaker-change
 * mark (`>>`), and a phrase left with no letter or digit at all.
 *
 * Round brackets and stars inside speech stay ("He said (to no one) that…"): only a phrase that
 * is nothing but such a sound goes. Used by the app before a window is kept, and by any screen
 * or request that reads phrases kept before.
 */
object RecogniserTags {
    private val SQUARE = Regex("""\[[^\[\]]*]""")
    private val ROUND = Regex("""\([^()]*\)""")
    private val STARS = Regex("""\*[^*]+\*""")
    private val MUSIC = Regex("[♪♫♬]")
    private val SPEAKER = Regex("""(^|\s)>>(\s|$)""")
    private val SPACES = Regex("""\s+""")

    /** [text] without the recogniser's tags, its spaces tidied; null when nothing is left to show. */
    fun clean(text: String): String? {
        var t = SQUARE.replace(text, " ")
        t = MUSIC.replace(t, " ")
        t = SPEAKER.replace(t, " ")
        t = SPACES.replace(t, " ").trim()
        if (!hasWords(t)) return null
        // A phrase that is nothing but described sounds: "(music)", "*sighs*", "- (laughs)".
        if (!hasWords(STARS.replace(ROUND.replace(t, " "), " "))) return null
        return t
    }

    /** Whether [phrase] has anything to show. */
    fun shown(phrase: Phrase): Boolean = clean(phrase.text) != null

    private fun hasWords(t: String): Boolean = t.any { it.isLetterOrDigit() }
}
