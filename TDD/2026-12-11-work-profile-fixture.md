# Work-profile ring icon test fixture — 2026-12-11

## Purpose and boundaries

`RingIconProfileTest` uses the known package `com.galaxyrio.gracelauncher.profilefixture` for both the no-launcher profile resource-glyph and artwork cases. The fixture is a resource-only APK with a distinctive app icon: no code, activity, service, provider, permission, network access, or backup. Install it only in the managed profile (device user 10 on the planned 5590 run); do not install or `install-existing` it for owner user 0.

The denied-resource test uses the instrumentation target itself as the explicit owner-only package. The shared-package glyph test retains its existing dynamic selection because a resource-only work-only fixture cannot be shared with the owner and cannot supply differing per-user APK resources.

## Source

- `TDD/work-profile-icon-fixture/AndroidManifest.xml`
- `TDD/work-profile-icon-fixture/res/drawable/profile_fixture.xml`

## Build/install

Build without a Gradle module, using the installed Android SDK Build Tools 36.1.0 and the existing `~/.android/debug.keystore` (`AndroidDebugKey`; SHA-256 certificate `f1849f419e633e9f078b53a0095d6e963683da46fe439b25e705e9b267665ce2`). The generated APK is stored under the approved private temp directory, not the repository. `aapt2` links the source manifest/resource against `platforms/android-37.0/android.jar`; `zipalign` runs before `apksigner`. Signing uses the local key password via `apksigner`'s `env:` password sources; no password is stored here.

Install only for the managed profile with `adb -s <serial> install --user 10 <fixture.apk>`. Required preconditions for the focused instrumentation class:

1. `RingIconProfileTest` runs in owner user 0, with the managed profile visible and its debugging restriction temporarily relaxed by the tester if necessary.
2. The fixture package is installed for user 10 only, is absent from owner user 0, and exposes the application icon but no launcher activity.
3. The app-under-test (`com.galaxyrio.gracelauncher`) is installed for owner user 0 and absent from user 10, so the owner-icon fallback assertion has a real owner icon to reject.

Run the three tests with:

```sh
adb -s <serial> shell am instrument -w \
  -e class com.galaxyrio.gracelauncher.RingIconProfileTest \
  com.galaxyrio.gracelauncher.test/androidx.test.runner.AndroidJUnitRunner
```

`samePackageNotificationGlyphUsesTheWorkUsersApplicationResources` still needs a shared launcher package with differing owner/work alpha masks; `workOnlyPackageWithoutLauncherActivityUsesItsProfileApplicationInfo` requires the explicit fixture above; `unavailableWorkResourceNeverFallsBackToThePersonalCopy` uses the owner-only instrumentation target. Missing required fixture/owner-package conditions fail the test rather than skip. No device test is run by this worker.

## Build evidence

- Fixture APK: `/private/var/folders/d4/g73rwlh56w3b712vq80zl2y40000gn/T/opencode/GraceLauncher-work-profile-fixture/grace-work-profile-icon-fixture.apk` (8,616 bytes; SHA-256 `0e3d237950ce2779380e085ca11caaa16e69ff102b6a1ab7e1d6c3bd8bb8e337`; signer SHA-256 `f1849f419e633e9f078b53a0095d6e963683da46fe439b25e705e9b267665ce2`). `aapt dump badging` confirmed the package and no launcher activity; `zipalign -c 4` and `apksigner verify` passed.
- Focused build: `JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home ANDROID_USER_HOME=/Users/susuresh/.android bash ./gradlew :app:assembleDebugAndroidTest` — PASS (JDK 21.0.12.1; `compileDebugAndroidTestKotlin`, `packageDebugAndroidTest`, and `assembleDebugAndroidTest`). Test APK: `app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk`, SHA-256 `8a8361492e5177a51542372e7c1cd8a30d1bd5e4813c4c7cccdcfed396b570d7`; signer SHA-256 `f1849f419e633e9f078b53a0095d6e963683da46fe439b25e705e9b267665ce2`; zip alignment PASS. APK manifest inspection confirmed package `com.galaxyrio.gracelauncher.test`, target `com.galaxyrio.gracelauncher`, and `androidx.test.runner.AndroidJUnitRunner`. The main debug APK remains at SHA-256 `dc4032d42e6c8450c8e7abece81b4de455ef33c674dbd083d8c2de92099e52d6`.
- No device test/install was run. No `install-existing` is required or recommended for this work-only fixture: doing so would add it to owner user 0 and violate the fixture precondition, while the same APK resources would not yield distinct per-user glyphs. The shared-package test continues to use its existing shared launcher package selection.
