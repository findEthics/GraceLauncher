# Test Plan: Memory Suggestions on Close — device diagnosis on emulator-5590 (findings only)

Status: approved 2026-11-21

## Overview
User reports "Suggestions on close" (spec `assets/plans/2026-11-21-memory-suggestions-on-close.md`, Follow-up 1) not working as intended on 5590. Run extensive device testing and produce a findings report pinpointing which stage fails and why. **Findings only — do not fix product code.**

## Decisions
- Target: **emulator-5590** only (AVD `grace-model-matrix-api36`, API 36, Gemma4E4B selected/ready, debug cert). Don't touch other emulators/devices or change models.
- Two layers: (A) real UI end-to-end via adb; (B) opt-in diagnostic instrumentation that calls the real pipeline stages to locate failures.
- Raw model output may be captured ONLY into ignored `app/build/reports/memory/suggest-diagnosis-20261121/` (never logcat, never tracked files, never commit).
- Temporary diagnostic code allowed, but working tree must be restored exactly afterwards (except the report folder, which is gitignored), and the clean current build reinstalled.

## Preconditions (record in report)
- `ANDROID_USER_HOME=/Users/susuresh/.android`, JDK 21.
- `git status` snapshot before starting; record it so the restore can be verified (current tree has uncommitted feature work — do NOT stash/reset/discard it).
- 5590 running (if not: start `grace-model-matrix-api36` visibly, no wipe; else stop and report).
- Installed base.apk SHA-256 vs fresh `:app:assembleDebug` APK; debug cert `f1849f419e633e9f078b53a0095d6e963683da46fe439b25e705e9b267665ce2` on both; update with `adb -s emulator-5590 install -r` only if needed.
- Assistant enabled, "Suggest memories when chat closes" ON (`offline_assistant` prefs: `enabled`, `suggest_on_close`) — check via UI or `run-as` read of shared_prefs (debuggable). Model ready. Record existing active memories via `/recall` (don't delete pre-existing ones).
- Note: a Health token is provisioned on 5590 → saved memories sync to the real Supabase backend. Avoid pressing Save except in the dedupe scenario; prefix any saved test memory body with `GRACE-TEST` and `/purge` it at the end (confirm).

## A. UI end-to-end (adb)
Drive with `adb shell input text/keyevent`, `uiautomator dump` (read the XML for cards/notice text), screenshots allowed only as evidence files in the report folder (not visual QA). Open chat via Space on idle Home (KEYCODE_SPACE) or the Home chat button. For each scenario record: messages sent, reply arrived (y/n, latency), Back pressed, time until reopen, cards shown (count, type/subject/body), notice shown, anything odd.
1. EN preference: "I'm vegetarian and I hate meetings before 10am." → Back → wait 30 s on Home → reopen. Expect ≥1 card.
2. EN event: "My dentist appointment is on 2026-12-03." → expect event card with date.
3. DE: "Ich trinke morgens nur grünen Tee." → expect card.
4. Reopen immediately after Back (pass still running) → cards should appear when ready while chat open.
5. Only memory/slash commands (`/recall`) → Back → expect no pass/no cards.
6. Too short ("hi") → no cards.
7. Submit a new message while pass runs → pass cancelled, no cards.
8. HOME instead of Back → reopen → no cards; transcript retained.
9. Dedupe: save one `GRACE-TEST` memory via `/remember`, then chat restating it → expect no duplicate card (or replacement candidate).
10. Toggle OFF → no cards.
Also run scenario 1 with Web source selected vs source None (remove chip) to see if source matters.

## B. Stage diagnosis (opt-in instrumentation)
Add a temporary opt-in androidTest (e.g. `MemorySuggestDiagnosisTest`, gated by `-e memorySuggestDiag true`, pattern like existing `MemoryQualityTest`/`ModelMatrixTest`) that, using the real selected engine on device, for scenarios 1–3 (+ 2 extra realistic multi-message transcripts):
- builds the eligible texts + prompt exactly as `MemorySuggest.kt` does;
- runs the same inference call/instructions as the controller (`MEMORY_SUGGEST_INSTRUCTIONS`, greedy tool-free) and measures latency vs the 20 s timeout (also measure without timeout to know true duration);
- records raw output (report folder only), parse result, per-item field validation, grounding score/decision, dedupe decision, final cards.
Also inspect (code reading + test) controller wiring for likely bugs: is `onEnd(BACK)` reached on real Back (vs other close path, e.g. `chat.clear()` from elsewhere or Back handled by `minimize`)? does `pause()`/ON_PAUSE fire on Back close or keyboard/IME transitions and cancel the pass? does `chat.visible` delivery fire on reopen via Space/button? does `inferOnce` hold the engine mutex/timeout differently? is `enabled && suggestOnClose` read correctly? is model readiness required and satisfied?
Install test APK with `adb -s emulator-5590 install -t -r`; run with `adb -s emulator-5590 shell am instrument -w -e class … -e memorySuggestDiag true …`. Never `connectedDebugAndroidTest`.

## Restore
- Remove all temporary diagnostic code/files; `git status`/`git diff` must match the pre-start snapshot (report folder is ignored — verify with `git check-ignore`).
- Rebuild clean debug, `install -r` on 5590, verify installed SHA-256 = clean build SHA.
- `/purge` any `GRACE-TEST` memories; leave toggle state as found (record).

## Report (deliverable)
`app/build/reports/memory/suggest-diagnosis-20261121/summary.md`:
- Environment + APK SHAs + git snapshot.
- Scenario table A (expected vs actual, latency).
- Stage table B per transcript (eligible? prompt tokens, latency, timed out?, parsed?, items, grounding scores, dedupe, final).
- Root cause(s) ranked by severity with file:line evidence, and recommended fix directions (no fixes applied).
- What was not checked.

## Scope Guardrails
- **Never**: modify product code permanently; commit/push; uninstall/clear data; `connectedDebugAndroidTest`; touch other emulators/Titan; change selected model; log raw model output/transcripts to logcat or tracked files; edit `AGENTS.md`.
- **Ask first (stop and report)**: anything requiring data clearing, model change, or leaving the tree different from the snapshot.
- Don't edit `tasks.md` (planner decides after findings).

## Tests to Run
- Section A scenarios and section B instrumentation as above; report pass/fail per item.
- No JVM/lint reruns needed unless diagnostic code touches main sources (it shouldn't).
- No visual QA claims.
