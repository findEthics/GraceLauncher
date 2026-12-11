@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.galaxyrio.gracelauncher.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.core.content.ContextCompat
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.galaxyrio.gracelauncher.R
import com.galaxyrio.gracelauncher.data.media.MediaAccess
import com.galaxyrio.gracelauncher.data.media.ringNotifications
import com.galaxyrio.gracelauncher.platform.LockScreenAccessibilityService
import com.galaxyrio.gracelauncher.ring.*
import com.galaxyrio.gracelauncher.ui.LauncherActions
import kotlin.math.roundToInt

@Composable
internal fun RingSettings(actions: LauncherActions, onBack: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember(context) { RingPreferences(context) }
    DisposableEffect(prefs) { onDispose { prefs.close() } }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var notificationAccess by remember { mutableStateOf(MediaAccess.isGranted(context)) }
    var accessibilityAccess by remember { mutableStateOf(LockScreenAccessibilityService.isEnabled(context)) }
    // Preview exists only while this page is visible; any pause/stop turns it off.
    var preview by remember { mutableStateOf(false) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                notificationAccess = MediaAccess.isGranted(context); accessibilityAccess = LockScreenAccessibilityService.isEnabled(context)
            } else if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) preview = false
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); preview = false }
    }
    val configuration = LocalConfiguration.current
    val scene = remember(configuration) { RingScene.read(context) }
    val cal = prefs.calibration
    val blocked = prefs.enabled && !(notificationAccess && accessibilityAccess)
    Box(Modifier.fillMaxSize()) {
        SettingsScaffold(stringResource(R.string.ring_title), "settings_ring", onBack) { padding ->
            SettingsList(padding) {
                item {
                    SettingsToggleItem(stringResource(R.string.ring_enable), stringResource(R.string.ring_enable_summary),
                        prefs.enabled, 0, 1, "ring_enable") { prefs.enable(it) }
                }
                item { SettingsHeading(stringResource(R.string.ring_status_heading)) }
                item {
                    Column(Modifier.fillMaxWidth().testTag("ring_status")) {
                        Text(stringResource(if (blocked) R.string.ring_status_blocked else if (prefs.enabled) R.string.ring_status_ready else R.string.ring_status_off),
                            style = MaterialTheme.typography.bodyMedium)
                        Text(stringResource(R.string.ring_disclosure), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (!notificationAccess) item {
                    SettingsActionItem(stringResource(R.string.notification_allow), stringResource(R.string.ring_notification_access_needed),
                        0, if (accessibilityAccess) 1 else 2, "ring_notification_access", onClick = actions.requestMediaAccess)
                }
                if (!accessibilityAccess) item {
                    SettingsActionItem(stringResource(R.string.ring_accessibility_action), stringResource(R.string.ring_accessibility_access_needed),
                        if (notificationAccess) 0 else 1, if (notificationAccess) 1 else 2, "ring_accessibility_access", onClick = actions.openAccessibilitySettings)
                }
                item { SettingsHeading(stringResource(R.string.ring_mode_heading)) }
                item {
                    Column(Modifier.selectableGroup()) {
                        for (mode in RingMode.entries) {
                            val label = stringResource(if (mode == RingMode.Breathing) R.string.ring_mode_breathing else R.string.ring_mode_steady)
                            Row(Modifier.fillMaxWidth().selectable(prefs.mode == mode, role = Role.RadioButton, onClick = { prefs.mode(mode) })
                                .padding(vertical = 8.dp).testTag("ring_mode_${mode.name.lowercase()}"), verticalAlignment = Alignment.CenterVertically) {
                                RadioButton(prefs.mode == mode, onClick = null)
                                Text(label, Modifier.padding(start = 12.dp))
                            }
                        }
                    }
                }
                item { SettingsHeading(stringResource(R.string.ring_color_heading)) }
                item {
                    Column(Modifier.selectableGroup()) {
                        for (color in RingColorMode.entries) {
                            Row(Modifier.fillMaxWidth().selectable(prefs.colorMode == color, role = Role.RadioButton, onClick = { prefs.colorMode(color) })
                                .padding(vertical = 8.dp).testTag("ring_color_${color.name.lowercase()}"), verticalAlignment = Alignment.CenterVertically) {
                                RadioButton(prefs.colorMode == color, onClick = null)
                                Text(stringResource(if (color == RingColorMode.Color) R.string.ring_color_color else R.string.ring_color_white), Modifier.padding(start = 12.dp))
                            }
                        }
                    }
                }
                if (scene != null) {
                    item {
                        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            if (!preview) OutlinedButton(onClick = { preview = true }, modifier = Modifier.testTag("ring_preview")) {
                                Text(stringResource(R.string.ring_preview))
                            }
                            TextButton(onClick = { prefs.resetCalibration() }, modifier = Modifier.testTag("ring_reset")) { Text(stringResource(R.string.ring_reset)) }
                        }
                    }
                }
            }
        }
        // Local, static preview on black at the real position; it is part of this page only (no window/global overlay).
        if (preview && scene != null) RingPreview(scene, cal, prefs.colorMode,
            onCalibration = { prefs.calibrate(it) }, onStop = { preview = false })
    }
    // Declared last so it outranks the parent navigation: Back closes only the preview, then behaves normally.
    BackHandler(enabled = preview) { preview = false }
}

/** Static preview: black, then the row of current eligible symbols (labeled sample symbols when there are none) in the shared geometry. */
@Composable
private fun RingPreview(
    scene: RingScene,
    cal: RingCalibration,
    colorMode: RingColorMode,
    onCalibration: (RingCalibration) -> Unit,
    onStop: () -> Unit,
) {
    val context = LocalContext.current
    val items by ringNotifications.items.collectAsState()
    val iconCache = remember(context) { RingIconCache(context) }
    DisposableEffect(iconCache) { onDispose { iconCache.clear() } }
    val accent = MaterialTheme.colorScheme.primary.toArgb()
    val sizeDp = scene.resolved(cal).size
    val fit = RingGeometry.fitCount(scene.frame.width, sizeDp)
    val real = remember(iconCache, items, sizeDp, scene.density, fit, colorMode, accent) {
        iconCache.prepare(items, (sizeDp * scene.density).roundToInt(), colorMode).render { accent }.filterNotNull().take(fit).map { it.asImageBitmap() }
    }
    // With no stock/notification color, generic samples use exactly the current Material primary too.
    val shown = if (real.isEmpty()) remember(context, sizeDp, scene.density, fit, colorMode, accent) {
        sampleSymbols(context, (sizeDp * scene.density).roundToInt(), colorMode, accent).take(fit)
    } else real
    val row = scene.row(cal, shown.size)
    val resolved = scene.resolved(cal)
    val w = scene.frame.naturalWidth.roundToInt(); val h = scene.frame.naturalHeight.roundToInt()
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black).testTag("ring_preview_canvas")) {
        Canvas(Modifier.fillMaxSize()) {
            val d = density
            shown.forEachIndexed { i, image ->
                val left = row.leftOf(i) * d; val size = row.size * d
                drawImage(image, dstOffset = IntOffset(left.roundToInt(), (row.top * d).roundToInt()), dstSize = IntSize(size.roundToInt(), size.roundToInt()))
            }
        }
        Surface(
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .heightIn(max = maxHeight * 0.58f).navigationBarsPadding().imePadding(),
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f),
            contentColor = MaterialTheme.colorScheme.onSurface,
        ) {
            Column(Modifier.fillMaxWidth()) {
                Row(Modifier.fillMaxWidth().padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.ring_calibration_heading), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = onStop, modifier = Modifier.testTag("ring_preview")) {
                        Text(stringResource(R.string.ring_preview_stop))
                    }
                }
                Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 4.dp).testTag("ring_preview_controls")) {
                    if (real.isEmpty()) Text(stringResource(R.string.ring_preview_sample), Modifier.padding(bottom = 8.dp),
                        style = MaterialTheme.typography.bodySmall)
                    RingNumberRow(stringResource(R.string.ring_offset_x), resolved.offsetX, -w..w, "ring_x") {
                        onCalibration(cal.copy(offsetX = it))
                    }
                    RingNumberRow(stringResource(R.string.ring_offset_y), resolved.offsetY, -h..h, "ring_y") {
                        onCalibration(cal.copy(offsetY = it))
                    }
                    RingNumberRow(stringResource(R.string.ring_size), resolved.size, RingGeometry.MIN_SIZE..RingGeometry.MAX_SIZE, "ring_diameter") {
                        onCalibration(cal.copy(size = it))
                    }
                }
            }
        }
    }
}

/** Three generic platform glyphs (chat, call, sync), White or tinted like real monochrome symbols; empty if a glyph is missing. */
private fun sampleSymbols(context: Context, sizePx: Int, colorMode: RingColorMode, accent: Int): List<ImageBitmap> {
    val px = sizePx.coerceIn(96, 256)
    return listOf(android.R.drawable.stat_notify_chat, android.R.drawable.stat_sys_phone_call, android.R.drawable.stat_notify_sync).mapNotNull { id ->
        runCatching {
            val pixels = runCatching glyph@ {
                val drawable = ContextCompat.getDrawable(context, id) ?: return@glyph null
                val bitmap = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
                try {
                    drawable.mutate().apply { setBounds(0, 0, px, px); draw(AndroidCanvas(bitmap)) }
                    IntArray(px * px).also { bitmap.getPixels(it, 0, px, 0, 0, px, px) }
                } finally { bitmap.recycle() }
            }.getOrNull()
            if (colorMode == RingColorMode.White) return@runCatching pixels?.let {
                Bitmap.createBitmap(ringWhitePixels(it), px, px, Bitmap.Config.ARGB_8888).asImageBitmap()
            }
            Bitmap.createBitmap(ringColorPixels(pixels, px, accent), px, px, Bitmap.Config.ARGB_8888).asImageBitmap()
        }.getOrNull()
    }
}

@Composable
private fun RingNumberRow(title: String, value: Int, range: IntRange, tag: String, onChange: (Int) -> Unit) {
    var text by remember(value) { mutableStateOf(value.toString()) }
    val parsed = parseRingDp(text, range)
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(title, style = MaterialTheme.typography.bodyMedium)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Slider(value.toFloat(), { onChange(it.roundToInt().coerceIn(range)) }, Modifier.weight(1f).testTag(tag).semantics { contentDescription = title },
                valueRange = range.first.toFloat()..range.last.toFloat(), steps = (range.last - range.first - 1).coerceIn(0, 10_000))
            OutlinedTextField(text, { text = it; parseRingDp(it, range)?.let(onChange) }, Modifier.width(96.dp).testTag("${tag}_value"),
                singleLine = true, isError = parsed == null, suffix = { Text(stringResource(R.string.ring_dp)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
        }
    }
}
