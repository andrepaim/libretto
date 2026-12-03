package libretto.core.companion

import libretto.core.transcript.Phrase
import libretto.importer.Norm

/**
 * What is taken out of a transcript before any of it is sent to the model (docs/formats.md
 * section 14, "What is sent of a transcript"). Only what is plainly not the book is taken out:
 *
 * - **the recogniser's tags** for what is not speech: anything in square brackets
 *   (`[BLANK_AUDIO]`, `[MUSIC]`, `[ Silence ]`), a bracket `( )` or a pair of stars `* *` whose
 *   words name a sound (`(music playing)`, `*sighs*`) or are all capitals (`(SOUND)`), and music
 *   signs. A phrase left with no letter or digit is dropped;
 * - **LibriVox's notice** read aloud: a sentence that names LibriVox (also as the recogniser
 *   mishears it, "Libri Vox"), says "public domain", "to volunteer" or "please visit", or begins
 *   "Recording by" or "Recorded by"; and, in the first [NOTICE_WINDOW_MS] of a part, one that
 *   begins "Read by", "Reading by" or "For more information". What is read with it (the
 *   chapter's title, "End of chapter three") stays;
 * - **repeats**: a sentence said again at once inside a phrase is kept once, and a phrase whose
 *   words are those of the phrase kept just before it (the recogniser's loop) is dropped.
 *
 * Every rule looks only at the phrase and the one kept before it, so the rows of a part that only
 * grows stay the same, and so do the recaps made from them.
 */
internal object TranscriptCleaning {
    /** The start of a part, where LibriVox's notice and the reader's name are read. */
    const val NOTICE_WINDOW_MS = 90_000L

    private val SQUARE = Regex("""\[[^\[\]]*]""")
    private val ROUND = Regex("""\(([^()]*)\)""")
    private val STARS = Regex("""\*([^*]{1,40})\*""")
    private val MUSIC_SIGNS = Regex("[♩♪♫♬🎵🎶]")
    private val SPACES = Regex("""\s+""")
    private val SPACE_BEFORE_MARK = Regex("""\s+([,.;:!?])""")
    private val SENTENCE_END = Regex("""(?<=[.!?…]["'”’)]?)\s+""")
    private val SOUNDS = listOf(
        "music", "silence", "blank", "applause", "laugh", "sigh", "cough", "noise", "inaudible", "static", "sound",
        "speaking", "foreign", "indistinct", "breath", "clap", "chime", "bell ring", "birds", "wind blow", "audio",
    )
    private val LIBRIVOX = Regex("""libr[aeiy]\s*-?\s*v[ao]x""")
    private val ANYWHERE = listOf("public domain", "to volunteer", "please visit")
    private val ANYWHERE_START = listOf("recording by", "recorded by")
    private val AT_START = listOf("read by", "reading by", "for more information")

    private fun isTag(inner: String): Boolean {
        val s = inner.trim()
        if (s.isEmpty()) return true
        val lower = s.lowercase()
        if (SOUNDS.any { it in lower }) return true
        return s.any { it.isLetter() } && s.none { it.isLowerCase() }
    }

    /** [text] of a phrase that starts [startMs] into its part, without what is not the book; null when nothing is left. */
    fun phrase(text: String, startMs: Long): String? {
        var s = SQUARE.replace(text, " ")
        s = ROUND.replace(s) { m -> if (isTag(m.groupValues[1])) " " else m.value }
        s = STARS.replace(s) { m -> if (isTag(m.groupValues[1])) " " else m.value }
        s = MUSIC_SIGNS.replace(s, " ")
        s = SPACE_BEFORE_MARK.replace(SPACES.replace(s, " "), "$1").trim()
        val kept = ArrayList<String>()
        var last: List<String>? = null
        for (sentence in s.split(SENTENCE_END)) {
            val t = sentence.trim()
            if (t.isEmpty() || isNotice(t, startMs)) continue
            val words = Norm.words(t)
            if (words.isNotEmpty() && words == last) continue
            kept += t
            last = words
        }
        val out = kept.joinToString(" ")
        return out.takeIf { o -> o.any { it.isLetterOrDigit() } }
    }

    private fun isNotice(sentence: String, startMs: Long): Boolean {
        val lower = sentence.lowercase()
        if (LIBRIVOX.containsMatchIn(lower) || ANYWHERE.any { it in lower }) return true
        val opening = lower.trimStart { !it.isLetter() }
        if (ANYWHERE_START.any { opening.startsWith(it) }) return true
        return startMs < NOTICE_WINDOW_MS && AT_START.any { opening.startsWith(it) }
    }

    /** The phrases of one part that are sent, each with its index in the part, cleaned; in order. */
    fun rows(phrases: List<Phrase>): List<Pair<Int, String>> {
        val out = ArrayList<Pair<Int, String>>()
        var last: List<String>? = null
        for ((i, p) in phrases.withIndex()) {
            val t = phrase(p.text, p.startMs) ?: continue
            val words = Norm.words(t)
            if (words == last) continue
            out += i to t
            last = words
        }
        return out
    }
}
