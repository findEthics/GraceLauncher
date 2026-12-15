# Land harness frontier 01+09 in the app

## Overview
The harness optimization run `20261214-e4b` promoted two prompt changes:
- **01 `wiki-final-cite-reminder`:** adds "end every factual sentence with its source number" to the Wikipedia final-turn suffix (`WebTurn.kt`).
- **09 `web-answer-note-budget-safe`:** adds an app-owned note to non-Wikipedia web tool results in `webToolResult` (`TurnEvidence.kt`/`TurnPrompts.kt`). With several sources (`WEB_FIGURE_DISAGREEMENT_NOTE`), the model is told to compare them and give differing figures with their source numbers. With one source (`WEB_COVERAGE_NOTE`), it is told to say plainly what the excerpts don't state. The note is dropped when the token budget is tight.

The cumulative patch is `docs/harness-optimization/runs/20261214-e4b/frontier.patch`. It is in git, made against C2 `5cfbef5`, and touches 5 files: 3 main and 2 tests. No app code changed between C2 and the current HEAD `275d3c9`, and `git apply --check` passes at HEAD.

Executor skill: `test-driven-development`. The red step applies the tests before the production change.

## Business & UX Decisions
- **Land the patch unchanged.** It is the exact code that was evaluated: dev 1.4412 → 1.4712; host held-out gains on E4B, E2B and Qwen3; on 5590, the matched subset of 189/209 tasks went 1.4322 → 1.4477. Changing it would invalidate that evidence.
- **Source commit only.** No version bump (it stays 1.3.1/35), no signed APK and no device step. The user wants to release this later together with other work.
- **No new device tests.** The final run already tested C2+patch on 5590: `ModelMatrixTest` 7/7 PASS and `MemoryQualityTest` 5/5 grounded. HEAD's app code is identical to C2.
- **Local commit only, no push.** The user decides on pushing after review.
- **Branch `work/from-7587164`.** It already equals `harness-optimization` (`275d3c9`) and was pushed to origin. The landing commit goes on `work/from-7587164`.
- **No new spec.** `docs/harness-optimization/` already covers the change, which is 16 lines of prompt text.

## Technical Decisions
- Switch the main worktree with `git switch work/from-7587164`. It is the same commit, so no files change, and uncommitted and untracked files carry over untouched.
- Apply the patch in two steps so the tests are shown failing first:
  - RED: `git apply --include='app/src/test/*' docs/harness-optimization/runs/20261214-e4b/frontier.patch`
  - GREEN: `git apply --exclude='app/src/test/*' docs/harness-optimization/runs/20261214-e4b/frontier.patch`
- Exactness check after both steps: `git apply --reverse --check docs/harness-optimization/runs/20261214-e4b/frontier.patch` must succeed. That proves the working tree equals HEAD plus the patch.
- Gradle needs JDK 21 (for example `JAVA_HOME=$(/usr/libexec/java_home -v 21)`) and `ANDROID_USER_HOME=/Users/susuresh/.android`. Run it from the repo root, which holds `settings.gradle.kts`.

## Relevant Files
Changed by the patch:
- `app/src/main/java/com/galaxyrio/gracelauncher/assistant/TurnEvidence.kt` (+9/−4): `webToolResult` adds the 09 note when it fits the budget.
- `app/src/main/java/com/galaxyrio/gracelauncher/assistant/TurnPrompts.kt` (+6): the `WEB_FIGURE_DISAGREEMENT_NOTE` and `WEB_COVERAGE_NOTE` text.
- `app/src/main/java/com/galaxyrio/gracelauncher/assistant/WebTurn.kt` (+1/−1): the 01 citation reminder in the Wikipedia final suffix.
- `app/src/test/java/com/galaxyrio/gracelauncher/assistant/WebFinalDisagreementTest.kt` (new, 57 lines).
- `app/src/test/java/com/galaxyrio/gracelauncher/assistant/WikiFinalCitationTest.kt` (new, 17 lines).

Also edited:
- `tasks.md`: append-only log. Add one entry at the end, following the existing entry style.

## Acceptance Criteria
Automated, all owned by the implementer:
1. The branch is `work/from-7587164`, and HEAD before the commit is `275d3c9`.
2. RED: with only the test files applied, the focused run of the 2 tests fails (a compile error or an assertion failure). Record which.
3. GREEN: with the full patch applied, the same focused run passes.
4. `git apply --reverse --check` of `frontier.patch` succeeds.
5. `:app:testDebugUnitTest`, `:app:lintDebug` (0 errors) and `:app:assembleDebug` all pass. Report the JVM test count.
6. The `tasks.md` entry says: the frontier landed as a source change with no release; the dev and held-out scores above; the reused 5590 device evidence; caveats (defect 4: `checks.abstains` misses "not yet decided", so 09's dev margin depends on `web-069` and is +0.0080 when that phrase counts; 5590 held-out was a matched subset; no Titan/physical, signed-release or 16 KiB runtime check).
7. Exactly one new local commit on `work/from-7587164`. It contains only the 5 patch files plus `tasks.md` and is authored by `findEthics <finds_ethics.0j@icloud.com>`. Suggested message: `Add web disagreement note and Wikipedia citation reminder`. No tool attribution. Not pushed.

User-owned: none. There are no visual changes.

## Tests to Add/Run
- No new tests to write. The patch brings `WebFinalDisagreementTest` and `WikiFinalCitationTest`.
- Focused (RED, then GREEN):
  `bash ./gradlew :app:testDebugUnitTest --tests 'com.galaxyrio.gracelauncher.assistant.WebFinalDisagreementTest' --tests 'com.galaxyrio.gracelauncher.assistant.WikiFinalCitationTest'`
- Final:
  `bash ./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug`
- Final verification owner: the implementer. Report the actual results.
- Do not run `HostEvalTest` directly, any harness-loop or harness-eval suites, or device/instrumentation tests.

## Scope Guardrails
- Do not edit the patch content, the benchmark (tasks, rubrics, `manifest.json`, judge, judge caches) or `tools/harness-*`.
- Do not stage or modify unrelated files: the 21 untracked files (other plans and handoffs, `.agents/`, `specs/`, `TDD/`, `assets/audits/`, the paper PDF, `PhotosPartialIndexIntegrationTest.kt`) and the modified `handoffs/handoff-20261122-000419-assistant-memory-share.md`. Stage the 6 files by explicit path only, never `git add -A` or `git add .`.
- Do not change the version, signing, `AGENTS.md` or `~/.config/opencode/`. Never read or print `.env`/`auth.json`.
- No device or emulator contact (5590, 5558), no push, no worktree or branch deletion.
- `tasks.md` is append-only. Do not edit existing entries.

## Open Questions & Risks
- Defect 4: 09's dev margin over 01 is weak, at +0.0080 when "not yet decided" counts. Its real dev fixes are `hweb-012` and `web-068`. This is accepted, because held-out improved on all models.
- No check on a physical Titan, the signed release or 16 KiB runtime. That is deferred to the next release.

## Implementation Task List
Serial, one implementer:
- [x] T1: `git switch work/from-7587164`. Confirm HEAD is `275d3c9`, `tasks.md` is clean and the git identity is findEthics.
- [x] T2 RED: apply the test files only, run the focused tests and confirm they fail.
- [x] T3 GREEN: apply the rest of the patch, run the focused tests and confirm they pass. Then `git apply --reverse --check`.
- [x] T4: run the final Gradle command (JVM tests, lint, debug build).
- [x] T5: append the `tasks.md` entry, stage the 6 files by path and make one local commit. Report the commit hash and `git status`.

## Status
- T1–T5 done: commit `40c02c3` on `work/from-7587164`, local only. JVM 1020 run, 0 failures, 2 skipped; lint 0 errors; `assembleDebug` PASS. Gradle used `JAVA_HOME=/opt/homebrew/opt/openjdk@21`, because `java_home -v 21` finds nothing.

## Follow-up T6 (user-authorized 2026-12-15): install on 5590 and run device tests
The user explicitly asked for a debug install on 5590 plus the relevant device tests. This **replaces the "no device contact" guardrail for T6 only, and only for `emulator-5590`**.

**Target:** `emulator-5590` (`grace-model-matrix-api36`, API 36 arm64). Pass `adb -s emulator-5590` on every command.
- **Never touch** the physical Titan `TITAN20000043709`, which is currently connected, or 5558 or any other device.
- If 5590 isn't running, start its existing AVD with a visible window (no `-no-window`).
- Never wipe, recreate, uninstall or clear app data. If the AVD can't be found, stop and report.

**Build:**
- Build the debug APK and the androidTest APK at `40c02c3`: `bash ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest`. Use JDK 21 and `ANDROID_USER_HOME=/Users/susuresh/.android`.
- The working tree must have no app changes beyond `40c02c3`.
- Verify that both APKs are signed with the debug certificate SHA-256 `f1849f419e633e9f078b53a0095d6e963683da46fe439b25e705e9b267665ce2`. If the certificate doesn't match, stop and ask: never regenerate the key or uninstall to fix a mismatch.

**Install, preserving data and models:**
- `adb -s emulator-5590 install -r <debug apk>` and `adb -s emulator-5590 install -t -r <androidTest apk>`.
- Confirm the installed base.apk SHA-256 matches the built debug APK.
- Before running tests, confirm the version is 1.3.1/35 and that Gemma4E4B is selected and ready.
- **Never use `connectedDebugAndroidTest`.** Its teardown can remove the retained models.

**Tests:** run each with a filtered `adb -s emulator-5590 shell am instrument -w -r ... com.galaxyrio.gracelauncher.test/androidx.test.runner.AndroidJUnitRunner`.
- Reuse the exact arguments and opt-in flags from the final run's records in `~/.local/share/grace-launcher/harness-eval/runs/20261214-e4b/final/device-tests/`. That directory is read-only: don't write into it.
- In priority order:
  1. `com.galaxyrio.gracelauncher.ModelMatrixTest` with `-e modelMatrix true` and `-e models Gemma4E4B` (only E4B is on disk). It covers live Web, Wikipedia and Health, which is the main check for the 01 and 09 prompt changes.
  2. `com.galaxyrio.gracelauncher.WikipediaTurnFixturesTest`
  3. `com.galaxyrio.gracelauncher.WikipediaReaderFixturesTest`
  4. `com.galaxyrio.gracelauncher.WebSearchTest`
  5. `com.galaxyrio.gracelauncher.WikipediaSearchTest`
- Use the real package and class names as found in `app/src/androidTest`.
- Skip `AssistantUiTest` (it has 3 known pre-existing failures), `NewsLatencyTest`, `NotesAccessSmokeTest`, and the memory and attachment tests.
- If a test needs a missing prerequisite or an opt-in flag that isn't recorded, report it as SKIPPED with the reason. Don't add new setup.

**Limits:**
- Run each class once. Make no code changes, even if a test fails.
- Live Tavily use is limited to these test runs; stop and report if more than 10 credits would be needed.
- Never read or print `.env` or the Health token.
- No commit, no push, no `tasks.md` edit. The planner records the results.

**Report:**
- The built and installed hashes, the certificate, the version, the model state, and `/data` free space before and after.
- For each class: run, pass, fail and skip counts, the `INSTRUMENTATION_STATUS_CODE`/`INSTRUMENTATION_CODE` summary, and the reason for any failure.
- Save the raw outputs under `app/build/reports/frontier-landing-5590/` (gitignored) and include a one-line path for each.

- [x] T6: 5590 install and device tests, as above.

### T6 result (INCOMPLETE)
- **Install:** debug APK `3efe5d8c…efa9` is installed on 5590 and matches the build. Certificate `f1849f41…`, version 1.3.1/35, Gemma4E4B ready.
- **Live failures:** 5590 had no DNS (`unknown host` for wikipedia, tavily and google; `ping 8.8.8.8` worked). ModelMatrix cases 3–5 failed, and `WebSearchTest`'s two live tests failed at `TavilyTransport.kt:62`.
- **Fixture failures (cause unknown):**
  - `WebSearchTest` at lines 33, 90 and 289
  - `WikipediaTurnFixturesTest:26`
  - `WikipediaSearchTest` at lines 64 and 144
- Raw outputs are in `app/build/reports/frontier-landing-5590/`.

### T6b (user-authorized 2026-12-15): fix 5590 DNS by cold boot, then rerun
1. Record the running 5590 emulator's full command line (`ps -o args` of its qemu process) and its AVD home.
2. Stop 5590 with `adb -s emulator-5590 emu kill`.
3. Cold-boot the same AVD on the same port with the same arguments, plus `-no-snapshot-load -dns-server 8.8.8.8,1.1.1.1`. Use a visible window: remove any `-no-window`.
4. Never wipe, never pass `-wipe-data`, and change no AVD config.
5. Wait for `sys.boot_completed`. Then verify on 5590 that `ping -c 1` resolves `en.wikipedia.org`, `api.tavily.com` and `findethics-health-dashboard.hf.space`. Also verify that the installed base.apk hash still matches `3efe5d8c…`, the version is 1.3.1/35 and Gemma4E4B is ready. If DNS still fails, stop and report.
6. Rerun once each, with the same filtered `am instrument` commands as T6:
   - `ModelMatrixTest` (`-e modelMatrix true -e models Gemma4E4B`)
   - `WebSearchTest`
   - `WikipediaSearchTest`
   - `WikipediaTurnFixturesTest`
7. Same limits as T6: 5590 only (never the Titan `TITAN20000043709`, never 5558), no code changes, no commits, at most 10 Tavily credits. Save outputs under `app/build/reports/frontier-landing-5590/rerun-dns/`.
8. Report per class: counts, the exact failures, and whether each fixture failure is unchanged from T6.

### T6b result (COMPLETE)
- The cold boot with `-dns-server` fixed DNS. The original launch command was `-avd grace-model-matrix-api36 -port 5590`, with the AVD home at `~/.android/avd`.
- `ModelMatrixTest` on E4B passed 7/7, and both live Tavily tests pass.
- The same 6 fixture failures remain. They don't touch the network:
  - `WebSearchTest` at lines 33, 90 and 289
  - `WikipediaSearchTest` at lines 64 and 144
  - `WikipediaTurnFixturesTest` at line 26
- Outputs are in `app/build/reports/frontier-landing-5590/rerun-dns/`.

### T6c (user-authorized 2026-12-15): baseline the fixture failures on pre-patch code
Goal: find out which of the 6 failures the frontier patch caused and which were already failing before it.
1. **Baseline source:** the worktree `/Users/susuresh/genie/grace-launcher/GraceLauncher-harness-20261214-e4b-final-base`. It is detached at C2 `5cfbef5`, and its `app/` is identical to `275d3c9`.
   - Verify `git -C <wt> rev-parse HEAD` = `5cfbef5…` and `git -C <wt> status --porcelain -- app/` is empty.
   - If either check fails, stop and report. Do not modify, clean or reset the worktree.
2. **Build** in that worktree: `bash ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest`, with JDK 21 (`JAVA_HOME=/opt/homebrew/opt/openjdk@21`) and `ANDROID_USER_HOME=/Users/susuresh/.android`.
   - Verify both APKs are signed with debug certificate `f1849f41…5ce2`. If not, stop.
   - The Tavily key is irrelevant for these fixture classes.
3. **Install on 5590 only:** `adb -s emulator-5590 install -r <base debug apk>` and `install -t -r <base androidTest apk>`.
   - Never uninstall or clear data. Never use `connectedDebugAndroidTest`.
   - Confirm the installed base.apk hash equals the built baseline hash.
4. **Run** `WebSearchTest`, `WikipediaSearchTest` and `WikipediaTurnFixturesTest` once each.
   - Use the same filtered `am instrument` commands recorded in `app/build/reports/frontier-landing-5590/rerun-dns/`.
   - These classes include 2 live Tavily tests (about 2 credits). That's acceptable; there are no other network tests.
   - Save the outputs to `app/build/reports/frontier-landing-5590/baseline-275d3c9/`.
5. **Restore the frontier build:**
   - `adb -s emulator-5590 install -r /Users/susuresh/genie/grace-launcher/GraceLauncher/app/build/outputs/apk/debug/app-debug.apk` (expected SHA-256 `3efe5d8c…efa9`), and `install -t -r` its androidTest APK (`bc1fc8fa…0460`).
   - Check both hashes first. If they don't match, rebuild them in the main repo at `40c02c3`, which must have no app changes.
   - Confirm the installed base.apk hash is `3efe5d8c…`, the version is 1.3.1/35 and Gemma4E4B is ready.
6. **Limits:** 5590 only (never `TITAN20000043709` or 5558), no code changes, no commits, no AVD or emulator restarts.
7. **Report** a table of the 6 failing tests (plus any new failures) showing baseline pass/fail against frontier pass/fail, with the baseline failure message and line for each. Also report the hashes, the restored state and `/data` free space.

- [x] T6c: baseline fixture attribution, as above.

### T6c result (COMPLETE)
- Baseline debug APK `cb50719e…d148` and androidTest APK `c175f356…4d0f`, both signed with `f1849f41…`. The build needed `ANDROID_HOME=/opt/homebrew/share/android-commandlinetools`.
- All 6 fixture failures also fail at the baseline C2. They were already broken before the patch, and the androidTest sources are identical between `5cfbef5` and `40c02c3`.
- **Planner review:**
  - In `WebSearchTest.retrospectiveSelectionKeepsNumberingBoundsAndExplicitHistory`, the baseline passes the size assertion at `:33` (`result bytes <= webContextTokens(request)/2`) and fails later at `:36`, on the heading/excerpt format.
  - The frontier build fails earlier, at `:33`. So the 09 note pushes that tool result over the test's half-budget bound. That regression is hidden behind the older failure at `:36`.
  - The other 5 tests fail at the same lines in both builds.
- The frontier build is restored on 5590: `3efe5d8c…`, version 1.3.1/35, E4B model present.
- Outputs are in `app/build/reports/frontier-landing-5590/baseline-275d3c9/`.

### Decision (2026-12-15): no code change for line 33
- `WebSearchTest.kt:33` is a stale check that compares bytes against tokens. Commit `89ea138` moved production budgets to estimated tokens, but this device test still compares the result's UTF-8 byte count with `webContextTokens(...)/2`, which is a token budget.
- With the note, the result is about 1,478 B but only about 497 estimated tokens, against a per-search budget of 1,430 tokens. `TurnEvidence.kt:67–78` already counts the note against that budget, so this is not a 09 defect.
- The user chose to record it rather than fix it. Leave the other 5 stale device tests unfixed too.

### T7 (user-authorized 2026-12-15): record the results in `tasks.md`
1. Append exactly one new entry at the end of `tasks.md`. It is append-only, so don't edit existing entries. Keep it concise and follow the existing style.
2. **Device run:** frontier 01+09 debug build on 5590, `3efe5d8c…efa9`, version 1.3.1/35, debug cert `f1849f41…`, Gemma4E4B.
3. **First live failures:** the early live Web/Wikipedia failures were emulator DNS. Hostnames didn't resolve, although pinging an IP worked. A cold boot with `-no-snapshot-load -dns-server 8.8.8.8,1.1.1.1` fixed it and kept the data.
4. **After the DNS fix:**
   - `ModelMatrixTest` on E4B passed 7/7 (Nobel → Han Kang [1]; Canberra [2]; "source 1"; Health Live).
   - `WebSearchTest`'s two live tests passed.
   - The Tavily key is embedded from the root `.env` and is non-empty. It was not the cause.
5. **Failures already present (unfixed, not investigated):** all 6 also fail on the baseline C2 `5cfbef5` (debug `cb50719e…`).
   - `WebSearchTest.retrospectiveSelectionKeepsNumberingBoundsAndExplicitHistory`: fails at `:36` on the old heading format.
   - `WebSearchTest.dynamicBudgetKeepsTwoCompleteDatedResultsForLongAndShortInputs`: `:90`.
   - `WebSearchTest.replyWideSelectionFiltersBeforeTenResultCapAndKeepsNumbersStableAcrossQueries`: `:289`.
   - `WikipediaSearchTest.discoverReadFinalAndLeadFastPathUseSharedManualLoop`: `:64`.
   - `WikipediaSearchTest.unsupportedCitationsFailClosedWithoutSummaryAndCurrentCitationsPass`: `:144`, expected 2 but was 1.
   - `WikipediaTurnFixturesTest.rankedLateHeadingAndActualPublishedContentRespectCompleteBudgets`: `:26`.
6. **Line 33:** on the frontier build, `WebSearchTest.kt:33` now also fails. The earlier failure at `:36` hides it. It's a stale bytes-vs-tokens check dating from `89ea138`, not a 09 defect: the result with the note is about 1,478 B but about 497 estimated tokens, against the 1,430-token per-search budget, and the note is budgeted in `TurnEvidence.kt`. No code change, per the user's decision.
7. **Evidence:** `app/build/reports/frontier-landing-5590/` (`/`, `rerun-dns/`, `baseline-275d3c9/`). This directory is ignored by git.
8. **Build notes:** `JAVA_HOME=/opt/homebrew/opt/openjdk@21`. Builds in a worktree with no `local.properties` need `ANDROID_HOME=/opt/homebrew/share/android-commandlinetools`.
9. Change only `tasks.md`. No commit, no device contact, no other files. Report the diff stat.

- [x] T7: `tasks.md` entry, as above.
