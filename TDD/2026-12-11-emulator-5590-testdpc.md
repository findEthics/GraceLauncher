# TestDPC managed profile — emulator-5590 — 2026-12-11

## Result: INCOMPLETE — profile created; management smoke outstanding

- Device lane handed back. Original 20-call total budget reached; no further device commands planned.
- Exactly one managed profile exists: **userId 10, serial 10, parent userId 0**, named `Sample Managed Profile`.
- Both users 0 and 10 are `RUNNING_UNLOCKED`.
- Profile owner: `com.afwsamples.testdpc/.DeviceAdminReceiver`, user 10; `isOrganizationOwnedDevice=false`.
- Final device-policy dump: profile provisioningState `3`; parent provisioningState `5`, resulting from the supported provisioning flow, not manual settings writes.
- Account adding was skipped through the official app. Final foreground: user 10 `com.afwsamples.testdpc/.FinalizeActivity`; `AddAccountActivity` is paused/finished.
- **Unchecked:** any remaining finalization-screen confirmation and harmless `PolicyManagementActivity` launch. Do not call the whole provisioning acceptance PASS until these are checked.
- `dpm list-owners` prints two descriptions of the same user-10 owner (`ProfileOwner` and `ManagedProfileOwner(parentUserId=0)`), not two managed profiles.

## Authentic artifact and integrity

- Official HTTPS source: https://github.com/googlesamples/android-testdpc/releases/download/v9.0.12/TestDPC_9.0.12.apk
- Local directory: `/private/var/folders/d4/g73rwlh56w3b712vq80zl2y40000gn/T/opencode/testdpc-official-9.0.12-20261211/`
- APK: `TestDPC_9.0.12.apk`, **11,054,659 bytes**.
- APK SHA-256: `aad38c1f608b1c7289405c4e866977f5d231502643ce2e2401a7c305808f9c00`.
- Installed parent-user `base.apk` SHA-256 matches exactly; package manager reports the same package installed for users 0 and 10.
- Package `com.afwsamples.testdpc`; version **9.0.12 / 9012**; minSdk **21**, targetSdk **34**.
- `apksigner verify --verbose --print-certs`: PASS, v1/v2/v3 verified, SourceStamp verified, one signer.
- Measured signer certificate SHA-256: `8090f6630b4e8962479123249087cb4658feaae36a1b57dbeafd74d109b333dc`.
- Certificate subject: `CN=testdpc, OU=Android, O=Google Inc., L=Mountain View, ST=California, C=US`.
- Official release API supplied no digest baseline; hashes/certificate above are measured, not independently published expected values.
- Verifier warned that two `META-INF/services/kotlinx.coroutines.*` entries lack legacy JAR-entry protection; full APK v2/v3 verification passed. Original APK was not modified/re-signed.

## Supported flow actually executed

1. Read-only baseline: package absent, only user 0 running, no owners; F-Droid `REQUEST_INSTALL_PACKAGES: deny`.
2. Installed the authentic APK once; installation returned `Success`.
3. Queried actual launcher activities; launched exported launcher alias `.SetupManagementLaunchActivity` with MAIN/LAUNCHER, user 0.
4. Observed `Set up managed profile` checked; tapped `Next` at `(888,1260)`.
5. Observed `Let's set up your work profile`; tapped `Accept & continue` at `(803,1260)`.
6. Official provisioning created one profile without the previous unsupported-installer error. When enabled, tapped work-information `Next` at `(888,1260)`.
7. UI hierarchy retrieval became unavailable on the work-profile screen. Captured and visually inspected `after-work-next.png`: official `Add account` screen, both visible account-add choices unselected, `Next` visible.
8. Exact tagged `AddAccountActivity.java:194–216` and its layout confirm `add_account_skip` is the default checked radio and Next finishes the account screen. Pressed the observed Next once, leaving account-add choices unselected.
9. Read-only final verification confirmed profile identity/state/owner, account activity finished, matching installed APK hash, and F-Droid install-source permission still denied.

Source prerequisite: official tag archive `https://codeload.github.com/googlesamples/android-testdpc/zip/refs/tags/v9.0.12`. `SetupManagementFragment.java:252–254` automatically requests `EXTRA_PROVISIONING_ALLOW_OFFLINE=true` on API 33+; no external provisioning intent or offline-toggle hack was used. Tagged README `49–52` documents launching Set up TestDPC and skipping account adding.

## Commands and evidence

- All device commands explicitly targeted `adb -s emulator-5590` or `android … --device=emulator-5590`.
- Install: `adb -s emulator-5590 install <local-directory>/TestDPC_9.0.12.apk`.
- Launcher discovery: `adb -s emulator-5590 shell cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER com.afwsamples.testdpc`.
- Launch: `adb -s emulator-5590 shell am start --user 0 -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n com.afwsamples.testdpc/.SetupManagementLaunchActivity`.
- Final checks: `shell pm list users`, `shell dpm list-owners`, `shell dumpsys user`, `shell dumpsys device_policy`, `shell dumpsys activity activities`, `shell dumpsys package com.afwsamples.testdpc`, `shell pm path --user 0 com.afwsamples.testdpc`, `shell sha256sum <returned-base.apk>`, `shell cmd appops get org.fdroid.fdroid REQUEST_INSTALL_PACKAGES`.
- Read-only `pm path --user 10` was rejected: `Shell does not have permission to access user 10`; no bypass or restriction change attempted. Parent-user APK checksum plus package-manager per-user installation state were checked instead.
- Raw outputs, screenshots, source excerpts and final command/exit records are in the private directory above: `download-evidence.json`, `apksigner.txt`, `badging.txt`, `manifest.txt`, setup JSON files, `after-work-next.png`, `final-*.txt`, `final-command-records.json`.

## Preservation and next steps

- No wipe/reset/account removal/existing-data clear, device-owner flow, forced ownership, root, setup-flag edits, modified controller, or extra profile-creation attempt.
- No Grace/Lumen builds, installation, tests, app-data edits, model/gallery/Health/preference changes, user-app cloning, or notification-access changes were performed. Preservation is based on performed operations, not a new app/data regression test.
- F-Droid install-source permission remains **deny**. Existing Shelter/F-Droid installations were not removed.
- Next authorized lane: inspect the existing user-10 Finalize screen, finish only its supported confirmation if necessary, then open the existing work-profile Test DPC management app harmlessly. Do not rerun setup/create another profile. Shell cross-user access is restricted; use supported visible UI, not a bypass.
- Only after finalization/management smoke should the coordinator decide separately whether to clone apps or enable notification access; neither was done here.
- No commits. No app-code/test changes. This report is the only repository change from this assignment.
