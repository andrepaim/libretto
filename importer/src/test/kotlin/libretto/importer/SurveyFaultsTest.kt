package libretto.importer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The importer faults I1 to I6 found by the screening survey (docs/phase0-survey.md), each on a
 * few lines of the public-domain book where it was seen. Chapter bodies are shortened.
 */
class SurveyFaultsTest {
    private fun import(body: String, title: String? = null): Edition {
        val header = if (title == null) "" else "Title: $title\n\nCharacter set encoding: UTF-8\n\n"
        val source = (header + "*** START OF THE PROJECT GUTENBERG EBOOK 1 ***\n\n\n\n" + body + "\n\n*** END OF THE PROJECT GUTENBERG EBOOK 1 ***\n").toByteArray()
        val e = Importer.import(source, "u")
        Fixtures.checkInvariants(e, source)
        return e
    }

    private fun titles(e: Edition) = e.chapters.map { it.level to it.title }

    private fun block(e: Edition, prefix: String): Block =
        e.blocks.firstOrNull { e.text.substring(it.start, it.end).startsWith(prefix) }
            ?: error("no block \"$prefix\" in:\n" + e.blocks.joinToString("\n") { "${it.kind}: ${e.text.substring(it.start, it.end)}" })

    private fun kind(e: Edition, prefix: String) = block(e, prefix).kind

    // I1. Chapter headings not found.

    @Test
    fun barTitlesListedInTheContentsAreChapters() {
        // Gutenberg 54: titles standing alone, four blank lines before and two after.
        val e = import(
            """
            The Marvelous Land of Oz

            by L. Frank Baum




            LIST OF CHAPTERS

             Tip Manufactures Pumpkinhead
             The Marvelous Powder of Life
             The Flight of the Fugitives




            Tip Manufactures a Pumpkinhead


            In the Country of the Gillikins, which is at the North of the Land of
            Oz, lived a youth called Tip. There was more to his name than that, for
            old Mombi often declared that his whole name was Tippetarius.




            The Marvelous Powder of Life


            After considering the matter carefully, Tip decided that the best place
            to locate Jack would be at the bend in the road, a little way from the
            house.




            The Flight of the Fugitives


            Tip reflected.

            “It’s a hard thing, to be a marble statue,” he thought, rebelliously,
            “and I’m not going to stand it. For years I’ve been a bother to her,
            she says; so she’s going to get rid of me.”
            """.trimIndent(),
            title = "The Marvellous Land of Oz",
        )
        assertEquals(
            listOf(1 to "Tip Manufactures a Pumpkinhead", 1 to "The Marvelous Powder of Life", 1 to "The Flight of the Fugitives"),
            titles(e),
        )
        assertEquals("other", kind(e, "Tip Manufactures Pumpkinhead\nThe Marvelous"))
        assertEquals("paragraph", kind(e, "Tip reflected."))
    }

    @Test
    fun mixedCaseEssayTitlesEndingInAFullStop() {
        // Gutenberg 16722: the book's title repeated, then the essays.
        val e = import(
            """
            AMERICANS AND OTHERS

            BY
            AGNES REPPLIER, LITT.D.




            Contents

              A Question of Politeness
              The Mission of Humour




            AMERICANS AND OTHERS




            A Question of Politeness


            Many years ago a witty and rather cynical Frenchman said to me: "The
            difference between French and English manners is this. Our politeness
            is very fine at the top, and very poor at the bottom."




            The Mission of Humour.


            We were wont to be told that a sense of humour was the common heritage
            of all who spoke our tongue, and that it lay beneath the gravity of
            the race like a deep and quiet stream.
            """.trimIndent(),
            title = "Americans and Others",
        )
        assertEquals(listOf(1 to "A Question of Politeness", 1 to "The Mission of Humour."), titles(e))
        assertNull(block(e, "AMERICANS AND OTHERS").chapter)
    }

    @Test
    fun aNumberAndATitleOnOneLine() {
        // Gutenberg 42236.
        val e = import(
            """
            JEWELS OF GWAHLUR

            By Robert E. Howard




            1 Paths of Intrigue


            The cliffs rose sheer from the jungle, towering ramparts of stone that
            glinted jade-blue and dull crimson in the rising sun.




            2 A Goddess Awakens


            The Cimmerian at first made no attempt to fight the current that was
            sweeping him through lightless night.
            """.trimIndent(),
        )
        assertEquals(listOf(1 to "1 Paths of Intrigue", 1 to "2 A Goddess Awakens"), titles(e))
    }

    @Test
    fun aNumberAndATitleWithAColonOrADash() {
        // Gutenberg 1386 and 2760.
        val e = import(
            """
            *MURAT—1815*




            I—TOULON


            On the 18th of June, 1815, at the very moment when the destiny of Europe
            was being decided at Waterloo, a man dressed like a beggar was silently
            following the road from Toulon to Marseilles.




            II—CORSICA


            Murat had determined to return to Corsica, and, as we have said, he had
            been forced to wait a long while for an opportunity.




            *THE MARQUISE DE BRINVILLIERS*


            Towards the end of the year 1665, on a fine autumn evening, a considerable
            crowd was collected on the Pont Neuf.
            """.trimIndent(),
        )
        assertEquals(listOf(1 to "MURAT—1815", 2 to "I—TOULON", 2 to "II—CORSICA", 1 to "THE MARQUISE DE BRINVILLIERS"), titles(e))
        assertFalse(e.text, e.text.contains("*MURAT"))
    }

    @Test
    fun aChapterNumberWithOneBlankLineThatContinuesTheSequence() {
        // Gutenberg 32439: "I." right after the story's title, while II. and III. have four blank lines.
        val e = import(
            """
            _The Doctor, his Wife, and the Clock._

            I.


            On the 17th of July, 1851, a tragedy of no little interest occurred in
            one of the residences of the Colonnade in Lafayette Place.




            II.


            Mr. Hasbrouck, a well-known and highly respected citizen, was attacked
            in his own house by a stranger.
            """.trimIndent(),
            title = "The Doctor, his Wife, and the Clock",
        )
        assertEquals(listOf(1 to "I.", 1 to "II."), titles(e))
    }

    @Test
    fun theTitleOfThePlayAfterItsForeword() {
        // Gutenberg 7700: the play's title after a separator, so the play is not inside the foreword.
        val e = import(
            """
            FOREWORD


            Lysistrata has probably been more often translated than any other of
            the comedies of Aristophanes.

            JACK LINDSAY.


                   *       *       *       *       *


            LYSISTRATA

            The Persons of the drama.

            LYSISTRATA
            CALONICE
            MYRRHINE


            LYSISTRATA _stands alone with the Propylaea at her back._


            LYSISTRATA

            If they had been summoned to a Bacchanal, to a feast of Pan or
            Aphrodite or Genetyllis, why! the streets would have been impassable.
            There would have been a fine sound of tambourines! Now there's never a
            woman here--ah! except my neighbour Calonice, whom I see approaching
            yonder.
            """.trimIndent(),
            title = "Lysistrata",
        )
        assertEquals(listOf(1 to "FOREWORD", 1 to "LYSISTRATA"), titles(e))
        assertEquals(1, block(e, "The Persons of the drama.").chapter)
    }

    @Test
    fun sketchesNumberedByAnOrdinalAreInsideTheirWork() {
        // Gutenberg 15859: SKETCH FIRST and SECOND after the title with two blank lines, the others with four.
        val e = import(
            """
            THE LIGHTNING-ROD MAN.


            What grand irregular thunder, thought I, standing on my hearth-stone
            among the Acroceraunian hills, as the scattered bolts boomed overhead.




            THE ENCANTADAS; OR, ENCHANTED ISLES


            SKETCH FIRST.
            THE ISLES AT LARGE.

            Take five-and-twenty heaps of cinders dumped here and there in an
            outside city lot; imagine some of them magnified into mountains.


            SKETCH SECOND.
            TWO SIDES TO A TORTOISE.

            In view of the description given, may one be gay upon the Encantadas?
            Yes: that is, find one the gaiety, and he will be gay.




            SKETCH THIRD.
            ROCK RODONDO.

            To go up into a high stone tower is not only a very fine thing in
            itself, but the very best mode of gaining a comprehensive view.




            THE BELL-TOWER.


            In the south of Europe, nigh a once frescoed capital, now with dank
            mould cankering its bloom, central in a plain, stands what, at distance,
            seems the black mossed stump of some immeasurable pine.
            """.trimIndent(),
        )
        assertEquals(
            listOf(
                1 to "THE LIGHTNING-ROD MAN.", 1 to "THE ENCANTADAS; OR, ENCHANTED ISLES", 2 to "SKETCH FIRST. THE ISLES AT LARGE.",
                2 to "SKETCH SECOND. TWO SIDES TO A TORTOISE.", 2 to "SKETCH THIRD. ROCK RODONDO.", 1 to "THE BELL-TOWER.",
            ),
            titles(e),
        )
    }

    @Test
    fun aHeadingOfTwoLinesANumberAndATitle() {
        // Gutenberg 16134: "I" / "THE CALL OF THE WOODSMAN", then the numeral again.
        val e = import(
            """
            THE FIRST CHRISTMAS TREE




            I
            THE CALL OF THE WOODSMAN


            I

            The day before Christmas, in the year of our Lord 722.

            Broad snow-meadows glistening white along the banks of the river
            Moselle; pallid hill-sides blooming with mystic roses.



            II

            THE TRAIL THROUGH THE FOREST


            II

            Two years had passed, to a day, almost to an hour, since that
            Christmas eve in the cloister of Pfalzel.
            """.trimIndent(),
            title = "The First Christmas Tree",
        )
        assertEquals(listOf(1 to "I. THE CALL OF THE WOODSMAN", 1 to "II. THE TRAIL THROUGH THE FOREST"), titles(e))
        assertEquals("heading", kind(e, "I\nTHE CALL"))
    }

    @Test
    fun aPartHeadingThatEndsWithTheFirstChapterNumber() {
        // Gutenberg 12833: "PART I." / "THE MELODY." / "I." in one block.
        val e = import(
            """
            PART I.
            THE MELODY.
            I.

            Dartmouth had been at home a week and was beginning to feel bored,
            when he received a letter from his friend Hollington.




            II.

            It was a cold night in the early winter, and the wind was rising over
            the moors.




            PART II.
            THE DISCORD.
            I.

            They were married in the early spring, at the old church in the
            valley.
            """.trimIndent(),
        )
        assertEquals(listOf(1 to "PART I. THE MELODY.", 2 to "I.", 2 to "II.", 1 to "PART II. THE DISCORD.", 2 to "I."), titles(e))
    }

    @Test
    fun sectionsOfPoemsAreAboveThePoems() {
        // Gutenberg 2679: a numbered section and its name, then poems numbered from I again.
        val e = import(
            """
            PREFACE

            The verses of Emily Dickinson belong emphatically to what Emerson long
            since called "the Poetry of the Portfolio."




            I.

            LIFE.




            I.

            I'm nobody! Who are you?
            Are you nobody, too?
            Then there 's a pair of us -- don't tell!
            They 'd banish us, you know.




            II.

            I bring an unaccustomed wine
            To lips long parching, next to mine,
            And summon them to drink.




            II.

            LOVE.




            I.

            Mine by the right of the white election!
            Mine by the royal seal!
            Mine by the sign in the scarlet prison
            Bars cannot conceal!
            """.trimIndent(),
        )
        assertEquals(listOf(1 to "PREFACE", 1 to "I. LIFE.", 2 to "I.", 2 to "II.", 1 to "II. LOVE.", 2 to "I."), titles(e))
    }

    @Test
    fun aBookTitleWithItsSubtitleCommaIsStillAHeading() {
        // Gutenberg 39162: BOOK II has the subtitle "MR. COOTE, THE CHAPERON".
        val e = import(
            """
            BOOK I

            THE MAKING OF KIPPS




            CHAPTER I

            THE LITTLE SHOP AT NEW ROMNEY

            Until he was nearly arrived at manhood, it did not dawn upon Kipps that
            the circumstances of his birth were in any way mysterious.




            BOOK II

            MR. COOTE, THE CHAPERON




            CHAPTER I

            THE NEW CONDITIONS

            Kipps had been in the stables of the Royal Grand some days before he
            began to realise what his inheritance meant.
            """.trimIndent(),
        )
        assertEquals(
            listOf(
                1 to "BOOK I. THE MAKING OF KIPPS", 2 to "CHAPTER I. THE LITTLE SHOP AT NEW ROMNEY",
                1 to "BOOK II. MR. COOTE, THE CHAPERON", 2 to "CHAPTER I. THE NEW CONDITIONS",
            ),
            titles(e),
        )
    }

    // I2. Front and back matter made chapters.

    @Test
    fun theBooksOwnTitleIsNotAChapter() {
        // Gutenberg 311: the title, a byline and a citation before PART I.
        val e = import(
            """
            BUNNER SISTERS

            By Edith Wharton

            Scribner's Magazine 60 (Oct. 1916): 439-58; 60 (Nov. 1916): 575-96.




            PART I




            I

            In the days when New York's traffic moved at the pace of the drooping
            horse-car, when society applauded Christine Nilsson at the Academy of
            Music.




            II

            On the day Ann Eliza Bunner went out to buy her sister a birthday present
            the shop was closed.




            PART II




            III

            Evelina's illness was long, and the visit of the doctor was a daily
            event at the little house.
            """.trimIndent(),
            title = "Bunner Sisters",
        )
        assertEquals(listOf(1 to "PART I", 2 to "I", 2 to "II", 1 to "PART II", 2 to "III"), titles(e))
        assertNull(block(e, "BUNNER SISTERS").chapter)
        assertEquals("heading", kind(e, "BUNNER SISTERS"))
    }

    @Test
    fun aBookTitleBeforeTheFirstChapterIsNotAChapter() {
        // Gutenberg 42757 and 30302: the title repeated just before CHAPTER I.
        val e = import(
            """
            CONTENTS.

            CHAPTER I. The New Men at the Wheel.
            CHAPTER II. Gilbert's Candidate.




            THE COUNTESS OF CHARNY.




            CHAPTER I.

            THE NEW MEN AT THE WHEEL.

            The Legislative Assembly, which opened on the first of October, 1791,
            was composed of men new to public affairs.




            CHAPTER II.

            GILBERT'S CANDIDATE.

            The King had been informed of everything that had passed in the
            Assembly.
            """.trimIndent(),
            title = "The Countess of Charny; Or, The Execution of King Louis XVI",
        )
        assertEquals(listOf(1 to "CHAPTER I. THE NEW MEN AT THE WHEEL.", 1 to "CHAPTER II. GILBERT'S CANDIDATE."), titles(e))
    }

    @Test
    fun aStoryNamedLikeTheBookIsAChapterOfACollection() {
        // Gutenberg 9905: "A DEAL IN WHEAT" is the first story of A Deal in Wheat and Other Stories.
        val e = import(
            """
            A DEAL IN WHEAT


            I. THE BEAR--WHEAT AT SIXTY-TWO

            As Sam Lewiston backed the horse into the shafts of his buckboard and
            began hitching the tugs to the whiffletree, his wife came out from the
            kitchen door of the house.


            II. THE BULL--WHEAT AT A DOLLAR-TEN

            At half-past nine o'clock Cyrus Ryder, the bull, came out of his house
            and stood on the steps for a moment.




            THE WIFE OF CHINO


            I. CHINO'S WIFE

            "Tell you what," said Strelitz, the mining expert, "that mine of yours
            out there in the Panamint country is worth looking at."
            """.trimIndent(),
            title = "A Deal in Wheat; And Other Stories of the New and Old West",
        )
        assertEquals(
            listOf(
                1 to "A DEAL IN WHEAT", 2 to "I. THE BEAR--WHEAT AT SIXTY-TWO", 2 to "II. THE BULL--WHEAT AT A DOLLAR-TEN",
                1 to "THE WIFE OF CHINO", 2 to "I. CHINO'S WIFE",
            ),
            titles(e),
        )
    }

    @Test
    fun publishersMatterBeforeTheTitleAndAfterTheEnd() {
        // Gutenberg 32439.
        val e = import(
            """
            THE AUTONYM LIBRARY.


            Small works by representative writers, whose contributions will bear
            their signatures.

                32mo, limp cloth, each 50 cents.

                I. THE UPPER BERTH, by F. Marion Crawford.

                II. FOUND AND LOST, by Mary Putnam-Jacobi.




                                [Illustration]


                                  THE DOCTOR
                                   HIS WIFE
                                 AND THE CLOCK

                                      BY

                             ANNA KATHARINE GREEN




            THE DOCTOR, HIS WIFE, AND THE CLOCK




            I.


            On the 17th of July, 1851, a tragedy of no little interest occurred in
            one of the residences of the Colonnade in Lafayette Place.




            II.


            Mr. Hasbrouck, a well-known and highly respected citizen, was attacked
            in his own house by a stranger.

            THE END.




            THE INCOGNITO LIBRARY.


            A series of small books by representative writers, whose names will for
            the present not be given.

                32mo, limp cloth, each 50 cents.




            WORKS BY ANNA KATHARINE GREEN


                THE LEAVENWORTH CASE. A Lawyer’s Story. 4to, paper, 20 cents;
                  16mo, paper, 50 cents; cloth $1 00
            """.trimIndent(),
            title = "The Doctor, his Wife, and the Clock",
        )
        assertEquals(listOf(1 to "I.", 1 to "II."), titles(e))
        assertNull(block(e, "THE AUTONYM LIBRARY.").chapter)
        assertEquals("other", kind(e, "THE AUTONYM LIBRARY."))
        assertEquals("other", kind(e, "Small works by"))
        assertEquals("heading", kind(e, "THE DOCTOR\nHIS WIFE"))
        assertEquals("paragraph", kind(e, "ANNA KATHARINE GREEN"))
        assertEquals("other", kind(e, "THE INCOGNITO LIBRARY."))
        assertEquals("other", kind(e, "WORKS BY ANNA"))
        assertEquals("other", kind(e, "THE LEAVENWORTH CASE"))
    }

    @Test
    fun aListOfBooksByTheSameAuthorAtTheEndIsNotAChapter() {
        // Gutenberg 30302: no "THE END" before it.
        val e = import(
            """
            CHAPTER I

            There was no doubt that Anna was very poor, considering who she was;
            for a woman, so long as she is young and not ill-favoured, ought to be
            provided with a husband.




            CONCLUSION

            The rest of her life Anna lived in the house at Kleinwalde, and the
            people round about came to call her the Benefactress after all.




            BY THE SAME AUTHOR

            Elizabeth and Her German Garden

            The Solitary Summer
            """.trimIndent(),
            title = "The Benefactress",
        )
        assertEquals(listOf(1 to "CHAPTER I", 1 to "CONCLUSION"), titles(e))
        assertEquals("other", kind(e, "BY THE SAME AUTHOR"))
        assertEquals("other", kind(e, "The Solitary Summer"))
    }

    @Test
    fun entriesOfTheContentsAreNotChapters() {
        // Gutenberg 39786: the parts of the contents are set apart by three blank lines.
        val e = import(
            """
                                            CONTENTS


                                   PART I.—THE FORGE.

            CHAP.

                  I. BY ACT OF PARLIAMENT
                 II. THE FORGE OF JOHN STICH



                                  PART II.—THE HEATH.

                III. THE OUTLAW
                 IV. A RENCONTRE ON THE HEATH




                                      BEAU BROCADE



                                         PART I

                                        THE FORGE


                                       CHAPTER I

                                  BY ACT OF PARLIAMENT

            The gaffers stood round and shook their heads. The Squire had declared
            himself unable to do anything, and the parson said it was God's will.




                                       CHAPTER II

                                THE FORGE OF JOHN STICH

            The forge stood at the corner of the village street, and its fire could
            be seen from the high road on a winter's night.




                                         PART II

                                        THE HEATH


                                      CHAPTER III

                                       THE OUTLAW

            Through the hamlets and villages of the moor the news spread that a
            highwayman had come back to the heath.
            """.trimIndent(),
            title = "Beau Brocade",
        )
        assertEquals(
            listOf(
                1 to "PART I. THE FORGE", 2 to "CHAPTER I. BY ACT OF PARLIAMENT", 2 to "CHAPTER II. THE FORGE OF JOHN STICH",
                1 to "PART II. THE HEATH", 2 to "CHAPTER III. THE OUTLAW",
            ),
            titles(e),
        )
        assertEquals("other", kind(e, "PART II.—THE HEATH."))
    }

    @Test
    fun contentsEntriesWithDescriptionsAreNotChapters() {
        // Gutenberg 35470: each entry is a chapter number and an indented description.
        val e = import(
            """
            CONTENTS.


            Preface

            CHAPTER I.

              Theology--its definition--historical illustrations

            CHAPTER II.

              Progress, decline and final loss of the science of Theology among
              the Gentiles--foreshadowings of its restoration for the ushering in
              of the Millennium

            CHAPTER III.

              Origin of the Universe




            PREFACE.


            The present is an age of progress, of change, of rapid advance, and of
            wonderful revolutions.




            CHAPTER I.

            THEOLOGY--ITS DEFINITION--HISTORICAL ILLUSTRATIONS.

            Theology is the science of communication, or of correspondence, between
            God, angels, spirits, and men.




            CHAPTER II.

            Some of the ancients were so well versed in the science of Theology,
            that they understood the use of the Urim and Thummim.




            CHAPTER III.

            ORIGIN OF THE UNIVERSE.

            The elements are eternal; the universe is organized from them.
            """.trimIndent(),
        )
        assertEquals(
            listOf(
                1 to "PREFACE.", 1 to "CHAPTER I. THEOLOGY--ITS DEFINITION--HISTORICAL ILLUSTRATIONS.", 1 to "CHAPTER II.",
                1 to "CHAPTER III. ORIGIN OF THE UNIVERSE.",
            ),
            titles(e),
        )
        assertEquals("other", kind(e, "Progress, decline"))
    }

    @Test
    fun errataAndAnEditorsBookmarksAreNotChapters() {
        // Gutenberg 35470 and 3555.
        val e = import(
            """
            CHAPTER I.

            Theology is the science of communication, or of correspondence, between
            God, angels, spirits, and men.




            CHAPTER II.

            The elements are eternal; the universe is organized from them by the
            wisdom of the Gods.




            ERRATA.

            Page 26, line 8, for "these" read "those."




            ETEXT EDITOR'S BOOKMARKS:

            Calumny such powerful charms . . . . . . . . . . . . . . . . . . . . .
            Immortality is the recollection one leaves . . . . . . . . . . . . . .
            """.trimIndent(),
        )
        assertEquals(listOf(1 to "CHAPTER I.", 1 to "CHAPTER II."), titles(e))
        assertEquals("other", kind(e, "ERRATA."))
        assertEquals("other", kind(e, "Page 26"))
        assertEquals("other", kind(e, "ETEXT EDITOR'S"))
        assertEquals("other", kind(e, "Calumny"))
    }

    @Test
    fun advertisementsAtTheEndWithNoMarkerBeforeThem() {
        // Gutenberg 22829: the publisher's books after the last recipe, each with its price.
        val e = import(
            """
            SOUPS

            Take two pounds of mixed vegetables, wash them well, cut them up small
            and stew them gently for two hours in three pints of water.




            CAKES

            Mix one pound of wheatmeal with half a pound of chopped raisins and a
            little water, and bake in a slow oven for an hour.




            SCIENTIFIC LIVING

            A book for those who would live long and well.

            Bound in extra cloth, price, $1.00.

            Sent prepaid on receipt of price, $1.00. Address the publishers.




            RACE CULTURE

            The most important book of the year for parents.

            Paper, 50 cents; cloth, $1.00.
            """.trimIndent(),
        )
        assertEquals(listOf(1 to "SOUPS", 1 to "CAKES"), titles(e))
        assertEquals("other", kind(e, "SCIENTIFIC LIVING"))
        assertEquals("other", kind(e, "Paper, 50 cents"))
        assertEquals("paragraph", kind(e, "Mix one pound"))
    }

    @Test
    fun theUnheadedFirstSectionOfAnIntroduction() {
        // Gutenberg 21040: the introduction's sections are II., III., its first under its title.
        val e = import(
            """
            SOME INFORMAL PRELIMINARY REMARKS


            The noted Brazilian critic, Jose Verissimo, in a short but important
            essay on the deficiencies of his country's letters, has expressed
            serious doubt as to whether there exists a genuinely Brazilian
            literature.


            II.

            Machado de Assis is the outstanding figure of Brazilian letters, a
            writer whose work has been compared with that of Anatole France.




            THE ATTENDANT'S CONFESSION


            So you think that what happened to me in 1860 could be put into a
            book? Very well, I will tell it to you.




            THE FORTUNE-TELLER


            Hamlet observes to Horatio that there are more things in heaven and
            earth than are dreamt of in our philosophy.
            """.trimIndent(),
        )
        assertEquals(
            listOf(1 to "SOME INFORMAL PRELIMINARY REMARKS", 2 to "II.", 1 to "THE ATTENDANT'S CONFESSION", 1 to "THE FORTUNE-TELLER"),
            titles(e),
        )
    }

    // I3. Contents not marked other.

    @Test
    fun contentsWithASynopsisAndAPageNumberAreOther() {
        // Gutenberg 32274.
        val e = import(
            """
            CONTENTS.


            HOW THEY MET.
                                                                                   PAGE

            What there wasn't--What there was--A fancied recognition--Singular
            coincidences--Preamble and resolution--A third party--A fourth
            party--Accusation of petty larceny--Satisfactory explanation      11


            HOW THE CLUB ORGANIZED.

            The great question--Which is the best way?--The Elephant
            Club--Constitution and By-Laws--Offices and Officers              41




            HISTORY AND RECORDS.

            HOW THEY MET.


            There was no elephant in the case, at first; but a great many queer
            things happened, which were not elephants, and which were certainly not
            anything like them.




            HOW THE CLUB ORGANIZED.


            On the next evening, according to agreement, the seven assembled in the
            back room of an oyster saloon on Broadway.

            THE END.




            DOESTICKS' BOOKS.


            NOTICES OF THE PRESS. "The book is full of fun, as laughable as anything
            yet published." Price $1.00.
            """.trimIndent(),
        )
        // The running title above the first chapter's own, which the contents lists, joins it.
        assertEquals(listOf(1 to "HISTORY AND RECORDS. HOW THEY MET.", 1 to "HOW THE CLUB ORGANIZED."), titles(e))
        assertEquals("other", kind(e, "What there wasn't"))
        assertEquals("other", kind(e, "The great question"))
        assertEquals("other", kind(e, "DOESTICKS' BOOKS."))
    }

    @Test
    fun wrappedEntriesOfTheContentsAreOther() {
        // Gutenberg 15962: entries with page numbers, the first line of a part without one.
        val e = import(
            """
            Contents.



            Capital and Interest.
              Introduction                                                        1
              Capital and Interest                                                5
              The Sack of Corn                                                   19

            That Which Is Seen, and That Which Is Not Seen.
              Introduction                                                       49
              The Broken Window                                                  50

            Government                                                          119




            Capital and Interest.



            My object in this treatise is to examine into the real nature of the
            Interest of Capital, for the purpose of proving that it is lawful.




            That Which Is Seen, and That Which Is Not Seen


            In the department of economy, an act, a habit, an institution, a law,
            gives birth not only to an effect, but to a series of effects.




            Government.


            I wish some one would offer a prize for a good, simple, and intelligible
            definition of the word "government."
            """.trimIndent(),
        )
        assertEquals("other", kind(e, "Capital and Interest.\nIntroduction"))
        assertEquals("other", kind(e, "That Which Is Seen, and That Which Is Not Seen.\nIntroduction"))
        assertEquals("other", kind(e, "Government 119"))
        assertEquals(
            listOf(1 to "Capital and Interest.", 1 to "That Which Is Seen, and That Which Is Not Seen", 1 to "Government."),
            titles(e),
        )
    }

    // I4. A transcriber's note takes in what follows it.

    @Test
    fun aTranscribersNoteDoesNotTakeTheTitle() {
        // Gutenberg 30796.
        val e = import(
            """
                                     Transcriber’s Note:

              This etext was produced from Analog Science Fact & Fiction May 1963.
              Extensive research did not uncover any evidence that the U.S. copyright
              on this publication was renewed.


                                     THE DUELING MACHINE


                 The trouble with great ideas is that someone is sure to
                 expend enormous effort and ingenuity figuring out how to
                 louse them up.


                                by BEN BOVA and MYRON R. LEWIS


            Dulaq rode the slide to the upper pedestrian level, stepped off and
            walked over to the railing. The city stretched out all around him.
            """.trimIndent(),
            title = "The Dueling Machine",
        )
        assertEquals("other", kind(e, "Transcriber’s Note:"))
        assertEquals("other", kind(e, "This etext was produced"))
        assertEquals("heading", kind(e, "THE DUELING MACHINE"))
        assertEquals("paragraph", kind(e, "The trouble with great ideas"))
        assertEquals("paragraph", kind(e, "by BEN BOVA"))
    }

    // I5. Lines made headings that are not.

    @Test
    fun aSignatureAndTheLinesOfADedicationAreNotHeadings() {
        // Gutenberg 54 and 4327.
        val e = import(
            """
            Author’s Note

            Having, in a former book, described the Land of Oz, I received many
            letters from children asking for more.

            L. FRANK BAUM.

            Chicago, June, 1904


            TO

            MY FRIENDS

            PAUL AND MINNIE BOURGET




            CHAPTER I

            In the Country of the Gillikins, which is at the North of the Land of
            Oz, lived a youth called Tip.
            """.trimIndent(),
        )
        assertEquals("paragraph", kind(e, "L. FRANK BAUM."))
        assertEquals("paragraph", kind(e, "MY FRIENDS"))
        assertEquals("paragraph", kind(e, "PAUL AND MINNIE BOURGET"))
    }

    // I6. Markup and decoration left in the text.

    @Test
    fun boldMarkupIsRemovedAndRecorded() {
        // Gutenberg 61635.
        val e = import(
            """
            CHAPTER I

            =1. Opening Frontiers.=—New trails are blazed, frontiers are pushed
            back, and the nation grows.

            =4. Scots, Scotch-Irish, and Welsh.=—Sturdy Scotch-Irish and Scots
            open the back country. See http://example.org/books?vid=Oz3E2 for it.
            """.trimIndent(),
        )
        assertTrue(e.text, e.text.contains("1. Opening Frontiers.—New trails are blazed"))
        assertTrue(e.text, e.text.contains("4. Scots, Scotch-Irish, and Welsh.—Sturdy"))
        assertTrue(e.text, e.text.contains("vid=Oz3E2"))
        assertFalse(e.text, e.text.contains("=1.") || e.text.contains("Welsh.="))
        val s = e.text.indexOf("4. Scots")
        assertTrue(Span(s, s + "4. Scots, Scotch-Irish, and Welsh.".length) in e.emphasis)
        assertTrue(Fixtures.sentenceTexts(e).none { it == "=4." || it == "4." })
    }

    @Test
    fun htmlEmphasisTagsAreEmphasis() {
        // Gutenberg 311.
        val e = import(
            """
            I

            She wondered how she could have been foolish enough to suppose that, even
            if Mr. Ramy <i>did</i> go to that particular market, he would hit on the same
            day and hour.
            """.trimIndent(),
        )
        assertFalse(e.text, e.text.contains("<i>") || e.text.contains("</i>"))
        val d = e.text.indexOf("did go")
        assertTrue(Span(d, d + 3) in e.emphasis)
    }

    @Test
    fun asterisksAroundATitleAreRemoved() {
        // Gutenberg 2760.
        val e = import(
            """
            *URBAIN GRANDIER—1634*




            CHAPTER I

            In the year 1631, on a beautiful morning in autumn, a man of about
            thirty-five years of age entered the town of Loudun.




            *NISIDA—1825*


            Those who have visited Naples know the little island of Nisida, which
            rises from the sea at the end of the bay.
            """.trimIndent(),
        )
        assertEquals(listOf(1 to "URBAIN GRANDIER—1634", 2 to "CHAPTER I", 1 to "NISIDA—1825"), titles(e))
        assertTrue(e.text.startsWith("URBAIN GRANDIER—1634\n\n"))
    }

    @Test
    fun theFrameOfABoxIsRemoved() {
        // Gutenberg 22467.
        val e = import(
            """
            SAND DOOM

            BY MURRAY LEINSTER

                +--------------------------------------------------------------+
                | _The problem was as neat a circle as one could ask for;      |
                | without repair parts, they couldn't bring in the ship that   |
                | carried the repair parts!_                                   |
                +--------------------------------------------------------------+


            Bordman knew there was something wrong when the throbbing, acutely
            uncomfortable vibration of the landing rockets reached him.
            """.trimIndent(),
        )
        val b = block(e, "The problem was")
        assertEquals("paragraph", b.kind)
        assertEquals(
            "The problem was as neat a circle as one could ask for; without repair parts, they couldn't bring in the ship that carried the repair parts!",
            e.text.substring(b.start, b.end),
        )
        assertFalse(e.text.contains("+---") || e.text.contains("|"))
    }
}
