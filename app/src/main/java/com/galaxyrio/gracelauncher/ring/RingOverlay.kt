package com.galaxyrio.gracelauncher.ring

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.os.Build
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
 * Full-screen opaque black accessibility overlay that masks the OEM AOD, with the notification symbols drawn on top.
 * Shown only in native doze (never awake/off, never waking the screen) and kept black even with no notifications.
 * Some OEMs block accessibility overlays or draw AOD elements above them. Owned by [LockScreenAccessibilityService];
 * [stop] removes every observer, callback and window.
 */
class RingOverlay(private val service: AccessibilityService) {
    private val context: Context = service
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val prefs = RingPreferences(context)
    private val icons = RingIconCache(context)
    private val power = context.getSystemService(PowerManager::class.java)
    private val displays = context.getSystemService(DisplayManager::class.java)
    private val windows = context.getSystemService(WindowManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var view: RingView? = null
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
    private val configCallbacks = object : ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) = evaluate()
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
        context.registerComponentCallbacks(configCallbacks)
        ringNotifications.items.onEach { evaluate() }.launchIn(scope)
        evaluate()
    }

    /** Re-entrancy guard: revalidation may publish new items, which collect back into evaluate(). */
    private fun evaluate() {
        if (evaluating) { reevaluate = true; return }
        evaluating = true
        try { do { reevaluate = false; evaluateOnce() } while (reevaluate && !stopped) } finally { evaluating = false }
    }

    private fun evaluateOnce() {
        if (stopped) return
        val display = displays.getDisplay(Display.DEFAULT_DISPLAY)
        val mask = display != null && ringMaskShouldShow(
            enabled = prefs.enabled,
            accessibilityGranted = LockScreenAccessibilityService.isEnabled(context),
            notificationAccess = MediaAccess.isGranted(context),
            interactive = power?.isInteractive != false, displayState = display.state,
        )
        if (!mask) { hide(); return }
        val scene = RingScene.read(context) ?: run { hide(); return }
        // The cached list may be stale (profile quiet/lock/removal has no callback); use a fresh profile/identity re-read.
        val items = ringNotifications.revalidate()
        val size = scene.resolved(prefs.calibration).size
        val sizePx = (size * scene.density).roundToInt()
        val fit = RingGeometry.fitCount(scene.frame.width, size)
        // Newest first; unresolvable icons are skipped so the row holds the newest resolvable ones that fit.
        val bitmaps = icons.resolve(items, sizePx, prefs.colorMode).filterNotNull().take(fit)
        show(scene.row(prefs.calibration, bitmaps.size), scene.density, bitmaps)
    }

    private fun show(row: RingRow, density: Float, bitmaps: List<Bitmap>) {
        val params = WindowManager.LayoutParams(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= 30) WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                else WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            // Fit nothing: the black must cover the status/navigation bands too, not stop at the system-bar insets.
            if (Build.VERSION.SDK_INT >= 30) { fitInsetsTypes = 0; fitInsetsSides = 0 }
            title = "GraceLauncher notification blackout"
        }
        val current = view
        if (current == null) {
            val created = RingView(context, handler).apply { setBackgroundColor(Color.BLACK); mode = prefs.mode; set(row, density, bitmaps) }
            if (runCatching { windows.addView(created, params) }.isSuccess) view = created
        } else {
            current.mode = prefs.mode; current.set(row, density, bitmaps)
        }
        view?.start()
    }

    private fun hide() {
        icons.clear() // no overlay (or required access lost) means no cached private icons, even when no view exists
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
        runCatching { context.unregisterComponentCallbacks(configCallbacks) }
        context.contentResolver.unregisterContentObserver(settingsObserver)
        scope.cancel()
    }
}

/**
 * Opaque black first, then the symbols. Only the symbols' paint alpha pulses; the black layer and the view/window stay
 * fully opaque. Stops scheduling frames when stopped, in Steady, with reduced motion or with no icons.
 */
private class RingView(context: Context, private val handler: Handler) : View(context) {
    // Plain vars do not invalidate; Steady mode has no frame loop, so changes must repaint themselves.
    var mode by repaintOnChange(RingMode.Breathing) { invalidate() }
    private var row = RingRow(0f, 0f, 0f, 0)
    private var density = 1f
    private var bitmaps: List<Bitmap> = emptyList()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val dst = RectF()
    private val begin = SystemClock.uptimeMillis()
    private var running = false
    private val frame = object : Runnable {
        override fun run() { if (running) { invalidate(); handler.postDelayed(this, 33) } }
    }

    private fun animationsEnabled() = Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f

    fun set(row: RingRow, density: Float, bitmaps: List<Bitmap>) {
        if (this.row == row && this.density == density && this.bitmaps == bitmaps) return
        this.row = row; this.density = density; this.bitmaps = bitmaps
        invalidate()
    }

    fun start() {
        invalidate()
        if (!ringNeedsFrames(mode, animationsEnabled(), bitmaps.size)) stop()
        else if (!running) { running = true; handler.post(frame) }
    }

    fun stop() { running = false; handler.removeCallbacks(frame) }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Color.BLACK)
        paint.alpha = (255 * ringAlpha(mode, animationsEnabled(), SystemClock.uptimeMillis() - begin)).roundToInt()
        bitmaps.forEachIndexed { i, bitmap ->
            val left = row.leftOf(i) * density
            dst.set(left, row.top * density, left + row.size * density, (row.top + row.size) * density)
            canvas.drawBitmap(bitmap, null, dst, paint)
        }
    }
}
