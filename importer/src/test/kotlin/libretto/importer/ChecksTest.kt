package libretto.importer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The signs of [Checks], each on an edition made wrong on purpose the way importer 0.2.0 made
 * the books of the screening survey wrong, and on the same edition made right.
 */
class ChecksTest {
    private val header = "Title: Bunner Sisters\n\n"

    private fun body(text: String) = "*** START OF THE PROJECT GUTENBERG EBOOK 1 ***\n\n\n\n" + text + "\n\n*** END OF THE PROJECT GUTENBERG EBOOK 1 ***\n"

    private fun import(text: String, title: Boolean = true): Edition = Importer.import(((if (title) header else "") + body(text)).toByteArray(), "u")

    /** [e] with [chapters] given as (title, first block, last block, level), blocks' chapters made to match. */
    private fun withChapters(e: Edition, vararg chapters: List<Any>): Edition {
        val list = chapters.map { Chapter(it[0] as String, e.blocks[it[1] as Int].start, e.blocks[it[2] as Int].end, it[3] as Int) }
        val blocks = e.blocks.map { b ->
            val inner = list.indices.lastOrNull { list[it].start <= b.start && b.end <= list[it].end }
            b.copy(chapter = inner)
        }
        return e.copy(chapters = list, blocks = blocks)
    }

    private fun signs(e: Edition, text: String, title: String? = "Bunner Sisters"): List<String> {
        val lines = Gutenberg.strip(Gutenberg.splitLines(body(text))).lines
        return Checks.of(e, "UTF-8", lines, title).map { it.sign }
    }

    private fun blockOf(e: Edition, prefix: String) = e.blocks.indexOfFirst { e.text.substring(it.start, it.end).startsWith(prefix) }

    private val bunner = """
        BUNNER SISTERS

        By Edith Wharton




        PART I




        I

        In the days when New York's traffic moved at the pace of the drooping
        horse-car, when society applauded Christine Nilsson at the Academy of
        Music and basked in the sunsets of the Hudson River School.




        II

        On the day Ann Eliza Bunner went out to buy her sister a birthday present
        the shop was closed, and she walked the length of the street twice before
        she found another that would serve, and came home tired and happy.
    """.trimIndent()

    @Test
    fun aRightEditionRaisesNoSign() {
        val e = import(bunner)
        assertEquals(listOf("PART I", "I", "II"), e.chapters.map { it.title })
        assertEquals(emptyList<String>(), signs(e, bunner))
        assertEquals(emptyList<Check>(), e.checks)
    }

    @Test
    fun theBooksTitleMadeAChapter() {
        // Gutenberg 311 under importer 0.2.0.
        val e = import(bunner)
        val wrong = withChapters(e, listOf("BUNNER SISTERS", 0, 1, 1), listOf("PART I", 2, e.blocks.size - 1, 1),
            listOf("I", 3, 4, 2), listOf("II", 5, e.blocks.size - 1, 2))
        assertTrue(signs(wrong, bunner).toString(), "title_chapter" in signs(wrong, bunner))
    }

    @Test
    fun aLongBookWithHeadingsButNoChapters() {
        // Gutenberg 54 under importer 0.2.0: titles set apart by four blank lines, no chapter.
        val chapter = "Tip went down the road and thought about the pumpkin he had carved, and about the " +
            "old woman who would come home at night and find it on the fence by the gate.\n\n"
        val text = (1..12).joinToString("") { "\n\n\n\nThe Chapter Called Number $it\n\n\n" + chapter.repeat(60) }
        val e = import(text, title = false)
        val wrong = e.copy(chapters = emptyList(), blocks = e.blocks.map { it.copy(chapter = null) })
        val s = signs(wrong, text, null)
        assertTrue(s.toString(), "no_chapters" in s && "headings_not_chapters" in s)
        assertTrue(signs(e, text, null).toString(), signs(e, text, null).isEmpty())
    }

    @Test
    fun entriesOfTheContentsMadeChapters() {
        // Gutenberg 35470 under importer 0.2.0.
        val chapter = "The elements are eternal; the universe is organized from them by the wisdom of the Gods. ".repeat(40)
        val text = "CONTENTS.\n\nCHAPTER I.\n\nCHAPTER II.\n\nCHAPTER III.\n\n\n\n\n" +
            (1..3).joinToString("") { "CHAPTER ${"I".repeat(it)}.\n\n$chapter\n\n\n\n\n" }
        val e = import(text, title = false)
        assertEquals(listOf("other", "other", "other", "other"), e.blocks.take(4).map { it.kind })
        assertTrue(signs(e, text, null).toString(), signs(e, text, null).isEmpty())
        // Each entry of the contents a chapter of its own (blocks 1 to 3), then the real chapters.
        val real = e.chapters.map { c -> listOf(c.title, e.blocks.indexOfFirst { it.start == c.start }, e.blocks.indexOfLast { it.end <= c.end }, 1) }
        assertEquals(3, real.size)
        val tiny = listOf(listOf("CHAPTER I.", 1, 1, 1), listOf("CHAPTER II.", 2, 2, 1), listOf("CHAPTER III.", 3, 3, 1))
        val wrong = withChapters(e, *(tiny + real).toTypedArray())
        assertTrue(signs(wrong, text, null).toString(), "contents_as_chapters" in signs(wrong, text, null))
    }

    @Test
    fun publishersMatterMadeAChapter() {
        // Gutenberg 32439 under importer 0.2.0.
        val text = bunner + "\n\nTHE END.\n\n\n\n\nWORKS BY ANNA KATHARINE GREEN\n\n" +
            "THE LEAVENWORTH CASE. 4to, paper, 20 cents; cloth $1 00\n\nBEHIND CLOSED DOORS. 16mo, paper, 50 cents\n\n" +
            "HAND AND RING. 16mo, cloth, $1 00\n"
        val e = import(text)
        assertTrue(signs(e, text).toString(), signs(e, text).isEmpty())
        val works = blockOf(e, "WORKS BY")
        val wrong = withChapters(e, listOf("PART I", 2, works - 1, 1), listOf("I", 3, 4, 2), listOf("II", 5, works - 1, 2),
            listOf("WORKS BY ANNA KATHARINE GREEN", works, e.blocks.size - 1, 1))
        assertTrue(signs(wrong, text).toString(), "publisher_matter" in signs(wrong, text))
    }

    @Test
    fun aDivisionMissedLeavesItsNumbersRepeated() {
        // Gutenberg 1390 under importer 0.2.0: the stories' titles missed, their parts I, II, I, II.
        val part = "Mr. Scipio le Moyne rode down the trail with the boss and talked of the cattle all the way. ".repeat(20)
        val text = "\nThe Jimmyjohn Boss\n\n\nI\n\n$part\n\n\nII\n\n$part\n\n\n\n\nHank's Woman\n\n\nI\n\n$part\n\n\nII\n\n$part\n\n\n\n\nPadre Ignazio\n\n\n$part"
        val e = import(text, title = false)
        assertEquals(listOf("The Jimmyjohn Boss", "I", "II", "Hank's Woman", "I", "II", "Padre Ignazio"), e.chapters.map { it.title })
        assertTrue(signs(e, text, null).toString(), signs(e, text, null).isEmpty())
        val flat = e.chapters.filter { it.level == 2 }.map { c -> listOf(c.title, e.blocks.indexOfFirst { it.start == c.start }, e.blocks.indexOfLast { it.end <= c.end }, 1) }
        val wrong = withChapters(e, *flat.toTypedArray())
        assertTrue(signs(wrong, text, null).toString(), "repeated_title" in signs(wrong, text, null))
    }

    @Test
    fun aSketchOutsideItsWork() {
        // Gutenberg 15859 under importer 0.2.0: SKETCH THIRD beside the work that holds the first two.
        val sketch = "Take five-and-twenty heaps of cinders dumped here and there in an outside city lot. ".repeat(20)
        val text = "THE ENCANTADAS\n\n\nSKETCH FIRST.\n\n$sketch\n\n\nSKETCH SECOND.\n\n$sketch\n\n\n\n\nSKETCH THIRD.\n\n$sketch\n\n\n\n\nTHE BELL-TOWER\n\n\n$sketch"
        val e = import(text, title = false)
        assertEquals(listOf(1, 2, 2, 2, 1), e.chapters.map { it.level })
        val c = e.chapters.map { ch -> listOf(ch.title, e.blocks.indexOfFirst { it.start == ch.start }, e.blocks.indexOfLast { it.end <= ch.end }) }
        val wrong = withChapters(e, listOf(c[0][0], c[0][1], (c[3][1] as Int) - 1, 1), c[1] + 2, c[2] + 2, listOf(c[3][0], c[3][1], c[3][2], 1), c[4] + 1)
        assertTrue(signs(wrong, text, null).toString(), "levels_mixed" in signs(wrong, text, null))
        assertTrue(signs(e, text, null).toString(), signs(e, text, null).isEmpty())
    }

    @Test
    fun markupLeftInTheText() {
        val text = "CHAPTER I\n\nYuki San [Footnote: The honorific Chan is changed to San.] had passed from childhood into girlhood.\n\n" +
            "=4. Scots.= They came, and Mr. Ramy did go there."
        val e = import(text, title = false)
        val wrong = e.copy(text = e.text.replace("Mr. Ramy did", "Mr. Ramy=did"))
        assertTrue(signs(e, text, null).toString(), "markup_left" in signs(e, text, null))
        assertTrue(signs(wrong, text, null).contains("markup_left"))
        val clean = import("CHAPTER I\n\nYuki San had passed from childhood into girlhood, a = b, http://x.org/?vid=Oz3E2 and word* too.", title = false)
        assertTrue(signs(clean, "CHAPTER I\n\nYuki San", null).toString(), "markup_left" !in signs(clean, "", null))
    }

    @Test
    fun theContentsNamesNoChapter() {
        val chapter = "Kipps had been in the stables of the Royal Grand some days before he understood. ".repeat(30)
        val text = "CONTENTS\n\nTHE LITTLE SHOP AT NEW ROMNEY      1\nTHE EMPORIUM      40\nTHE WOOD-CARVING CLASS      80\n\n\n\n\n" +
            "CHAPTER I\n\nTHE LITTLE SHOP AT NEW ROMNEY\n\n$chapter\n\n\n\n\nCHAPTER II\n\nTHE EMPORIUM\n\n$chapter\n\n\n\n\nCHAPTER III\n\nTHE WOOD-CARVING CLASS\n\n$chapter"
        val e = import(text, title = false)
        assertTrue(signs(e, text, null).toString(), signs(e, text, null).isEmpty())
        val wrong = e.copy(chapters = e.chapters.map { it.copy(title = it.title.substringBefore('.')) })
        assertTrue(signs(wrong, text, null).toString(), "contents_unmatched" in signs(wrong, text, null))
    }

    @Test
    fun textLostByTheImporter() {
        val e = import(bunner)
        val lines = Gutenberg.strip(Gutenberg.splitLines(body(bunner + "\n\n" + "word ".repeat(2000)))).lines
        assertTrue(Checks.of(e, "UTF-8", lines, null).any { it.sign == "lost_text" })
    }
}
