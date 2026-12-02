package libretto.core.companion

import libretto.core.EditionVersion

/**
 * A stored recap of the book: sentences [from] to [to] of [edition], the place it stops at being
 * [to]. A [Kind.PART] recaps one piece (a chapter, or part of a long one) from its text alone; a
 * [Kind.STORY] recaps the story from the start of the text ([from] is its first sentence) to
 * [to], folded from earlier recaps. A recap is reused only where it stops at or before the
 * current limit ([BookSoFar.mayUse]) and only for the same edition version.
 */
data class Recap(val edition: EditionVersion, val kind: Kind, val from: Int, val to: Int, val text: String) {
    enum class Kind { PART, STORY }
}

/** Where recaps are kept between uses. The app keeps them in a file, with [RecapsJson]. */
interface RecapStore {
    /** Every recap stored for [edition]. */
    fun recaps(edition: EditionVersion): List<Recap>

    /** Stores [recap], replacing one of the same edition, kind and sentences. */
    fun put(recap: Recap)
}

/** Recaps in memory; [onChange] is given every recap after each change, for the app to save. */
class InMemoryRecapStore(initial: List<Recap> = emptyList(), private val onChange: (List<Recap>) -> Unit = {}) : RecapStore {
    private data class Key(val edition: EditionVersion, val kind: Recap.Kind, val from: Int, val to: Int)

    private val map = LinkedHashMap<Key, Recap>()

    init {
        for (r in initial) map[key(r)] = r
    }

    private fun key(r: Recap) = Key(r.edition, r.kind, r.from, r.to)

    @Synchronized override fun recaps(edition: EditionVersion): List<Recap> = map.values.filter { it.edition == edition }

    override fun put(recap: Recap) {
        val all = synchronized(this) {
            map[key(recap)] = recap
            map.values.toList()
        }
        onChange(all)
    }

    @Synchronized fun all(): List<Recap> = map.values.toList()
}

/**
 * One turn of "Ask about the book": the question, the answer, and the limit it was made at (the
 * sentence at the place then). A turn is added to a later request only if its limit is at or
 * before the limit of that request ([BookSoFar.mayUse]); after going back, later turns stay
 * stored but are not sent.
 */
data class Turn(val edition: EditionVersion, val limit: Int, val question: String, val answer: String, val at: Long)

/** Where the conversation is kept. The app keeps it in a file, with [ConversationJson]. */
interface ConversationStore {
    /** The turns made in [edition], oldest first. */
    fun turns(edition: EditionVersion): List<Turn>

    fun add(turn: Turn)

    /** Forgets the conversation about [edition]. */
    fun clear(edition: EditionVersion)
}

/** The conversation in memory; [onChange] is given every turn after each change, for the app to save. */
class InMemoryConversationStore(initial: List<Turn> = emptyList(), private val onChange: (List<Turn>) -> Unit = {}) : ConversationStore {
    private val list = ArrayList(initial)

    @Synchronized override fun turns(edition: EditionVersion): List<Turn> = list.filter { it.edition == edition }

    override fun add(turn: Turn) {
        val all = synchronized(this) { list += turn; list.toList() }
        onChange(all)
    }

    override fun clear(edition: EditionVersion) {
        val all = synchronized(this) { list.removeAll { it.edition == edition }; list.toList() }
        onChange(all)
    }

    @Synchronized fun all(): List<Turn> = list.toList()
}
