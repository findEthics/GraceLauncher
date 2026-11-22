# Fix: slash popup Enter on Titan (IME Send / newline / Activity paths) + release 1.2.14/22

## Overview
On the emulator, Enter in the chat composer with the `/` popup open applies the highlighted command (it becomes a chip). On the physical Unihertz Titan 2 Elite, Enter **submits the incomplete text** (e.g. `/wi`) as a chat message. The Home `@`/`#` magic panels behave correctly on the Titan.

**Root cause** (code inspection by `mastermind-explorer`; the exact Titan event sequence is not proven):
- Chat applies the popup row **only** in the raw-key `onPreviewKeyEvent` branch (`assistant/AssistantUi.kt:260–275`).
- Three other submit paths ignore the popup:
  - `KeyboardActions(onSend = { send() })` (`AssistantUi.kt:289`); `send()` at `:150` checks only busy/blank;
  - the Activity-level Enter fallback in `assistant/AssistantController.kt:149–152`, which calls `submit()` directly;
  - an IME-committed `"\n"`, which `onValueChange` (`:257`) just stores.
- The Titan keyboard most likely delivers Enter as an IME Send editor action.
- Magic routes **every** path to one `submit()` that picks the highlighted row:
  - raw key: `magic/MagicCommandWindow.kt:543–564`;
  - `onSend`: `:585`;
  - single inserted newline via `isSingleNewlineInsertion`: `:525–531`, `magic/MagicState.kt:18–22`;
  - Activity-level interception: `MagicState.kt:207–229`, connected via `c.onSubmit = submit` at `MagicCommandWindow.kt:427`.

Use **test-driven development** (skill `test-driven-development`): write the reproducing test first and see it fail before fixing.

## Business & UX Decisions
- **All 4 Enter paths go through one chat handler**, following the magic panel's design, so behaviour is the same on every keyboard or IME.
- The newline path counts only while the popup is open. The popup shows only when the composer has no newline, so ordinary multi-line chat and Shift+Enter keep working.
- No behaviour changes beyond this: popup contents and matching, chips, Recall's empty submit, the busy guard, Shift+Enter, and Escape/Tab/arrow handling stay as they are.
- **Ship:** bump to 1.2.14/22, sign the release, smoke-test it on 5558, commit, then push. The user installs it on the Titan and confirms. The implementer does **not** touch the Titan.

## Technical Decisions
- In `AssistantChatWindow` (`assistant/AssistantUi.kt`), add one local lambda next to `send` (~:150):
  ```kotlin
  val enter = {
      if (slashRows.isNotEmpty()) applySlash(chat, slashRows[slashSelected.coerceIn(slashRows.indices)])
      else send()
  }
  ```
  `slashRows`/`slashSelected`/`applySlash` already exist (~:119–125, :237); make sure `enter` is declared where they're in scope. Then wire it into each path:
  - **Raw key** (`:260–285`): for the unshifted Enter/NumPadEnter first KeyDown, call `enter()` in both branches, merging the popup and non-popup branches if that's simpler. Keep the consumption of KeyUp/repeats and the Shift+Enter newline insertion.
  - **IME action** (`:289`): `KeyboardActions(onSend = { enter() })`. Keep `ImeAction.Send`.
  - **Newline insertion** (`:257`): `onValueChange = { if (slashRows.isNotEmpty() && isSingleNewlineInsertion(chat.input, it)) enter() else chat.input = it }`.
    - Reuse `isSingleNewlineInsertion` from `magic/MagicState.kt:18–22`. If it's private, make it `internal` (same module) rather than duplicating it. Check its parameter types: it works on `.text` there, so pass strings accordingly.
    - Don't store the newline-bearing value. A bare `"\n"` with the popup hidden keeps today's behaviour (stored as text).
  - **Activity-level fallback** (`AssistantController.kt:149–152`): it must run the same `enter` logic as the composer.
    - Follow the magic pattern: the composer registers its handler on the controller, e.g. `controller.onEnter = enter` inside a `DisposableEffect` that clears it on dispose, the way `c.onSubmit = submit` does.
    - The fallback calls `onEnter?.invoke() ?: submit()`.
    - Keep its existing focus and eligibility conditions unchanged.
- Don't change `MagicCommandWindow.kt` or `MagicState.kt` behaviour. A visibility-only change to `isSingleNewlineInsertion` is allowed.
- **Version:** `app/build.gradle.kts` → `versionCode = 22`, `versionName = "1.2.14"`. Update any test asserting the version.
- **Release procedure:** exactly as `assets/plans/2026-11-20-commit-release-1.2.13-smoke-push.md` (read it): JDK 21, `ANDROID_USER_HOME=/Users/susuresh/.android`, `assembleRelease` from a **clean HEAD**, `zipalign -P 16`, `apksigner` with the existing release key (`--ks-pass file:` only, omit `--key-pass`), then verify v2/v3, cert `7c928de3824f4c6d91056d5e5615c5cb5414fece82643c0930c0ca600f583a0b`, P16 alignment, badging (1.2.14/22, non-debuggable), DEX keeps and SHA-256.
  - Output: `app/build/reports/release-1.2.14/GraceLauncher-1.2.14-signed.apk` plus logs and `summary.md`.

## Relevant Files
- `app/src/main/java/com/galaxyrio/gracelauncher/assistant/AssistantUi.kt`: `send` (:150), `applySlash` (:119–125), slash rows (:237), composer `onValueChange` (:257), `onPreviewKeyEvent` (:260–285), `KeyboardActions` (:289).
- `assistant/AssistantController.kt:149–152`: Activity-level Enter fallback; `MainActivity.kt:90–95`: dispatch order (Magic → Assistant → Home).
- `magic/MagicCommandWindow.kt:401–427, 525–531, 543–585`, `magic/MagicState.kt:18–22, 207–229`: the reference pattern.
- `assistant/SlashCommands.kt`: `slashSuggestions` (no newline means the popup can show).
- `app/src/androidTest/java/com/galaxyrio/gracelauncher/assistant/AssistantUiTest.kt`: existing slash tests (`slashEnterAppliesFirstRow…`, `slashShiftEnterStillInsertsNewline…`, etc.) and Enter/IME tests (~:265, :281, :297).
- `app/build.gradle.kts`, `tasks.md`, `AGENTS.md`.

## Acceptance Criteria
1. With `/wi` typed, the IME Send action (`performImeAction`) applies the highlighted row (the Wikipedia chip is selected and the composer is empty) and **no message is submitted**.
2. With `/wi` typed, an IME-committed single `"\n"` applies the highlighted row, doesn't store the newline, and submits nothing.
3. With the popup open, the Activity-level Enter fallback applies the highlighted row instead of submitting.
4. The raw Enter/NumpadEnter key works as before: it applies the row while the popup is open and submits otherwise. Down then Enter applies the second row.
5. With the popup hidden, IME Send and Enter submit as before; Shift+Enter inserts a newline; the busy guard and Recall's empty submit are unchanged; all existing slash/Enter tests still pass.
6. Version 1.2.14/22. JVM, lintDebug, assembleDebug and assembleDebugAndroidTest PASS. The filtered `AssistantUiTest` on 5590 passes apart from the 3 accepted pre-existing failures (`offlineAssistantExposesGemma4…`, `wikipediaFailuresKeepSourceCredits…`, `webCardsKeepFullText…`).
7. The signed 1.2.14 release was built from a clean HEAD and verified, then `install -r`'d on 5558. On 5558, typing `/wi` + Enter shows the Wikipedia chip and sends no message; plain chat works; Web works; logcat has no crash markers.
8. The fix + bump commit and an evidence commit were pushed with `git push origin work/from-7587164` (no force), only after 7 passes.

## Tests to Add/Run
- **RED first:** add `AssistantUiTest.slashImeSendAppliesHighlightedRowInsteadOfSubmitting`: type `/wi` → `performImeAction()` → assert the Wikipedia chip exists, the composer is empty, and no user message was sent. Use whatever fake or recorder the existing Enter/IME tests use (~:281). Run it on 5590 before the fix and record the FAIL, then implement and see it PASS.
- `slashSingleNewlineInsertionAppliesRow`: simulate the IME committing `"\n"`, e.g. `performTextReplacement("/wi\n")` or `performTextInput("\n")` after `/wi`, whichever goes through `onValueChange` → assert chip selected, no newline stored, nothing sent.
- Activity fallback: if the controller path is testable in `AssistantUiTest` or a JVM test, assert that with the handler registered, the fallback invokes it. Otherwise add a small JVM test of the controller routing (`onEnter` set → invoked; unset → submit).
- Run `bash ./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest`.
- On 5590 only: verify the cert is `f1849f41…`, `install -r` / `install -t -r`, then filtered `am instrument -e class com.galaxyrio.gracelauncher.assistant.AssistantUiTest`. **Never** run `connectedDebugAndroidTest`.
- Run the release verification, then a short 5558 smoke (AC 7) via adb input / uiautomator; no screenshots for visual judgement. Note that adb `input keyevent ENTER` is a raw key, so it doesn't reproduce the Titan path. The Compose tests cover the IME path.

## Scope Guardrails
- Don't change popup contents or matching, chip semantics, memory, sources, magic behaviour, Home routing order, or `ImeAction`.
- Don't touch the Titan, 5590 data/models (beyond the debug update-install) or any other device. Never uninstall, clear or wipe.
- Commits: clean messages, no tool attribution, existing local author; one commit for fix + bump and one for evidence (`tasks.md` + `AGENTS.md` current-state bullet). No force-push, no other branches. Push only after the 5558 smoke passes; at most 2 bounded repairs per failure, otherwise stop without pushing.
- Never print or commit `.env` values, tokens, the Supabase host or the signing password.

## Open Questions & Risks
- The Titan's exact event (IME Send vs newline vs Activity key) is unproven. Covering all 4 paths makes the fix independent of that. Only the user's Titan check confirms it.
- Tab/arrow keys on the Titan might also arrive via the IME (e.g. a committed `"\t"`); this is not in scope. The magic panel handles a single inserted Tab, so a follow-up could mirror that if the user reports it.

## Implementation Task List
- [ ] Write the RED Compose test for IME Send with the popup open; run it on 5590 and record the FAIL.
- [ ] Add the `enter` lambda; wire the raw key, `onSend` and newline insertion (make `isSingleNewlineInsertion` internal if needed).
- [ ] Route the Activity-level fallback through the registered handler (DisposableEffect register/clear).
- [ ] Add the newline and fallback tests; confirm the existing slash/Enter tests pass.
- [ ] Bump to 1.2.14/22; run JVM, lint and both debug builds; run the filtered 5590 `AssistantUiTest`.
- [ ] Commit fix + bump; clean tree; build, sign and verify the release; `install -r` on 5558; smoke.
- [ ] Evidence commit (`tasks.md`, `AGENTS.md`); push `work/from-7587164`; confirm upstream is level.
