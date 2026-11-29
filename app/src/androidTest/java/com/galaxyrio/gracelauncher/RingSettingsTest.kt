package com.galaxyrio.gracelauncher

import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.galaxyrio.gracelauncher.ring.RingColorMode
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

    // Settings pages are lazy lists: off-screen rows are not composed, so scroll by node before touching them.
    private fun scrolled(tag: String): SemanticsNodeInteraction {
        compose.onNodeWithTag("settings_list").performScrollToNode(hasTestTag(tag))
        return compose.onNodeWithTag(tag)
    }

    private lateinit var dispatcher: OnBackPressedDispatcher

    private fun back() { compose.runOnUiThread { dispatcher.onBackPressed() }; compose.waitForIdle() }

    private fun openPage() {
        compose.setContent {
            val owner = requireNotNull(LocalOnBackPressedDispatcherOwner.current)
            SideEffect { dispatcher = owner.onBackPressedDispatcher }
            GraceLauncherTheme(darkTheme = false, dynamicColor = false) { LauncherSettingsScreen(LauncherUiState(isLoadingApps = false), LauncherActions(), onBack = {}) }
        }
        compose.onNodeWithTag("settings_category_productivity").performClick()
        scrolled("settings_notification_ring").performClick()
        compose.onNodeWithTag("settings_ring").assertIsDisplayed()
    }

    @Test fun defaultsOffBreathingAndSavesModeAndEnablement() {
        openPage()
        compose.onNodeWithTag("ring_enable").assertIsOff()
        scrolled("ring_mode_breathing").assertIsSelected()
        scrolled("ring_mode_steady").performClick()
        scrolled("ring_enable").performClick().assertIsOn()
        compose.runOnIdle { assertTrue(prefsFile.getBoolean("enabled", false)); assertEquals("Steady", prefsFile.getString("mode", null)) }
    }

    @Test fun typedValuesAreValidatedAndResetKeepsModeAndEnablement() {
        openPage()
        compose.onNodeWithTag("ring_enable").performClick()
        scrolled("ring_mode_steady").performClick()
        scrolled("ring_diameter_value").performTextReplacement("60")
        compose.runOnIdle { assertEquals(60, prefsFile.getInt("diameter", -1)) }
        compose.onNodeWithTag("ring_thickness").assertDoesNotExist()
        scrolled("ring_diameter_value").performTextReplacement("5000") // out of range: ignored
        compose.runOnIdle { assertEquals(60, prefsFile.getInt("diameter", -1)) }
        scrolled("ring_reset").performClick()
        compose.runOnIdle {
            assertFalse(prefsFile.contains("diameter"))
            assertTrue(prefsFile.getBoolean("enabled", false)); assertEquals("Steady", prefsFile.getString("mode", null))
        }
    }

    @Test fun previewIsLocalAndTogglesOff() {
        openPage()
        compose.onNodeWithTag("ring_preview_canvas").assertDoesNotExist()
        scrolled("ring_preview").performClick()
        compose.onNodeWithTag("ring_preview_canvas").assertExists()
        // With no eligible notifications the preview is labeled as sample symbols.
        compose.onNodeWithText(context.getString(R.string.ring_preview_sample)).assertExists()
        compose.onNodeWithTag("ring_preview").performClick()
        compose.onNodeWithTag("ring_preview_canvas").assertDoesNotExist()
    }

    @Test fun backClosesOnlyThePreviewThenLeavesThePage() {
        openPage()
        scrolled("ring_diameter_value").performTextReplacement("60")
        scrolled("ring_preview").performClick()
        compose.onNodeWithTag("ring_preview_canvas").assertExists()
        back()
        compose.onNodeWithTag("ring_preview_canvas").assertDoesNotExist()
        compose.onNodeWithTag("settings_ring").assertIsDisplayed()
        compose.runOnIdle { assertEquals(60, prefsFile.getInt("diameter", -1)) }
        back()
        compose.onNodeWithTag("settings_ring").assertDoesNotExist()
        compose.onNodeWithTag("settings_productivity").assertIsDisplayed()
    }

    @Test fun iconColorDefaultsToWhiteSavesColorAndSurvivesReset() {
        openPage()
        scrolled("ring_color_white").assertIsSelected()
        compose.runOnIdle { assertFalse(prefsFile.contains("color_mode")) }
        scrolled("ring_color_color").performClick().assertIsSelected()
        compose.runOnIdle { assertEquals("Color", prefsFile.getString("color_mode", null)) }
        scrolled("ring_diameter_value").performTextReplacement("60")
        scrolled("ring_reset").performClick()
        compose.runOnIdle { assertFalse(prefsFile.contains("diameter")); assertEquals("Color", prefsFile.getString("color_mode", null)) }
        scrolled("ring_color_white").performClick().assertIsSelected()
        compose.runOnIdle { assertEquals("White", prefsFile.getString("color_mode", null)) }
    }

    @Test fun preferencesSurviveRecreationAndFallBackWhenInvalid() {
        prefsFile.edit().putString("mode", "bogus").putString("color_mode", "bogus").putInt("diameter", -4).commit()
        val prefs = RingPreferences(context)
        try {
            assertEquals(RingMode.Breathing, prefs.mode); assertEquals(RingColorMode.White, prefs.colorMode); assertEquals(12, prefs.calibration.size)
            prefs.enable(true)
            RingPreferences(context).use { assertTrue(it.enabled) }
        } finally { prefs.close() }
    }
}
