package com.galaxyrio.gracelauncher.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.galaxyrio.gracelauncher.ui.theme.launcherDarkTheme
import com.galaxyrio.gracelauncher.ui.theme.GraceLauncherTheme

/** Both activities observe the same persisted appearance settings. */
@Composable
internal fun LauncherAppTheme(viewModel: LauncherViewModel, content: @Composable () -> Unit) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val dark = launcherDarkTheme(state.settings.darkMode, isSystemInDarkTheme())
    GraceLauncherTheme(
        darkTheme = dark,
        amoledMode = state.settings.amoledMode,
        dynamicColor = state.settings.useDynamicColors,
        seedColor = Color(state.settings.themeColor),
        fontId = state.settings.appFontId,
        content = content,
    )
}
