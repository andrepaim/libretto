package libretto.core.transcript

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The catalog's language names, mapped to the recogniser's codes; anything else is left to detection. */
class TranscriptLanguageTest {
    @Test fun everyLanguageTheCatalogHolds() {
        // The 49 names in the catalog copy of 30 November 2026, and what each gives.
        val expected = mapOf(
            "English" to "en", "German" to "de", "Spanish" to "es", "French" to "fr", "Dutch" to "nl",
            "Multilingual" to null, "Portuguese" to "pt", "Italian" to "it", "Russian" to "ru",
            "Ancient Greek" to "el", "Japanese" to "ja", "Greek" to "el", "Polish" to "pl", "Chinese" to "zh",
            "Hebrew" to "he", "Latin" to "la", "Finnish" to "fi", "Swedish" to "sv", "Catalan" to "ca",
            "Danish" to "da", "Esperanto" to null, "Church Slavonic" to null, "Bulgarian" to "bg",
            "Tagalog" to "tl", "Ukrainian" to "uk", "Middle English" to "en", "Arabic" to "ar", "Korean" to "ko",
            "Romanian" to "ro", "Hungarian" to "hu", "Tamil" to "ta", "Hindi" to "hi", "Old English" to null,
            "Latvian" to "lv", "Urdu" to "ur", "Javanese" to "jw", "Indonesian" to "id", "Dholuo/Luo" to null,
            "Persian/Farsi" to "fa", "Bisaya/Cebuano" to null, "Maori" to "mi", "Telugu" to "te",
            "Norwegian" to "no", "Croatian" to "hr", "Cantonese Chinese" to "zh", "Czech" to "cs",
            "Luxembourgish" to "lb", "Macedonian" to "mk", "Irish" to null,
        )
        assertEquals(49, expected.size)
        for ((name, code) in expected) assertEquals(name, code, TranscriptLanguage.code(name))
    }

    @Test fun codesAndOtherSpellings() {
        assertEquals("en", TranscriptLanguage.code("en"))
        assertEquals("pt", TranscriptLanguage.code(" PT "))
        assertEquals("pt", TranscriptLanguage.code("portuguese"))
        assertEquals("pt", TranscriptLanguage.code("pt-BR"))
        assertEquals("de", TranscriptLanguage.code("Deutsch"))
        assertEquals("fr", TranscriptLanguage.code("Français"))
        assertEquals("es", TranscriptLanguage.code("Español"))
        assertEquals("haw", TranscriptLanguage.code("Hawaiian"))
        assertNull(TranscriptLanguage.code(null))
        assertNull(TranscriptLanguage.code(""))
        assertNull(TranscriptLanguage.code("Klingon"))
        assertNull(TranscriptLanguage.code("xx"))
        assertNull("Cantonese's own code is not in the small models", TranscriptLanguage.code("yue"))
    }
}
