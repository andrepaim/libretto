package io.github.andrepaim.libretto.data

import org.junit.Assert.*
import org.junit.Test

class UpdatesTest {
    @Test fun includeAlphaReleasesButNeverTheBookIndexDraftsOrMissingApks() {
        fun row(version: String, draft: Boolean = false, apk: Boolean = true): String {
            val url = "https://github.com/andrepaim/libretto/releases/download/v$version/libretto-$version.apk"
            val assets = if (apk) """[{"browser_download_url":"$url"}]""" else "[]"
            return """{"tag_name":"v$version","draft":$draft,"assets":$assets}"""
        }
        val feed = listOf("""{"tag_name":"read-along-v1"}""", row("0.1.0-alpha.9"), row("0.1.0-alpha.10"),
            row("0.1.0-alpha.12", draft = true), row("0.1.0-alpha.11", apk = false)).joinToString(",", "[", "]")
        assertEquals("0.1.0-alpha.10", AppUpdates.latest(feed))
        assertTrue(AppUpdates.newer("0.1.0-alpha.10", "0.1.0-alpha.9"))
        assertFalse(AppUpdates.newer("0.1.0-alpha.9", "0.1.0-alpha.9"))
        assertTrue(AppUpdates.newer("0.1.0", "0.1.0-alpha.10"))
        assertTrue(runCatching { AppUpdates.latest("[]") }.isFailure)
    }
}
