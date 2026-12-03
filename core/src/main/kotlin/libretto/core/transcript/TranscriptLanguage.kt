package libretto.core.transcript

/**
 * The language a recording's transcript is made in: the catalog's language (LibriVox names it in
 * English, `"English"`, `"Portuguese"`, `"Multilingual"`) as the code the recogniser takes
 * (whisper.cpp's two-letter codes, three for Hawaiian), or null for "detect it".
 *
 * Every name in the catalog copy of 30 November 2026 is mapped. Null for a recording of several
 * languages, and for a language the small models do not know (Esperanto, Church Slavonic, Old
 * English, Dholuo, Cebuano, Irish). Two readings, each could be overruled: Ancient Greek is
 * recognised as Greek, Middle English as English. Cantonese is recognised as Chinese, since the
 * Tiny and Base models have no Cantonese of their own (`yue` came with large-v3).
 */
object TranscriptLanguage {
    /** whisper.cpp's languages in the Tiny and Base models: code to English name. */
    private val WHISPER = linkedMapOf(
        "en" to "english", "zh" to "chinese", "de" to "german", "es" to "spanish", "ru" to "russian",
        "ko" to "korean", "fr" to "french", "ja" to "japanese", "pt" to "portuguese", "tr" to "turkish",
        "pl" to "polish", "ca" to "catalan", "nl" to "dutch", "ar" to "arabic", "sv" to "swedish",
        "it" to "italian", "id" to "indonesian", "hi" to "hindi", "fi" to "finnish", "vi" to "vietnamese",
        "he" to "hebrew", "uk" to "ukrainian", "el" to "greek", "ms" to "malay", "cs" to "czech",
        "ro" to "romanian", "da" to "danish", "hu" to "hungarian", "ta" to "tamil", "no" to "norwegian",
        "th" to "thai", "ur" to "urdu", "hr" to "croatian", "bg" to "bulgarian", "lt" to "lithuanian",
        "la" to "latin", "mi" to "maori", "ml" to "malayalam", "cy" to "welsh", "sk" to "slovak",
        "te" to "telugu", "fa" to "persian", "lv" to "latvian", "bn" to "bengali", "sr" to "serbian",
        "az" to "azerbaijani", "sl" to "slovenian", "kn" to "kannada", "et" to "estonian", "mk" to "macedonian",
        "br" to "breton", "eu" to "basque", "is" to "icelandic", "hy" to "armenian", "ne" to "nepali",
        "mn" to "mongolian", "bs" to "bosnian", "kk" to "kazakh", "sq" to "albanian", "sw" to "swahili",
        "gl" to "galician", "mr" to "marathi", "pa" to "punjabi", "si" to "sinhala", "km" to "khmer",
        "sn" to "shona", "yo" to "yoruba", "so" to "somali", "af" to "afrikaans", "oc" to "occitan",
        "ka" to "georgian", "be" to "belarusian", "tg" to "tajik", "sd" to "sindhi", "gu" to "gujarati",
        "am" to "amharic", "yi" to "yiddish", "lo" to "lao", "uz" to "uzbek", "fo" to "faroese",
        "ht" to "haitian creole", "ps" to "pashto", "tk" to "turkmen", "nn" to "nynorsk", "mt" to "maltese",
        "sa" to "sanskrit", "lb" to "luxembourgish", "my" to "myanmar", "bo" to "tibetan", "tl" to "tagalog",
        "mg" to "malagasy", "as" to "assamese", "tt" to "tatar", "haw" to "hawaiian", "ln" to "lingala",
        "ha" to "hausa", "ba" to "bashkir", "jw" to "javanese", "su" to "sundanese",
    )

    private val BY_NAME = WHISPER.entries.associate { (code, name) -> name to code }

    /** The catalog's names that are not whisper's own English names, and a few names in the language itself. */
    private val OTHER_NAMES = mapOf(
        "ancient greek" to "el",
        "middle english" to "en",
        "cantonese chinese" to "zh",
        "cantonese" to "zh",
        "mandarin" to "zh",
        "persian/farsi" to "fa",
        "farsi" to "fa",
        "norwegian bokmål" to "no",
        "filipino" to "tl",
        "deutsch" to "de",
        "français" to "fr",
        "español" to "es",
        "português" to "pt",
        "italiano" to "it",
        "nederlands" to "nl",
        "русский" to "ru",
    )

    /** The recogniser's code for [catalog] (a language name or a code), or null: let it detect the language. */
    fun code(catalog: String?): String? {
        val s = catalog?.trim()?.lowercase() ?: return null
        if (s.isEmpty()) return null
        if (s in WHISPER) return s
        BY_NAME[s]?.let { return it }
        OTHER_NAMES[s]?.let { return it }
        // A tag with a region ("pt-BR", "en_GB"): its language.
        val base = s.substringBefore('-').substringBefore('_')
        if (base != s && base in WHISPER) return base
        return null
    }
}
