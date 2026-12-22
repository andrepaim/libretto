package libretto.core

/** A reviewed selection of edition sentences. Significance is an optional model score, never a vote. */
data class LiteraryHighlight(val sentences: IntRange, val sources: List<String>, val significance: Double?) {
    /** Use the linked playhead when available, otherwise stop before the committed reading place. */
    fun available(end: SentenceTime?, file: Int, positionMs: Long, readingPlace: Int?): Boolean =
        if (end != null) end.file < file || (end.file == file && end.endMs <= positionMs)
        else readingPlace != null && sentences.last < readingPlace
}

/** Validate only after the ordinary text and timing checks. Keep at most 150 ID lookups. */
internal fun Document.readHighlights(): List<LiteraryHighlight>? {
    val value = top["highlights"] ?: return emptyList()
    val rows = (value as? JsonValue.Arr)?.items ?: return null
    val textRows = text ?: return null
    if (rows.size > 50 || textRows.fields["included"] != JsonValue.Bool(true)) return null
    val sentences = textRows.sentences ?: return null
    val blocks = textRows.blocks ?: return null
    val ids = mutableSetOf<Int>()
    val allowed = setOf("start_sentence", "end_sentence", "sources", "significance")
    val sources = setOf("manual", "wikiquote", "wikipedia", "ai")
    val selections = rows.map { row ->
        if (row !is JsonValue.Obj || !allowed.containsAll(row.fields.keys)) return null
        val start = row["start_sentence"].asInt()
        val end = row["end_sentence"].asInt()
        if (start !in 0..Int.MAX_VALUE.toLong() || end !in start..minOf(start + 2, Int.MAX_VALUE.toLong())) return null
        val range = start.toInt()..end.toInt()
        var block: Long? = null
        for (id in range) {
            val at = java.util.Arrays.binarySearch(sentences.id.a, 0, sentences.size, id.toLong())
            if (at < 0 || !ids.add(id)) return null
            val ref = sentences.ref[at]
            if (block != null && block != ref) return null
            block = ref
            val b = java.util.Arrays.binarySearch(blocks.id.a, 0, blocks.size, ref)
            if (b < 0 || blocks.kind[b] !in 1..2) return null
        }
        val names = (row["sources"] as? JsonValue.Arr)?.items?.map { it.str() ?: return null } ?: return null
        if (names.isEmpty() || names.distinct().size != names.size || !sources.containsAll(names)) return null
        val score = row["significance"].numberValue()
        if ("ai" in names) {
            if (score == null || score !in 0.0..1.0) return null
        } else if ("significance" in row.fields) return null
        LiteraryHighlight(range, names, score)
    }
    val files = mutableMapOf<Int, Int>()
    timing!!.files!!.forEachIndexed { file, entry ->
        val times = entry.sentences!!
        for (i in 0 until times.size) {
            val id = times.id[i].toInt()
            if (id in ids) files[id] = file
        }
    }
    if (files.size != ids.size || selections.any { h -> h.sentences.any { files[it] != files[h.sentences.first] } }) return null
    return selections
}
