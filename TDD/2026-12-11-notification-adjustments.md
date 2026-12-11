# TDD record — notification adjustments — 2026-12-11

**Status: APPROVED TO RESUME** — user approved the spec on 2026-12-11. Approval is not runtime/device acceptance. This record reports the initial checkpoint honestly; no production or test source had been changed by this worker at that point.

## Test-first plan for an authorized continuation

1. Start from the inherited dirty tree without resetting or overwriting it. Confirm the two target behaviors and read only their direct flows. This step is complete; no unrelated dirty files were changed.
2. Run the existing focused tests first and record their results as inherited behavior. Since the implementation is already present, a first-pass green test is not a RED and must not be described as one.
3. Before any production edit, add/adjust the smallest tests for the uncovered acceptance:
   - Preview: assert the label, controls only while the live preview is open, all three adjustments update persisted X/Y/diameter values, and existing toggle/Back behavior is preserved.
   - Profile icons: retain same-package owner/work and denied/no-fallback helper coverage; add Android-boundary coverage that exercises the production resource lookup with notification user identity, a work app with no launcher activity, and missing/denied profile resources. Add recovery coverage only if the existing cache lifecycle makes it a real contract.
4. Run each new test before any matching production change. Record an actual failure as RED only if the command demonstrably fails for the new assertion; otherwise record “RED NOT OBSERVED” and explain why. No inherited production code may be reverted to manufacture a failure. After a needed production change, rerun the focused test and then the full JVM/lint/debug/androidTest-compile checks in the spec.
5. No instrumentation/device command is allowed in this assignment. Report such acceptance as unchecked.

## Inherited state observed before this worker's edits

- At task start, the worktree was already dirty. Relevant inherited changes were `RingSettings.kt`, `RingIcons.kt`, base `strings.xml`, and `app/src/androidTest/java/com/galaxyrio/gracelauncher/RingSettingsTest.kt`. `tasks.md` was already modified and is intentionally untouched. Many unrelated files were also dirty; preserve them.
- `RingSettingsTest.kt` already contained `positionAndSizePreviewContainsAdjustableSliders`, checking “Position and Size”, preview controls and persisted X=42, plus preview toggle/Back tests. `RingSettings.kt` placed the X/Y/diameter rows inside `RingPreview`.
- An untracked `app/src/test/java/com/galaxyrio/gracelauncher/RingIconProfileTest.kt` already existed. It tests helper branch selection for the same package in personal/work and asserts a null or `SecurityException` profile load does not invoke the owner loader. It does not exercise the Android `LauncherApps`/`PackageManager` calls.
- `RingIcons.kt` already used a profile-scoped `ApplicationInfo` for work symbol resources and work stock artwork when no launcher activity was found, with no deliberate owner retry after a failed non-owner lookup. No clean pre-fix baseline was inspected; the bug's original root cause is therefore **not independently proven**.
- A broader `WorkProfileIdentityTest.kt` exists, but no production Android-boundary ring-icon test was found in `app/src/androidTest`.

## Work after approval

- Extended `app/src/androidTest/java/com/galaxyrio/gracelauncher/RingSettingsTest.kt`: sliders are absent while the settings page is closed; X/Y/diameter values persist after changes in the open preview.
- Added `app/src/androidTest/java/com/galaxyrio/gracelauncher/RingIconProfileTest.kt`. It exercises the real `RingIconCache` with `LauncherApps`/`PackageManager` for same-package personal/work copies with differing alpha masks, a work-only/no-launcher stock-app path when a suitable fixture exists, and missing/denied work-resource no-fallback. Cases requiring a managed profile/package explicitly skip if unavailable.
- No production source was changed: the inherited implementation already uses the notification `UserHandle` for profile `ApplicationInfo`/`PackageManager` resolution and does not retry the owner package after profile lookup failure. No clean pre-fix baseline was available; inherited pre-fix behavioral RED remains unavailable.

## Initial checkpoint evidence (before approval to resume)

- **RED: NOT OBSERVED.** No test was run at the initial checkpoint; the inherited implementation/test files were present at task start, and no source/test edits had been made by this worker.
- **GREEN: NOT RUN.** No JVM test, lint, debug build, Android-test compile, instrumentation test, or device check was run by this worker.
- The initial status/diff inspection confirmed pre-existing unrelated changes; no changed production/test file was written by this worker at that checkpoint. This worker created only this TDD record and `specs/2026-12-11-notification-adjustments.md`.

## After-resumption verification evidence

- **Behavioral RED for inherited production bug: NOT OBSERVED.** Both production fixes were already present in the dirty tree; no pre-fix baseline was available and no source was reverted to manufacture a failure.
- **Focused inherited JVM test: GREEN, 4/4.** `:app:testDebugUnitTest --tests 'com.galaxyrio.gracelauncher.RingIconProfileTest'`; JUnit XML reported 4 tests, 0 failures/errors.
- **Android-test compile RED then GREEN (test-source errors only).** Initial `:app:assembleDebugAndroidTest` reported unresolved `drawablePixels` and a `Bitmap`/`Drawable` mismatch in the new Android test. Fixed those test-only references; rerun passed. This was not a product-behavior RED; instrumentation was not run.
- **Preview runtime test: NOT RUN.** `RingSettingsTest` compiled with the Android-test build; no device was contacted.
- **Full JVM GREEN, 940/940.** `:app:testDebugUnitTest` passed; XML summary: 111 suites, 940 tests, 0 failures/errors.
- **Build checks GREEN.** `:app:lintDebug` and `:app:assembleDebug` passed under OpenJDK 21.0.12.1 with `ANDROID_USER_HOME=/Users/susuresh/.android`.
- Initial `/usr/libexec/java_home -v 21` lookup failed before Gradle ran in this tool environment; the installed JDK path `/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home` succeeded.

## Stop conditions / remaining proof

- User has approved work to resume against the bounded spec; retain this record as approval, not device/runtime acceptance.
- Android-boundary tests are compile-verified only. They require a managed-profile device and may skip when no distinct same-package assets or work-only/no-launcher package exists.
- Work-profile runtime icon rendering, Android denial behavior, visual preview acceptance, and runtime failure-to-recovery remain unchecked. Recovery is expected via existing profile revalidation and cache rebuild; no production cache-policy change was made.
- Do not edit shared `tasks.md`; the parent may add a task entry after approval and completion evidence.
