package com.galaxyrio.gracelauncher

import android.content.Intent
import android.annotation.SuppressLint
import android.graphics.Color
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import com.galaxyrio.gracelauncher.platform.LauncherAppTransitions
import com.galaxyrio.gracelauncher.ui.LauncherAppTheme
import com.galaxyrio.gracelauncher.ui.LauncherRoute
import com.galaxyrio.gracelauncher.ui.LauncherViewModel
import com.galaxyrio.gracelauncher.ui.components.LocalAppTransitions

class MainActivity : ComponentActivity() {
    internal val homeAppNavigation = com.galaxyrio.gracelauncher.ui.home.HomeAppNavigation()
    private val launcherViewModel: LauncherViewModel by viewModels()
    private var widgetEditRequest by mutableIntStateOf(0)
    private val appTransitions by lazy { LauncherAppTransitions(this, lifecycleScope) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.getBooleanExtra(EXTRA_EDIT_WIDGET, false)) { widgetEditRequest++; intent.removeExtra(EXTRA_EDIT_WIDGET) }
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        setContent {
            CompositionLocalProvider(LocalAppTransitions provides appTransitions) {
                LauncherAppTheme(launcherViewModel) {
                    LauncherRoute(viewModel = launcherViewModel, widgetEditRequest = widgetEditRequest)
                }
            }
        }
        appTransitions.onHomeIntent(intent)
        if (intent.action == Intent.ACTION_ASSIST) launcherViewModel.assistant.openChat()
        if (savedInstanceState == null) receiveShared(intent) // a recreated Activity must not re-deliver the share
    }

    // Exported: any app may send this action; it only prefills a quoted block, nothing executes.
    private fun receiveShared(intent: Intent) {
        if (intent.action != ACTION_SHARED_TEXT) return
        val text = intent.getStringExtra(EXTRA_SHARED_TEXT)
        intent.removeExtra(EXTRA_SHARED_TEXT)
        if (text.isNullOrBlank()) return
        launcherViewModel.magic.close()
        launcherViewModel.assistant.receiveShared(text)
    }

    override fun onResume() {
        super.onResume()
        launcherViewModel.refreshApps()
        launcherViewModel.refreshSchedule()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == Intent.ACTION_ASSIST) {
            launcherViewModel.magic.close()
            launcherViewModel.assistant.openChat()
        }
        receiveShared(intent)
        if (intent.getBooleanExtra(EXTRA_EDIT_WIDGET, false)) { widgetEditRequest++; intent.removeExtra(EXTRA_EDIT_WIDGET) }
        if (intent.action == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_HOME)) {
            launcherViewModel.magic.close()
            // HOME removes the Compose editor; clear its platform focus before the next idle shortcut.
            currentFocus?.takeIf { it.onCheckIsTextEditor() }?.clearFocus()
            launcherViewModel.requestReturnHome()
            appTransitions.onHomeIntent(intent)
        }
    }

    override fun onPause() {
        homeAppNavigation.release()
        appTransitions.close()
        super.onPause()
    }

    override fun onDestroy() {
        appTransitions.close()
        super.onDestroy()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) appTransitions.close()
        return super.dispatchTouchEvent(event)
    }

    // AndroidX marks its override restricted; this must still delegate to Android's public dispatch chain.
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (launcherViewModel.magic.hardwareKey(event, currentFocus?.onCheckIsTextEditor() == true ||
                launcherViewModel.assistant.chat.visible || launcherViewModel.assistant.composerFocused)) return true
        if (launcherViewModel.assistant.hardwareKey(event, currentFocus?.onCheckIsTextEditor() == true)) return true
        if (homeAppNavigation.key(event, currentFocus?.onCheckIsTextEditor() == true)) return true
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (homeAppNavigation.motion(event, currentFocus?.onCheckIsTextEditor() == true)) return true
        return super.dispatchGenericMotionEvent(event)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) homeAppNavigation.release()
    }

    companion object {
        const val EXTRA_EDIT_WIDGET = "editHomeWidget"
        const val ACTION_SHARED_TEXT = "com.galaxyrio.gracelauncher.action.SHARED_TEXT"
        const val EXTRA_SHARED_TEXT = "sharedText"
    }
}
