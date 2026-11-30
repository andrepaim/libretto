package libretto.importer

import org.junit.Assert.assertEquals
import org.junit.Test

class SentencesTest {
    private fun split(text: String): List<String> = Sentences.split(text, 0, text.length).map { text.substring(it.start, it.end) }

    private fun check(text: String, vararg expected: String) = assertEquals(text, expected.toList(), split(text))

    @Test
    fun plainSentences() = check("It was cold. He left! Did she? Yes.", "It was cold.", "He left!", "Did she?", "Yes.")

    @Test
    fun titles() = check(
        "Mr. Smith met Mrs. Jones and Dr. Watson at St. Paul's. Then Messrs. Baring came.",
        "Mr. Smith met Mrs. Jones and Dr. Watson at St. Paul's.", "Then Messrs. Baring came.",
    )

    @Test
    fun initials() = check("J. K. Rowling and M. Lambert came. They sat.", "J. K. Rowling and M. Lambert came.", "They sat.")

    @Test
    fun thePronounIEndsASentence() = check("He saw Agrafena and I. Then we left.", "He saw Agrafena and I.", "Then we left.")

    @Test
    fun latinAbbreviations() = check(
        "Some fruits, e.g. Apples, keep well, i.e. For months. Others do not.",
        "Some fruits, e.g. Apples, keep well, i.e. For months.", "Others do not.",
    )

    @Test
    fun numberAbbreviation() = check("He lived at No. 7 Baker Street. It rained.", "He lived at No. 7 Baker Street.", "It rained.")

    @Test
    fun ellipsisAttachedToAWordEndsASentenceBeforeACapital() =
        check("He waited... Nobody came... and then he went.", "He waited...", "Nobody came... and then he went.")

    @Test
    fun aFreeStandingEllipsisIsAPause() = check("I tracked her ... I shall go on.", "I tracked her ... I shall go on.")

    @Test
    fun unicodeEllipsis() = check("He waited… Nobody came.", "He waited…", "Nobody came.")

    @Test
    fun dialogueWithASpeechVerbAfterTheQuote() {
        check("\"Ach, mein Gott!\" cried the German.", "\"Ach, mein Gott!\" cried the German.")
        check("\"Help!\" Ivan cried. \"Help!\"", "\"Help!\" Ivan cried.", "\"Help!\"")
        check("“Oh!” said I. “No.”", "“Oh!” said I.", "“No.”")
    }

    @Test
    fun aQuotationEndingASentence() = check(
        "\"I will go.\" He went. \"Will you?\" She would not.",
        "\"I will go.\"", "He went.", "\"Will you?\"", "She would not.",
    )

    @Test
    fun aLowerCaseWordAfterAQuestionContinuesTheSentence() =
        check("\"How so? how can it affect them?\"", "\"How so? how can it affect them?\"")

    @Test
    fun parenthesesAndBrackets() = check("(He left.) Then she came. [Done.] End.", "(He left.)", "Then she came.", "[Done.]", "End.")

    @Test
    fun numbersAndYears() = check("It was 1865. In 1866 it ended.", "It was 1865.", "In 1866 it ended.")

    @Test
    fun aDecimalNumberIsNotABoundary() = check("It cost 3.50 roubles. Fine.", "It cost 3.50 roubles.", "Fine.")

    @Test
    fun repeatedPunctuation() = check("What?! Never!!! Well.", "What?!", "Never!!!", "Well.")

    @Test
    fun leadingAndTrailingSpaceIsNotPartOfASentence() = check("  One.  Two.  ", "One.", "Two.")

    @Test
    fun linesOfVerseRunOn() = check(
        "Sweet is the breath of morn,\nher rising sweet.\nWith charm of earliest birds;",
        "Sweet is the breath of morn,\nher rising sweet.", "With charm of earliest birds;",
    )

    @Test
    fun aFragmentWithoutWordsJoinsThePreviousSentence() = check("He said so. --", "He said so. --")

    @Test
    fun offsetsAreIntoTheWholeText() {
        val text = "xx One. Two. yy"
        assertEquals(listOf(Span(3, 7), Span(8, 12)), Sentences.split(text, 3, 12))
    }
}
