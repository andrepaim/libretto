package io.github.andrepaim.libretto.library

import java.text.Normalizer
import java.util.Locale

/**
 * Text as search compares it: lower case, without accents, punctuation as spaces. "Misérables"
 * and "miserables" are the same word.
 */
fun fold(s: String): String =
    Normalizer.normalize(s, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").lowercase(Locale.ROOT)
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
