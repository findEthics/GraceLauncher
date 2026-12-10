# Spec: AOD notification icon color

Status: approved.

## Objective

In AOD → Notification icons → **Color**, use the stock app icon as the source of the tint. Keep the notification’s small-icon shape and transparency, including for glyphs that already have color. If the glyph cannot be loaded, show a tinted generic dot.

[AODLed’s color resolver](https://github.com/7Ds7/AODLed/blob/e4f3efb12245c69dc6f22b712266d8fc80fd8703/app/src/main/java/com/binaryunit/aodled/colour/Colours.kt#L26-L80) is the reference for sampling app artwork. Grace uses the stock icon color first and the launcher theme accent as its final fallback.

## Behavior and acceptance

- Use the first available tint: **usable color from the stock app icon → valid notification accent → the launcher’s Material theme accent**, which is normally derived from wallpaper. Do not use hardcoded cyan.
- Recolor all usable glyphs while preserving shape and per-pixel transparency. For example, an app with a blue stock icon produces a blue glyph even if the glyph is green or the notification accent is red.
- Bright saturated stock colors, including fully bright red, must be eligible. Neutral, transparent, missing, or inaccessible artwork without a usable color falls through to the next tint source.
- A missing or unloadable small glyph displays a compact generic dot using the same tint priority. Color mode does not display full app artwork as a substitute.
- Live AOD and settings preview use the same policy. A preview with no app or notification color uses the launcher theme accent.
- On the first eligible Color-mode notification for an app in a given Android profile, extract and cache its stock color (or the absence of a usable color). Reuse that result for the app’s later glyphs or fallback dots until the cache entry is evicted or invalidated. Keep the cache bounded, retain only the color result, and do not scan installed apps or retain full stock app bitmaps.
- Read the current launcher accent when AOD opens or next reevaluates through an existing event. Only theme-fallback indicators use the new accent. An indicator already on screen may keep its old theme accent until that event. Do not add a wallpaper listener. The settings preview uses the current Material accent when it updates and keeps its cache across accent changes.
- Animation frames draw prepared indicators without sampling app icons or recoloring bitmaps.
- Preserve the existing black overlay and native AOD/doze gating: show indicators only while an eligible notification is pending. Add no display or CPU wake requests, wakelocks, or periodic polling to draw or refresh indicators.
- White rendering, the White default, and existing saved mode choices remain unchanged.

## Scope and project structure

- Kotlin Android app, Gradle module `:app`. The relevant sources under `app/src/main/java/com/galaxyrio/gracelauncher/` are `ring/RingColor.kt`, `ring/RingIcons.kt`, `ring/RingOverlay.kt`, `ring/RingPreferences.kt`, and `ui/settings/RingSettings.kt`.
- Reuse the stock drawable loader, shared rendering policy, and launcher theme accent. Preserve Android profile boundaries and notification eligibility, accessibility, animation, and geometry. Add no preferences, dependencies, or permissions.
- Notification icons outside AOD, launcher icon packs, release packaging, and device installation are out of scope. Adding a dim/static rendering policy or a battery-saving mode, changing breathing or pulsing, and measuring battery use are out of scope.

## Verification

- Use the existing `RingColorTest` JVM suite where possible. Write focused failing tests first for tint priority, bright red, neutral or transparent stock artwork, valid and invalid notification accents, and White regressions.
- At existing rendering seams, verify a loadable colored glyph retains shape and transparency when tinted, a missing glyph becomes a dot, and preview and live AOD resolve the same tint for the same accent. Use device-dependent tests only where needed; any emulator target requires separate authorization under repository rules.
- Verify repeated eligible notifications from one app reuse its extraction result, including when no usable stock color was found. After an accent change, verify the next normal AOD evaluation picks up the current accent for theme-fallback entries only. Check that animation frames reuse prepared results and introduce no wake requests.
- Run `bash ./gradlew :app:testDebugUnitTest`, `bash ./gradlew :app:lintDebug`, and `bash ./gradlew :app:assembleDebug`.

## Technical checks for planning

- Trace how the live AOD service can read the same Material accent as the settings preview at normal evaluation time.
- Confirm existing cache bounds and invalidation so stock colors are reused per app and profile and theme-only changes do not rebuild unaffected entries. Confirm the smallest extractor adjustment that accepts bright colors while still rejecting unusable pixels.
