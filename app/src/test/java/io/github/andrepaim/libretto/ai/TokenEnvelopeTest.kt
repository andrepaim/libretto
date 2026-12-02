// Copied from DistillPod's core/src/test/kotlin/dev/distillpod/core/TokenEnvelopeTest.kt at commit
// 8b204f715d3d175b49089420c0f31e17b79effee (GPL-3.0-only). Changes: the package.
package io.github.andrepaim.libretto.ai
import javax.crypto.KeyGenerator
import org.junit.Assert.*
import org.junit.Test

class TokenEnvelopeTest {
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    @Test fun `credentials round trip without storing plaintext`() {
        val encrypted = sealToken("private-refresh-token", key)
        assertFalse(String(encrypted).contains("private-refresh-token"))
        assertEquals("private-refresh-token", openToken(encrypted, key))
        assertFalse(encrypted.contentEquals(sealToken("private-refresh-token", key)))
    }
    @Test fun `tampering and wrong key fail authentication`() {
        val encrypted = sealToken("secret", key)
        encrypted[encrypted.lastIndex] = (encrypted.last().toInt() xor 1).toByte()
        assertThrows(Exception::class.java) { openToken(encrypted, key) }
        val other = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        assertThrows(Exception::class.java) { openToken(sealToken("secret", key), other) }
    }
}
