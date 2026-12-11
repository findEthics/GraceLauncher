# TDD Plan: Grace Photo Search via Lumen

## Later deterministic cancellation investigation
The original observations below are historical. Added two blocked-completion JVM tests before considering production changes; both passed unchanged production (no RED/fix claimed). Current focused JVM **27/27**, debug/androidTest compilation PASS. Personal 5590 composer/chip cancellation fixtures **2/2** and Android Bundle/JPEG checks **3/3 PASS**. First Enter completes `/clear`; second submits even while Photos is busy. Clear/chip removal invalidate the generation and reject a deliberately released synthetic late reply. Original rapid-attempt cause remains unproven; missing the second submission is consistent with observed behavior. Real Binder cancellation delivery/forced late IPC remain unchecked. Details, hashes, commands and limits: `TDD/2026-12-11-debug-smoke-5590.md`, deterministic follow-up section. Prior full 946-JVM/lint evidence reused for unchanged production; no new full-suite/lint claim.

**Module id:** `grace-photo-search` | **Status:** USER APPROVED — executed test-first consumer loop | **Date:** 2026-12-11

Observed: wrote `PhotosConsumerTest` before production changes. Initial invocation used an invalid JDK location (environment failure, not RED). With Homebrew JDK 21, focused test compilation failed for absent `handlePhotoSubmit`, `PHOTOS`, `PhotoSession`, and `PhotoWire` (`app/build/reports/photos-consumer/red.log`). Minimum consumer implementation then passed the 6 new JVM tests plus existing `SlashCommandsTest` (`green.log`). RED was a missing-symbol compile failure, not a behavioral assertion failure. `PhotosBoundaryTest` adds real Android Bundle/JPEG checks; no instrumentation/device run was performed. Final integration results are recorded in `tasks.md` after execution. Original preconditions/planned commands below are historical planning context, superseded by the approved implemented contract in the spec.

## Preconditions

1. Approve `specs/2026-12-11-assistant-and-notifications-capability-map.md`, then approve `specs/2026-12-11-photos-assistant.md`.
2. Freeze the Lumen package/action/protocol, release/debug signer identities, caller allow-list, cancellation semantics, byte/count/time/expiry bounds, and fixed error/status contract. Do not put guessed certificate hashes or candidate protocol fields in tests.
3. Confirm photo search runs without local-model readiness; if the existing submit path prevents that, stop for a scope/design decision before implementing around it.
4. Keep tests in Grace's existing Gradle/JUnit/Android test layout. Use fakes for deterministic unit tests; a fake does not replace real signer validation or later cross-app smoke.

## RED → GREEN Order

| Order | Test to write first | Intended assertions | Expected RED (not run) |
|---|---|---|---|
| 1 | `app/src/test/java/com/galaxyrio/gracelauncher/assistant/PhotosSlashCommandTest.kt` | `/photos` appears in the slash command flow; `/photos <query>` selects the source and preserves the query; source can be removed; unknown/unavailable source behavior follows the approved spec. | No current `ChatSource.PHOTOS` or `photos` parser/suggestion path. |
| 2 | `.../assistant/PhotoSearchTurnTest.kt` | A nonblank query calls only the fake Lumen provider; photo search succeeds when the local model is unavailable; missing/not-ready/denied returns the fixed status, with no Web/model fallback. | No Grace photo turn/provider client or status mapping exists. |
| 3 | `.../assistant/PhotoSearchPrivacyTest.kt` | Query/result/thumbnail data is excluded from model input, Web requests, memory suggestions/sync, saved history, preferences and logs; only RAM UI state holds results. | No photo result isolation path exists. |
| 4 | `.../assistant/PhotoSearchLifecycleTest.kt` | Removal, `/clear`, Back/close, model switch, disable/dispose and explicit cancellation invalidate in-flight work and clear results; late responses are ignored; HOME/minimize retains the source like `/web`. | No photo search lifecycle/cancellation path exists. |
| 5 | `.../assistant/PhotoProviderValidationTest.kt` or a focused `platform` package test | Reject wrong package/signer/version, malformed or over-limit results, invalid/expired handles and oversized thumbnails; accept only the exact approved provider identity and limits. | No photo provider identity or response validator exists; exact contract values are a prerequisite. |
| 6 | `app/src/androidTest/java/com/galaxyrio/gracelauncher/PhotoSearchUiTest.kt` (if needed) | Grace renders thumbnail cards and fixed unavailable states; tapping a result launches only the explicit Lumen target; no automatic launch. | No photo result UI exists. UI-test location and harness are provisional; verify project conventions before adding. |

After each RED, add the smallest behavior that makes that test pass, rerun that focused test, then run the relevant focused group. Keep the privacy, cancellation and trust tests in the loop; do not treat the fake-provider tests as end-to-end security proof.

## Planned Commands

The repo requires JDK 21 and uses the checked-in wrapper. `ANDROID_USER_HOME` must be set for builds in this environment:

```sh
export ANDROID_USER_HOME=/Users/susuresh/.android

# After writing a new RED test (example)
bash ./gradlew :app:testDebugUnitTest \
  --tests 'com.galaxyrio.gracelauncher.assistant.PhotosSlashCommandTest'

# Focused photo-search JVM group after the planned classes exist
bash ./gradlew :app:testDebugUnitTest \
  --tests 'com.galaxyrio.gracelauncher.assistant.PhotosSlashCommandTest' \
  --tests 'com.galaxyrio.gracelauncher.assistant.PhotoSearchTurnTest' \
  --tests 'com.galaxyrio.gracelauncher.assistant.PhotoSearchPrivacyTest' \
  --tests 'com.galaxyrio.gracelauncher.assistant.PhotoSearchLifecycleTest' \
  --tests 'com.galaxyrio.gracelauncher.assistant.PhotoProviderValidationTest'

# Completion checks after implementation
bash ./gradlew :app:testDebugUnitTest
bash ./gradlew :app:lintDebug
bash ./gradlew :app:assembleDebug
```

These commands are planned, not executed. The focused new-class commands become runnable only after those test classes are added. Any Android instrumentation/cross-app run requires an explicitly authorized target; `emulator-5584` is unavailable, and no replacement device may be selected without authorization.

## Acceptance Evidence to Record Later

- For every planned unit test, record the actual initial RED and GREEN output; do not mark an expected RED as observed.
- Record full JVM, lint and debug-build results with the commands above.
- Record the exact verified provider package/signer identities and approved limits in test setup/evidence without exposing private photo data or credentials.
- For the cross-app smoke, record the explicitly authorized device, installed app versions/signers, successful search, unavailable/denied behavior, explicit result tap and cancellation/late-response result. Do not claim device acceptance from unit tests or APK assembly.
