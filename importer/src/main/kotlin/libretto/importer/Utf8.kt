package libretto.importer

/**
 * Strict UTF-8, written out so that no platform character set is involved: a desktop JVM and
 * Android implement theirs differently, and malformed input is where decoders differ most.
 *
 * Well-formed means the definition of the Unicode standard (table 3-7): no overlong forms, no
 * surrogates, nothing above U+10FFFF, no stray or missing continuation bytes.
 */
internal object Utf8 {
    /** The text of [bytes], or null when they are not well-formed UTF-8. */
    fun decode(bytes: ByteArray): String? {
        val out = StringBuilder(bytes.size)
        var i = 0
        val n = bytes.size
        while (i < n) {
            val b0 = bytes[i].toInt() and 0xFF
            if (b0 < 0x80) {
                out.append(b0.toChar())
                i++
                continue
            }
            val need: Int
            var lo = 0x80
            var hi = 0xBF
            var cp: Int
            when (b0) {
                in 0xC2..0xDF -> { need = 1; cp = b0 and 0x1F }
                0xE0 -> { need = 2; cp = 0; lo = 0xA0 }
                in 0xE1..0xEC, 0xEE, 0xEF -> { need = 2; cp = b0 and 0x0F }
                0xED -> { need = 2; cp = 0x0D; hi = 0x9F }
                0xF0 -> { need = 3; cp = 0; lo = 0x90 }
                in 0xF1..0xF3 -> { need = 3; cp = b0 and 0x07 }
                0xF4 -> { need = 3; cp = 4; hi = 0x8F }
                else -> return null
            }
            if (i + need >= n) return null
            for (k in 1..need) {
                val b = bytes[i + k].toInt() and 0xFF
                if (b < lo || b > hi) return null
                lo = 0x80
                hi = 0xBF
                cp = (cp shl 6) or (b and 0x3F)
            }
            Chars.appendCode(out, cp)
            i += need + 1
        }
        return out.toString()
    }

    /** [s] as UTF-8. A lone surrogate, which a decoded source can never contain, is an error. */
    fun encode(s: String): ByteArray {
        val out = java.io.ByteArrayOutputStream(s.length + s.length / 4)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            var cp = c.code
            if (c in '\uD800'..'\uDFFF') {
                cp = Chars.codeAt(s, i)
                require(cp >= 0x10000) { "lone surrogate at $i" }
            }
            when {
                cp < 0x80 -> out.write(cp)
                cp < 0x800 -> {
                    out.write(0xC0 or (cp shr 6))
                    out.write(0x80 or (cp and 0x3F))
                }
                cp < 0x10000 -> {
                    out.write(0xE0 or (cp shr 12))
                    out.write(0x80 or ((cp shr 6) and 0x3F))
                    out.write(0x80 or (cp and 0x3F))
                }
                else -> {
                    out.write(0xF0 or (cp shr 18))
                    out.write(0x80 or ((cp shr 12) and 0x3F))
                    out.write(0x80 or ((cp shr 6) and 0x3F))
                    out.write(0x80 or (cp and 0x3F))
                }
            }
            i += Chars.charCount(cp)
        }
        return out.toByteArray()
    }
}
