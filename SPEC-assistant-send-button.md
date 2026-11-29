# Spec: Assistant Send Button — V1

Status: implemented 2026-11-29 (1.2.21/29); automated JVM/lint/debug-build checks passed; on-device, OEM and visual verification pending.
Module: `assistant-send-button` in [capability map](CAPABILITY-MAP-assistant-and-notification-ring.md).

## Objective

Help touchscreen users submit assistant messages without a physical keyboard. Add an optional Material Send icon at the existing composer's trailing/right edge, without changing keyboard-first interaction.

## Current and New Behavior

- Today the composer has a leading tools button and a trailing Stop control only while busy. Enter/IME Send submit; highlighted slash commands take priority; Shift+Enter inserts a newline.
- Add **Show send button** under Advanced → Offline assistant. Default **on**, including when an existing installation has no saved value.
- Persist it in the existing private `offline_assistant` preferences and observe changes across Home/settings controllers, following the existing Home-button preference pattern.
- Enabled and idle: show a Material icon button inside the existing text field's trailing slot. Use the same valid-submission/availability rules as Enter, including existing Recall behavior; do not replace them with a simplistic nonblank check.
- Clicking has the same action as Enter: a highlighted slash command is applied rather than accidentally submitted as a message. Otherwise submit once through the existing path. Preserve input focus/keyboard behavior.
- Busy: replace Send with the existing Stop control. Stop remains available even when **Show send button** is off.
- Disabled and idle: preserve today's no-trailing-Send layout. No separate Send row, text label, or additional composer.
- Applies to this shared assistant composer regardless of its selected source; it does not enable cloud inference or alter source selection.

## Tech Stack

Native Android/Kotlin; min API 28, compile/target 37; Kotlin 2.4.20; Compose BOM 2026.09.00; Material3 1.5.0-alpha26. Use installed dependencies only. Build requires JDK 21, SDK Platform 37 and Build Tools 36.1.0.

## Commands

Run from the repository root. These are future implementation checks, not checks already performed:

```sh
export JAVA_HOME="$(/usr/libexec/java_home -v 21)"
export ANDROID_USER_HOME=/Users/susuresh/.android
# RED/GREEN: use the actual focused test class created for this feature.
bash ./gradlew :app:testDebugUnitTest --tests 'com.galaxyrio.gracelauncher.assistant.AssistantSendButtonPolicyTest'
bash ./gradlew :app:testDebugUnitTest
bash ./gradlew :app:lintDebug
bash ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
```

If no nontrivial new pure logic is needed, do not invent a policy abstraction merely to fit that illustrative focused class name: write the behavioral regression at the existing appropriate test layer and record its real command. No device install/run is authorized; see Testing Strategy.

## Project Structure

Relative to `app/src/main/java/com/galaxyrio/gracelauncher/`:

- `assistant/AssistantController.kt`: observable assistant preferences and setters.
- `assistant/AssistantUi.kt`: `AssistantChatWindow`, shared submit handling and `AssistantSettings`.
- `ui/settings/SettingsComponents.kt`: standard Material settings conventions.
- `app/src/main/res/values/strings.xml`: new English labels/content descriptions; retain one strings file per locale. Existing locale fallback is acceptable; do not fabricate bulk translations.
- `app/src/test/java/`: JVM tests; `app/src/androidTest/java/`: Compose/Android behavior tests, including existing assistant UI/Home-keyboard tests.
- `tasks.md`: implementation evidence and unverified checks, not a replacement plan.

## Code Style

Keep the existing architecture, observable preferences and Material components. Actual settings style from `ui/settings/ClockStyleSettings.kt`:

```kotlin
SegmentedListItem(
    shapes = ListItemDefaults.segmentedShapes(index, count),
    colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surfaceBright),
    modifier = Modifier.testTag("${tag}_item"),
```

Use string resources, meaningful test tags, an accessible Send description and standard touch-target sizing. Preserve existing fonts, colors and rounded composer shape.

## Testing Strategy

- Follow TDD for changed behavior: write the focused regression, record RED, make the minimal implementation, record GREEN. Do not write tests after the fix and claim a RED cycle.
- Cover default-on persistence/observation, setting off, idle/busy control selection, empty/valid/Recall cases, click submission, slash-command priority and existing keyboard behavior at their appropriate layers.
- Reuse existing tests and the shared submit path; do not duplicate submit logic just to test it separately.
- Run the full JVM suite, lint and both debug APK builds once changes are final. Re-run only checks affected by later changes.
- Android/Compose tests require a device for actual execution. The default debug emulator is unavailable; do not substitute another target. Compile these tests and explicitly report them as **not run** unless the user separately authorizes a target.
- User performs appearance/touchscreen verification. No screenshots, visual QA or device manipulation by implementer.

## Boundaries

- **Always:** preserve Enter/IME Send, Shift+Enter, slash selection, Stop, accessibility and existing request guards; disclose actual check results.
- **Ask first:** new dependency, database/schema change, new device target, installation, release/version/signing changes or material requirement changes.
- **Never:** commit/push without instruction; touch secrets/signing keys; clear app data; change source/network/model behavior; remove failing tests; overwrite existing dirty files.

## Success Criteria

1. A persisted default-on **Show send button** switch appears in Advanced → Offline assistant and updates the shared composer without an app restart.
2. Enabled/idle shows exactly one accessible Material Send control at the text field's trailing/right side. Disabled/idle does not.
3. Send follows the existing Enter contract, including slash selection, Recall and invalid/busy guards, without duplicate sends.
4. During generation, exactly the existing Stop control occupies the trailing slot regardless of this preference.
5. Existing composer, source, lifecycle and Home-keyboard contracts remain intact.
6. Automated check outcomes and device-only limitations are recorded accurately; no appearance or physical-device pass is inferred from JVM/build success.

## Out of Scope (Deferred)

- Automatic physical-keyboard detection — explicit user control is sufficient.
- Composer redesign or additional shortcut/source behavior — unrelated to submission visibility.
- Release packaging, installation and new translations — not requested in this cycle.

## Open Questions

No product decisions remain. Device-only checks remain pending separate authorization/user verification. Implementation must stop for approval if existing behavior cannot be preserved within this scope.
