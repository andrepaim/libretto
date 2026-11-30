package libretto.importer

/**
 * Writes an [Edition] as JSON with a fixed field order and fixed layout: one array element per
 * line, two-space indentation, `\n` line ends, UTF-8 without escaping non-ASCII text. Integers
 * only, so no number formatting can differ between platforms.
 */
object EditionJson {
    const val FORMAT = 1

    fun write(e: Edition): ByteArray {
        val out = StringBuilder(e.text.length * 3 + e.words.size * 64)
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
        return Utf8.encode(out.toString())
    }

    private fun <T> array(out: StringBuilder, name: String, items: List<T>, item: (StringBuilder, T) -> Unit) {
        out.append("  \"").append(name).append("\": [")
        if (items.isEmpty()) {
            out.append(']')
            return
        }
        for ((i, x) in items.withIndex()) {
            out.append(if (i == 0) "\n    " else ",\n    ")
            item(out, x)
        }
        out.append("\n  ]")
    }

    /** A JSON string: quotes, backslashes and control characters escaped, everything else as is. */
    fun string(out: StringBuilder, s: String) {
        val hex = "0123456789abcdef"
        out.append('"')
        for (c in s) {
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
        out.append('"')
    }
}
