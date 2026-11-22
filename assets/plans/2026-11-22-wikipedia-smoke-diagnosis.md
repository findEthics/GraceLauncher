# Wikipedia smoke failure diagnosis (release 1.2.15)

## Overview
The signed 1.2.15 release smoke on emulator-5558 (selected model **Qwen3 1.7B**) failed the Wikipedia step:
- Beatles prompt: partial/unavailable evidence notice, answer without source cards;
- short France-capital probe: failed closed ("could not verify from retrieved Wikipedia evidence").

Evidence: `app/build/reports/release-1.2.15/summary.md` (step 3), `wikipedia-reply.xml`, `wikipedia-short.xml`.

The Notes work in commit `76130b5` touched the shared tool loop (`WebTurn.kt`) and `AssistantController.kt`, which Wikipedia also uses. **Goal:** decide whether this is a regression from today's changes or a Qwen3-specific limitation. **Report only. No fixes.**

## Business & UX Decisions
- Diagnose before fixing, so a model-quality limit isn't "fixed" with code churn, and a real regression doesn't ship unnoticed.
- Use **5590** (current debug build of the same source, Gemma4E4B). Don't touch 5558 or change models anywhere.

## Technical Decisions
1. **History check (no device):** read `app/build/reports/release-1.2.14/summary.md` and `release-1.2.13/summary.md` (and `tasks.md`). Record whether the Wikipedia smoke passed there, with which prompts, and which model 5558 had selected at the time.
2. **Code-read:** `git diff 65f0df5..76130b5 -- app/src/main/java/com/galaxyrio/gracelauncher/assistant/` focusing on the Wikipedia path:
   - `WebTurn.kt` loop (step counting, tool registration per source, parallel-call rejection, envelope recovery, `warning`/evidence handling, final-pass rules);
   - `AssistantController.kt` (source dispatch, `withConversation`/`ConversationRelease` wrapping of `webPass`, history formatting, budgets);
   - `WikipediaSearch.kt` / `WikipediaTurn`.

   List every behavior change that can affect Wikipedia, with file:line.
3. **Device runs on 5590**, current debug build. Check that the installed debug APK hash matches a fresh build of HEAD `d0b03c0` (app source identical to `76130b5`). If it doesn't match, build and `install -r` after checking cert H; never uninstall or clear.
   - Select Wikipedia (`/wikipedia`) in a fresh chat. Run "Who were the members of the Beatles?" and "What is the capital of France?", **2× each**, fresh chat each time.
   - Record for each run:
     - whether the model made a valid `query_wikipedia` call (and a section read);
     - Wikipedia HTTP success;
     - whether evidence was accepted;
     - source rows shown;
     - the warning text;
     - whether the reply failed closed.
   - Use content-free probes (tool name, status category, counts) via a test-side observer or a temporary log, reverted afterwards, or UI dumps. Use direct `am instrument` with an opt-in test if helpful (never `connectedDebugAndroidTest`).
   - Network: Wikipedia API calls are expected. No Tavily.
4. **Verdict:** regression (and suspected change), model-specific (E4B passes on the same build and history shows earlier passes with Gemma), or unclear. Include 2–3 fix options with trade-offs for the user to choose from.

## Relevant Files
- `app/src/main/java/com/galaxyrio/gracelauncher/assistant/WebTurn.kt`, `AssistantController.kt`, `WikipediaSearch.kt`, `WikipediaContent.kt`, `ConversationRelease.kt`, `NotesAssistant.kt`.
- `app/src/test/java/com/galaxyrio/gracelauncher/assistant/` (existing Wikipedia tests), `app/src/test/resources/wikipedia/`.
- `app/build/reports/release-1.2.15/`, `release-1.2.14/`, `release-1.2.13/`.

## Acceptance Criteria
1. The history check, code-read change list (file:line) and 4 device runs are recorded, each with a per-run status table.
2. Clear verdict with evidence, plus fix options.
3. No production changes: after any probe reverts, `git status` shows only ignored report files. No commits. 5558 untouched; model unchanged; only 5590 used.

## Tests to Add/Run
- Optionally run the existing Wikipedia JVM tests (`bash ./gradlew :app:testDebugUnitTest --tests '*Wikipedia*'`) and record the counts.
- Device runs as above. Write the report to `app/build/reports/release-1.2.15/wikipedia-diagnosis/summary.md`. No visual QA.

## Scope Guardrails
- No fixes, prompt edits or model changes; no 5558/Titan/other emulators; no commits/pushes.
- No uninstall/clear/`connectedDebugAndroidTest`.
- Never log chat or model content.

## Open Questions & Risks
- Wikipedia/network flakiness can mimic a regression. Record HTTP status per run.
- E4B passing doesn't prove Qwen3 behavior; the verdict should say so.

## Implementation Task List
- [ ] History check (1.2.13/1.2.14 Wikipedia smoke + models).
- [ ] Code-read the Wikipedia-affecting diff.
- [ ] 5590 APK check/install; 4 Wikipedia runs with content-free status capture; revert probes.
- [ ] Write the diagnosis summary with verdict and fix options.

---

## Follow-up 1 (2026-11-22): like-for-like rerun on 5558

### Why
5590 (E4B) passed all 4 runs, and the code-read found no Wikipedia-path change apart from the new `stream()` wrapper (`ConversationRelease.kt`). 1.2.13's Qwen3 pass on 5558 used a different prompt (Tokyo population). The user chose a cheap like-for-like rerun on 5558's installed 1.2.15 release before any model switch.

### Decisions
- On **emulator-5558**, use the installed signed 1.2.15 release (Qwen3, unchanged). No install, model change, preference change, uninstall or clear data, and no instrumentation (release build).
- Drive the UI through `adb -s emulator-5558 shell` input + `uiautomator dump`, as in the release smoke. Fresh chat (clear) each run, select `/wikipedia`.
- Prompts:
  - the **exact 1.2.13 Tokyo-population prompt** (copy it verbatim from `app/build/reports/release-1.2.13/summary.md` or its evidence files) ×2;
  - "Who were the members of the Beatles?" ×2;
  - "What is the capital of France?" ×2.
- Per run, record from UI dumps (scroll the transcript to capture source rows; don't assume off-screen means absent):
  - reply completed or failed closed;
  - warning text (partial/unavailable);
  - number of Wikipedia source rows;
  - whether citations resolve.

  No content-free logging probes are possible in the release, so record the UI state only. Do a logcat crash scan since the start epoch, without clearing logs.
- Verdict:
  - Tokyo passes and Beatles/France fail → prompt/model-specific (Qwen3 limit);
  - Tokyo fails too → likely regression since 1.2.13 (suspect the `stream()` wrapper or other listed changes);
  - mixed or inconsistent → flaky; say so.

  Add 2–3 fix options with trade-offs.
- Append the results to `app/build/reports/release-1.2.15/wikipedia-diagnosis/summary.md` under "Follow-up 1".

### Acceptance (Follow-up 1)
- 6 runs recorded on 5558 with a per-run table, plus a crash scan and verdict.
- No changes to 5558 state other than chat transcripts (RAM-only); model still Qwen3.
- No code changes, commits or pushes; 5590/Titan untouched.

### Task list (Follow-up 1)
- [x] Find the exact 1.2.13 Tokyo prompt.
- [x] 6 UI runs on 5558; dumps and crash scan.
- [x] Append the verdict and fix options.

Outcome: accepted as Qwen3 limitation (user decision)
