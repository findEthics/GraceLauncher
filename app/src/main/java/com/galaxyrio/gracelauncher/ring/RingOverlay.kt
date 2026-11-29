package com.galaxyrio.gracelauncher.ring

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.database.ContentObserver
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.core.content.ContextCompat
import com.galaxyrio.gracelauncher.data.LauncherDatabase
import com.galaxyrio.gracelauncher.data.LauncherSettings
import com.galaxyrio.gracelauncher.data.LauncherSettingsRepository
import com.galaxyrio.gracelauncher.data.media.MediaAccess
import com.galaxyrio.gracelauncher.data.media.ringNotifications
import com.galaxyrio.gracelauncher.platform.LockScreenAccessibilityService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlin.math.roundToInt

/**
 * Transparent, touch-through ring-only accessibility overlay, drawn only while the device is in native doze (AOD).
 * It never wakes the screen or replaces the OEM AOD; some OEMs block accessibility overlays or freeze animation in doze.
 * Owned by [LockScreenAccessibilityService]; [stop] removes every observer, callback and window.
 */
class RingOverlay(private val service: AccessibilityService) {
    private val context: Context = service
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val prefs = RingPreferences(context)
    private val power = context.getSystemService(PowerManager::class.java)
    private val displays = context.getSystemService(DisplayManager::class.java)
    private val windows = context.getSystemService(WindowManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var view: RingView? = null
    private var primary = 0xFFFFFFFF.toInt()
    private var settings: LauncherSettings? = null
    private var evaluating = false
    private var reevaluate = false
    private var stopped = false

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) { if (displayId == Display.DEFAULT_DISPLAY) evaluate() }
    }
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) = evaluate()
    }
    // Wallpaper (dynamic color) and uiMode (System dark) can change the primary without a settings write.
    private val themeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) = refreshTheme()
    }
    private val configCallbacks = object : ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) = refreshTheme()
        @Deprecated("Deprecated in Java") override fun onLowMemory() = Unit
    }
    private val settingsObserver = object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean) = evaluate()
    }

    init {
        prefs.onChanged = ::evaluate
        displays.registerDisplayListener(displayListener, handler)
        ContextCompat.registerReceiver(context, screenReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        for (name in listOf("enabled_notification_listeners" /* public settings key, no SDK constant */, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)) {
            context.contentResolver.registerContentObserver(Settings.Secure.getUriFor(name), false, settingsObserver)
        }
        ContextCompat.registerReceiver(context, themeReceiver, IntentFilter(Intent.ACTION_WALLPAPER_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
        context.registerComponentCallbacks(configCallbacks)
        ringNotifications.signal.onEach { evaluate() }.launchIn(scope)
        LauncherSettingsRepository(LauncherDatabase.getInstance(context)).snapshots.onEach { snapshot ->
            settings = snapshot.settings; refreshTheme()
        }.launchIn(scope)
        evaluate()
    }

    /** Re-resolve the Material primary; the view repaints itself (also in Steady, which has no frame loop). */
    private fun refreshTheme() {
        if (stopped) return
        val current = settings ?: return
        primary = runCatching { resolveMaterialPrimary(context, current) }.getOrDefault(primary)
        view?.color = primary
    }

    /** Re-entrancy guard: revalidation may publish a new signal, which collects back into evaluate(). */
    private fun evaluate() {
        if (evaluating) { reevaluate = true; return }
        evaluating = true
        try { do { reevaluate = false; evaluateOnce() } while (reevaluate && !stopped) } finally { evaluating = false }
    }

    private fun evaluateOnce() {
        if (stopped) return
        val display = displays.getDisplay(Display.DEFAULT_DISPLAY)
        // The cached signal may be stale (profile quiet/lock/removal has no callback); gate on a fresh profile/identity re-read.
        fun gate(eligible: Boolean) = display != null && ringShouldRender(
            enabled = prefs.enabled, hasEligibleNotification = eligible,
            accessibilityGranted = LockScreenAccessibilityService.isEnabled(context),
            notificationAccess = MediaAccess.isGranted(context),
            interactive = power?.isInteractive != false, displayState = display.state,
        )
        val render = gate(true) && gate(ringNotifications.revalidate())
        if (!render) { hide(); return }
        val scene = RingScene.read(context) ?: run { hide(); return }
        show(scene.place(prefs.calibration), scene.density)
    }

    private fun show(p: RingPlacement, density: Float) {
        val size = (p.outer * density).roundToInt().coerceAtLeast(1)
        val params = WindowManager.LayoutParams(size, size, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (p.centerX * density).roundToInt() - size / 2
            y = (p.centerY * density).roundToInt() - size / 2
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            title = "GraceLauncher notification ring"
        }
        val current = view
        if (current == null) {
            val created = RingView(context, handler).apply { color = primary; thickness = p.thickness * density; mode = prefs.mode }
            if (runCatching { windows.addView(created, params) }.isSuccess) view = created
        } else {
            current.color = primary; current.thickness = p.thickness * density; current.mode = prefs.mode
            runCatching { windows.updateViewLayout(current, params) }.onFailure { hide() }
        }
        view?.start()
    }

    private fun hide() {
        val current = view ?: return
        view = null
        current.stop()
        runCatching { windows.removeViewImmediate(current) }
    }

    fun stop() {
        if (stopped) return
        stopped = true
        hide()
        prefs.onChanged = null; prefs.close()
        displays.unregisterDisplayListener(displayListener)
        runCatching { context.unregisterReceiver(screenReceiver) }
        runCatching { context.unregisterReceiver(themeReceiver) }
        runCatching { context.unregisterComponentCallbacks(configCallbacks) }
        context.contentResolver.unregisterContentObserver(settingsObserver)
        scope.cancel()
    }
}

/** Draws the ring only (no text, no backdrop). Brightness-only breathing; stops scheduling frames when stopped. */
private class RingView(context: Context, private val handler: Handler) : View(context) {
    // Plain vars do not invalidate; Steady mode has no frame loop, so changes must repaint themselves.
    var color by repaintOnChange(0xFFFFFFFF.toInt()) { invalidate() }
    var thickness by repaintOnChange(1f) { invalidate() }
    var mode by repaintOnChange(RingMode.Breathing) { invalidate() }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val begin = SystemClock.uptimeMillis()
    private var running = false
    private val frame = object : Runnable {
        override fun run() { if (running) { invalidate(); handler.postDelayed(this, 33) } }
    }

    private fun animationsEnabled() = Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f

    fun start() {
        invalidate()
        if (!ringAnimates(mode, animationsEnabled())) stop() // Steady/reduced motion: no frame loop
        else if (!running) { running = true; handler.post(frame) }
    }

    fun stop() { running = false; handler.removeCallbacks(frame) }

    override fun onDraw(canvas: Canvas) {
        val t = thickness.coerceAtLeast(1f)
        paint.strokeWidth = t
        paint.color = color
        paint.alpha = (255 * ringAlpha(mode, animationsEnabled(), SystemClock.uptimeMillis() - begin)).roundToInt()
        val r = (minOf(width, height) - t) / 2f
        if (r > 0f) canvas.drawCircle(width / 2f, height / 2f, r, paint)
    }
}
