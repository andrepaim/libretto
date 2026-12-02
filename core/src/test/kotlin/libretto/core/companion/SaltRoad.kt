package libretto.core.companion

import libretto.core.AudioFileState
import libretto.core.Book
import libretto.core.EditionText
import libretto.core.Fixtures
import libretto.core.JsonReader
import libretto.core.JsonValue
import libretto.core.Pack
import libretto.core.PackReader
import libretto.core.PackResult
import libretto.core.Timeline
import java.io.File
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine

/** The planted-facts book of testdata/companion/ (made by make_book.py), and what the tests need around it. */
object SaltRoad {
    val dir = File(Fixtures.repoRoot, "testdata/companion")
    val packFile = File(dir, "90003.edition-pack.json")

    val pack: Pack by lazy {
        when (val r = packFile.inputStream().use { PackReader.read(it) }) {
            is PackResult.Valid -> r.pack
            is PackResult.Refused -> error("the planted-facts book is refused: ${r.problems}")
        }
    }
    val edition: EditionText by lazy { EditionText.of(pack)!! }
    val timeline: Timeline by lazy { Timeline(pack) }

    /** The current recording with every file downloaded and checked: every file linked. */
    val book: Book by lazy {
        Book(pack.recording.librivoxId, pack.recording.files.map { AudioFileState(it.sha1, downloaded = true) }, timeline, edition)
    }

    /** Invented word -> the chapter (1 to 6) it is planted in, from facts.json. */
    val facts: Map<String, Int> by lazy {
        val o = JsonReader.fromString(File(dir, "facts.json").readText()).readValue() as JsonValue.Obj
        (o["facts"] as JsonValue.Obj).fields.mapValues { (it.value as JsonValue.Num).long.toInt() }
    }

    val sentenceIds: List<Int> by lazy { (0 until edition.included.sentences.size).map { edition.included.sentences.id(it) } }

    fun sentenceText(id: Int): String = edition.included.sentenceText(id)!!

    /** The first sentence each invented word appears in. */
    val firstAppearance: Map<String, Int> by lazy {
        facts.keys.associateWith { word -> sentenceIds.first { sentenceText(it).lowercase().contains(word) } }
    }

    /** The facts that lie after a place at sentence [limit]. */
    fun laterThan(limit: Int): List<String> = firstAppearance.filter { it.value > limit }.keys.sorted()

    fun cut(sentence: Int): BookSoFar = BookSoFar.cut(edition, edition.place(sentence))!!

    /** The sentence ids of the chapter titled [title] (its block's chapter). */
    fun chapterSentences(title: String): List<Int> = sentenceIds.filter { edition.included.chapterOfSentence(it)?.title == title }
}

/** Runs a suspending block to its end; the fakes never suspend, so no coroutine library is needed. */
fun <T> runSync(block: suspend () -> T): T {
    var result: Result<T>? = null
    block.startCoroutine(Continuation(EmptyCoroutineContext) { result = it })
    return checkNotNull(result) { "the block suspended" }.getOrThrow()
}

/**
 * A fake model that records every request and answers with the invented words it was shown, so a
 * recap made from text with a later fact carries it on into anything that reuses that recap.
 * [pad] words of filler make its recaps long enough to need folding.
 */
class Recorder(private val words: Collection<String>, private val pad: Int = 0) : Completer {
    data class Call(val instructions: String, val input: String)

    val calls = ArrayList<Call>()

    override suspend fun complete(instructions: String, input: String, onDelta: (String) -> Unit): String {
        calls += Call(instructions, input)
        val seen = words.filter { input.lowercase().contains(it) }.sorted()
        val answer = "Seen: ${seen.joinToString(" ")}." + " and so on".repeat(pad)
        answer.chunked(9).forEach(onDelta)
        return answer
    }
}
