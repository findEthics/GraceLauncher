package com.galaxyrio.gracelauncher

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.galaxyrio.gracelauncher.ring.RingMode
import com.galaxyrio.gracelauncher.ring.RingPreferences
import com.galaxyrio.gracelauncher.ui.LauncherActions
import com.galaxyrio.gracelauncher.ui.LauncherUiState
import com.galaxyrio.gracelauncher.ui.settings.LauncherSettingsScreen
import com.galaxyrio.gracelauncher.ui.theme.GraceLauncherTheme
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RingSettingsTest {
    @get:Rule val compose = createComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val prefsFile get() = context.getSharedPreferences("notification_ring", android.content.Context.MODE_PRIVATE)

    @Before fun clean() { prefsFile.edit().clear().commit() }
    @After fun restore() { prefsFile.edit().clear().commit() }

    private fun openPage() {
        compose.setContent {
            GraceLauncherTheme(darkTheme = false, dynamicColor = false) { LauncherSettingsScreen(LauncherUiState(isLoadingApps = false), LauncherActions(), onBack = {}) }
        }
        compose.onNodeWithTag("settings_category_productivity").performClick()
        compose.onNodeWithTag("settings_notification_ring").performScrollTo().performClick()
        compose.onNodeWithTag("settings_ring").assertIsDisplayed()
    }

    @Test fun defaultsOffBreathingAndSavesModeAndEnablement() {
        openPage()
        compose.onNodeWithTag("ring_enable").assertIsOff()
        compose.onNodeWithTag("ring_mode_breathing").assertIsSelected()
        compose.onNodeWithTag("ring_mode_steady").performScrollTo().performClick()
        compose.onNodeWithTag("ring_enable").performClick().assertIsOn()
        compose.runOnIdle { assertTrue(prefsFile.getBoolean("enabled", false)); assertEquals("Steady", prefsFile.getString("mode", null)) }
    }

    @Test fun typedValuesAreValidatedAndResetKeepsModeAndEnablement() {
        openPage()
        compose.onNodeWithTag("ring_enable").performClick()
        compose.onNodeWithTag("ring_mode_steady").performScrollTo().performClick()
        compose.onNodeWithTag("ring_diameter_value").performScrollTo().performTextReplacement("60")
        compose.onNodeWithTag("ring_thickness_value").performScrollTo().performTextReplacement("6")
        compose.runOnIdle { assertEquals(60, prefsFile.getInt("diameter", -1)); assertEquals(6, prefsFile.getInt("thickness", -1)) }
        compose.onNodeWithTag("ring_diameter_value").performTextReplacement("5000") // out of range: ignored
        compose.runOnIdle { assertEquals(60, prefsFile.getInt("diameter", -1)) }
        compose.onNodeWithTag("ring_reset").performScrollTo().performClick()
        compose.runOnIdle {
            assertFalse(prefsFile.contains("diameter")); assertEquals(3, prefsFile.getInt("thickness", -1))
            assertTrue(prefsFile.getBoolean("enabled", false)); assertEquals("Steady", prefsFile.getString("mode", null))
        }
    }

    @Test fun previewIsLocalAndTogglesOff() {
        openPage()
        compose.onNodeWithTag("ring_preview_canvas").assertDoesNotExist()
        compose.onNodeWithTag("ring_preview").performScrollTo().performClick()
        compose.onNodeWithTag("ring_preview_canvas").assertExists()
        compose.onNodeWithTag("ring_preview").performClick()
        compose.onNodeWithTag("ring_preview_canvas").assertDoesNotExist()
    }

    @Test fun preferencesSurviveRecreationAndFallBackWhenInvalid() {
        prefsFile.edit().putString("mode", "bogus").putInt("thickness", 999).putInt("diameter", -4).commit()
        val prefs = RingPreferences(context)
        try {
            assertEquals(RingMode.Breathing, prefs.mode); assertEquals(12, prefs.calibration.thickness); assertEquals(12, prefs.calibration.diameter)
            prefs.enable(true)
            RingPreferences(context).use { assertTrue(it.enabled) }
        } finally { prefs.close() }
    }
}
