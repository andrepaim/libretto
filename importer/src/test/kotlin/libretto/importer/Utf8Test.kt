package libretto.importer

import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class Utf8Test {
    private fun bytes(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }

    /** The JDK's strict decoder, as a reference on this desktop: null when it refuses the bytes. */
    private fun jdk(b: ByteArray): String? = try {
        Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(b)).toString()
    } catch (e: java.nio.charset.CharacterCodingException) {
        null
    }

    @Test
    fun wellFormedTextOfEveryLength() {
        val text = "a é € 𝐀 \u0000 ￿ ퟿  􏿿"
        val encoded = text.toByteArray(Charsets.UTF_8)
        assertEquals(text, Utf8.decode(encoded))
        assertArrayEquals(encoded, Utf8.encode(text))
    }

    @Test
    fun malformedBytesAreRefused() {
        val bad = listOf(
            bytes(0x80), // a continuation byte alone
            bytes(0xC3), // truncated
            bytes(0xE2, 0x82), // truncated
            bytes(0xC0, 0xAF), // overlong '/'
            bytes(0xC1, 0xBF), // overlong
            bytes(0xE0, 0x80, 0xAF), // overlong
            bytes(0xF0, 0x80, 0x80, 0xAF), // overlong
            bytes(0xED, 0xA0, 0x80), // a surrogate, U+D800
            bytes(0xED, 0xBF, 0xBF), // a surrogate, U+DFFF
            bytes(0xF4, 0x90, 0x80, 0x80), // above U+10FFFF
            bytes(0xF5, 0x80, 0x80, 0x80),
            bytes(0xFE),
            bytes(0xFF),
            bytes(0xE2, 0x28, 0xA1), // a bad continuation
            bytes(0x61, 0xC3, 0x28),
        )
        for (b in bad) {
            assertNull(b.joinToString(" ") { "%02X".format(it) }, Utf8.decode(b))
            assertNull(jdk(b))
        }
    }

    @Test
    fun agreesWithTheJdkOnRandomBytes() {
        val random = Random(20261130)
        for (n in 0 until 20000) {
            val b = ByteArray(random.nextInt(1, 8)) { random.nextInt(256).toByte() }
            assertEquals(b.joinToString(" ") { "%02X".format(it) }, jdk(b), Utf8.decode(b))
        }
    }
}
