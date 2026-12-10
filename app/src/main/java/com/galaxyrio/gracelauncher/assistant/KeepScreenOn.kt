package com.galaxyrio.gracelauncher.assistant

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.keepScreenOn
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState

@Composable
internal fun Modifier.keepScreenOnWhile(active: Boolean): Modifier {
    val state by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    return keepScreenOnWhen(active, state)
}

// Compose owns each attached request; removing one cannot clear another owner's request.
// https://developer.android.com/develop/background-work/background-tasks/awake/screen-on
internal fun Modifier.keepScreenOnWhen(active: Boolean, state: Lifecycle.State): Modifier =
    if (active && state.isAtLeast(Lifecycle.State.RESUMED)) keepScreenOn() else this
