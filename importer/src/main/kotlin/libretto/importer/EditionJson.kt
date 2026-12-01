package libretto.importer

/**
 * Writes an [Edition] as JSON with a fixed field order and fixed layout: one array element per
 * line, two-space indentation, `\n` line ends, UTF-8 without escaping non-ASCII text. Integers
 * only, so no number formatting can differ between platforms.
 *
 * The document goes to the sink in pieces as it is written, never whole: the edition of a
 * 600,000-word book is a 53 MB file, and built whole as a string it did not fit in the heap an
 * Android app gets (importer/scripts/android_compare.sh).
 */
object EditionJson {
    const val FORMAT = 1

    /** About this many UTF-16 code units are collected before they go to the sink as UTF-8. */
    private const val PIECE = 1 shl 15

    /** The document as bytes in memory: for tests and small editions. */
    fun write(e: Edition): ByteArray {
        val bytes = java.io.ByteArrayOutputStream(e.text.length * 2 + e.words.size * 80)
        write(e, bytes)
        return bytes.toByteArray()
    }

    /** The document, written to [sink] as it is made; the sink is not closed. */
    fun write(e: Edition, sink: java.io.OutputStream) {
        val out = Pieces(sink)
        out.append("{\n")
        out.append("  \"format\": ").append(FORMAT).append(",\n")
        out.append("  \"importer\": ").also { string(it, e.importer) }.append(",\n")
        out.append("  \"source\": {\"url\": ").also { string(it, e.source.url) }
        out.append(", \"sha256\": ").also { string(it, e.source.sha256) }
        out.append(", \"kind\": ").also { string(it, e.source.kind) }.append("},\n")
        out.append("  \"text\": ").also { string(it, e.text) }.append(",\n")
        out.append("  \"text_sha256\": ").also { string(it, e.textSha256) }.append(",\n")
        array(out, "notices", e.notices) { o, n -> string(o, n) }
        out.append(",\n")
        array(out, "blocks", e.blocks) { o, b ->
            o.append("{\"kind\": ").also { string(it, b.kind) }
            o.append(", \"start\": ").append(b.start).append(", \"end\": ").append(b.end)
            o.append(", \"chapter\": ").append(b.chapter?.toString() ?: "null").append('}')
        }
        out.append(",\n")
        array(out, "chapters", e.chapters) { o, c ->
            o.append("{\"title\": ").also { string(it, c.title) }
            o.append(", \"start\": ").append(c.start).append(", \"end\": ").append(c.end)
            o.append(", \"level\": ").append(c.level).append('}')
        }
        out.append(",\n")
        array(out, "sentences", e.sentences) { o, s ->
            o.append("{\"start\": ").append(s.start).append(", \"end\": ").append(s.end)
            o.append(", \"block\": ").append(s.block)
            o.append(", \"first_word\": ").append(s.firstWord).append(", \"last_word\": ").append(s.lastWord).append('}')
        }
        out.append(",\n")
        array(out, "words", e.words) { o, w ->
            o.append("{\"start\": ").append(w.start).append(", \"end\": ").append(w.end)
            o.append(", \"norm\": ").also { string(it, w.norm) }
            o.append(", \"sentence\": ").append(w.sentence).append('}')
        }
        out.append(",\n")
        array(out, "emphasis", e.emphasis) { o, s ->
            o.append("{\"start\": ").append(s.start).append(", \"end\": ").append(s.end).append('}')
        }
        out.append(",\n")
        array(out, "checks", e.checks) { o, c ->
            o.append("{\"sign\": ").also { string(it, c.sign) }
            o.append(", \"chapter\": ").append(c.chapter?.toString() ?: "null")
            o.append(", \"block\": ").append(c.block?.toString() ?: "null")
            o.append(", \"detail\": ").also { string(it, c.detail) }.append('}')
        }
        out.append("\n}\n")
        out.flush()
    }

    /** A [StringBuilder] whose content goes to [sink] as UTF-8 whenever a piece is full. */
    private class Pieces(private val sink: java.io.OutputStream) : Appendable {
        val b = StringBuilder(PIECE + PIECE / 4)

        override fun append(c: Char): Pieces { b.append(c); return this }
        override fun append(s: CharSequence?): Pieces { b.append(s); return this }
        override fun append(s: CharSequence?, start: Int, end: Int): Pieces { b.append(s, start, end); return this }
        fun append(v: Int): Pieces { b.append(v); return this }

        /** Hands a full piece to the sink: only between characters that are not a surrogate pair. */
        fun cut() {
            if (b.length >= PIECE && b[b.length - 1] !in '\uD800'..'\uDBFF') flush()
        }

        fun flush() {
            if (b.isEmpty()) return
            sink.write(Utf8.encode(b.toString()))
            b.setLength(0)
        }
    }

    private fun <T> array(out: Pieces, name: String, items: List<T>, item: (Pieces, T) -> Unit) {
        out.append("  \"").append(name).append("\": [")
        if (items.isEmpty()) {
            out.append(']')
            return
        }
        for ((i, x) in items.withIndex()) {
            out.append(if (i == 0) "\n    " else ",\n    ")
            item(out, x)
            out.cut()
        }
        out.append("\n  ]")
    }

    /** A JSON string: quotes, backslashes and control characters escaped, everything else as is. */
    fun string(out: StringBuilder, s: String) {
        out.append('"')
        for (c in s) char(out, c)
        out.append('"')
    }

    private fun string(out: Pieces, s: String) {
        out.append('"')
        for (c in s) {
            char(out.b, c)
            out.cut()
        }
        out.append('"')
    }

    private fun char(out: StringBuilder, c: Char) {
        val hex = "0123456789abcdef"
        when {
            c == '"' -> out.append("\\\"")
            c == '\\' -> out.append("\\\\")
            c == '\n' -> out.append("\\n")
            c == '\r' -> out.append("\\r")
            c == '\t' -> out.append("\\t")
            c < ' ' || c == ' ' || c == ' ' -> {
                val v = c.code
                out.append("\\u").append(hex[(v shr 12) and 15]).append(hex[(v shr 8) and 15]).append(hex[(v shr 4) and 15]).append(hex[v and 15])
            }
            else -> out.append(c)
        }
    }
}
