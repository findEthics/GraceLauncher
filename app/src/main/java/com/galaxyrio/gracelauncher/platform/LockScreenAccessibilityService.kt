package com.galaxyrio.gracelauncher.platform

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import com.galaxyrio.gracelauncher.ring.RingOverlay
import java.lang.ref.WeakReference

/** Performs the user's double-tap lock action and, only if enabled, draws the optional AOD notification ring. */
class LockScreenAccessibilityService : AccessibilityService() {
    private var ring: RingOverlay? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        currentService = WeakReference(this)
        if (ring == null) ring = runCatching { RingOverlay(this) }.getOrNull()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        clearServiceReference()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        clearServiceReference()
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    private fun clearServiceReference() {
        ring?.stop(); ring = null
        if (currentService?.get() === this) currentService = null
    }

    companion object {
        @Volatile private var currentService: WeakReference<LockScreenAccessibilityService>? = null

        fun lockScreen(context: Context): Boolean {
            if (!isEnabled(context)) return false
            val service = currentService?.get() ?: return false
            if (!isEnabled(context)) return false
            return try {
                service.performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
            } catch (_: RuntimeException) {
                false
            }
        }

        internal fun isEnabled(context: Context): Boolean {
            if (Settings.Secure.getInt(context.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0) != 1) return false
            val component = ComponentName(context, LockScreenAccessibilityService::class.java)
            return Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
                .orEmpty().split(':').any { ComponentName.unflattenFromString(it) == component }
        }
    }
}
