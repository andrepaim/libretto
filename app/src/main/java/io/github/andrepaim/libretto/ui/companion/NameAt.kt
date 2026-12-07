package io.github.andrepaim.libretto.ui.companion

/**
 * The name under [offset] in [text], for "Who is this?" on a long-press: the capitalised word
 * there, with the capitalised words next to it ("White Rabbit", "Ivan Matveitch"), without a
 * possessive. Null where the word is not capitalised, is in capitals ("ORANGE MARMALADE"), or is
 * a capitalised small word that starts sentences ("The", "So"). A guess from the letters only: the
 * person sees the name in the menu before anything is asked.
 */
fun nameAt(text: String, offset: Int): String? {
    if (offset !in text.indices) return null
    val at = wordAround(text, offset) ?: return null
    if (!isNameWord(text, at)) return null
    var first = at
    var last = at
    while (true) {
        val before = wordBefore(text, first) ?: break
        if (!isNameWord(text, before) || possessive(text, before) != before.last + 1) break
        first = before
    }
    while (possessive(text, last) == last.last + 1) {
        val after = wordAfter(text, last) ?: break
        if (!isNameWord(text, after)) break
        last = after
    }
    val words = mutableListOf<String>()
    var w: IntRange? = first
    while (w != null) {
        words += text.substring(w.first, possessive(text, w))
        w = if (w == last) null else wordAfter(text, w)
    }
    if (words.size == 1 && words[0] in NOT_NAMES) return null
    return words.dropWhile { it in NOT_NAMES }.joinToString(" ").ifEmpty { null }
}

/**
 * The name a sentence or phrase offers to "Who is this?" without a finger on it (TalkBack's
 * "Options for …", #168): the first name after its first word (a capitalised first word starts
 * the sentence more often than it names anyone), else its first word when that is a name.
 */
fun nameIn(text: String): String? {
    val starts = text.indices.filter { i -> text[i].isLetter() && (i == 0 || !isWordChar(text[i - 1])) }
    val first = starts.firstOrNull() ?: return null
    return starts.drop(1).firstNotNullOfOrNull { nameAt(text, it) } ?: nameAt(text, first)
}

private fun isWordChar(c: Char) = c.isLetter() || c == '-' || c == '’' || c == '\''

private fun wordAround(text: String, offset: Int): IntRange? {
    if (!isWordChar(text[offset])) return null
    var a = offset
    var z = offset
    while (a > 0 && isWordChar(text[a - 1])) a--
    while (z < text.lastIndex && isWordChar(text[z + 1])) z++
    // Quotes are not part of a word at either end.
    while (a <= z && (text[a] == '’' || text[a] == '\'' || text[a] == '-')) a++
    while (z >= a && (text[z] == '’' || text[z] == '\'' || text[z] == '-')) z--
    return if (a <= z) a..z else null
}

/** The end of [word] without "’s" or "'s". */
private fun possessive(text: String, word: IntRange): Int {
    val w = text.substring(word.first, word.last + 1)
    return if (w.length > 2 && (w.endsWith("’s") || w.endsWith("'s"))) word.last - 1 else word.last + 1
}

private fun isNameWord(text: String, word: IntRange): Boolean {
    val w = text.substring(word.first, possessive(text, word))
    if (w.isEmpty() || !w[0].isUpperCase()) return false
    // In capitals: a label or a shout, not a name.
    return !(w.length > 1 && w.all { !it.isLetter() || it.isUpperCase() })
}

/** The word just before [word], separated from it by one space and no punctuation. */
private fun wordBefore(text: String, word: IntRange): IntRange? {
    val space = word.first - 1
    if (space < 1 || text[space] != ' ' || !text[space - 1].isLetter()) return null
    return wordAround(text, space - 1)
}

/** The word just after [word], separated from it by one space and no punctuation. */
private fun wordAfter(text: String, word: IntRange): IntRange? {
    val space = word.last + 1
    if (space + 1 > text.lastIndex || text[space] != ' ' || !text[space + 1].isLetter()) return null
    return wordAround(text, space + 1)
}

/** Capitalised words that start sentences more often than they name anyone. */
private val NOT_NAMES = setOf(
    "A", "An", "The", "And", "But", "Or", "Nor", "So", "Yet", "Then", "Now", "Well", "Oh", "Ah", "O", "Yes", "No", "Not",
    "I", "It", "Its", "He", "She", "They", "We", "You", "Me", "Him", "Her", "Them", "Us", "His", "Hers", "Their", "Our", "My", "Your",
    "This", "That", "These", "Those", "There", "Here", "What", "Who", "Whom", "Whose", "Which", "When", "Where", "Why", "How",
    "If", "As", "At", "In", "On", "Of", "For", "With", "By", "To", "From", "Into", "After", "Before", "While", "Though", "Although",
    "Is", "Was", "Be", "Do", "Did", "Does", "Let", "Down", "Up", "All", "Some", "One", "Every", "Each", "Even", "Only", "Just",
)
