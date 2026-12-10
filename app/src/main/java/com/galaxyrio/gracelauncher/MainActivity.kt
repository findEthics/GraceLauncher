package com.galaxyrio.gracelauncher

import android.content.Intent
import android.content.pm.PackageManager
import android.annotation.SuppressLint
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Process
import android.view.KeyEvent
import android.view.MotionEvent
import android.widget.Toast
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
import kotlinx.coroutines.channels.Channel

class MainActivity : ComponentActivity() {
    internal val homeAppNavigation = com.galaxyrio.gracelauncher.ui.home.HomeAppNavigation()
    private val launcherViewModel: LauncherViewModel by viewModels()
    private var widgetEditRequest by mutableIntStateOf(0)
    private val appTransitions by lazy { LauncherAppTransitions(this, lifecycleScope) }
    /** Buffered once in the Activity only, so a cold-start share survives until the composer is composed. */
    internal val sharedAttachmentDeliveries = Channel<SharedAttachmentUri>(Channel.BUFFERED)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.action != ACTION_SHARE_DELIVERY && intent.getBooleanExtra(EXTRA_EDIT_WIDGET, false)) {
            widgetEditRequest++; intent.removeExtra(EXTRA_EDIT_WIDGET)
        }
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
        receiveShared(intent) // the process-local relay consumes a delivery once, including cold starts
    }

    // MainActivity is exported for HOME/ASSIST; only a random process-local token can authorize a share handoff.
    private fun receiveShared(intent: Intent) {
        if (intent.action != ACTION_SHARE_DELIVERY) return
        val token = try { intent.getStringExtra(EXTRA_SHARE_DELIVERY_TOKEN) } catch (_: RuntimeException) { null }
        val delivery = ShareDeliveryRelay.consume(token)
        val dataUri = runCatching { intent.data }.getOrNull()
        val mimeType = runCatching { intent.type }.getOrNull()
        val clipData = runCatching { intent.clipData }.getOrNull()
        val hasReadGrant = dataUri != null && intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0 &&
            runCatching {
                checkUriPermission(dataUri, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION) ==
                    PackageManager.PERMISSION_GRANTED
            }.getOrDefault(false)
        val validTextEnvelope = dataUri == null && mimeType == null && clipData == null &&
            intent.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) == 0
        val validAttachmentEnvelope = delivery is ShareDelivery.Attachment &&
            dataUri?.toString() == delivery.value.uri && mimeType == delivery.value.mimeType && hasReadGrant &&
            clipData?.itemCount == 1 && runCatching { clipData.getItemAt(0).uri == dataUri }.getOrDefault(false)
        clearShareEnvelope(intent)

        when {
            delivery is ShareDelivery.Text && validTextEnvelope && delivery.text.isNotBlank() -> {
                if (!launcherViewModel.assistant.enabled) {
                    Toast.makeText(this, R.string.ask_grace_disabled, Toast.LENGTH_LONG).show()
                } else {
                    launcherViewModel.magic.close()
                    launcherViewModel.assistant.receiveShared(delivery.text)
                }
            }
            delivery is ShareDelivery.Attachment && validAttachmentEnvelope -> {
                if (!launcherViewModel.assistant.enabled) {
                    Toast.makeText(this, R.string.ask_grace_disabled, Toast.LENGTH_LONG).show()
                } else {
                    launcherViewModel.magic.close()
                    if (!launcherViewModel.assistant.downloading) launcherViewModel.assistant.cancel()
                    launcherViewModel.assistant.clearForIncomingAttachmentShare()
                    launcherViewModel.assistant.openChat()
                    if (sharedAttachmentDeliveries.trySend(delivery.value).isFailure) {
                        Toast.makeText(this, R.string.ask_grace_attachment_unavailable, Toast.LENGTH_LONG).show()
                    }
                }
            }
            delivery == null || delivery is ShareDelivery.Attachment ->
                Toast.makeText(this, R.string.ask_grace_attachment_unavailable, Toast.LENGTH_LONG).show()
        }
    }

    private fun clearShareEnvelope(intent: Intent) {
        intent.replaceExtras(null)
        intent.action = null
        intent.setDataAndType(null, null)
        intent.clipData = null
        val grants = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
        intent.flags = intent.flags and grants.inv()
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
        const val ACTION_SHARE_DELIVERY = "com.galaxyrio.gracelauncher.action.SHARE_DELIVERY"
        const val EXTRA_SHARE_DELIVERY_TOKEN = "shareDeliveryToken"
    }
}
