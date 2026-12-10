package com.galaxyrio.gracelauncher.ui.theme

import android.os.Build
import android.content.Context
import android.content.res.Configuration
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.LocalTonalElevationEnabled
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import com.materialkolor.PaletteStyle
import com.materialkolor.dynamiccolor.ColorSpec
import com.materialkolor.dynamicColorScheme
import com.galaxyrio.gracelauncher.data.LauncherSettings
import com.galaxyrio.gracelauncher.data.ThemeMode

val Ink = Color(0xFF071A19)
val DeepTeal = Color(0xFF123B37)
val Mint = Color(0xFF8BE0CA)
val MintContainer = Color(0xFF1D514A)
val Coral = Color(0xFFFFB3A7)
val Moon = Color(0xFFF2FAF7)
val Mist = Color(0xFFB7CBC5)

val Paper = Color(0xFFF4FBF8)
val Forest = Color(0xFF0A6257)
val PaleMint = Color(0xFFA8F2DE)
val Rose = Color(0xFF8E4A43)

private val DarkColorScheme = darkColorScheme(
    primary = Mint,
    onPrimary = Ink,
    primaryContainer = MintContainer,
    onPrimaryContainer = Moon,
    secondary = PaleMint,
    onSecondary = Ink,
    tertiary = Coral,
    background = Ink,
    onBackground = Moon,
    surface = Ink,
    onSurface = Moon,
    surfaceVariant = DeepTeal,
    onSurfaceVariant = Mist,
)

private val LightColorScheme = lightColorScheme(
    primary = Forest,
    onPrimary = Paper,
    primaryContainer = PaleMint,
    onPrimaryContainer = Ink,
    secondary = DeepTeal,
    tertiary = Rose,
    background = Paper,
    onBackground = Ink,
    surface = Paper,
    onSurface = Ink,
)

internal fun launcherDarkTheme(mode: ThemeMode, systemDark: Boolean) = when (mode) {
    ThemeMode.System -> systemDark
    ThemeMode.Light -> false
    ThemeMode.Dark -> true
}

/** The same Material roles for Compose and on-demand AOD evaluation; AMOLED does not change primary. */
internal fun launcherColorScheme(context: Context, darkTheme: Boolean, dynamicColor: Boolean, seedColor: Color?): ColorScheme = when {
    dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
        if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    seedColor != null -> dynamicColorScheme(
        seedColor = seedColor, isDark = darkTheme, style = PaletteStyle.TonalSpot,
        specVersion = ColorSpec.SpecVersion.SPEC_2025,
    )
    darkTheme -> DarkColorScheme
    else -> LightColorScheme
}

internal fun launcherColorScheme(context: Context, settings: LauncherSettings): ColorScheme = launcherColorScheme(
    context,
    launcherDarkTheme(settings.darkMode, context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES),
    settings.useDynamicColors, Color(settings.themeColor),
)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun GraceLauncherTheme(
    darkTheme: Boolean = true,
    dynamicColor: Boolean = true,
    seedColor: Color? = null,
    fontId: String? = null,
    amoledMode: Boolean = false,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    // Dynamic resources are read during recomposition, as before; seeded palettes only depend on these inputs.
    val colorScheme = if (dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
        launcherColorScheme(context, darkTheme, dynamicColor, seedColor)
    else remember(context, darkTheme, dynamicColor, seedColor) { launcherColorScheme(context, darkTheme, dynamicColor, seedColor) }

    val trueBlack = darkTheme && amoledMode
    // Keep raised cards and accent colors distinct while making page and sheet
    // backgrounds truly black, for both wallpaper-derived and custom palettes.
    val colors = if (trueBlack) colorScheme.copy(
        background = Color.Black,
        surface = Color.Black,
        surfaceDim = Color.Black,
        surfaceContainerLowest = Color.Black,
        surfaceContainerLow = Color.Black,
        surfaceContainer = Color.Black,
    ) else colorScheme

    val family = rememberAppFontFamily(fontId)
    val typography = remember(family) { launcherTypography(family) }
    CompositionLocalProvider(
        LocalLauncherTypography provides typography,
        // Elevation tint must not turn the black sheets back into tinted gray.
        LocalTonalElevationEnabled provides (LocalTonalElevationEnabled.current && !trueBlack),
    ) {
        MaterialExpressiveTheme(
            colorScheme = colors,
            typography = typography,
            content = content,
        )
    }
}
