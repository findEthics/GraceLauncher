# Implementation plan: AOD notification icon color

Status: implemented; JVM, lint, and debug build verified. Scope: [approved AOD notification icon color spec](2026-12-10-aod-notification-icon-color.md).

## Task order

- [x] Implement and verify the tint policy and glyph/dot behavior with focused RED → GREEN tests.
- [x] Wire the profile-aware stock-color cache, shared Material accent, and preview/live evaluation. Verify cache reuse and that the frame path stays draw-only.
- [x] Run the full JVM suite, lint, and debug build. Record actual results and device verification gaps in `tasks.md`.

Evidence: [build and verification summary](../app/build/reports/aod-icon-color/summary.md). Device behavior remains unverified.

## 1. Color policy and glyph rendering

- In `ring/RingColor.kt`, use the first available color: stock app artwork, valid notification accent, launcher theme accent. Carry whether the tint came from the theme so the cache can refresh selectively. Keep the current stock extraction and accent visibility adjustments where applicable; remove the brightness exclusion that drops fully saturated bright colors. Use the Material fallback color as supplied, without a cyan or brightness override.
- In `ring/RingIcons.kt`, reuse the existing profile-aware stock drawable lookup for color extraction and the existing small-icon lookup for shape. Apply the selected tint to every loadable glyph while preserving its alpha. For an unavailable glyph, prepare a centered compact dot. This also applies when the existing lookup cannot load a work-profile glyph; keep profile eligibility and lookup permissions unchanged. Leave the White rendering path and its app artwork fallback alone.
- RED → GREEN in `RingColorTest`: app color beats accent (including fully bright red); neutral, transparent or missing artwork falls through; invalid accent falls through to the exact Material color; colored glyphs retain shape/alpha when tinted; missing glyph produces the dot. Retain the existing White and preference regressions. Keep pure color/pixel tests on the JVM; check Drawable/Bitmap wiring at the actual caller rather than introducing Android test infrastructure for it.

## 2. Shared launcher accent on normal evaluation

- Trace `LauncherAppTheme.kt` and `Theme.kt` in the normal Compose path and launcher appearance settings. Share the existing Material color-scheme calculation with live AOD rather than copying it. Use the scheme’s `primary` in both surfaces, with the same effective dark mode, dynamic wallpaper setting, seed, and platform fallback. The icon theming path in `ItemIconStore.kt` returns `primaryContainer` and is not the source for this fallback.
- In `RingOverlay.kt`, read the current accent on AOD entry and subsequent evaluations already triggered by the overlay. Resolve it on demand for theme-fallback entries, at most once per evaluation. A fallback glyph or dot already on screen may retain its old accent until the next evaluation. Add no wallpaper listener, dedicated refresh trigger, polling, or wake request. Keep the native doze and notification eligibility gates before rendering.

## 3. Cache and rendering integration

- Keep a bounded stock-color cache by package and user/profile, independent of the notification glyph, notification accent, and requested render size. Populate it lazily for eligible Color-mode items; cache both extracted colors and no usable color. Reuse it across normal notification changes and AOD sessions within the cache owner’s lifetime. Use existing app/profile invalidation if available. Keep only the extracted result; release temporary stock bitmaps after sampling. Do not enumerate apps to warm the cache.
- Keep the existing bounded rendered-glyph cache and one preview cache per context. Preserve normal size, mode, profile, and notification input invalidation. At the next evaluation after an accent change, recolor theme-fallback entries only, reusing their prepared glyph or dot where possible without sampling stock artwork again. Keep bitmaps used by the current frame stable until replacements are ready.
- In `RingSettings.kt`, use the current Material accent for the shared renderer and generic samples. Keep `RingView.onDraw` drawing prepared bitmaps only; leave the animation, geometry, black background, and wake behavior unchanged.
- RED → GREEN: a later eligible notification from the same app/profile reuses the cached extraction, even when no usable color was found; another profile has a separate entry; a changed theme accent updates theme-fallback entries only at the next evaluation. Verify preview cache identity survives an accent change. Prefer existing test seams to new helpers that only mirror the implementation.

## 4. Verification and limits

- Run focused JVM tests RED → GREEN, then `bash ./gradlew :app:testDebugUnitTest`, `bash ./gradlew :app:lintDebug`, and `bash ./gradlew :app:assembleDebug`.
- Verify that only eligible items trigger stock extraction, no full stock bitmaps are retained, preview/live share the Material accent, and no animation frame loads icons, samples pixels, recolors bitmaps, or wakes the display or CPU. No new dependencies, permissions, preferences, or changes to other surfaces.
- No device is authorized for this task. Report wallpaper accent pickup on the next normal AOD evaluation, preview/live visual parity, and profile rendering as unverified on-device unless authorized later. Do not substitute an emulator for the unavailable default 5584.
