package libretto.importer

import java.security.MessageDigest

/**
 * Turns one Project Gutenberg plain-text file into an [Edition] (docs/formats.md section 1).
 *
 * The result depends only on the bytes and on [VERSION]: no clock, locale, character set or
 * platform text routine is consulted. Character data comes from the importer's own tables for one
 * pinned Unicode version ([Chars], [Norm], [UnicodeTables]) and UTF-8 from [Utf8].
 */
object Importer {
    /** Any change that can move an offset or a sentence boundary changes this. */
    const val VERSION = "0.3.0"
    const val KIND = "gutenberg-txt"

    fun import(bytes: ByteArray, sourceUrl: String): Edition {
        val sourceSha = sha256Hex(bytes)
        val decoded = Gutenberg.decode(bytes)
        val body = Gutenberg.strip(Gutenberg.splitLines(decoded.text))
        val layout = Structure.build(body.lines, body.title)

        val text = StringBuilder()
        val blocks = ArrayList<Block>(layout.blocks.size)
        val emphasis = ArrayList<Span>()
        for ((i, b) in layout.blocks.withIndex()) {
            if (i > 0) text.append("\n\n")
            val start = text.length
            text.append(b.text)
            blocks.add(Block(b.kind, start, text.length, b.chapter))
            for (e in b.emphasis) emphasis.add(Span(start + e.start, start + e.end))
        }
        val full = text.toString()
        val chapters = layout.chapters.map { Chapter(it.title, blocks[it.firstBlock].start, blocks[it.lastBlock].end, it.level) }

        val sentences = ArrayList<Sentence>()
        val words = ArrayList<Word>()
        for ((index, b) in blocks.withIndex()) {
            val spans = when (b.kind) {
                "heading" -> Sentences.whole(full, b.start, b.end)
                "other" -> Sentences.perLine(full, b.start, b.end)
                else -> Sentences.split(full, b.start, b.end)
            }
            val blockWords = ArrayList<Word>()
            for (w in Norm.wordSpans(full, b.start, b.end)) {
                val norm = Norm.normalizeWord(full.substring(w.start, w.end))
                if (norm.isNotEmpty()) blockWords.add(Word(w.start, w.end, norm, -1))
            }
            var next = 0
            for (s in spans) {
                val first = words.size
                while (next < blockWords.size && blockWords[next].end <= s.end) {
                    val w = blockWords[next]
                    check(w.start >= s.start) { "word at ${w.start} falls between sentences" }
                    words.add(Word(w.start, w.end, w.norm, sentences.size))
                    next++
                }
                check(words.size > first) { "sentence at ${s.start} has no words" }
                sentences.add(Sentence(s.start, s.end, index, first, words.size - 1))
            }
            check(next == blockWords.size) { "block $index has words outside its sentences" }
        }

        val edition = Edition(
            importer = VERSION,
            source = Source(sourceUrl, sourceSha, KIND),
            text = full,
            textSha256 = sha256Hex(Utf8.encode(full)),
            notices = body.notices,
            blocks = blocks,
            chapters = chapters,
            sentences = sentences,
            words = words,
            emphasis = emphasis,
        )
        return edition.copy(checks = Checks.of(edition, decoded.charset, body.lines, body.title))
    }

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val hex = "0123456789abcdef"
        val out = StringBuilder(digest.size * 2)
        for (byte in digest) {
            val v = byte.toInt() and 0xff
            out.append(hex[v shr 4]).append(hex[v and 0x0f])
        }
        return out.toString()
    }
}
