# Notification adjustments — 2026-12-11

**Status: APPROVED FOR IMPLEMENTATION** — user approved continuation on 2026-12-11. This approves only the two bounded fixes and their verification; it is not runtime/device acceptance.

## Capability map

| Capability | Module | Inherited/current behavior observed | Success criteria |
|---|---|---|---|
| Ring preview calibration | `ui/settings/RingSettings.kt`, base `res/values/strings.xml`, `RingSettingsTest.kt` | `RingPreview` contains the X, Y and diameter rows (`ring_x`, `ring_y`, `ring_diameter`); base `ring_preview` reads “Position and Size”. Existing Android test asserts the renamed label, controls in the open preview, and persisted X adjustment. | Settings entry is “Position and Size”; X/Y/icon-size controls are available and adjustable inside the live preview, not on the closed settings page; edits persist and affect the preview; preview toggle and Back behavior remain intact. Non-base locales may use the existing base-string fallback. |
| Profile-scoped notification icon resources | `ring/RingIcons.kt` plus existing ring/cache/profile state flow | Current code selects owner vs profile resource paths. Non-owner symbol lookup uses `LauncherApps.getApplicationInfo(package, flags, notificationUser)` then `PackageManager.getDrawable(..., appInfo)`; white mode prioritizes profile-badged artwork then a profile-scoped symbol. Stock artwork uses profile `ApplicationInfo` if no launcher activity is available. A failed profile load returns unavailable rather than intentionally retrying the owner package. JVM helpers cover same-package owner/work selection and null/denied no-fallback. | With the same package in personal and work profiles, resolve using the notification's `UserHandle`; resolve a work-only app even if it has no launcher activity; missing/denied work resources fail closed without personal fallback; recovery, if cache invalidation makes it relevant, uses the existing invalidation/reprepare flow. Preserve user/package cache identity and all existing profile eligibility, quiet/unlocked, authorization, and revision checks. Android-boundary regression coverage is added but requires a suitable managed-profile device to execute. |

## Non-goals and boundaries

- No changes to notification eligibility, listener permissions, profile authorization/quiet-state policy, notification content, cache policy beyond a demonstrated recovery defect, or launcher behavior outside the ring preview.
- No assistant, photos, Lumen, settings-schema, database/schema, dependency, signing, release, or shared `tasks.md` changes. Do not rewrite or discard inherited/unrelated dirty work.
- No device contact, emulator start/install, or instrumentation execution in this assignment. The documented default AVD is unavailable; do not substitute another target.
- Do not claim a root cause from the dirty tree alone. Compare/reproduce only if the parent authorizes continuation and a trustworthy pre-fix baseline is available.

## File scope

- Existing/inherited relevant files: `app/src/main/java/com/galaxyrio/gracelauncher/ui/settings/RingSettings.kt`, `app/src/main/java/com/galaxyrio/gracelauncher/ring/RingIcons.kt`, `app/src/main/res/values/strings.xml`, `app/src/androidTest/java/com/galaxyrio/gracelauncher/RingSettingsTest.kt`, and `app/src/test/java/com/galaxyrio/gracelauncher/RingIconProfileTest.kt`.
- Added test-only coverage: `app/src/androidTest/java/com/galaxyrio/gracelauncher/RingIconProfileTest.kt`. It uses actual `LauncherApps`/`PackageManager` APIs to compare a work-profile glyph against the profile resource output when same-package copies have different alpha masks, cover a work-only no-launcher package when the platform exposes one, and assert a missing/denied work resource does not render the owner copy. Cases conditionally skip without suitable managed-profile/package fixtures; tests were compiled, not run.
- The inherited JVM helper test remains at `app/src/test/java/com/galaxyrio/gracelauncher/RingIconProfileTest.kt`; the Android test has the same simple name in its separate source set.
- Touch `RingIndicatorCache.kt`, `RingState.kt`, `RingPreferences.kt`, `RingOverlay.kt`, or `MediaNotificationListener.kt` only if a focused failing test demonstrates a required fix; preserve their current eligibility and cache behavior otherwise.

## Test strategy and executable verification

Use JDK 21, from the directory containing `settings.gradle.kts`; set `ANDROID_USER_HOME=/Users/susuresh/.android` for builds. Test first; record inherited passing behavior as such rather than inventing a RED. Focused unit test, followed by the full JVM suite and required build checks:

```sh
ANDROID_USER_HOME=/Users/susuresh/.android bash ./gradlew :app:testDebugUnitTest --tests 'com.galaxyrio.gracelauncher.RingIconProfileTest'
ANDROID_USER_HOME=/Users/susuresh/.android bash ./gradlew :app:testDebugUnitTest
ANDROID_USER_HOME=/Users/susuresh/.android bash ./gradlew :app:lintDebug
ANDROID_USER_HOME=/Users/susuresh/.android bash ./gradlew :app:assembleDebug
ANDROID_USER_HOME=/Users/susuresh/.android bash ./gradlew :app:assembleDebugAndroidTest
```

`RingSettingsTest` and any new Android-boundary icon test require instrumentation. Do not run `connectedDebugAndroidTest` or contact a device in this assignment; compile Android tests only and leave device acceptance unchecked. If a later authorized device run is requested, use only the project-approved target and its documented safeguards.

Checks completed here: focused profile helper **4/4**, full JVM **940/940**, `lintDebug`, `assembleDebug`, and `assembleDebugAndroidTest` PASS. Instrumented tests, visual preview behavior, and real work-profile resource rendering remain unexecuted; build results are not runtime/device acceptance.

## Unresolved questions

- Which approved device/test environment can provide a managed profile with same-package copies whose masks differ and a work-only no-launcher package? Android tests conditionally skip when these fixtures are absent.
- Is failure-to-recovery behavior observable through current ring-cache invalidation, or is the required acceptance only fail-closed behavior?
- Visual/device confirmation of the preview and real work-profile icon display remains unavailable under the current no-device boundary.
