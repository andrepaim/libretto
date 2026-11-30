package libretto.importer

/**
 * Every character test the importer makes, from its own Unicode data ([UnicodeTables], Unicode
 * [UnicodeTables.VERSION]) and never from the platform's: `Character.getType`, `isLetter`,
 * `lowercase` and `java.text.Normalizer` follow the Unicode version of the runtime, which differs
 * between a desktop JVM and each Android release. `PlatformIndependenceTest` fails if one of
 * them is used anywhere in the importer.
 *
 * Everything else in the importer compares characters with explicit literals.
 */
internal object Chars {
    private const val NONE: Byte = 0
    private const val UPPER: Byte = 1
    private const val LOWER: Byte = 2
    private const val OTHER: Byte = 3
    private const val DIGIT: Byte = 4

    private val starts: IntArray
    private val ends: IntArray
    private val classes: ByteArray

    /** The class of every code point of the Basic Multilingual Plane, for a quick lookup. */
    private val bmp = ByteArray(0x10000)

    init {
        val s = ArrayList<Int>()
        val e = ArrayList<Int>()
        val k = ArrayList<Byte>()
        for (chunk in UnicodeTables.RANGES) {
            var p = 0
            while (p < chunk.length) {
                val c1 = chunk.indexOf(',', p)
                val c2 = chunk.indexOf(',', c1 + 1)
                val end = chunk.indexOf(';', c2 + 1)
                s.add(hex(chunk, p, c1))
                e.add(hex(chunk, c1 + 1, c2))
                k.add(
                    when (chunk[c2 + 1]) {
                        'U' -> UPPER
                        'L' -> LOWER
                        'O' -> OTHER
                        'D' -> DIGIT
                        else -> error("bad class in UnicodeTables")
                    },
                )
                p = end + 1
            }
        }
        starts = s.toIntArray()
        ends = e.toIntArray()
        classes = k.toByteArray()
        for (r in starts.indices) {
            if (starts[r] > 0xFFFF) break
            for (c in starts[r]..minOf(ends[r], 0xFFFF)) bmp[c] = classes[r]
        }
    }

    /** A hexadecimal number written in ASCII, `s[from, to)`. */
    fun hex(s: String, from: Int, to: Int): Int {
        var v = 0
        for (p in from until to) {
            val c = s[p]
            v = v * 16 + when (c) {
                in '0'..'9' -> c - '0'
                in 'A'..'F' -> c - 'A' + 10
                in 'a'..'f' -> c - 'a' + 10
                else -> error("bad hex digit")
            }
        }
        return v
    }

    private fun classOf(codePoint: Int): Byte {
        if (codePoint < 0) return NONE
        if (codePoint <= 0xFFFF) return bmp[codePoint]
        var lo = 0
        var hi = starts.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            when {
                codePoint < starts[mid] -> hi = mid - 1
                codePoint > ends[mid] -> lo = mid + 1
                else -> return classes[mid]
            }
        }
        return NONE
    }

    /** Rule N1: a Unicode letter (general category L*) or a decimal digit (Nd). */
    fun isWordChar(codePoint: Int): Boolean = classOf(codePoint) != NONE

    fun isLetter(codePoint: Int): Boolean {
        val k = classOf(codePoint)
        return k == UPPER || k == LOWER || k == OTHER
    }

    /** An upper-case or title-case letter (Lu, Lt). */
    fun isUpper(codePoint: Int): Boolean = classOf(codePoint) == UPPER

    /** A lower-case letter (Ll). */
    fun isLower(codePoint: Int): Boolean = classOf(codePoint) == LOWER

    /** A decimal digit of any script (Nd). */
    fun isDigit(codePoint: Int): Boolean = classOf(codePoint) == DIGIT

    fun isAsciiDigit(c: Char): Boolean = c in '0'..'9'

    fun isAsciiUpper(c: Char): Boolean = c in 'A'..'Z'

    fun isAsciiLower(c: Char): Boolean = c in 'a'..'z'

    /** Horizontal white space as it occurs in Gutenberg plain text. Fixed list, no Unicode lookup. */
    fun isSpace(c: Char): Boolean = c == ' ' || c == '\t' || c == ' ' || c == '\u000B' || c == '\u000C'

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

    /** The number of UTF-16 code units [codePoint] takes. */
    fun charCount(codePoint: Int): Int = if (codePoint >= 0x10000) 2 else 1

    /** The code point at [i]: a surrogate pair is read as one. */
    fun codeAt(s: CharSequence, i: Int): Int {
        val hi = s[i]
        if (hi in '\uD800'..'\uDBFF' && i + 1 < s.length) {
            val lo = s[i + 1]
            if (lo in '\uDC00'..'\uDFFF') return 0x10000 + ((hi.code - 0xD800) shl 10) + (lo.code - 0xDC00)
        }
        return hi.code
    }

    fun appendCode(b: StringBuilder, codePoint: Int) {
        if (codePoint < 0x10000) {
            b.append(codePoint.toChar())
        } else {
            val v = codePoint - 0x10000
            b.append((0xD800 + (v shr 10)).toChar()).append((0xDC00 + (v and 0x3FF)).toChar())
        }
    }
}
