package libretto.core.companion

import libretto.core.Checksums
import libretto.core.EditionVersion

/**
 * A stored recap of the book: sentences [from] to [to], the place it stops at being [to]. A
 * [Kind.PART] recaps one piece (a chapter, or part of a long one) from its text alone; a
 * [Kind.STORY] recaps the story from the start of the text ([from] is its first sentence) to
 * [to], folded from earlier recaps. A recap is reused only where [BookSoFar.mayUse] admits it: it
 * stops at or before the current limit, and it was made from the same text.
 *
 * Made from an edition, [edition] is its version and [transcript] is null. Made from a recording's
 * transcript, [edition] is null and [transcript] names the recording and the exact transcript the
 * recap was made from; [from] and [to] are then phrases, as [PhraseIds] packs them. One of the two,
 * never both.
 */
data class Recap(
    val edition: EditionVersion?,
    val kind: Kind,
    val from: Int,
    val to: Int,
    val text: String,
    val transcript: TranscriptKey? = null,
) {
    enum class Kind { PART, STORY }

    init {
        require((edition == null) != (transcript == null)) { "a recap is made from an edition or from a transcript, and only one" }
    }
}

/**
 * The transcript a recap was made from: [recording], and [sha256], the checksum of everything
 * the recap was made from (formats.md section 14): for each part it covers, the part, its audio's
 * SHA-1 and size, the speech model and its checksum, and every phrase sent with its index. Two
 * recaps of the same phrases have the same key only when all of these are the same; a part made
 * again from other audio, with another model, or with other words gives another key, and the
 * recap made before is not used ([BookSoFar.mayUse]).
 */
data class TranscriptKey(val recording: String, val sha256: String)

/** Where recaps are kept between uses. The app keeps them in a file, with [RecapsJson]. */
interface RecapStore {
    /** Every recap stored for [edition]. */
    fun recaps(edition: EditionVersion): List<Recap>

    /** Every recap stored for the transcript of [recording]. */
    fun transcriptRecaps(recording: String): List<Recap>

    /** Stores [recap], replacing one of the same edition or transcript, kind and sentences. */
    fun put(recap: Recap)
}

/**
 * Recaps in memory; [onChange] is given every recap after each change, for the app to save. It is
 * called under the store's lock, in the order of the changes, so the last list it was given is the
 * latest: it must be quick and must not call the store back.
 */
class InMemoryRecapStore(initial: List<Recap> = emptyList(), private val onChange: (List<Recap>) -> Unit = {}) : RecapStore {
    private data class Key(val edition: EditionVersion?, val transcript: TranscriptKey?, val kind: Recap.Kind, val from: Int, val to: Int)

    private val map = LinkedHashMap<Key, Recap>()

    init {
        for (r in initial) map[key(r)] = r
    }

    private fun key(r: Recap) = Key(r.edition, r.transcript, r.kind, r.from, r.to)

    @Synchronized override fun recaps(edition: EditionVersion): List<Recap> = map.values.filter { it.edition == edition }

    @Synchronized override fun transcriptRecaps(recording: String): List<Recap> = map.values.filter { it.transcript?.recording == recording }

    @Synchronized override fun put(recap: Recap) {
        map[key(recap)] = recap
        onChange(map.values.toList())
    }

    @Synchronized fun all(): List<Recap> = map.values.toList()
}

/**
 * One turn of "Ask about the book": the question, the answer, and the limit it was made at (the
 * sentence at the place then). A turn is added to a later request only if its limit is at or
 * before the limit of that request ([BookSoFar.mayUse]); after going back, later turns stay
 * stored but are not sent.
 *
 * Made from a recording's transcript, [edition] is null, [limit] is the last phrase sent (as
 * [PhraseIds] packs it) and [transcript] says where in the audio what was sent ends; the turn is
 * sent again only where the transcript sent reaches at least that far in the same audio.
 */
data class Turn(
    val edition: EditionVersion?,
    val limit: Int,
    val question: String,
    val answer: String,
    val at: Long,
    val transcript: TranscriptStop? = null,
    /**
     * The rules of what is sent that the turn was made under ([RULES] for a turn made now; 1 for
     * one kept before they were recorded). A turn made from an edition under rules before 2 may
     * hold a chapter's subtitle from after its place, and is not used ([BookSoFar.mayUse]).
     */
    val rules: Int = RULES,
) {
    init {
        require((edition == null) != (transcript == null)) { "a turn is made from an edition or from a transcript, and only one" }
    }

    companion object {
        /** 2: a chapter's title is sent only as far as the book so far has it (#62). */
        const val RULES = 2
    }
}

/**
 * Where the transcript sent with a turn ended: at [ms] into part [part] (from 0) of [recording],
 * the end of the last phrase sent, in that part's audio [audioSha1] (null: not known). [sent] is
 * what was sent, to check it is still there; null in a turn kept before it was recorded, which is
 * never sent again.
 */
data class TranscriptStop(val recording: String, val part: Int, val ms: Long, val audioSha1: String?, val sent: SentKey? = null)

/**
 * The transcript sent with a turn: phrases [from] to the turn's limit, whose checksum is
 * [sha256], made as a recap's is ([TranscriptKey], formats.md section 14).
 */
data class SentKey(val from: Int, val sha256: String)

/** Where the conversation is kept. The app keeps it in a file, with [ConversationJson]. */
interface ConversationStore {
    /** The turns made in [edition], oldest first. */
    fun turns(edition: EditionVersion): List<Turn>

    /** The turns made from the transcript of [recording], oldest first. */
    fun transcriptTurns(recording: String): List<Turn>

    fun add(turn: Turn)

    /** Forgets the conversation about [edition]. */
    fun clear(edition: EditionVersion)

    /** Forgets the conversation made from the transcript of [recording]. */
    fun clearTranscript(recording: String)
}

/**
 * The conversation in memory; [onChange] is given every turn after each change, for the app to
 * save. As for [InMemoryRecapStore], it is called under the store's lock, in the order of the
 * changes.
 */
class InMemoryConversationStore(
    initial: List<Turn> = emptyList(),
    owner: ConversationOwner? = null,
    private val onChange: (List<Turn>) -> Unit = {},
) : ConversationStore {
    private val list = ArrayList(initial)

    /** Whose conversation this is, or null when no account has claimed it (a file kept before owners were recorded). */
    @get:Synchronized var owner: ConversationOwner? = owner
        private set

    /**
     * [owner] claims the conversation: every turn kept so far is forgotten, and later turns are
     * theirs. A null [owner] leaves it with no owner, and empty.
     */
    @Synchronized fun claim(owner: ConversationOwner?) {
        list.clear()
        this.owner = owner
        onChange(list.toList())
    }

    /**
     * [owner] takes up a conversation that has none (one kept before owners were recorded), turns
     * and all; false, and nothing changes, when it already has an owner.
     */
    @Synchronized fun adopt(owner: ConversationOwner): Boolean {
        if (this.owner != null) return false
        this.owner = owner
        onChange(list.toList())
        return true
    }

    /** Adds [turn] only while the conversation is still [owner]'s; false when it was claimed meanwhile. */
    @Synchronized fun addFor(owner: ConversationOwner?, turn: Turn): Boolean {
        if (this.owner != owner) return false
        add(turn)
        return true
    }

    @Synchronized fun isEmpty(): Boolean = list.isEmpty()

    @Synchronized override fun turns(edition: EditionVersion): List<Turn> = list.filter { it.edition == edition }

    @Synchronized override fun transcriptTurns(recording: String): List<Turn> = list.filter { it.transcript?.recording == recording }

    @Synchronized override fun add(turn: Turn) {
        list += turn
        onChange(list.toList())
    }

    override fun clear(edition: EditionVersion) = remove { it.edition == edition }

    override fun clearTranscript(recording: String) = remove { it.transcript?.recording == recording }

    @Synchronized private fun remove(which: (Turn) -> Boolean) {
        list.removeAll(which)
        onChange(list.toList())
    }

    @Synchronized fun all(): List<Turn> = list.toList()
}

/**
 * Whose conversation it is (formats.md section 14): [sha256] is the SHA-256 of the account's
 * verified subject with [salt], made by [of]. The subject itself is never kept with the
 * conversation, nor anything else of the account.
 */
data class ConversationOwner(val salt: String, val sha256: String) {
    init {
        require(SALT.matches(salt)) { "a salt is 32 lower-case hex digits" }
        require(HEX64.matches(sha256)) { "an owner is 64 lower-case hex digits" }
    }

    companion object {
        private val SALT = Regex("[0-9a-f]{32}")
        private val HEX64 = Regex("[0-9a-f]{64}")

        /** The owner record of the account whose verified subject is [subject], with [salt]. */
        fun of(salt: String, subject: String): ConversationOwner =
            ConversationOwner(salt, Checksums.sha256Hex(Checksums.utf8("libretto conversation owner 1\n$salt\n$subject")))

        /** A new salt: 16 random bytes in lower-case hex. */
        fun newSalt(): String = Checksums.hex(ByteArray(16).also { java.security.SecureRandom().nextBytes(it) })
    }
}

/**
 * A phrase of a transcript as one sentence number: part [part] (from 0) in the high bits and the
 * phrase's index in that part in the low [PHRASE_BITS], so that the phrases of a recording are in
 * order and a part's numbers do not change when another part grows. In memory only; the files
 * keep the part and the phrase.
 */
object PhraseIds {
    const val PHRASE_BITS = 18

    /** Phrases a part may have: 262,144, a phrase every second for three days. */
    const val MAX_PHRASES = 1 shl PHRASE_BITS

    /** Parts a recording may have: 8,192. */
    const val MAX_PARTS = (Int.MAX_VALUE ushr PHRASE_BITS) + 1

    fun fits(part: Int, phrase: Int) = part in 0 until MAX_PARTS && phrase in 0 until MAX_PHRASES

    fun of(part: Int, phrase: Int): Int {
        require(fits(part, phrase)) { "phrase $phrase of part $part cannot be numbered" }
        return (part shl PHRASE_BITS) or phrase
    }

    fun part(id: Int): Int = id ushr PHRASE_BITS

    fun phrase(id: Int): Int = id and (MAX_PHRASES - 1)
}
