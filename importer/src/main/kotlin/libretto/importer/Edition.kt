package libretto.importer

/** `edition.json`, docs/formats.md section 1. Offsets are UTF-16 code units into [text]. */
data class Edition(
    val importer: String,
    val source: Source,
    val text: String,
    val textSha256: String,
    val notices: List<String>,
    val blocks: List<Block>,
    val chapters: List<Chapter>,
    val sentences: List<Sentence>,
    val words: List<Word>,
    /** Extra field: the stretches the source marked `_like this_`, markers removed. */
    val emphasis: List<Span>,
    /** Signs that a person should look at this edition ([Checks]); empty when none applies. */
    val checks: List<Check> = emptyList(),
)

data class Source(val url: String, val sha256: String, val kind: String)

data class Block(val kind: String, val start: Int, val end: Int, val chapter: Int?)

data class Chapter(val title: String, val start: Int, val end: Int, val level: Int)

data class Sentence(val start: Int, val end: Int, val block: Int, val firstWord: Int, val lastWord: Int)

/**
 * One sign of [Checks]: [sign] names the test, [chapter] and [block] point at where it applies
 * (null when it concerns the whole edition), [detail] says what was seen.
 */
data class Check(val sign: String, val chapter: Int?, val block: Int?, val detail: String)

data class Word(val start: Int, val end: Int, val norm: String, val sentence: Int)

/** The source cannot be imported: no Project Gutenberg start marker, or bytes that are not UTF-8. */
class ImportException(message: String) : Exception(message)
