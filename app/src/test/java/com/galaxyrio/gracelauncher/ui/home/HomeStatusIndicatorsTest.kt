package com.galaxyrio.gracelauncher.ui.home

import androidx.compose.ui.graphics.Color
import com.galaxyrio.gracelauncher.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HomeStatusIndicatorsTest {
    @Test
    fun wifiIndicatorTracksWifiAssociationRatherThanOtherNetworks() {
        val networksWithoutWifi = listOf(false, false)
        // Transport-only input: no Internet-validation state can hide an associated Wi-Fi network.
        val vpnDefaultWithWifiAssociation = listOf(false, true)

        assertEquals(R.drawable.home_wifi_disconnected, wifiDisconnectedIcon(networksWithoutWifi))
        assertNull(wifiDisconnectedIcon(vpnDefaultWithWifiAssociation))
        assertEquals(R.drawable.home_wifi_disconnected, wifiDisconnectedIcon(emptyList()))
    }

    @Test
    fun batteryPercentageUsesErrorColorOnlyFromZeroThroughTwenty() {
        val normal = Color.Blue
        val error = Color.Red

        listOf(0, 19, 20).forEach { level ->
            assertEquals("level $level", error, batteryPercentageColor(level, normal, error))
        }
        listOf(21, 100).forEach { level ->
            assertEquals("level $level", normal, batteryPercentageColor(level, normal, error))
        }
        assertEquals(normal, batteryPercentageColor(null, normal, error))
        assertEquals(normal, batteryPercentageColor(-1, normal, error))
    }
}
