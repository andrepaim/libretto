package libretto.core.companion

import libretto.core.BlockKind
import libretto.core.Book
import libretto.core.Position
import libretto.core.transcript.RecordingTranscript

/** [first] is an edition sentence id or a [PhraseIds] id. All fields come from the permitted prefix. */
data class BookCharacter(
    val name: String,
    val aliases: List<String>,
    val mentions: Int,
    val first: Int,
    val excerpt: String,
)

data class NameLink(val range: IntRange, val person: BookCharacter)

/** A snapshot can outlive the worker that produced it. It never learns names from a visible future paragraph. */
class CharacterIndex internal constructor(val through: Int, val people: List<BookCharacter>) {
    private val lookup = buildMap {
        for (person in people) {
            put(person.name, person)
            for (alias in person.aliases) put(alias, person)
        }
    }

    fun links(id: Int, text: String): List<NameLink> {
        if (id !in 0..through || lookup.isEmpty()) return emptyList()
        return candidates(text).mapNotNull { range ->
            lookup[text.substring(range)]?.let { NameLink(range, it) }
        }
    }

    companion object {
        val EMPTY = CharacterIndex(-1, emptyList())
    }
}

// The same token boundaries drive recognition and hit testing, including curly possessives.
private val word = Regex("""(?<![\p{L}\p{M}])(?:Mr|Mrs|Ms|Dr|Prof|Rev)\.|(?<![\p{L}\p{M}])\p{Lu}[\p{L}\p{M}]*(?:[-’']\p{Lu}[\p{L}\p{M}]*)*""")
private val titles = setOf("Mr", "Mrs", "Miss", "Ms", "Dr", "Prof", "Rev", "Sir", "Lady", "Lord", "Captain", "Prince", "Princess", "Count", "Countess", "Madame", "Monsieur", "Doctor")
private val skip = """
    A An The And But Or For Nor So Yet Then Now Well Oh Ah Yes No Not Never I It Its He She They We You Me Him Her Them
    Us His Hers Their Our Your My Yours This That These Those There Here What Who Whom Whose Which When Where Why How
    If As At In On Of From Into Onto Up Upon With By To Is Was Were Are Am Had Has Have Did Does Can Could May Might
    Will Would Shall Should Be Do Let Down Out All Some One Every Each Even Only Just Nobody Everybody Nothing Something
    Somebody Anybody Someone Anyone Everyone Everything Anything Neither Another Both Many Several Others
    Suddenly Somewhere Chapter Part Book Volume End Contents Line Recording Read Gutenberg January February March April
    June July August September October November December Monday Tuesday Wednesday Thursday Friday Saturday Sunday
    Good Dear Poor Old Young Little Very Great New Last First Next After Before While Though Although Since Again
    Come Go Look Please Really Said Sure Keep Pray Hold Suppose Think Stop Perhaps Indeed Quite Course
    American English French German Russian Italian European Latin Egyptian Spanish Foreign British Jew
""".trim().split(Regex("""\s+""")).toSet()
private val nonPeople = setOf(
    "Street", "Road", "Square", "Side", "Prospect", "City", "Ponds", "Palace", "River", "Sea", "House",
    "Park", "Hotel", "Bridge", "News", "Times", "Post", "Table", "Grammar", "School", "Church", "Station",
)
private val personBefore = Regex("""\b(said|asked|answered|cried|replied|whispered|shouted|exclaimed|met|saw|told|greeted|introduced|named|called|nicknamed|friend|wife|husband|brother|sister|son|daughter|father|mother|uncle|aunt|cousin)\s+$""", RegexOption.IGNORE_CASE)
private val personAfter = Regex("""^\s+(said|asked|answered|cried|replied|whispered|shouted|exclaimed|laughed|smiled|nodded|spoke|thought|sighed|looked|told|called|murmured|turned|arrived|entered|waited|listened|left|came|went|stood|sat|walked|ran|took|knew|felt|was born)\b""", RegexOption.IGNORE_CASE)
// Appositives can introduce someone long before the first line of dialogue.
private val roleBefore = Regex("""\b(porter|doctor|nurse|soldier|servant|teacher|barber|postmaster|friend|wife|husband|brother|sister|son|daughter|father|mother),\s+$""", RegexOption.IGNORE_CASE)
private val descriptionAfter = Regex(
    """^,\s+(?:(?:a|an|the|his|her|my|our|their)\s+(?:(?:old|young|little)\s+)?(?:man|woman|boy|girl|neighbou?r|friend|soldier|doctor|nurse|porter|teacher|barber)\b|(?:an?\s+\w+,\s+)?who\b)""",
    RegexOption.IGNORE_CASE,
)
private val possiblePersonBefore = Regex("""\b(watched|heard|helped|followed|thanked)\s+$""", RegexOption.IGNORE_CASE)
private val location = Regex("""\b(in|at|from|to|towards|town of|city of|street of|tower of)\s+$""", RegexOption.IGNORE_CASE)
// "Anne called Nell" can describe two people. A comma, passive voice or a naming cue is needed.
private val aliasBetween = Regex(
    """(?:,\s*called|,?\s*(?:was called|is called|(?:was |is )?(?:also known as|nicknamed|sometimes called|also called)|whom (?:everyone|they|we|his friends|her friends) called))\s+["“‘']?""",
    RegexOption.IGNORE_CASE,
)

private fun candidates(line: String): List<IntRange> {
    val result = ArrayList<IntRange>()
    var start = -1
    var end = -1
    fun finish() {
        if (start >= 0) result += start until end
        start = -1
    }
    for (match in word.findAll(line)) {
        val token = match.value.removeSuffix(".")
        if (token in skip || token.none { it.isLowerCase() }) {
            finish()
            continue
        }
        val at = match.range.first
        if (start >= 0 && (at != end + 1 || line[end] != ' ')) finish()
        if (start < 0) start = at
        end = match.range.last + 1
    }
    finish()
    return result
}

/** Evidence is accumulated per spelling. Reconsider short names when a second family member appears. */
internal class CharacterNames {
    private class Evidence(val first: Int, val excerpt: String) {
        var count = 0
        var strong = false
        var possible = false
        val recognized get() = strong || (count >= 2 && possible)
    }
    private val seen = linkedMapOf<String, Evidence>()
    private val nicknames = mutableMapOf<String, MutableSet<String>>()

    fun add(id: Int, line: String) {
        if (line.startsWith("Contents:", ignoreCase = true) || line.startsWith("Chapter ", ignoreCase = true)) return
        var previous: IntRange? = null
        for (range in candidates(line)) {
            val name = line.substring(range)
            if (name.removeSuffix(".") in titles || name.length > 64 || name.substringAfterLast(' ') in nonPeople) continue
            val before = line.substring(maxOf(0, range.first - 40), range.first)
            val after = line.substring(range.last + 1, minOf(line.length, range.last + 30))
            val entry = seen.getOrPut(name) {
                val start = (range.first - 65).coerceAtLeast(0)
                val end = (range.last + 110).coerceAtMost(line.length)
                Evidence(id, (if (start > 0) "…" else "") + line.substring(start, end).trim() + if (end < line.length) "…" else "")
            }
            entry.count++
            val titled = name.substringBefore(' ').removeSuffix(".") in titles
            val personal = personBefore.containsMatchIn(before) || personAfter.containsMatchIn(after)
                || roleBefore.containsMatchIn(before) || descriptionAfter.containsMatchIn(after)
            // A quoted title can look like a full name. Require independent evidence.
            val quoted = before.lastOrNull() in listOf('‘', '“', '\'', '"') &&
                after.trimStart('.', ',', '!', '?').firstOrNull() in listOf('’', '”', '\'', '"')
            val full = ' ' in name && !quoted && !location.containsMatchIn(before) && !before.endsWith("the ", ignoreCase = true)
            if (personal || titled || full && before.any { it.isLetter() }) entry.strong = true
            if (full || possiblePersonBefore.containsMatchIn(before) || after.startsWith("’s ") || after.startsWith("'s ")) entry.possible = true
            val prior = previous
            if (prior != null && aliasBetween.matches(line.substring(prior.last + 1, range.first).trimStart())) {
                val original = line.substring(prior)
                nicknames.getOrPut(name) { mutableSetOf() } += original
                seen.getValue(original).strong = true
                entry.strong = true
            }
            previous = range
        }
    }

    fun snapshot(through: Int): CharacterIndex {
        val targets = mutableMapOf<String, MutableSet<String>>()
        fun target(alias: String, name: String) {
            if (alias != name && alias in seen) targets.getOrPut(alias) { mutableSetOf() } += name
        }

        // Longest personal names claim their shorter forms first. A claimed form must
        // not compete with its own expansion for e.g. "Ivan". Rebuild on each snapshot
        // because a later introduction can make a surname or patronymic ambiguous.
        val fullNames = seen.mapNotNull { (name, evidence) ->
            if (!evidence.recognized || ' ' !in name) return@mapNotNull null
            val titled = name.substringBefore(' ').removeSuffix(".") in titles
            name to if (titled) name.substringAfter(' ') else name
        }.sortedByDescending { (name, bare) ->
            2 * bare.count { it == ' ' } + if (name != bare) 1 else 0
        }
        for ((name, bare) in fullNames) {
            if (name in targets) continue
            val surname = bare.substringAfterLast(' ')
            target(surname, name)
            if (' ' !in bare) continue
            target(bare.substringBefore(' '), name)
            val prefix = bare.substringBeforeLast(' ')
            if (' ' in prefix) target(prefix, name)
            if (bare == name || name.startsWith("Dr. ") || name.startsWith("Doctor ")) {
                target(bare, name)
                for (title in listOf("Doctor", "Dr.")) {
                    target("$title $surname", name)
                    if (' ' in prefix) target("$title $prefix", name)
                }
            }
        }
        for ((alias, owners) in nicknames) targets.getOrPut(alias) { mutableSetOf() }.addAll(owners)
        val groups = linkedMapOf<String, MutableList<String>>()
        for ((name, evidence) in seen) {
            val possible = targets[name]
            if (possible != null && possible.size > 1) continue
            if (possible == null && !evidence.recognized) continue
            val owner = possible?.singleOrNull() ?: name
            val full = targets[owner]?.singleOrNull() ?: owner
            groups.getOrPut(full) { mutableListOf() } += name
        }
        return CharacterIndex(through, groups.map { (name, forms) ->
            val first = seen.getValue(forms.first())
            BookCharacter(name, forms - name, forms.sumOf { seen.getValue(it).count }, first.first, first.excerpt)
        })
    }
}

/** One worker per open edition/transcript. Moving back drops all later evidence, including alias links. */
class CharacterTracker(private val book: Book, private val transcript: RecordingTranscript? = null) {
    private var names = CharacterNames()
    private var current = CharacterIndex.EMPTY

    fun at(position: Position?): CharacterIndex {
        val end = boundary(position)
        if (end == current.through) return current
        if (end < current.through) {
            names = CharacterNames()
            current = CharacterIndex.EMPTY
        }
        if (end < 0) return current
        val text = book.edition?.included
        if (text != null) {
            val sentences = text.sentences
            val from = if (current.through < 0) 0 else sentences.indexOf(current.through) + 1
            for (row in from..sentences.indexOf(end)) {
                val block = text.blocks.indexOf(sentences.block(row))
                if (block < 0 || text.blocks.kind(block) == BlockKind.HEADING) continue
                names.add(sentences.id(row), text.text.substring(sentences.start(row), sentences.end(row)))
            }
        } else if (transcript != null) {
            val start = current.through + 1
            for (part in PhraseIds.part(start)..PhraseIds.part(end)) {
                val phrases = transcript.part(part)?.phrases ?: continue
                val from = if (part == PhraseIds.part(start)) PhraseIds.phrase(start) else 0
                val last = if (part == PhraseIds.part(end)) PhraseIds.phrase(end) else phrases.lastIndex
                for (i in from..last) {
                    val phrase = phrases[i]
                    val line = TranscriptCleaning.phrase(phrase.text, phrase.startMs) ?: continue
                    names.add(PhraseIds.of(part, i), line)
                }
            }
        }
        return names.snapshot(end).also { current = it }
    }

    private fun boundary(position: Position?): Int {
        if (position == null || position.recording?.let { it != book.recording } == true) return -1
        if (book.edition != null) return (CompanionLimits.where(position, book) as? LimitNow.Text)?.sentence ?: -1
        val t = transcript?.takeIf { it.recording == book.recording } ?: return -1
        val heard = CompanionLimits.heardThrough(position, book, t) ?: return -1
        if (heard.part !in 0 until minOf(t.partCount, PhraseIds.MAX_PARTS)) return -1
        for (part in heard.part downTo 0) {
            val phrases = t.part(part)?.phrases ?: continue
            val last = if (part < heard.part) phrases.lastIndex else {
                val at = t.at(part, heard.ms)
                val index = at.phrase?.index ?: continue
                if (at.speaking) index - 1 else index
            }
            if (PhraseIds.fits(part, last)) return PhraseIds.of(part, last)
        }
        return -1
    }
}
