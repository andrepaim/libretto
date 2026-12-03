package io.github.andrepaim.libretto.speech

import org.junit.Assert.assertEquals
import org.junit.Test

/** The bridge's answer, as WhisperBridge.cpp writes it, read back. */
class WhisperEngineParseTest {
    @Test
    fun `phrases are read with their times and text`() {
        val json = """[{"startMs":0,"endMs":10500,"text":" And so my fellow Americans, \"ask not\"."},{"startMs":10500,"endMs":11000,"text":" Thank you."}]"""
        assertEquals(
            listOf(SpeechPhrase(0, 10_500, " And so my fellow Americans, \"ask not\"."), SpeechPhrase(10_500, 11_000, " Thank you.")),
            WhisperEngine.parse(json.toByteArray()),
        )
    }

    @Test
    fun `text in any language survives, and half a character does not stop the reading`() {
        val good = """[{"startMs":0,"endMs":1000,"text":"Über die Brücke — çà 😀"}]""".toByteArray()
        assertEquals("Über die Brücke — çà 😀", WhisperEngine.parse(good).single().text)
        // A phrase that ends inside a two-byte character (whisper.cpp splits on tokens, not characters).
        val cut = "[{\"startMs\":0,\"endMs\":1000,\"text\":\"Br".toByteArray() + byteArrayOf(0xC3.toByte()) + "\"}]".toByteArray()
        assertEquals("Br�", WhisperEngine.parse(cut).single().text)
    }

    @Test
    fun `an empty answer has no phrase, and bad times are made sane`() {
        assertEquals(emptyList<SpeechPhrase>(), WhisperEngine.parse("[]".toByteArray()))
        assertEquals(SpeechPhrase(0, 0, "x"), WhisperEngine.parse("""[{"startMs":-10,"endMs":-20,"text":"x"}]""".toByteArray()).single())
    }
}
