package io.github.andrepaim.libretto.covers

import io.github.andrepaim.libretto.download.NetworkAccess
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CoverNetworkTest {
    @Test fun downloadsWaitForSettingsAndAnAllowedUnmeteredNetwork() {
        val wifi = NetworkAccess(blocked = false, metered = false, wifi = true)
        for (wifiOnly in listOf(false, true)) {
            assertFalse(canFetchCover(wifi, false, wifiOnly))
            assertFalse(canFetchCover(null, true, wifiOnly))
            assertFalse(canFetchCover(wifi.copy(blocked = true), true, wifiOnly))
            assertFalse(canFetchCover(wifi.copy(metered = true), true, wifiOnly))
            assertTrue(canFetchCover(wifi, true, wifiOnly))
        }
        assertFalse(canFetchCover(wifi.copy(wifi = false), true, true))
        assertTrue(canFetchCover(wifi.copy(wifi = false), true, false))
    }
}
