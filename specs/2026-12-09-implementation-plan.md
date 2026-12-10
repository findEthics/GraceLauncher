# Implementation Plan — 2026-12-09

Status: approved. Proceed with task breakdown and delegated implementation. No commit or push.

## 1. Approved behavior

1. **Wi-Fi indicator:** show when there is no Wi-Fi association; hide when associated. Cellular, internet reachability, VPN, and captive-portal state do not affect it.
2. **Battery percentage:** only the percentage text turns red at level ≤20 (including 20). Above 20 retains its current color. Unknown/unavailable levels preserve existing behavior. Charging is not an exception.
3. **`/clear`:** leave the assistant open in a fresh blank state equivalent to Back then reopen; clear transcript, draft, and context; reset source to NONE; cancel/invalidate in-flight replies so late results cannot repopulate the chat. No inference/network call and no deletion of persistent memory, settings, or models. No new argument semantics.
4. **Keep-awake:** keep the screen on while the assistant is visible, including idle; release when hidden, minimized, or backgrounded. For model download, keep awake only while the download screen is visible and a download is actively progressing; release on navigation away, pause, completion, failure, or cancellation. Preserve the reply wakelock. No global keep-awake for an off-screen download.
5. **Regional news:** `/world-news`, `/usa-news`, `/eu-news`, and `/india-news` are cards-only, with or without extra text, and never invoke the model for a summary. Preserve existing non-model query semantics and safeguards. Bare `/news` remains a source selector and performs no fetch or summary itself; subsequent messages using the News source retain the existing summary behavior. Cards/status remain usable and completed turns do not leave a processing state, including for empty results.

## 2. Work packages and order

| WP | Scope | Touches to confirm while implementing | Order |
|---|---|---|---|
| A | Home Wi-Fi indicator and low-battery text color | Home status row and existing connectivity/battery state sources | First; keep together because both touch the Home status row |
| B | Assistant `/clear` | Slash registry, controller, chat state, assistant UI | Before C |
| C | Regional news cards-only behavior | Shared slash/controller/chat UI and News turn flow | After B; same owner or strictly sequential |
| D1 | Assistant keep-awake | Assistant UI visibility and current screen-on behavior | After C to avoid overlapping assistant UI edits |
| D2 | Download-screen keep-awake | Settings download UI/controller and progress state | May be developed separately; integrate with D1 |

## 3. TDD and implementation checkpoints

Write each focused test first, confirm it fails for the intended behavior, then implement the smallest change and confirm it passes.

### WP-A — Home indicators

- Wi-Fi visibility: associated → hidden; unassociated → visible. Cellular and internet-validity inputs must not affect the result.
- Battery color: 100, 21, and unknown retain current behavior; 20, 19, and 0 are red. Charging at or below 20 remains red. Only percentage text color changes.
- Confirm callback/observer cleanup and live updates using existing patterns.

### WP-B — `/clear`

- Test command recognition using existing slash-command conventions; do not add argument semantics.
- Test blank transcript/draft/context and source NONE, equivalent to Back then reopen.
- Test cancellation/invalidation while a reply is in flight, including a late result that must not repopulate the cleared chat.
- Assert no model/network call and no change to persistent memory, settings, or models.

### WP-C — News output

- Test each regional command, bare and with extra text: cards/status appear, model inference is not called, and existing non-model query semantics remain.
- Test bare `/news` selects the source without fetching or summarizing; a later message using News still follows the summary path.
- Test empty-result completion leaves no stuck processing placeholder and does not break source references or existing fallback behavior.

### WP-D1/D2 — Keep-awake

- Assistant policy: screen-on while visible, idle or busy; off when hidden, minimized, or backgrounded. Preserve the existing reply wakelock path.
- Download policy: screen-on only when download UI is visible and progress is active; off when hidden, idle, paused, complete, failed, or cancelled.
- Test state transitions and disposal/release paths. Make download progress observable only as needed; do not alter download/resume behavior.

## 4. Read-before-change checks for implementers

These are technical checks, not open behavior questions:

- Identify a supported Wi-Fi-association signal and reuse existing permission/lifecycle patterns; do not substitute validated internet or the default network.
- Confirm battery level source, unknown sentinel, and existing color convention.
- Confirm slash registry and dispatch conventions, controller cancellation/invalidation paths, and chat clear behavior.
- Trace regional retrieval, model invocation, card completion, and processing-state cleanup; preserve existing feeds, query behavior, fallbacks, citations, and source references.
- Confirm how assistant visibility distinguishes visible chat from HOME minimization/background, and how the settings download UI observes progress from its separate controller.
- Keep localized strings in the existing per-locale `strings.xml` files.

## 5. Verification

1. Run each focused JVM test during its RED→GREEN cycle.
2. Run `bash ./gradlew :app:testDebugUnitTest`.
3. Run `bash ./gradlew :app:lintDebug`.
4. Build with `ANDROID_USER_HOME=/Users/susuresh/.android bash ./gradlew :app:assembleDebug`.
5. Verify the debug certificate prefix `f1849f41…` on the APK.
6. Before installing on emulator-5590, record package version, installed certificate, selected model, and model files.
7. Update-install only with `adb -s emulator-5590 install -r`; do not uninstall or clear data.
8. After install, confirm app data/model state and selected model remain intact.
9. Smoke-test on 5590:
   - Wi-Fi indicator across association changes, only if an adb toggle is safe and works; otherwise mark partial.
   - Battery text at 20%, 21%, and 19% using an emulator battery override; always reset the override, including after failure.
   - `/clear` while idle and during a reply; verify source returns to NONE.
   - Regional cards-only commands, bare `/news`, and a subsequent News-source message.
   - Assistant visible/idle versus hidden. Test active-download keep-awake only if a non-destructive route exists; otherwise mark it unverified on-device.

## 6. Constraints and risks

- Use emulator-5590 only, with the existing debug certificate and `ANDROID_USER_HOME` above. Preserve its retained model and app data.
- Never switch models, uninstall, clear app data, run `connectedDebugAndroidTest`, or use another device.
- Wi-Fi toggling may not reliably exercise association on the emulator; report partial coverage rather than infer behavior.
- `/clear` invalidation must cover late streaming/tool/source results.
- Regional command and `/clear` edits share slash/controller/UI files; sequence them or use one owner.
- Download progress is currently a non-observable Boolean per prior scout notes; any observability change must remain minimal and preserve background download behavior.
- Active-download device verification is conditional on a non-destructive test path; do not alter retained model selection to create one.
- Do not commit or push unless requested.

## 7. Definition of done

- All five capabilities meet their approved specs and have focused RED→GREEN tests.
- Full JVM tests and lint pass; debug build and certificate verification pass.
- Debug APK is update-installed on 5590, with retained model/app data confirmed before and after.
- Smoke results are recorded, including any partial or unverified device checks.
- `tasks.md` distinguishes implemented behavior from verified behavior.
- No commit or push unless requested.

## Out of scope

Release/R8 build, installs on 5558 or Titan, model-quality changes, database migrations, and destructive download/model tests.
