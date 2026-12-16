package io.github.andrepaim.libretto.ui.reader

import io.github.andrepaim.libretto.reader.ReaderText
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class PassageHit(val sentence: Int, val chapter: String?, val excerpt: String, val match: IntRange)

/** Literal, case-insensitive matches across the included text. One result per starting sentence. */
internal suspend fun ReaderText.findPassages(query: String, limit: Int = 100): List<PassageHit> {
    val phrase = query.trim()
    if (phrase.isEmpty() || limit <= 0) return emptyList()
    val pattern = Regex(phrase.split(Regex("""\s+""")).joinToString("""\s+""") { Regex.escape(it) }, RegexOption.IGNORE_CASE)
    val source = edition.included.text
    val rows = edition.included.sentences
    val hits = mutableListOf<PassageHit>()
    var row = 0
    while (row < rows.size && hits.size < limit) {
        currentCoroutineContext().ensureActive()
        val range = pattern.find(source, rows.start(row))?.range ?: break
        while (row < rows.size && rows.end(row) <= range.first) row++
        if (row == rows.size) break
        if (rows.start(row) > range.first) continue
        val sentence = rows.id(row)
        val start = maxOf(rows.start(row), range.first - 42)
        val end = minOf(maxOf(rows.end(row), range.last + 1), range.last + 81)
        val prefix = if (start != rows.start(row)) "…" else ""
        val suffix = if (end < rows.end(row)) "…" else ""
        val excerpt = prefix + source.substring(start, end) + suffix
        hits += PassageHit(sentence, edition.chapterOf(sentence)?.title, excerpt, (range.first - start + prefix.length)..(range.last - start + prefix.length))
        row++
    }
    return hits
}
