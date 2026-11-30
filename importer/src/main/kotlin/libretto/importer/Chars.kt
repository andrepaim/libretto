package libretto.importer

/**
 * Every character test the importer makes. This is the only file that consults the platform's
 * Unicode tables (`Character.getType`), so a desktop/Android comparison needs to look only here,
 * plus `java.text.Normalizer` and `String.lowercase()` in [Norm].
 *
 * Everything else in the importer compares characters with explicit literals.
 */
internal object Chars {
    /** Rule N1: a Unicode letter (general category L*) or a decimal digit (Nd). */
    fun isWordChar(codePoint: Int): Boolean = when (Character.getType(codePoint)) {
        Character.UPPERCASE_LETTER.toInt(),
        Character.LOWERCASE_LETTER.toInt(),
        Character.TITLECASE_LETTER.toInt(),
        Character.MODIFIER_LETTER.toInt(),
        Character.OTHER_LETTER.toInt(),
        Character.DECIMAL_DIGIT_NUMBER.toInt() -> true
        else -> false
    }

    fun isLetter(codePoint: Int): Boolean = isWordChar(codePoint) && !isDigit(codePoint)

    fun isUpper(codePoint: Int): Boolean =
        Character.getType(codePoint) == Character.UPPERCASE_LETTER.toInt() ||
            Character.getType(codePoint) == Character.TITLECASE_LETTER.toInt()

    fun isLower(codePoint: Int): Boolean = Character.getType(codePoint) == Character.LOWERCASE_LETTER.toInt()

    fun isDigit(codePoint: Int): Boolean = Character.getType(codePoint) == Character.DECIMAL_DIGIT_NUMBER.toInt()

    fun isAsciiDigit(c: Char): Boolean = c in '0'..'9'

    fun isAsciiUpper(c: Char): Boolean = c in 'A'..'Z'

    fun isAsciiLower(c: Char): Boolean = c in 'a'..'z'

    /** Horizontal white space as it occurs in Gutenberg plain text. Fixed list, no Unicode lookup. */
    fun isSpace(c: Char): Boolean = c == ' ' || c == '\t' || c == ' ' || c == '\u000B' || c == '\u000C'

    /** [s] without leading and trailing [isSpace] characters. */
    fun trim(s: String): String {
        var a = 0
        var b = s.length
        while (a < b && isSpace(s[a])) a++
        while (b > a && isSpace(s[b - 1])) b--
        return s.substring(a, b)
    }

    fun leadingSpaces(s: String): Int {
        var a = 0
        while (a < s.length && isSpace(s[a])) a++
        return a
    }

    /** ASCII-only upper-casing, for matching marker words without locale or Unicode tables. */
    fun asciiUpper(s: String): String {
        val b = StringBuilder(s.length)
        for (c in s) b.append(if (c in 'a'..'z') c - 32 else c)
        return b.toString()
    }
}
