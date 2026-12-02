package io.github.andrepaim.libretto.ai

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AiSettingsFileTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun file() = File(tmp.root, "chatgpt.properties")

    @Test fun `nothing saved gives no model, and the model is kept across opens`() {
        assertEquals("", AiSettingsFile(file()).model())
        AiSettingsFile(file()).setModel("gpt-b")
        assertEquals("gpt-b", AiSettingsFile(file()).model())
        assertFalse(File(file().path + ".tmp").exists())
    }

    @Test fun `the installation id is made once and kept, beside the model`() {
        val first = AiSettingsFile(file()).installationId()
        assertTrue(first, first.matches(Regex("urn:uuid:[0-9a-f-]{36}")))
        AiSettingsFile(file()).setModel("gpt-a")
        assertEquals(first, AiSettingsFile(file()).installationId())
        assertEquals("gpt-a", AiSettingsFile(file()).model())
    }

    @Test fun `a file that cannot be read gives the defaults and is replaced by the next write`() {
        file().writeBytes(byteArrayOf(0x5c, 0x75, 0x7a)) // "\uz": a broken escape, refused by Properties
        val settings = AiSettingsFile(file())
        assertEquals("", settings.model())
        settings.setModel("gpt-a")
        assertEquals("gpt-a", AiSettingsFile(file()).model())
    }
}
