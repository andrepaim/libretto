package libretto.importer

/** The book's lines between the Project Gutenberg markers, and the marker lines themselves. */
internal class Body(val lines: List<String>, val notices: List<String>, val title: String? = null)

/** Decoding and removal of the Project Gutenberg header, footer and licence. */
internal object Gutenberg {
    /** The decoded text, and the character set it was read in. */
    class Decoded(val text: String, val charset: String)

    /**
     * Strict UTF-8: malformed bytes are an error rather than a replacement character, because
     * replacement is where decoders on different platforms are most likely to differ ([Utf8]). A leading
     * byte order mark is dropped and every line ending becomes `\n`.
     *
     * One exception, decided for importer 0.3.0: a file that is not valid UTF-8 but whose own
     * header declares ASCII or ISO-8859-1 (`Character set encoding: ASCII`, `ISO-646-US (US-ASCII)`,
     * `ISO-8859-1`, `ISO Latin-1`, `Windows-1252`) is read as Windows-1252 ([windows1252]). Such
     * files are old Project Gutenberg practice (Gutenberg 21040 declares ASCII and holds two bytes
     * `0xE9`, a Latin-1 "é"): a byte above 0x7F cannot be ASCII, so the declaration is wrong in
     * any case, and Latin-1 is what these files hold. Windows-1252 rather than ISO-8859-1 because
     * the two agree on every printable character and differ only on 0x80 to 0x9F, which are
     * control characters in ISO-8859-1 that no book uses and quotation marks and dashes in
     * Windows-1252 that such files do hold. The rule depends only on the bytes. A file that
     * declares UTF-8, or nothing, and is not valid UTF-8 is still refused.
     */
    fun decode(bytes: ByteArray): Decoded {
        var charset = "UTF-8"
        var text = Utf8.decode(bytes)
        if (text == null) {
            val single = windows1252(bytes)
            val declared = single?.let { declaredEncoding(it) }
            if (single == null || declared == null || !readAsWindows1252(declared)) {
                throw ImportException("the source is not valid UTF-8" + if (declared != null) " (it declares $declared)" else "")
            }
            text = single
            charset = "Windows-1252"
        }
        val out = StringBuilder(text.length)
        var i = if (text.startsWith("﻿")) 1 else 0
        while (i < text.length) {
            val c = text[i]
            if (c == '\r') {
                out.append('\n')
                if (i + 1 < text.length && text[i + 1] == '\n') i++
            } else {
                out.append(c)
            }
            i++
        }
        return Decoded(out.toString(), charset)
    }

    /** Windows-1252 at 0x80 to 0x9F; 0 where it has no character. */
    private val cp1252High = intArrayOf(
        0x20AC, 0, 0x201A, 0x0192, 0x201E, 0x2026, 0x2020, 0x2021, 0x02C6, 0x2030, 0x0160, 0x2039, 0x0152, 0, 0x017D, 0,
        0, 0x2018, 0x2019, 0x201C, 0x201D, 0x2022, 0x2013, 0x2014, 0x02DC, 0x2122, 0x0161, 0x203A, 0x0153, 0, 0x017E, 0x0178,
    )

    /** [bytes] as Windows-1252, or null when one of the five bytes it leaves undefined occurs. */
    fun windows1252(bytes: ByteArray): String? {
        val out = StringBuilder(bytes.size)
        for (byte in bytes) {
            val b = byte.toInt() and 0xFF
            if (b in 0x80..0x9F) {
                val c = cp1252High[b - 0x80]
                if (c == 0) return null
                out.append(c.toChar())
            } else {
                out.append(b.toChar())
            }
        }
        return out.toString()
    }

    /** The value of the header's `Character set encoding:` line, looked for before the start marker. */
    private fun declaredEncoding(text: String): String? {
        for (raw in splitLines(text)) {
            // Lines end in "\n"; a file with Windows line endings leaves a "\r" here, which is not
            // part of the name (the comparison is exact since #112).
            val line = if (raw.endsWith('\r')) raw.substring(0, raw.length - 1) else raw
            val t = collapse(Chars.trim(line))
            if (isStart(t) || isOldStart(t)) return null
            val u = Chars.asciiUpper(t)
            if (u.startsWith("CHARACTER SET ENCODING:")) return Chars.trim(t.substring("CHARACTER SET ENCODING:".length))
        }
        return null
    }

    /**
     * The names of ASCII, ISO-646-US, ISO-8859-1 (Latin-1) and Windows-1252 a header may declare,
     * in capitals with single spaces. Any other name, ISO-8859-15 or Latin-10 included, is refused.
     */
    private val windows1252Names = setOf(
        "ASCII", "US-ASCII", "US ASCII", "ISO-646", "ISO-646-US", "ISO646-US",
        "ISO-8859-1", "ISO8859-1", "ISO 8859-1", "ISO-LATIN-1", "ISO LATIN-1", "ISO LATIN 1", "LATIN-1", "LATIN1", "LATIN 1",
        "WINDOWS-1252", "WINDOWS 1252", "CP1252", "CP-1252",
    )

    /**
     * Whether the declared character set is read as Windows-1252: its name, what comes before a
     * note (`(`, `;` or `,`), is one of [windows1252Names]. A note is not read, so a declaration
     * like `Shift_JIS (ASCII compatible)` is refused.
     */
    private fun readAsWindows1252(declared: String): Boolean {
        val u = Chars.asciiUpper(declared)
        val cut = u.indexOfFirst { it == '(' || it == ';' || it == ',' }
        val name = collapse(Chars.trim(if (cut >= 0) u.substring(0, cut) else u))
        return name in windows1252Names
    }

    fun splitLines(text: String): List<String> {
        val lines = ArrayList<String>()
        var start = 0
        for (i in text.indices) {
            if (text[i] == '\n') {
                lines.add(text.substring(start, i))
                start = i + 1
            }
        }
        if (start < text.length) lines.add(text.substring(start))
        return lines
    }

    private val startPhrases = listOf("START OF THE PROJECT GUTENBERG", "START OF THIS PROJECT GUTENBERG", "START OF PROJECT GUTENBERG")
    private val endPhrases = listOf("END OF THE PROJECT GUTENBERG", "END OF THIS PROJECT GUTENBERG", "END OF PROJECT GUTENBERG")

    /** A marker line, possibly wrapped over up to three lines: its text and the number of lines it takes. */
    private class Marker(val text: String, val lineCount: Int)

    /**
     * Current files wrap a long marker (`*** START OF THE PROJECT GUTENBERG EBOOK THE ADVENTURES
     * OF SHERLOCK` / `HOLMES ***`), so a line that opens with asterisks but does not close with
     * them is joined with the next lines until one does.
     */
    private fun markerAt(lines: List<String>, index: Int): Marker {
        val first = collapse(Chars.trim(lines[index]))
        if (!first.startsWith("***") || first.endsWith("***")) return Marker(first, 1)
        var text = first
        var count = 1
        while (count < 3 && index + count < lines.size) {
            val next = collapse(Chars.trim(lines[index + count]))
            if (next.isEmpty()) break
            text = "$text $next"
            count++
            if (next.endsWith("***")) return Marker(text, count)
        }
        return Marker(first, 1)
    }

    private fun isStart(marker: String): Boolean {
        val u = Chars.asciiUpper(marker)
        return u.startsWith("*") && startPhrases.any { u.contains(it) }
    }

    /** The pre-2003 header ends with this line, and the book starts after it. */
    private fun isOldStart(marker: String): Boolean {
        // `*END*THE SMALL PRINT! ...`, and in some files of 2001 `*END THE SMALL PRINT! ...` (Gutenberg 3555).
        val u = Chars.asciiUpper(marker)
        return u.contains("END*THE SMALL PRINT") || u.contains("*END THE SMALL PRINT")
    }

    private fun isEnd(marker: String): Boolean {
        val u = Chars.asciiUpper(marker)
        var a = 0
        while (a < u.length && u[a] == '*') a++
        val rest = Chars.trim(u.substring(a))
        return endPhrases.any { rest.startsWith(it) }
    }

    fun strip(lines: List<String>): Body {
        var start = -1
        var startMarker: Marker? = null
        for (i in lines.indices) {
            val m = markerAt(lines, i)
            if (isStart(m.text)) {
                start = i
                startMarker = m
                break
            }
        }
        if (start < 0) {
            for (i in lines.indices) {
                val m = markerAt(lines, i)
                if (isOldStart(m.text)) {
                    start = i
                    startMarker = m
                    break
                }
            }
        }
        if (start < 0 || startMarker == null) throw ImportException("no Project Gutenberg start marker found")
        val bodyStart = start + startMarker.lineCount
        val notices = arrayListOf(startMarker.text)

        // The first end marker cuts the book. The marker lines directly after it (an old
        // "End of the Project Gutenberg EBook of ..." line is followed by "*** END OF ... ***")
        // are kept as notices too; everything after them is licence.
        var end = lines.size
        var i = bodyStart
        while (i < lines.size) {
            val m = markerAt(lines, i)
            if (isEnd(m.text)) {
                end = i
                notices.add(m.text)
                var j = i + m.lineCount
                while (j < lines.size) {
                    if (Chars.trim(lines[j]).isEmpty()) {
                        j++
                        continue
                    }
                    val next = markerAt(lines, j)
                    if (!isEnd(next.text)) break
                    notices.add(next.text)
                    j += next.lineCount
                }
                break
            }
            i += 1
        }
        return Body(lines.subList(bodyStart, end), notices, headerTitle(lines, start))
    }

    /**
     * The book's title as the header before the start marker gives it (`Title: Bunner Sisters`),
     * with a continuation line joined (`Title: A Deal in Wheat` / `       And Other Stories ...`
     * gives `A Deal in Wheat; And Other Stories ...`), or null.
     */
    private fun headerTitle(lines: List<String>, start: Int): String? {
        for (i in 0 until start) {
            val t = collapse(Chars.trim(lines[i]))
            if (!Chars.asciiUpper(t).startsWith("TITLE:")) continue
            var title = Chars.trim(t.substring("TITLE:".length))
            var j = i + 1
            while (j < start && lines[j].isNotEmpty() && Chars.isSpace(lines[j][0]) && Chars.trim(lines[j]).isNotEmpty()) {
                title = title + "; " + collapse(Chars.trim(lines[j]))
                j++
            }
            return title.ifEmpty { null }
        }
        return null
    }

    /** Runs of [Chars.isSpace] become one space. */
    fun collapse(s: String): String {
        val b = StringBuilder(s.length)
        var space = false
        for (c in s) {
            if (Chars.isSpace(c)) {
                space = true
            } else {
                if (space && b.isNotEmpty()) b.append(' ')
                space = false
                b.append(c)
            }
        }
        return b.toString()
    }
}
