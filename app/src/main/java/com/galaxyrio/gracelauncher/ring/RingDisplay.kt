package com.galaxyrio.gracelauncher.ring

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.util.DisplayMetrics
import android.view.Display

/** Default (built-in) display size, rotation and chosen cutout in dp; shared by the settings preview and the AOD overlay. */
class RingScene(val frame: RingFrame, val cutout: DpRect?, val density: Float) {
    val defaults get() = RingGeometry.defaults(frame, cutout)
    fun place(calibration: RingCalibration): RingPlacement {
        val d = defaults
        return RingGeometry.place(frame, d, RingGeometry.resolve(calibration, d, frame.naturalWidth, frame.naturalHeight))
    }
    fun resolved(calibration: RingCalibration) = RingGeometry.resolve(calibration, defaults, frame.naturalWidth, frame.naturalHeight)

    companion object {
        @Suppress("DEPRECATION")
        fun read(context: Context): RingScene? = runCatching {
            val display = context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY) ?: return null
            val metrics = DisplayMetrics().also { display.getRealMetrics(it) }
            val density = metrics.density.takeIf { it > 0f } ?: return null
            val rects = if (Build.VERSION.SDK_INT >= 29) display.cutout?.boundingRects.orEmpty().map {
                DpRect(it.left / density, it.top / density, it.right / density, it.bottom / density)
            } else emptyList()
            RingScene(RingFrame(metrics.widthPixels / density, metrics.heightPixels / density, display.rotation),
                RingGeometry.pickCutout(rects), density)
        }.getOrNull()
    }
}
