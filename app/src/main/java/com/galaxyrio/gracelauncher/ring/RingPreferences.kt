package com.galaxyrio.gracelauncher.ring

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Enablement, mode and calibration only; no notification content or AOD-compatibility claim is stored. */
class RingPreferences(context: Context) : AutoCloseable {
    private val prefs = context.applicationContext.getSharedPreferences("notification_ring", Context.MODE_PRIVATE)
    var enabled by mutableStateOf(false); private set
    var mode by mutableStateOf(RingMode.Breathing); private set
    var colorMode by mutableStateOf(RingColorMode.White); private set
    var calibration by mutableStateOf(RingCalibration()); private set
    /** Called after every change (the AOD overlay re-evaluates). */
    var onChanged: (() -> Unit)? = null
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> load(); onChanged?.invoke() }

    init { load(); prefs.registerOnSharedPreferenceChangeListener(listener) }

    private fun int(key: String) = if (prefs.contains(key)) runCatching { prefs.getInt(key, 0) }.getOrNull() else null

    private fun load() {
        enabled = runCatching { prefs.getBoolean("enabled", false) }.getOrDefault(false)
        mode = RingMode.fromStored(runCatching { prefs.getString("mode", null) }.getOrNull())
        colorMode = RingColorMode.fromStored(runCatching { prefs.getString("color_mode", null) }.getOrNull())
        calibration = RingCalibration.fromStored(int("x"), int("y"), int("diameter"))
    }

    fun enable(value: Boolean) { prefs.edit().putBoolean("enabled", value).apply() }
    fun mode(value: RingMode) { prefs.edit().putString("mode", value.name).apply() }
    fun colorMode(value: RingColorMode) { prefs.edit().putString("color_mode", value.name).apply() }

    fun calibrate(value: RingCalibration) {
        val e = prefs.edit().putInt("x", value.offsetX).putInt("y", value.offsetY)
        (value.size?.let { e.putInt("diameter", it) } ?: e.remove("diameter")).apply() // legacy key; an old "thickness" value is simply ignored
    }

    /** Geometry only: enablement, mode and icon color stay. */
    fun resetCalibration() = calibrate(RingCalibration.RESET)

    override fun close() { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
}
