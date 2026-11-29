# Spec: Native-AOD Notification Camera Ring — V1

Status: implemented 2026-11-29 (1.2.21/29); **amended 2026-11-29 (notification symbols + native-AOD blackout)**: source implemented, automated JVM/lint/debug-build checks passed; on-device, OEM, compositor, visual and power verification pending.

> **Amendment (supersedes the circle-only sections below).** The calibrated hollow circle is replaced by a centered horizontal row of notification-tray symbols over an **opaque black full-screen cover**. Where the text below says "ring", "circle", "Material primary", "thickness/inner opening", "transparent/no black background" or "notification required to show", read this amendment instead. All other safety/privacy/access constraints stay in force.
> - **Cover:** while enabled, both accesses are granted, the device is noninteractive and the built-in display is `STATE_DOZE`/`STATE_DOZE_SUSPEND`, one full-screen `TYPE_ACCESSIBILITY_OVERLAY` paints alpha-255 black, **also with no notifications**. It masks (does not disable) the OEM AOD clock/charging/other graphics where composition permits. Never awake/OFF/unknown; removed on wake, disable, access loss or unbind. Not touchable/focusable; no wake/keep-awake/brightness override.
> - **Symbols:** one per `(trusted profile, package)`, from its newest eligible notification's resource small icon (own-package resources only), else stock app artwork, else omitted. Newest first, one row, 12 dp gaps, as many as fit, no wrap/scroll/counts. Work/personal stay separate; stock profile badge where available.
> - **Color (reference behavior, `zoff99/aod@ca42dde`, independently recreated):** colored symbols keep their pixels; monochrome symbols take a valid `Notification.color` (alpha >= 250, S >= .15, V >= .12), else the app artwork's dominant color, else cyan `#FF00E5FF`; HSV value raised to >= .55. No Material tint. **Amended (2026-11-29):** a persisted **Icon color** choice (Color/White, key `color_mode`, missing/invalid = **White**) selects this policy (Color) or the reference grayscale (White: `W = clamp(0.85*(.213R+.715G+.072B)+40)`, RGB=W, alpha kept, applied to raw symbol/badged artwork/samples, accent/dominant-color path bypassed). Reset keeps it.
> - **Calibration:** the saved diameter is now each icon's **Icon size** (12–120 dp); X/Y offsets move the whole row's center; the unoffset row top is 8 dp below the chosen cutout (no cutout: top center, centre 24 dp down, 32 dp). No Thickness. Reset is geometry only.
> - **Motion:** Breathing/Steady and the 2 s cycle apply to the icons only; the black cover never pulses. No frame loop with no icons, Steady or reduced motion.
> - **Preview:** static, local, black, real eligible icons or labeled sample dots; stops when the page is not visible. System Back with Preview open closes only the preview (page stays); the next Back is normal.
> - **Unchanged:** default off, existing two grants, eligibility/DND/summary/profile rules, event-driven revalidation (accepted limitation), RAM-only icon cache, no persistence of content.
Module: `notification-camera-ring` in [capability map](CAPABILITY-MAP-assistant-and-notification-ring.md).

## Objective

Provide a simple, optional notification light around a punch-hole camera **only during native always-on display (AOD)**. Preserve the OEM's AOD clock/widgets. Support any native-AOD phone on a best-effort basis, without claiming universal compatibility.

## User Experience

### Settings and access

- Productivity → **Notification ring** opens a dedicated Material settings page.
- Master switch defaults **off**. Store preferences privately, independently of assistant enablement, using the existing observable SharedPreferences pattern; no Room migration.
- Reuse `LockScreenAccessibilityService`, already requested for screen locking. Do not add another accessibility service or expand event subscriptions, content retrieval, touch exploration or gesture capabilities.
- Reuse existing notification access. Explain this added use even when access is already granted, update the existing service description, and provide explicit system-settings actions when either access is missing.
- Allow saved enable intent with a clear blocked/needs-access status. Missing or revoked access always means no operational ring. Disabling the ring must not disable the shared accessibility service or break locking/media/notification previews.
- Explain that native AOD must be enabled separately in system settings, OEM support varies, animation may freeze, and persistent light can affect battery/OLED wear. Do not label a device compatible without evidence.

### Appearance and calibration

- One circular ring, using the **same resolved Material primary color as the app**, including custom seed/dynamic theme and theme changes. No independent color picker.
- Mode selector: **Breathing** (default: fixed geometry, two-second brightness fade cycle) or **Steady**. No speed setting. Respect disabled system animations by rendering steadily.
- Start at the reported built-in display camera-cutout center. Cutout rectangles are only an approximation, not guaranteed lens detection; use a deterministic candidate and allow calibration.
- If unavailable, use a top-center starting anchor at 24 dp from the top and a 32 dp outer diameter; clamp to visible bounds.
- Default outer diameter: detected cutout's larger dimension + 8 dp, constrained to 12–120 dp. Default thickness: 3 dp; default X/Y offsets: zero.
- Four labelled Material sliders with editable numeric dp values: X offset, Y offset, outer diameter (12–120 dp), thickness (1–12 dp). Offset ranges span the display dimensions so manual placement can reach the screen. Use 1 dp steps and validate typed values.
- Keep the ring hollow: thickness must leave at least a 2 dp inner diameter. Constrain dependent values explicitly rather than allowing invalid geometry.
- Calibrate in natural display coordinates; preview and runtime share a rotation-aware transformation. Keep the ring's outer bounds visible without overwriting stored calibration on rotation.
- **Reset calibration** restores only detected/fallback geometry, not enablement or Breathing/Steady choice.
- Explicit **Preview** is the only awake-display exception: show the real-position ring locally on this settings page while preview is enabled. No notification or accessibility access is required for this in-app preview. Stop it on leaving the page, loss of visibility or disabling preview; never let it overlay other apps.

### Notifications and lifetime

- Show while **any eligible active notification remains**, not for a fixed timeout and not based on an invented unread flag.
- Include silent and textless ordinary notifications. Exclude ongoing services, media notifications, suspended/blocked notifications and secret notifications; preserve existing supported-profile/identity restrictions.
- Suppress a group summary only when an eligible child of that same user/package/group exists. Do not count unrelated or filtered children.
- Respect Android's per-notification DND **ambient visual suppression**; allowed exceptions can still qualify. Do not replace this with an unconditional global-DND block or change notification-preview DND behavior.
- Hide on wake and resume on the next AOD if eligible notifications remain. Dismissal, ranking/profile/access changes and listener disconnection must update the ring without requiring Home to open.
- Profile/access refresh is event-driven, with a fresh trusted check before rendering transitions; no periodic polling. If Android silently changes profile access without delivering an event, an existing ring may remain until the next event. The user explicitly accepted this battery-conscious limitation on 2026-11-29.
- Listener reconnection/process recreation rebuilds from current active notifications. No notification history or ring-specific content persistence.

## Platform Contract

- Use a small, transparent, touch-through, nonfocusable `TYPE_ACCESSIBILITY_OVERLAY` owned by the existing bound accessibility service. Draw only the circle; no black background, copied notification content, controls or full-screen interception.
- Operational eligibility requires saved enablement, both accesses, eligible notifications, a noninteractive device and the built-in display in `STATE_DOZE`/`STATE_DOZE_SUSPEND`. `STATE_OFF` cannot render; `STATE_ON` is not accepted as AOD merely because an OEM uses unusual reporting.
- Observe display/power state in service lifetime, not Activity lifetime. Remove/hide promptly when eligibility stops; clean up listeners, callbacks, animator/window on unbind/destruction.
- Native-AOD rendering and pulsing are **experimental and OEM-dependent**. Public APIs do not guarantee that an overlay composites or continues animating during doze. Never wake/keep awake the screen, use hidden draw wake locks/APIs, request root/ADB setup, replace AOD, or silently fall back to an awake display.
- No extra foreground service, boot receiver, battery-exemption flow, exact alarms or keep-awake mechanism for this feature. Restore from normal system service binding and notification bootstrap.
- Independently implement the idea; do not copy reference-app code. Both repos have GPLv3 text, but no source import is needed.

## Tech Stack

Android/Kotlin; min 28, compile/target 37; Kotlin 2.4.20; Compose BOM 2026.09.00; Material3 1.5.0-alpha26; MaterialKolor 4.1.1. Public Android display/accessibility/notification APIs and existing libraries only. Build prerequisites: JDK 21, SDK 37, Build Tools 36.1.0.

## Commands

Run from the repository root during implementation; no commands below have been run for this specification:

```sh
export JAVA_HOME="$(/usr/libexec/java_home -v 21)"
export ANDROID_USER_HOME=/Users/susuresh/.android
# Use the actual focused class names authored during TDD.
bash ./gradlew :app:testDebugUnitTest --tests 'com.galaxyrio.gracelauncher.NotificationRingStateTest'
bash ./gradlew :app:testDebugUnitTest --tests 'com.galaxyrio.gracelauncher.NotificationRingGeometryTest'
bash ./gradlew :app:testDebugUnitTest
bash ./gradlew :app:lintDebug
bash ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
```

No runtime/device command is authorized. Compiling instrumentation is not executing it.

## Project Structure and Integration

Paths below relative to `app/src/main/java/com/galaxyrio/gracelauncher/` unless fully qualified:

- `platform/LockScreenAccessibilityService.kt`: existing service/lock behavior; own ring display observation and overlay lifecycle here or in one small directly owned helper.
- `data/media/MediaNotificationListener.kt`: notification bootstrap/post/remove/ranking/disconnect; Home-independent profile refresh.
- `data/notifications/AppNotificationStore.kt`: preserve preview state/filters. Add a **separate ring eligibility Boolean** and compact metadata, rather than deriving from preview text/buckets or changing their behavior.
- Ring metadata may retain only what eligibility/removal/grouping needs: ephemeral key, user/serial, group/summary, ongoing/media/privacy and ranking state. No additional title/body retention or notification persistence.
- Missing/failed ranking/profile/access information fails closed for the ring, without changing existing preview fallback rules. Removal must recompute even for textless ring-only entries. Disconnect/bootstrap failure/destruction clears ring metadata and signal.
- Background profile lock/quiet/removal must invalidate eligibility independently of Home. Availability/unlock must resnapshot current notifications because previously rejected notifications are not restored by republishing alone.
- `ui/settings/ProductivitySettings.kt`, `ui/settings/LauncherSettingsScreen.kt`: new destination and entry; retain correct grouped-row shape counts.
- New focused files as needed for ring preferences, geometry/eligibility and settings UI. Reuse nearby patterns; no generalized overlay/settings framework.
- `ui/theme/Theme.kt`, `ui/LauncherAppTheme.kt`, `data/icons/ItemIconStore.kt`: theme-resolution conventions; icon `primaryContainer` is **not** the requested primary color.
- `app/src/main/res/xml/lock_screen_accessibility_service.xml` and `xml-v31/…`: preserve narrow capabilities; update descriptions through resources.
- `app/src/main/res/values/strings.xml`: labels, validation and disclosures. Existing locale fallback is acceptable; do not bulk-generate translations.
- `app/src/test/java/`, `app/src/androidTest/java/`, `tasks.md`: tests, evidence and limitations.

## Code Style

Follow current Kotlin/Material settings patterns; for example, existing `ClockStyleSettings.kt` uses:

```kotlin
SegmentedListItem(
    shapes = ListItemDefaults.segmentedShapes(index, count),
    colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surfaceBright),
    modifier = Modifier.testTag("${tag}_item"),
```

Use resource strings, accessible labelled controls/values, standard touch targets and validated bounded preferences. Use pure functions for genuinely nontrivial state/geometry; avoid creating abstractions solely for testing.

## Testing Strategy

- TDD: focused failing tests before new behavior, minimal implementation, GREEN, then full applicable checks. Record the actual commands/results and distinguish Android stubs from real platform behavior.
- JVM: eligibility/state truth table; access/disconnect/failure/wake/off/doze gates; ongoing/media/silent/textless/secret/blocked/DND cases; eligible-child summary suppression; profile identity/lock invalidation; geometry/defaults/ranges/rotation/hollow bounds; Breathing/Steady selection and reduced-animation behavior where pure.
- Android tests: retain/extend `LockScreenAccessibilityServiceTest` capability assertions; cover preference persistence, settings navigation/inputs/reset/preview cleanup, and notification/ranking/profile integration using existing synthetic fixtures. Test actual boundaries where needed, not fabricated process-death guarantees.
- Run full JVM suite, lint and both debug builds. Compile instrumentation but do not run it without a separately authorized device. Default debug emulator is unavailable; never substitute retained emulators or a physical device.
- Real OEM AOD composition, animation/battery behavior and appearance require **user verification**. No implementer screenshots, visual QA, AOD settings changes or device commands. Report these acceptance items pending, not passed.

## Boundaries

- **Always:** keep the existing locking feature and notification previews/media intact; keep access opt-in, overlay touch-through, filters profile-safe and content unlogged; clean up on every unavailable/disabled path.
- **Ask first:** new dependencies, schema/config/CI changes outside the named surface, broader permissions, unsupported-API workaround, new device access, installation, release/version/signing changes or material design deviations.
- **Never:** read screen content/typing, perform gestures, collect ring notification content/history, copy secrets, wake the display, replace native AOD, add hidden APIs/root/ADB requirements, clear app data, alter unrelated dirty files, or commit/push without instruction.

## Success Criteria

1. Productivity exposes the default-off dedicated ring page with access disclosure/status, Breathing/Steady selection, local Preview, four editable calibration controls and geometry-only Reset.
2. Settings persist/react promptly; theme color and geometry match between preview/runtime; local preview cannot escape its page.
3. The existing accessibility service is reused with unchanged narrow capabilities and lock behavior; missing/revoked access disables operational rendering.
4. Only eligible active notifications sustain the ring. Delivered DND/profile/ranking/removal/reconnect events update it without Home; fresh checks guard rendering transitions. Silent, unreported profile changes have the explicitly accepted event-driven delay above. Preview/media eligibility is unchanged.
5. Outside explicit local Preview, rendering is gated to noninteractive native-doze display states and cleans up on wake/off/unbind/disable. No screen-waking or AOD replacement fallback exists.
6. Ring geometry stays circular, hollow, bounded and rotation-aware; Breathing changes brightness only, Steady does not pulse.
7. Automated evidence accurately identifies what was executed. Physical native-AOD rendering/pulsing, appearance and battery remain pending user verification; no universal-support claim.

## Out of Scope (Deferred)

- Awake-app/lockscreen notification overlays — user explicitly chose native AOD only.
- App-owned black AOD, clocks/widgets, wake-to-notify and OEM workarounds — preserve the system AOD and avoid invasive power behavior.
- App allowlists, per-app colors, schedules, timeout modes, speed controls and multiple rings — keep configuration small.
- Automatic detection of OEM compatibility — no reliable public cross-device proof.
- Release packaging/install, battery benchmarks and bulk translations — require separate scope/authorization.

## Open Questions and Risks

No product decision is outstanding. The principal accepted risk is OEM native-AOD compatibility, including frozen/absent overlays despite correct public-API gating. This cannot be closed by emulator/JVM checks. Platform restrictions are not permission to add a wake-screen workaround; stop for user approval if the implementation cannot satisfy these constraints.

Reference: [zoff99/aod](https://github.com/zoff99/aod) is inspiration, not a portable compatibility contract. Official API references: [overlay windows](https://developer.android.com/reference/android/view/WindowManager.LayoutParams), [Display states](https://developer.android.com/reference/android/view/Display), [DisplayCutout](https://developer.android.com/reference/android/view/DisplayCutout), [notification ranking](https://developer.android.com/reference/android/service/notification/NotificationListenerService.Ranking), [Doze](https://developer.android.com/training/monitoring-device-state/doze-standby).
