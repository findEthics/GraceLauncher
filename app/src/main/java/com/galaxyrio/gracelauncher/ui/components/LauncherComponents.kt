package com.galaxyrio.gracelauncher.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.res.stringResource
import com.galaxyrio.gracelauncher.R
import com.galaxyrio.gracelauncher.data.LauncherApp
import com.galaxyrio.gracelauncher.data.LauncherFolder
import com.galaxyrio.gracelauncher.data.PrivateSpaceFolderId
import com.galaxyrio.gracelauncher.data.RecentlyInstalledFolderId
import com.galaxyrio.gracelauncher.data.notifications.AppNotification
import com.galaxyrio.gracelauncher.ui.theme.LocalLauncherAppearance

// Retained desktop lists keep their scroll position under full-screen pages,
// but must cancel the long press that opened the page before being unplaced.
internal val LocalLauncherInputEnabled = staticCompositionLocalOf { true }

@Composable
fun AppIcon(app: LauncherApp, modifier: Modifier = Modifier, size: Dp = 38.dp, applyDisplaySize: Boolean = true) {
    val displaySize = size * if (applyDisplaySize) LocalLauncherAppearance.current.iconSize / 100f else 1f
    val iconModifier = if (app.folderId == null) modifier.launcherAnimationTarget(listOf(app.componentName)) else modifier
    Box(iconModifier.size(displaySize)) {
        if (LocalLauncherAppearance.current.themedIcons && app.monochromeIcon != null) {
            Box(Modifier.size(displaySize).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
                Image(
                    bitmap = app.monochromeIcon,
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(MaterialTheme.colorScheme.onPrimaryContainer),
                    // Adaptive monochrome drawables include the platform's safe-zone inset.
                    modifier = Modifier.size(displaySize).graphicsLayer { scaleX = app.monochromeScale; scaleY = app.monochromeScale },
                )
            }
        } else if (app.icon != null) {
            Image(bitmap = app.icon, contentDescription = null, modifier = Modifier.size(displaySize))
        } else if (app.folderId != null) {
            FolderIcon(Modifier, displaySize, when (app.folderId) {
                PrivateSpaceFolderId -> LauncherSymbol.Lock
                RecentlyInstalledFolderId -> LauncherSymbol.History2
                else -> LauncherSymbol.Folder
            })
        } else {
            val colors = listOf(
                Color(0xFF65D5BE), Color(0xFFFFB3A7), Color(0xFFAEC6FF),
                Color(0xFFFFD18A), Color(0xFFD4B7FF),
            )
            val color = remember(app.key) { colors[(app.key.hashCode() and Int.MAX_VALUE) % colors.size] }
            Box(
                modifier = Modifier.size(displaySize).background(color, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = app.label.firstOrNull()?.uppercase().orEmpty(),
                    color = Color(0xFF13201E),
                    fontSize = (displaySize.value * 0.43f).sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
        if (app.isWorkProfile) {
            val badgeSize = displaySize * 0.42f
            val description = stringResource(R.string.work_profile_badge)
            Box(Modifier.align(Alignment.BottomEnd).size(badgeSize).semantics { contentDescription = description }
                .testTag("work_indicator:${app.key}")
                .background(MaterialTheme.colorScheme.surface, CircleShape)
                .border(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.2f), CircleShape), contentAlignment = Alignment.Center) {
                LauncherIcon(LauncherSymbol.Work, Modifier.size(badgeSize * 0.72f), MaterialTheme.colorScheme.primary)
            }
        }
        if (app.isPrivateSpace && app.showPrivateIndicator) {
            val badgeSize = displaySize * 0.42f
            Box(Modifier.align(Alignment.BottomEnd).size(badgeSize).testTag("private_indicator:${app.key}")
                .background(MaterialTheme.colorScheme.surface, CircleShape)
                .border(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.2f), CircleShape), contentAlignment = Alignment.Center) {
                LauncherIcon(LauncherSymbol.Encrypted, Modifier.size(badgeSize * 0.68f), MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
fun FolderIcon(modifier: Modifier = Modifier, size: Dp = 40.dp, symbol: LauncherSymbol = LauncherSymbol.Folder) {
    Box(
        modifier.size(size).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        LauncherIcon(
            symbol,
            modifier = Modifier.size(size * 0.6f),
            tint = MaterialTheme.colorScheme.onPrimaryContainer,
        )
    }
}

@Composable
fun LauncherAppRow(
    app: LauncherApp,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
    onSwipeRight: (Rect) -> Unit = {},
    gestures: AppRowGestures = AppRowGestures(),
    highlighted: Boolean = false,
    notifications: List<AppNotification> = emptyList(),
    showLabel: Boolean = true,
    openNotificationsOnClick: Boolean = false,
) {
    val eligibleNotifications = notifications.filter {
        app.shortcut == null && !app.isPrivateSpace &&
            (app.isWorkProfile || app.user == null && app.userSerial == null) &&
            it.packageName == app.packageName && it.userSerial == app.userSerial
    }.sortedByDescending(AppNotification::postedAt)
    val dismissNotifications = gestures.onDismissNotifications
        ?.takeIf { eligibleNotifications.any { notification -> notification.canDismiss } }
        ?.let { dismiss -> { dismiss(app) } }
    LauncherRow(
        rowKey = "app:${app.key}",
        label = app.label,
        onClick = { _, iconBounds ->
            if (openNotificationsOnClick && eligibleNotifications.isNotEmpty()) {
                gestures.onPrepare(app)
                onSwipeRight(iconBounds)
            } else gestures.onLaunchAt?.invoke(app, iconBounds) ?: onClick()
        },
        onLongClick = onLongClick,
        onOpen = onSwipeRight,
        onPrepare = { gestures.onPrepare(app) },
        onDrag = { bounds, expanded -> gestures.onDrag(app, bounds, expanded) },
        onDragEnd = gestures.onDragEnd,
        onDismissNotifications = dismissNotifications,
        openDescription = stringResource(R.string.app_shortcuts),
        detailsDescription = stringResource(R.string.app_actions),
        modifier = modifier,
        highlighted = highlighted,
        notifications = eligibleNotifications.take(3),
        showLabel = showLabel,
    ) { iconModifier -> AppIcon(app, modifier = iconModifier, size = 40.dp) }
}

@Composable
fun FolderRow(
    folder: LauncherFolder,
    onOpen: (Rect) -> Unit,
    onLongClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    onDrag: (Rect, Boolean) -> Unit = { _, _ -> },
    onDragEnd: (Boolean) -> Unit = {},
    highlighted: Boolean = false,
    showLabel: Boolean = true,
    app: LauncherApp = folder.asApp(),
    trailing: (@Composable () -> Unit)? = null,
) {
    LauncherRow(
        rowKey = "folder:${folder.id}",
        label = folder.name,
        onClick = { _, iconBounds -> onOpen(iconBounds) },
        onLongClick = onLongClick,
        onOpen = onOpen,
        onPrepare = {},
        onDrag = onDrag,
        onDragEnd = onDragEnd,
        openDescription = stringResource(R.string.open_folder),
        detailsDescription = stringResource(R.string.folder_actions),
        modifier = modifier,
        highlighted = highlighted,
        showLabel = showLabel,
        trailing = trailing,
    ) { iconModifier ->
        AppIcon(app, modifier = iconModifier.launcherAnimationTarget(
            folder.appKeys.mapNotNull(android.content.ComponentName::unflattenFromString), folder = true), size = 40.dp)
    }
}

/** Apps and folders share hit targets, ripple clipping, and one swipe recognizer. */
@Composable
private fun LauncherRow(
    rowKey: String,
    label: String,
    onClick: (rowBounds: Rect, iconBounds: Rect) -> Unit,
    onLongClick: (() -> Unit)?,
    onOpen: (Rect) -> Unit,
    onPrepare: () -> Unit,
    onDrag: (Rect, Boolean) -> Unit,
    onDragEnd: (Boolean) -> Unit,
    onDismissNotifications: (() -> Unit)? = null,
    openDescription: String,
    detailsDescription: String,
    modifier: Modifier,
    highlighted: Boolean,
    notifications: List<AppNotification> = emptyList(),
    showLabel: Boolean = true,
    trailing: (@Composable () -> Unit)? = null,
    icon: @Composable (Modifier) -> Unit,
) {
    val appearance = LocalLauncherAppearance.current
    val inputEnabled = LocalLauncherInputEnabled.current
    val dismissNotificationsDescription = stringResource(R.string.notification_dismiss_all)
    val currentPrepare by rememberUpdatedState(onPrepare)
    val currentDrag by rememberUpdatedState(onDrag)
    val currentDragEnd by rememberUpdatedState(onDragEnd)
    val currentDismissNotifications by rememberUpdatedState(onDismissNotifications)
    var bounds by remember { mutableStateOf(Rect.Zero) }
    var iconBounds by remember { mutableStateOf(Rect.Zero) }
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val highlight by animateColorAsState(
        // Press feedback comes from Material ripple. Only a selected details
        // row retains a subtle state layer after the pointer has been released.
        if (highlighted) selectionHighlightColor() else Color.Transparent,
        animationSpec = tween(100), label = "launcherRowPressSurface",
    )
    // Opaque container needs readable text; icon bitmaps are never tinted.
    val rowText by animateColorAsState(
        if (highlighted) onSelectionHighlightColor() else appearance.text,
        animationSpec = tween(100), label = "launcherRowText",
    )
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = LauncherLayout.RowMinHeight)
            .testTag(rowKey)
            .onGloballyPositioned { bounds = it.boundsInWindow() }
            .clip(SelectionHighlight.Shape)
            .background(highlight)
            .pointerInput(rowKey, inputEnabled) {
                if (!inputEnabled) return@pointerInput
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    currentPrepare()
                }
            }
            .pointerInput(rowKey, inputEnabled, onDismissNotifications != null) {
                if (!inputEnabled) return@pointerInput
                val swipe = PopupSwipeIntent(reversalSlop = 8.dp.toPx(), dismissOnLeft = onDismissNotifications != null)
                detectHorizontalDragGestures(
                    onDragStart = { swipe.reset() },
                    onDragCancel = {
                        if (swipe.revealed) currentDragEnd(false)
                        swipe.reset()
                    },
                    onDragEnd = {
                        if (swipe.dismissOnCommit) currentDismissNotifications?.invoke()
                        else if (swipe.revealed) currentDragEnd(swipe.expanded)
                        swipe.reset()
                    },
                ) { change, amount ->
                    change.consume()
                    swipe.drag(amount)?.let { expanded ->
                        currentDrag(iconBounds, expanded)
                    }
                }
            }
            .semantics {
                // Visual labels may be hidden, but TalkBack must still identify
                // favorites and expose their existing launch/shortcut actions.
                if (!showLabel) contentDescription = label
                selected = pressed || highlighted
                customActions = buildList {
                    add(CustomAccessibilityAction(openDescription) { onOpen(iconBounds); true })
                    if (onLongClick != null) add(CustomAccessibilityAction(detailsDescription) { onLongClick(); true })
                    if (inputEnabled && onDismissNotifications != null) add(CustomAccessibilityAction(
                        dismissNotificationsDescription,
                    ) { onDismissNotifications(); true })
                }
            }
            .combinedClickable(
                enabled = inputEnabled,
                interactionSource = interactionSource, indication = ripple(bounded = true, color = appearance.text),
                onClick = { onClick(bounds, iconBounds) },
                onLongClick = onLongClick,
            )
            .padding(LauncherLayout.ContentInset),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        icon(Modifier.testTag("$rowKey:icon").onGloballyPositioned { iconBounds = it.boundsInWindow() })
        Spacer(Modifier.width(LauncherLayout.IconLabelGap))
        Column(Modifier.weight(1f)) {
            if (showLabel) Text(
                text = label + (notifications.firstOrNull()?.let { " · ${notificationAge(it.postedAt)}" } ?: ""),
                modifier = Modifier.testTag("$rowKey:label"),
                style = MaterialTheme.typography.bodyLarge.merge(
                    TextStyle(fontWeight = FontWeight.Normal, letterSpacing = 0.2.sp, shadow = appearance.textShadow),
                ),
                color = rowText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (notifications.isNotEmpty()) {
                if (showLabel) Spacer(Modifier.height(2.dp))
                notifications.forEach { notification ->
                    val firstBodyLine = notification.text.lineSequence().firstOrNull { it.isNotBlank() }
                    val showTitle = notification.title.isNotBlank() &&
                        firstBodyLine?.startsWith("${notification.title}:") != true
                    if (showTitle) {
                        Text(notification.title, color = rowText.copy(alpha = 0.88f),
                            style = MaterialTheme.typography.bodyMedium.copy(shadow = appearance.textShadow),
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    notification.text.lineSequence().filter { it.isNotBlank() }
                        .take(if (showTitle) 2 else 3).forEach { line ->
                            Text(line, color = rowText.copy(alpha = 0.88f),
                                style = MaterialTheme.typography.bodyMedium.copy(shadow = appearance.textShadow),
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                }
            }
        }
        trailing?.invoke()
        if (notifications.isNotEmpty()) {
            IconButton(
                onClick = { onPrepare(); onOpen(iconBounds) },
                enabled = inputEnabled,
                modifier = Modifier.size(48.dp).testTag("notification_arrow:$rowKey")
                    .semantics { contentDescription = openDescription },
            ) {
                LauncherIcon(LauncherSymbol.Chevron,
                    Modifier.rotate(if (LocalLayoutDirection.current == LayoutDirection.Ltr) -90f else 90f),
                    tint = rowText)
            }
        }
    }
}

data class AppRowGestures(
    val onPrepare: (LauncherApp) -> Unit = {},
    val onDrag: (LauncherApp, Rect, Boolean) -> Unit = { _, _, _ -> },
    val onDragEnd: (Boolean) -> Unit = {},
    val onLaunchAt: ((LauncherApp, Rect) -> Unit)? = null,
    val onDismissNotifications: ((LauncherApp) -> Unit)? = null,
)
