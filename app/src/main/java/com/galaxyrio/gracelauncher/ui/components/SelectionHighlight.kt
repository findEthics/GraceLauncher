package com.galaxyrio.gracelauncher.ui.components

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** The launcher-wide selected/focused row style (magic panels, `/` popup, `+` menu, Home/drawer rows, app search). */
object SelectionHighlight {
    val Shape = RoundedCornerShape(20.dp)
}

@Composable
fun selectionHighlightColor(): Color = MaterialTheme.colorScheme.secondaryContainer

@Composable
fun onSelectionHighlightColor(): Color = MaterialTheme.colorScheme.onSecondaryContainer
