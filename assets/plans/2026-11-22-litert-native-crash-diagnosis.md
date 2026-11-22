# LiteRT native crash diagnosis (Back-close → next inference)

## Overview
During Follow-up 2 of `assets/plans/2026-11-22-notes-assistant-access.md`, the first 5590 smoke run crashed natively. Evidence is in `app/build/reports/notes-access-20261122/summary.md` ("Follow-up 2", log `followup2-device-smoke.log`):
- SIGSEGV, null dereference in `liblitertlm_jni.so` (top PC `0x68efa0`, BuildId `3cfb2461223d025c2157f77d48bf7124`);
- PID 23576 / Thread-46 at 13:33:17;
- the run used `closeChat()` between a Notes turn and an ordinary inference.

The retry avoided it by using `chat.clear()`. The root cause is unknown.

The hypothesis is that the opt-in memory-suggestion pass started by Back-close (`ChatEnd.BACK`, `assistant/memory/MemorySuggest.kt`) overlaps the next reply on the same LiteRT engine, or races an engine close. This task is **diagnosis only**: reproduce, isolate and report. **No production fix.**

## Business & UX Decisions
- **Report only.** The user decides on a fix after seeing the findings. Because this is a native crash, guessing at a fix risks hiding it.
- **A/B on the current build** (memory suggestions ON vs OFF). No downgrade or clean-HEAD install, to protect 5590's data.
- **5590 only.** No model change, no Save taps on suggestion cards (5590 syncs memory to real Supabase), no other emulators.

## Technical Decisions
- Build: the current dirty tree (Grace 1.2.15/23, uncommitted Notes-access work). JDK 21, `ANDROID_USER_HOME=/Users/susuresh/.android`. Verify debug and androidTest certs are H `f1849f419e633e9f078b53a0095d6e963683da46fe439b25e705e9b267665ce2` before `adb -s emulator-5590 install -r` / `install -t -r`.
- Driver: a test-only instrumentation method, e.g. in `app/src/androidTest/.../assistant/NotesAccessSmokeTest.kt` or a new `NativeCrashDiagnosisTest`, behind an opt-in runner argument such as `-e crashDiagnosis true`. Run it directly with `adb -s emulator-5590 shell am instrument -w -e class … -e crashDiagnosis true com.galaxyrio.gracelauncher.test/androidx.test.runner.AndroidJUnitRunner`. Never use `connectedDebugAndroidTest`.
- The sequence per iteration must follow the real user path, the same path the crashing run used:
  1. Ensure chat is open with no source selected.
  2. Send "what is on my to do list?" (keyword-gated Notes turn) and wait for it to complete.
  3. Close the chat with a single **Back**, the real `ChatEnd.BACK` path, not `chat.clear()`.
  4. Reopen the chat, immediately send "tell me a joke", and wait for completion or a crash.
- **Arm A:** pref `offline_assistant/suggest_on_close` ON, 5 iterations.
- **Arm B:** the same pref OFF, 5 iterations.
- Record the pref's original value and restore it at the end. A process crash ends the iteration. Relaunch and continue, recording the crash.
- Timing probe: temporary `Log.d("GraceDiag", …)` lines recording **only event names and monotonic timestamps** (no chat content, prompts or model output). Cover:
  - suggestion pass start, end and cancel;
  - engine/conversation create and close;
  - next-reply inference start and end;
  - which thread/coroutine owns the engine.

  Put them in `AssistantController` and `MemorySuggest`, or wherever engine use happens. **Revert all probe lines afterwards** so `git diff` shows no probe residue in `app/src/main`. If a probe needs a code hook that's hard to revert, use the androidTest side or logcat-only observation instead.
- Evidence per crash:
  - `adb -s emulator-5590 logcat -b crash` and the main log around the event (no log clearing; use since-epoch filters);
  - tombstone if accessible (`adb -s emulator-5590 shell ls /data/tombstones` may need root; if it isn't accessible, record that and use the logcat backtrace).
- Code-read support: trace whether the suggestion pass and a new reply can use the engine concurrently. Look at the mutex/serialization around inference, engine close on chat end, and coroutine scopes/cancellation. For any race found, point to file:line.

## Relevant Files
- `app/src/main/java/com/galaxyrio/gracelauncher/assistant/memory/MemorySuggest.kt`: `MemorySuggestions` coordinator, `ChatEnd`, 20 s timeout.
- `app/src/main/java/com/galaxyrio/gracelauncher/assistant/AssistantController.kt`: close-chat path, inference, engine lifecycle, Notes routing.
- `app/src/main/java/com/galaxyrio/gracelauncher/assistant/WebTurn.kt`: shared tool loop and inference pass, used by Notes turns.
- `app/src/main/java/com/galaxyrio/gracelauncher/assistant/AssistantUi.kt`: Back handling (`onInterceptKeyBeforeSoftKeyboard`).
- `app/src/androidTest/java/com/galaxyrio/gracelauncher/assistant/NotesAccessSmokeTest.kt`: existing smoke patterns.
- `app/build/reports/notes-access-20261122/followup2-device-smoke.log`: original crash.
- Prior related diagnosis: `assets/plans/2026-11-21-memory-suggestions-device-diagnosis.md`, `app/build/reports/memory/suggest-diagnosis-20261121/`.

## Acceptance Criteria
1. Both arms are run, 5 iterations each (or fewer with the reason recorded), with a crash count per arm.
2. Each crash has a backtrace (logcat crash buffer and tombstone if available) plus the event-order timeline around it.
3. The report states whether the crash correlates with the suggestion pass. It names the likely root cause with file:line evidence (or says it couldn't be determined), and lists 2–3 fix options with trade-offs for the user to choose from.
4. No production behavior change: `git diff app/src/main` is identical to before this task (probes reverted). Only optional test-only additions remain, and they're listed.
5. The suggestion pref is restored; no suggestion card saved; model still Gemma4E4B; only 5590 touched.

## Tests to Add/Run
- Add the opt-in diagnosis instrumentation method described above. Build with `bash ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest`, check certs, then `install -r` / `install -t -r` on 5590.
- Run arms A and B directly via `am instrument`.
- After reverting the probes: rebuild, reinstall `install -r` so 5590 ends on the probe-free current build, and run `bash ./gradlew :app:testDebugUnitTest` once to confirm nothing changed (expect 571/571).
- Report in `app/build/reports/notes-access-20261122/crash-diagnosis/summary.md`. Put raw logs beside it, with no chat content in committed files; reports are ignored anyway. Never log memory/notes content.
- No screenshots/visual QA.

## Scope Guardrails
- No fix to inference, engine lifecycle, suggestions or Notes code, not even a tiny one; propose options in the report.
- No commits/pushes, release builds, Titan/5558, or other emulators.
- No uninstall, clear data, `connectedDebugAndroidTest`, model switch or download.
- Don't tap Save on memory suggestion cards; dismiss them or ignore them.
- Leave Notes data alone; don't create new Notes items. The read-only to-do question is fine.

## Open Questions & Risks
- The crash may not reproduce in 10 iterations, so it may be intermittent. If so, report "not reproduced" with timings, and optionally suggest raising the iteration count (needs approval).
- Tombstones may be inaccessible without root; then use the logcat backtrace only.
- The probes could change timing enough to hide a race (Heisenbug). Note this if arm A doesn't reproduce.

## Implementation Task List
- [ ] Record baseline: `git diff --stat`, the suggestion pref value, the selected model.
- [ ] Code-read the close/suggestion/inference/engine paths and note candidate races.
- [ ] Add the temporary probes and the opt-in diagnosis instrumentation; build, check certs, install on 5590.
- [ ] Run arm A (ON ×5) and arm B (OFF ×5); collect crash logs, tombstones and timelines.
- [ ] Restore the pref, revert the probes, rebuild, reinstall `install -r`, run the JVM suite.
- [ ] Write the crash-diagnosis summary with root-cause assessment and fix options.
