package io.github.andrepaim.libretto.ui.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The name under a long-press, for "Who is this?". */
class NameAtTest {
    private val a2 = "So she was considering in her own mind, when suddenly a White Rabbit with pink eyes ran close by her."
    private val croc = "“A capital idea!” he said. Elena Ivanovna, the wife of Ivan Matveitch’s friend, expressed the desire."

    private fun at(text: String, word: String, plus: Int = 1) = nameAt(text, text.indexOf(word) + plus)

    @Test fun aNameOfSeveralWordsIsTakenWhole() {
        assertEquals("White Rabbit", at(a2, "White"))
        assertEquals("White Rabbit", at(a2, "Rabbit", 3))
        assertEquals("Elena Ivanovna", at(croc, "Ivanovna"))
    }

    @Test fun aPossessiveAndQuotesAreLeftOut() {
        assertEquals("Ivan Matveitch", at(croc, "Matveitch"))
    }

    @Test fun aWordThatIsNotANameGivesNone() {
        assertNull(at(a2, "considering"))
        assertNull(at(a2, "So"))
        assertNull(at(croc, "capital"))
        assertNull(at(croc, "A capital", 0))
        assertNull(nameAt("She took down a jar labelled “ORANGE MARMALADE”, but it was empty.", 30))
        assertNull(nameAt(a2, -1))
        assertNull(nameAt(a2, a2.length + 5))
    }

    @Test fun aNameAtTheStartOfASentenceIsStillAName() {
        assertEquals("Alice", nameAt("Alice was beginning to get very tired.", 2))
    }

    /**
     * #168: the name TalkBack's "Options for …" offers for a sentence or a phrase, as a long-press
     * on it would: the first name after its first word, else the first word if that is a name.
     */
    @Test fun theNameOfASentenceIsItsFirstNameAfterItsFirstWord() {
        assertEquals("White Rabbit", nameIn("Then the White Rabbit ran close by her."))
        assertEquals("White Rabbit", nameIn("Suddenly the White Rabbit ran close by her, and Alice followed."))
        assertEquals("Alice", nameIn("Alice was beginning to get very tired."))
        assertEquals("Ivan Matveitch", nameIn("“A capital idea!” said Ivan Matveitch’s wife."))
        assertNull(nameIn("So she was considering in her own mind."))
        assertNull(nameIn("She took down a jar labelled “ORANGE MARMALADE”, but it was empty."))
        assertNull(nameIn(""))
    }
}
