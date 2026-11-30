package libretto.importer

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/** The book's lines between the Project Gutenberg markers, and the marker lines themselves. */
internal class Body(val lines: List<String>, val notices: List<String>)

/** Decoding and removal of the Project Gutenberg header, footer and licence. */
internal object Gutenberg {
    /**
     * Strict UTF-8: malformed bytes are an error rather than a replacement character, because
     * replacement is where decoders on different platforms are most likely to differ. A leading
     * byte order mark is dropped and every line ending becomes `\n`.
     */
    fun decode(bytes: ByteArray): String {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val text = try {
            decoder.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (e: CharacterCodingException) {
            throw ImportException("the source is not valid UTF-8 (${e.javaClass.simpleName})")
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
        return out.toString()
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
    private fun isOldStart(marker: String): Boolean = Chars.asciiUpper(marker).contains("END*THE SMALL PRINT")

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
        return Body(lines.subList(bodyStart, end), notices)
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
