package libretto.importer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Blocks and chapters on small excerpts of the Phase 0 books (all public domain). */
class LayoutTest {
    private fun import(body: String): Edition {
        val source = ("*** START OF THE PROJECT GUTENBERG EBOOK 1 ***\n\n\n\n" + body + "\n\n*** END OF THE PROJECT GUTENBERG EBOOK 1 ***\n").toByteArray()
        val e = Importer.import(source, "u")
        Fixtures.checkInvariants(e, source)
        return e
    }

    private fun blocks(e: Edition) = e.blocks.map { it.kind to e.text.substring(it.start, it.end) }

    private fun kindOf(e: Edition, prefix: String): String =
        e.blocks.first { e.text.substring(it.start, it.end).startsWith(prefix) }.kind

    private fun titles(e: Edition) = e.chapters.map { it.level to it.title }

    @Test
    fun transcriptionMarkupAroundALineIsRemoved() {
        // Gutenberg 1342 marks the opening and the address line of a letter with /* ... */.
        val e = import(
            """
            CHAPTER VII.

            “It is from Miss Bingley,” said Jane, and then read it aloud.

                 /* NIND “My dear friend, */

                 “If you are not so compassionate as to dine to-day with Louisa and
                 me, we shall be in danger of hating each other for the rest of our
                 lives.

                 /* RIGHT “Hunsford, near Westerham, Kent, _15th October_. */

                 “Dear Sir,
            """.trimIndent(),
        )
        assertFalse(e.text, e.text.contains("/*") || e.text.contains("*/") || e.text.contains("NIND") || e.text.contains("RIGHT"))
        assertTrue(blocks(e).contains("paragraph" to "“My dear friend,"))
        assertTrue(blocks(e).contains("paragraph" to "“Hunsford, near Westerham, Kent, 15th October."))
        val p = e.text.indexOf("15th October")
        assertTrue(Span(p, p + "15th October".length) in e.emphasis)
    }

    @Test
    fun bracketedTextOfTheBookIsProseButNotesAreOther() {
        // Gutenberg 36034 and 40745.
        val e = import(
            """
            CHAPTER I.

            And I hurried to read the letter; I had a presentiment of something
            dreadful and did not know what to think.

            ["Oh, if only he were you," echoed in my mind. I remembered your words,
            Nastenka!]

            [Footnote 1: i. e. small bean.]

            [Illustration: He came down to see the place]

            [1] The author of the diary and the diary itself are, of course,
            imaginary.
            """.trimIndent(),
        )
        assertEquals("paragraph", kindOf(e, "[\"Oh, if only"))
        assertEquals("other", kindOf(e, "[Footnote 1"))
        assertEquals("other", kindOf(e, "[Illustration"))
        assertEquals("other", kindOf(e, "[1] The author"))
    }

    @Test
    fun transcribersNotesAtTheEndAreOther() {
        // Gutenberg 36034.
        val e = import(
            """
            CHAPTER I.

            Then Semyon Ivanovitch subsided, but after lying down for five minutes he
            raised his head again.


            Transcriber's Notes:

            The list of novels translated by Constance Garnett was moved from front
            of book to the end. Punctuation was standardized.

            Changes to text:

              'grandchlid' to 'grandchild' ... I tell you this, grandchild, ...
              'terrestial' to 'terrestrial' ... whole terrestrial globe ...
            """.trimIndent(),
        )
        assertEquals("other", kindOf(e, "Transcriber's Notes"))
        assertEquals("other", kindOf(e, "The list of novels"))
        assertEquals("other", kindOf(e, "Changes to text"))
        assertEquals("other", kindOf(e, "'grandchlid'"))
        assertEquals("paragraph", kindOf(e, "Then Semyon"))
    }

    @Test
    fun aPublishersListAfterThePrintersImprintIsNotAChapter() {
        // Gutenberg 36034.
        val e = import(
            """
            CHAPTER I.

            My liver is bad, well--let it get worse! I am a sick man. I am a spiteful
            man. I am an unattractive man.




              PRINTED IN GREAT BRITAIN BY RICHARD CLAY & SONS, LIMITED,
              BRUNSWICK ST., STAMFORD ST., S.E. 1, AND BUNGAY, SUFFOLK




              NOVELS BY FYODOR DOSTOEVSKY

              Translated from the Russian by
              CONSTANCE GARNETT.


              THE BROTHERS KARAMAZOV
              THE IDIOT
              THE POSSESSED
            """.trimIndent(),
        )
        assertEquals(listOf(1 to "CHAPTER I."), titles(e))
        assertEquals("other", kindOf(e, "PRINTED IN GREAT BRITAIN"))
        assertEquals("other", kindOf(e, "NOVELS BY FYODOR"))
        assertEquals("other", kindOf(e, "THE BROTHERS KARAMAZOV"))
    }

    @Test
    fun aCollectionWhoseStoryIsDividedIntoParts() {
        // Gutenberg 36034: a story in nights, a novel in parts with a footnote mark in its
        // title, then more stories. Parts and nights are inside their story, not the stories
        // after them inside the last part.
        val e = import(
            """
            WHITE NIGHTS

            A SENTIMENTAL STORY FROM THE DIARY OF A DREAMER


            FIRST NIGHT

            It was a wonderful night, such a night as is only possible when we are
            young, dear reader. The sky was so starry, so bright that, looking at
            it, one could not help asking oneself a question.


            SECOND NIGHT

            "Well, so you have survived!" she said, pressing both my hands. "I've
            been here for the last two hours; you don't know what a state I have
            been in all day."




              NOTES FROM UNDERGROUND[1]
              A NOVEL

              PART I
              UNDERGROUND


            I

            I am a sick man.... I am a spiteful man. I am an unattractive man. I
            believe my liver is diseased. However, I know nothing at all about my
            disease, and do not know for certain what ails me.


            II

            I want now to tell you, gentlemen, whether you care to hear it or not,
            why I could not even become an insect. I tell you solemnly, that I have
            many times tried to become an insect.




              PART II

              À PROPOS OF THE WET SNOW


            I

            At that time I was only twenty-four. My life was even then gloomy, ill-
            regulated, and as solitary as that of a savage. I made friends with no
            one and positively avoided talking.




            A FAINT HEART

            A STORY


            Under the same roof in the same flat on the same fourth storey lived two
            young men, colleagues in the service, Arkady Ivanovitch Nefedevitch and
            Vasya Shumkov.
            """.trimIndent(),
        )
        assertEquals(
            listOf(
                1 to "WHITE NIGHTS", 2 to "FIRST NIGHT", 2 to "SECOND NIGHT",
                1 to "NOTES FROM UNDERGROUND A NOVEL", 2 to "PART I UNDERGROUND", 2 to "I", 2 to "II",
                2 to "PART II. À PROPOS OF THE WET SNOW", 2 to "I",
                1 to "A FAINT HEART",
            ),
            titles(e),
        )
        assertEquals("heading", kindOf(e, "A SENTIMENTAL STORY"))
    }

    @Test
    fun aNovelWithPartsAndTitledChaptersKeepsItsParts() {
        // A book title directly before PART I, and titled chapters inside each part: the parts
        // stay above the chapters.
        val e = import(
            """
            THE OLD HOUSE




            PART I




            THE ARRIVAL

            We came to the old house late on a winter evening, when the snow lay deep
            in the lanes and the lamps were lit in every window of the village street.




            THE GARDEN

            The garden was larger than we had thought, and wilder; nobody had cut the
            hedges for years, and the paths had all but vanished under the brambles.




            PART II




            THE LETTER

            A letter came for my father in the spring, and after he had read it he sat
            for a long time at the window without saying a word to any of us.
            """.trimIndent(),
        )
        assertEquals(
            listOf(1 to "PART I", 2 to "THE ARRIVAL", 2 to "THE GARDEN", 1 to "PART II", 2 to "THE LETTER"),
            titles(e),
        )
    }
}
