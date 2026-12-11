# emulator-5590 work-profile setup — INCOMPLETE

Date: 2026-12-11. Only target: `emulator-5590`, AVD
`grace-model-matrix-api36`, Android 16 / API 36.

## Actual result

- **No managed profile created.** Final `pm list users`: only user 0 running.
- `dumpsys user`: user 0, serial 0, `RUNNING_UNLOCKED`.
- `dpm list-owners`: `no owners`. New userId/serial/parent: **none**.
- Both native action and Shelter's genuine provisioning flow displayed Android's
  **“Can't set up device / Contact your IT admin for help”** dialog.
- Initial attempt stopped without creating an orphan user or bypassing the OS.
- **Authorized continuation:** diagnosed Google role-holder installation failure;
  the supported offline native flow then stopped at mandatory DPC caller
  validation. No usable profile; details below. F-Droid install permission revoked.

## Method and native capability

- Read repository instructions, Android CLI skill and `references/interact.md`.
- Official Android documentation: `android docs search "managed profile provisioning device policy controller ACTION_PROVISION_MANAGED_PROFILE"`,
  then `android docs fetch kb://android/work/dpc/build-dpc`
  (<https://developer.android.com/work/dpc/build-dpc>).
- Documentation specifies a DPC, its admin component, and copying it into the
  new profile as profile owner. A bare profile user is not completion.
- Device advertises `android.software.managed_users` and
  `android.software.device_admin`; no initial owners or secondary users.
- `cmd package resolve-activity --brief -a android.app.action.PROVISION_MANAGED_PROFILE`
  resolves to `com.android.managedprovisioning/.preprovisioning.PreProvisioningActivity`.
- Native trial: `adb -s emulator-5590 shell am start -W -a android.app.action.PROVISION_MANAGED_PROFILE`.
  Without a DPC, this returned the error dialog and created no user.
  This does **not** establish that the managed-profile feature is absent.

## Official F-Droid → Shelter fallback

- Downloaded <https://f-droid.org/F-Droid.apk>; F-Droid **2.0.3 / 2000053**,
  package `org.fdroid.fdroid`, installed only into user 0.
- APK SHA-256: `dac55a0d17b1edf7e7286b48cfbd70c7c52fbb32a00af062c68830a437c47959`.
- `apksigner verify --print-certs` succeeded; certificate SHA-256
  `43238d512c1e5eb2d6569f4a3afbf5523418b82e0a3ed1552770abb9a9c9ccab`
  matches <https://f-droid.org/docs/Release_Channels_and_Signing_Keys/>.
- Denied F-Droid notifications. Temporarily allowed **F-Droid only** to install
  packages via Android's normal “Allow from this source” Settings UI. Revoked
  during the continuation below. Package verification was never disabled.
- Searched **Shelter** inside F-Droid and installed its PeterCxy app through
  F-Droid and Android's package installer, not an alternate APK source.
- Shelter **1.9.1 / 445**, `net.typeblog.shelter`, targetSdk 34.
  Package manager confirms installer and initiating package `org.fdroid.fdroid`.
- Pulled only the installed Shelter APK for verification; its SHA-256
  `d6d67b22f066d40f8771d8d7c0e0efe9315b37224d5b7e724f4c0e9b0eecca07`
  and verified certificate SHA-256
  `2d4837134f3519a11d104630ed42a4a795f4ab2327e1c9899cbebfbf89aba483`
  match <https://f-droid.org/repo/index-v1.jar> entry
  `net.typeblog.shelter_445.apk`. Package page:
  <https://f-droid.org/en/packages/net.typeblog.shelter/>.
- Launched `net.typeblog.shelter/.ui.MainActivity`; advanced its informational
  wizard through “Ready?” → NEXT. Android then refused setup as above.
  No optional Shelter permissions, clones, or other app installs were performed.

## Focused checks and limits

- All ADB commands explicitly targeted `-s emulator-5590`; UI inspected using
  `android layout --device emulator-5590`. No screenshots/gallery inspection.
- Final checks: `pm list users`, `dpm list-owners`, `dumpsys user`,
  `dumpsys package net.typeblog.shelter`; results recorded above.
- `settings get global device_provisioned` and
  `settings --user 0 get secure user_setup_complete` both return `1`.
- Initial filtered logcat did not establish the root cause; the authorized
  continuation below identifies the specific failures.
- Existing Grace/Lumen apps, models, gallery and personal data were not cleared,
  replaced, inspected, or rebuilt. No reboot, root, reset, device-owner conversion,
  user removal, security bypass, or unrelated-device interaction.
- **Unmet acceptance:** one usable managed profile, parent 0, running/unlocked,
  profile management and work-app launch. No work-icon verification possible.
- Initial session stopped at its 25-tool budget. No commits.

## Explicitly authorized continuation — diagnosis and safe repair attempt

The user authorized at most 12 additional tools, without clearing data, changing
setup/provisioned flags, root, resetting, faking owners, or bypassing security.

### Actual cause, not a capacity/restriction failure

Read-only commands (every device command used `adb -s emulator-5590`):

```text
shell pm get-max-users
shell pm get-max-running-users
shell getprop fw.max_users
shell getprop fw.show_multiuserui
shell dumpsys user
shell dumpsys device_policy
shell dumpsys package com.android.managedprovisioning
shell cmd role get-role-holders --user 0 android.app.role.DEVICE_POLICY_MANAGEMENT
logcat -b all -d -t 18000
logcat -d -s ManagedProvisioning:*
```

- Maximum users **4**, running users **3**. Managed-profile type enabled,
  `mMaxAllowedPerParent: 1`; user 0 can have a profile. User 0 local, device-policy
  and effective restrictions: **none**. No capacity or restriction fix needed.
- The original component-free native attempt failed with **“Neither the package
  name nor the component name of the admin are supplied”**.
- Shelter supplied its authentic admin component, but not
  `android.app.extra.PROVISIONING_ALLOW_OFFLINE`.
- Precise Shelter-attempt logs (16:04:57; corroborating retained 16:12:15 entries):
  - Google Play services launched
    `com.google.android.gms/.auth.managed.ui.DevicePolicyManagementRoleHolderInstallActivity`.
  - `AuthManaged, PhoneskyDpcInstallChimeraActivity`: **“Install is not supported.”**
  - ManagedProvisioning: **“Failed to perform a platform-requested role holder
    update. Result is 2 and allow offline provisioning is false”**.
- `dumpsys package com.android.vending` shows enabled system package **1.8 / 1801**
  at **`/product/app/LicenseChecker`**, not a functioning Play Store installer.
  A market-URI resolver returns F-Droid. Do not describe the vending package as
  absent: its placeholder is installed. `com.google.android.apps.work.clouddpc`
  is absent. GMS is **25.26.35 (260400-783060121)**.
- Therefore this failure is the Google role-holder install/update path being
  unsupported on this image, with Shelter not opting into platform/offline
  provisioning; it is not a disabled managed-profile capability.

### Public offline provisioning option tried; caller boundary respected

Checked official Android source before attempting the supported alternative:

- <https://android.googlesource.com/platform/frameworks/base/+/android-16.0.0_r1/core/java/android/app/admin/DevicePolicyManager.java>
  defines public `EXTRA_PROVISIONING_ALLOW_OFFLINE`; result code 2 is unrecoverable.
- <https://android.googlesource.com/platform/packages/apps/ManagedProvisioning/+/refs/heads/android16-release/src/com/android/managedprovisioning/preprovisioning/PreProvisioningActivityController.java>
  explicitly skips role-holder updating for `allowOffline` and selects platform
  provisioning. It also requires `startActivityForResult` from the same package
  as the proposed DPC, rejecting a null/different caller.

One native repair attempt used the installed verified Shelter admin:

```text
adb -s emulator-5590 shell am start -W \
  -a android.app.action.PROVISION_MANAGED_PROFILE \
  --ecn android.app.extra.PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME \
    net.typeblog.shelter/.receivers.ShelterDeviceAdminReceiver \
  --ez android.app.extra.PROVISIONING_ALLOW_OFFLINE true
```

Exact resulting platform logs at 16:12:26:

```text
allowOffline set, provisioning via platform.
Device is provisioned, FRP not required.
Calling package is null. Was startActivityForResult used to start this activity?
invalid intent or calling package
Pre-provisioning checks have failed, cancelling provisioning
```

The offline option reached the native flow, but an ADB-started activity is not
Shelter calling for itself. No attempt was made to spoof that identity, change
the signed Shelter APK, fake an owner, or manually create a profile user.
No further unsupported workaround is justified within the approved scope.

### Permission cleanup and final state

- Opened `android.settings.MANAGE_UNKNOWN_APP_SOURCES` for
  `package:org.fdroid.fdroid`; toggled “Allow from this source” **off** in Settings.
- Verified unchecked UI and
  `shell cmd appops get --user 0 org.fdroid.fdroid REQUEST_INSTALL_PACKAGES`:
  **`REQUEST_INSTALL_PACKAGES: deny`**. Installed F-Droid/Shelter remain intact.
- Rechecked `pm list users`, `dpm list-owners`, `dumpsys user`, and Shelter package:
  **only user 0 / serial 0, RUNNING_UNLOCKED; no owners; no new profile or orphan**.
  Shelter 1.9.1 remains installed in user 0 via F-Droid.
- No profile parent/serial to report; profile management, work-app launch and
  work-icon acceptance remain **unmet**, not passed. No test app/clone installed.
- No existing data clear, account removal, flag change, reboot, app replacement,
  Grace/Lumen build/install/test, or other-device operation during continuation.
- **Blocker / decision required:** the installed Shelter flow does not request
  offline provisioning, and ADB cannot substitute for its authenticated caller.
  A further attempt needs separate approval for a compatible authentic controller
  that itself requests the public offline flow, or an officially supported
  role-holder installation route on this image. Neither was installed/changed.
  Do not restart setup blindly or recreate/migrate the AVD under this permission.
- Once a profile exists, separately authorize a tiny fixture or an existing app
  inside it to test work icons. Personal gallery inspection is unnecessary.
