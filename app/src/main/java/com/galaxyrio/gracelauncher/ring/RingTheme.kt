package com.galaxyrio.gracelauncher.ring

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.galaxyrio.gracelauncher.data.LauncherSettings
import com.galaxyrio.gracelauncher.data.ThemeMode
import com.materialkolor.PaletteStyle
import com.materialkolor.dynamicColorScheme
import com.materialkolor.dynamiccolor.ColorSpec

/** The app's actual Material primary (same inputs as GraceLauncherTheme), for use outside Compose. */
fun resolveMaterialPrimary(context: Context, settings: LauncherSettings): Int {
    val dark = when (settings.darkMode) {
        ThemeMode.Dark -> true
        ThemeMode.Light -> false
        ThemeMode.System -> context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    }
    if (settings.useDynamicColors && Build.VERSION.SDK_INT >= 31) {
        return (if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)).primary.toArgb()
    }
    return dynamicColorScheme(seedColor = Color(settings.themeColor), isDark = dark, style = PaletteStyle.TonalSpot,
        specVersion = ColorSpec.SpecVersion.SPEC_2025).primary.toArgb()
}
