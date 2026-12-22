package libretto.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LiteraryHighlightsTest {
    private fun read(rows: String) = PackReader.read(
        Fixtures.packFile("valid").readText().replaceFirst("{", """{"highlights":[$rows],"""),
    )

    private val passage = """{"start_sentence":9,"end_sentence":10,"sources":["wikiquote","ai"],"significance":0.8}"""

    @Test
    fun rangesUseGlobalIdsAndRemainHiddenUntilComplete() {
        val pack = (read(passage) as PackResult.Valid).pack
        val text = pack.text.included!!
        val highlight = text.highlights.single()
        assertEquals(9..10, highlight.sentences)
        assertEquals(listOf("wikiquote", "ai"), highlight.sources)
        assertEquals(0.8, highlight.significance!!, 0.0)
        val end = SentenceTime(1, 10_000, 15_000)
        assertTrue(!highlight.available(end, 1, 14_999, null))
        assertTrue(highlight.available(end, 1, 15_000, null))
        assertTrue(!highlight.available(end, 0, 100_000, null))
        assertTrue(!highlight.available(null, 0, 0, 10))
        assertTrue(highlight.available(null, 0, 0, 11))
        assertTrue(!highlight.available(null, 0, 0, null))
        assertTrue(Fixtures.validPack().text.included!!.highlights.isEmpty())
    }

    @Test
    fun invalidOrOverlappingRangesAreRefused() {
        for (bad in listOf(
            passage.replace(":9,", ":8,"), passage.replace(":9,", ":7,"),
            passage.replace("0.8", "1.2"), passage.replace("wikiquote", "popular"),
            passage.replace(":10,", ":12,"), passage.replace(":9,", ":true,"),
            "$passage,$passage",
        )) {
            val result = read(bad) as PackResult.Refused
            assertEquals("highlights", result.problems.single().code)
        }
    }
}
