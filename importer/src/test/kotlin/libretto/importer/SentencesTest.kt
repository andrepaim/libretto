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
    fun aConjunctionAfterAQuotationOpensASentenceRatherThanAReportingClause() {
        // Gutenberg 35859 and 84 (importer 0.3.0): "But Louise laughed" is not a speaker and a verb.
        check(
            "“You’ll smother the poor thing.” But Louise laughed and regarded the scene delightedly.",
            "“You’ll smother the poor thing.”", "But Louise laughed and regarded the scene delightedly.",
        )
        check("“This is thy dirge!” As I said these words, I saw him.", "“This is thy dirge!”", "As I said these words, I saw him.")
        check("\"Oh!\" Mrs. Bennet cried.", "\"Oh!\" Mrs. Bennet cried.")
    }

    @Test
    fun theNumberOfAnItemAtTheStartOfABlock() {
        // Gutenberg 61635 and 15962 (importer 0.3.0).
        check("4. Scots, Scotch-Irish, and Welsh. They came.", "4. Scots, Scotch-Irish, and Welsh.", "They came.")
        check("IV. Theatres, Fine Arts. Ought the State to support the arts?", "IV. Theatres, Fine Arts.", "Ought the State to support the arts?")
        check("He came in 1851. Then he left.", "He came in 1851.", "Then he left.")
    }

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

    // A reporting clause after a quotation belongs to its sentence, whatever ends the quotation.

    @Test
    fun aReportingClauseWithATitledSpeaker() {
        check("\"Oh!\" Mrs. Bennet cried. \"Lizzy!\"", "\"Oh!\" Mrs. Bennet cried.", "\"Lizzy!\"")
        // Gutenberg 40745.
        check(
            "\"Still on business?\" Mr. Pralinsky observed affably, in a slightly ingratiating tone, playing with his hat.",
            "\"Still on business?\" Mr. Pralinsky observed affably, in a slightly ingratiating tone, playing with his hat.",
        )
    }

    @Test
    fun aReportingClauseAfterAPeriodInsideTheQuotation() = check(
        // Gutenberg 11.
        "“It’s the first position in dancing.” Alice said; but was dreadfully puzzled by the whole thing, and longed to change the subject.",
        "“It’s the first position in dancing.” Alice said; but was dreadfully puzzled by the whole thing, and longed to change the subject.",
    )

    @Test
    fun reportingVerbsBeyondSaidAndCried() {
        // Gutenberg 40745, 36034, 11 and 98.
        check("\"Enough!\" Klinevitch decided. \"I see there is excellent material.\"", "\"Enough!\" Klinevitch decided.", "\"I see there is excellent material.\"")
        check("\"Who denies it!\" I hastened to answer. \"Anything may happen.\"", "\"Who denies it!\" I hastened to answer.", "\"Anything may happen.\"")
        check("“Stupid things!” Alice began in a loud, indignant voice.", "“Stupid things!” Alice began in a loud, indignant voice.")
        check("\"But how about Ivan Matveitch?\" I put in, after letting the old man babble on.", "\"But how about Ivan Matveitch?\" I put in, after letting the old man babble on.")
        check("“Was it dreaded by him?” Mr. Lorry ventured to ask.", "“Was it dreaded by him?” Mr. Lorry ventured to ask.")
        check("“An invitation from the Queen to play croquet.” The Frog-Footman repeated, in the same solemn tone.", "“An invitation from the Queen to play croquet.” The Frog-Footman repeated, in the same solemn tone.")
    }

    @Test
    fun aPronounOtherThanIAfterAQuotationStartsASentence() = check(
        // Gutenberg 11 and 98.
        "“I suppose they are the jurors.” She said this last word two or three times over to herself. “Very much.” He said it with an involuntary shudder.",
        "“I suppose they are the jurors.”", "She said this last word two or three times over to herself.", "“Very much.”", "He said it with an involuntary shudder.",
    )

    @Test
    fun indirectSpeechAfterAQuotationStartsASentence() = check(
        "\"I fancied just before morning two men kept talking close by me.\" Okeanov said that he recognized Zimoveykin.",
        "\"I fancied just before morning two men kept talking close by me.\"", "Okeanov said that he recognized Zimoveykin.",
    )

    @Test
    fun aClauseThatIntroducesTheNextQuotationStartsASentence() = check(
        // Gutenberg 98.
        "Defarge went back to the counter, and said, “Certainly, a little like.” Madame sternly retorted, “I tell you a good deal like.” " +
            "Jacques Three pacifically remarked, “He is so much in your mind, see you, madame.”",
        "Defarge went back to the counter, and said, “Certainly, a little like.”", "Madame sternly retorted, “I tell you a good deal like.”",
        "Jacques Three pacifically remarked, “He is so much in your mind, see you, madame.”",
    )

    @Test
    fun aClauseThatContinuesTheSameQuotationStaysInItsSentence() {
        // Gutenberg 40745 and 36034.
        check(
            "\"Upon my word, Timofey Semyonitch!\" I cried, \"you are demanding almost supernatural self-sacrifice.\"",
            "\"Upon my word, Timofey Semyonitch!\" I cried, \"you are demanding almost supernatural self-sacrifice.\"",
        )
        check("'My benefactor!' I cried, 'I've wronged you.'", "'My benefactor!' I cried, 'I've wronged you.'")
        check("\"And, and ...\" Vasya went on, \"I have never spoken to you of this.\"", "\"And, and ...\" Vasya went on, \"I have never spoken to you of this.\"")
    }

    @Test
    fun aNameAfterAQuotationWithoutAReportingVerbStartsASentence() {
        check("\"Aïe!\" The lady dashed downstairs.", "\"Aïe!\"", "The lady dashed downstairs.")
        check("“Am I not?” Mr. Lorry opened his eyes.", "“Am I not?”", "Mr. Lorry opened his eyes.")
        check("\"Nothing, I just mentioned it!\" Emelyanoushka, my boy, I thought.", "\"Nothing, I just mentioned it!\"", "Emelyanoushka, my boy, I thought.")
    }

    @Test
    fun aFreeStandingEllipsisThatClosesAQuotationEndsTheSentence() {
        // Gutenberg 40745.
        check(
            "\"Unique opportunity! Fine tea, from our own plantations ...\" I made a nice little sum.",
            "\"Unique opportunity!", "Fine tea, from our own plantations ...\"", "I made a nice little sum.",
        )
        check("\"A shout ... some one shouted: 'wolf' ...\" I faltered out.", "\"A shout ... some one shouted: 'wolf' ...\" I faltered out.")
    }

    @Test
    fun aDashDirectlyAfterTheEndOfASentenceStartsTheNext() {
        // Gutenberg 11 and 40745.
        check(
            "“Where’s the other ladder?—Why, I hadn’t to bring but one; Bill’s got the other—Bill! fetch it here, lad!—Here, put ’em up at this corner.”",
            "“Where’s the other ladder?", "—Why, I hadn’t to bring but one; Bill’s got the other—Bill! fetch it here, lad!", "—Here, put ’em up at this corner.”",
        )
        check(
            "And what did I behold! I saw--oh, heavens!--I saw the luckless Ivan Matveitch.",
            "And what did I behold!", "I saw--oh, heavens!", "--I saw the luckless Ivan Matveitch.",
        )
        check("\"Well,\" said I.--\"Then go.\"", "\"Well,\" said I.", "--\"Then go.\"")
    }

    @Test
    fun aDashAfterAnAbbreviationDoesNotEndASentence() {
        check("P.S.--My little boy has been ailing for the last week.", "P.S.--My little boy has been ailing for the last week.")
        check("He spoke to Mr.--Smith, I think.", "He spoke to Mr.--Smith, I think.")
    }

    @Test
    fun titlesInCapitals() = check(
        // Gutenberg 1661.
        "“MY DEAR MR. SHERLOCK HOLMES,—You really did it very well. You took me in completely.”",
        "“MY DEAR MR. SHERLOCK HOLMES,—You really did it very well.", "You took me in completely.”",
    )

    @Test
    fun aTimeBeforeACapitalEndsTheSentence() {
        // Ambiguous from the characters alone. Sentence-final "p.m." is the usual case, and a
        // missed boundary would merge two sentences into one highlight.
        check("The train left at 9.15 p.m. We followed it.", "The train left at 9.15 p.m.", "We followed it.")
        check("It was 9 p.m. on Monday.", "It was 9 p.m. on Monday.")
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
