# Spec: Low-battery percentage color (`low-battery-percentage-color`)

Status: approved.

## Objective

On Home, turn the battery percentage text red when the battery level is 20% or lower. Above 20%, retain its current color.

## Behaviour and success criteria

- Levels 0–20 render the percentage text in the existing red/error color convention.
- Levels 21–100 retain the current percentage text color.
- Unknown or unavailable battery level preserves current rendering and color behavior.
- The threshold updates live as the battery level changes.
- Only the percentage text color changes; battery icon, text, layout, font, Wi-Fi indicator, and other status elements remain unchanged.
- Charging does not change the threshold: 20% or lower remains red.

## Tech stack, structure, and style

- Kotlin/Compose in `:app`; follow existing Home battery and theme-color conventions.
- Known path: `app/src/main/java/com/galaxyrio/gracelauncher/ui/home/HomeScreen.kt` (battery display in Home status row).
- Do not add a dependency, setting, preference, or color resource for this change.

## Testing strategy (TDD)

- First add focused JVM tests for levels 0, 19, 20, 21, 100, and unknown/unavailable; prove the 20/21 boundary before implementation.
- Verify only the percentage color changes and that live level updates select the correct color.
- Run `bash ./gradlew :app:testDebugUnitTest`, `bash ./gradlew :app:lintDebug`, and `bash ./gradlew :app:assembleDebug`.
- The final emulator-5590 validation follows the shared constraints in `2026-12-09-capability-map.md`; no separate device-only check is required for the threshold logic.

## Boundaries

- Always: use the existing red/error color convention and keep the change limited to percentage text.
- Ask first: add a setting, preference, dependency, or color resource.
- Never: alter battery data sources, icon appearance, persistence, or other Home indicators.

## Out of scope

- Configurable thresholds, battery notifications, charging exceptions, and battery icon changes.

## Open questions

- None.
