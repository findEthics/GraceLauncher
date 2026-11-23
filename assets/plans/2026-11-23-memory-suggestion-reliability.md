# Memory Suggestion Reliability

## Overview
Memory suggestions run when chat closes via Back (opt-in `suggest_on_close`, default OFF). The local model extracts at most 3 user-stated facts, and the cards show at the next chat open. The user reports that, intermittently, the cards never appear in the next session. Source inspection found drops that come from the design itself: `ON_PAUSE` cancels a running pass, pending cards are RAM-only, each Back-close wipes pending cards, and the 20s timeout includes the mutex wait, native drain and cold engine init. There are also about a dozen failure paths that drop the pass without any message. This plan fixes the design drops and adds a content-free **Pass outcome** so the remaining causes become visible. Terms follow `GLOSSARY.md` (Memory, Suggestion pass, Pending suggestion, Pass outcome).

## Business & UX Decisions
1. **Fix design drops + add diagnostics** (not diagnostics-only, not a trigger redesign). Why: several drops are certain and cheap to fix, and the rest cannot be told apart without data.
2. **Leaving the launcher no longer cancels a running pass.** HOME to another app or screen-off right after Back is the most likely drop. The engine is already loaded (Back and pause do not unload it), a pass takes about 2–8s on CPU, and the timeout bounds it. The original plan's "cancel on leaving launcher" policy (`assets/plans/2026-11-21-memory-suggestions-on-close.md`) is superseded. Model switch, assistant disable, controller dispose and model-using submits still cancel.
3. **Pending suggestions persist to disk** so they survive process death and launcher restarts. They hold at most 3 short user facts, in an app-private, no-backup location.
4. **Storage: one small JSON file in `noBackupFilesDir`, 7-day expiry per card.** No Room table, so no migration or schema export for at most 3 rows. Expired cards are dropped silently on load or delivery.
5. **Repeated Back-close merges and never wipes.** A pass that produces no cards (empty transcript, too short, `[]`, failure) leaves existing pending cards untouched. A pass that produces cards merges them with the existing pending cards: dedupe on normalized subject+body, newest first, cap 3.
6. **Delivery: shown once, then gone.** When pending cards are appended at chat open, the file is deleted. Back without Save counts as an implicit dismiss. Never re-offer them.
7. **A model-using submit during a pass still cancels it** (the user's turn wins), and is recorded as outcome `cancelled: submit`. Existing pending cards are untouched.
8. **Timeout raised from 20s to 45s** (single timer). Why: the mutex wait, the native drain (≤3s) and a cold init must fit. The wait is already bounded because model-using submits cancel the pass.
9. **Diagnostics: a content-free "Last suggestion pass" line in Advanced → Memory, plus `Log.w`.** It shows the outcome, the elapsed time and a relative or short timestamp. Never prompts, transcript, model output or card text.
10. **Parser and grounding stay as they are for now.** The diagnostics will show whether model output (parse failed / all filtered) dominates, and the parser is revisited only then.
11. **What clears the pending file:** assistant disabled, `suggest_on_close` toggled off, memory purge. **What keeps it:** controller dispose, process death, model switch (cards don't depend on the model).
12. **Verification:** JVM tests, lint and a debug build only. No device install, no version bump, no release.

## Technical Decisions
Paths are relative to `app/src/main/java/com/galaxyrio/gracelauncher/`.

### Pause
- Remove the `ON_PAUSE` → cancel-suggestion call (`AssistantUi.kt` ~line 68, and/or the controller's pause handler at `AssistantController.kt:176–182`). The pause handler must still cancel the in-flight **chat reply** as it does today; only the suggestion pass stops being cancelled. Keep the cancels on switch, disable, dispose and model-using submit (`MemorySuggest.kt:100–101,136–146`).
- The pass already runs in the Home `viewModelScope` (`ui/LauncherViewModel.kt:216`), which survives pause. No scope change.

### Timeout
- Change the suggestion timeout constant from 20s to 45s (`MemorySuggest.kt:113/127`). Do not touch the chat reply timeout.

### Pending store
- New small class (e.g. `assistant/memory/PendingSuggestionStore.kt`) holding a `File(noBackupFilesDir, "memory/pending-suggestions.json")` (or a similar name/subdir). Content: `{"v":1,"cards":[{"subject","body","type","date"?,"createdAt"}]}`, using `org.json` (Android framework, already used in main code; check how the existing memory code serializes before adding anything). API:
  - `load(now): List<Card>` drops cards older than 7 days. A missing or corrupt file returns empty and deletes the file (never crash).
  - `merge(newCards, now)` loads the existing cards, puts the new ones first, dedupes on the existing normalize function, caps at 3 and writes atomically (temp file + rename). Only called when the pass produced ≥1 card.
  - `clear()`.
  - All file I/O on `Dispatchers.IO`.
- Replace the RAM `pending` field (`MemorySuggest.kt:115–116`) with this store. To avoid duplicate I/O you may keep a RAM cache, but disk is the source of truth, so delivery after process death must work.
- **Delivery** (`openChat()` → `AssistantController.kt:131–136`, `MemorySuggest.kt:127–142`): load, run dedupe again against **active memories** (one may have been saved since), append the cards as today, then `clear()`. If a pass finishes while chat is open, append its cards directly as today and do not write them to the store.
- **Back-close** (`AssistantController.kt:176–180`): starting a new pass must no longer clear pending cards. Cancel only a *running* pass (as today), never the stored ones.
- **Clear hooks:** assistant disable, `suggest_on_close` off, memory purge (the `/purge` path and any Advanced purge) → `store.clear()`. Dispose and model switch must not clear it.

### Pass outcome
- `enum class PassOutcome { CARDS, EMPTY, PARSE_FAILED, ALL_FILTERED, TOO_SHORT, MODEL_UNAVAILABLE, TIMEOUT, ERROR, CANCELLED_SUBMIT, CANCELLED_SWITCH, CANCELLED_DISABLE, CANCELLED_DISPOSE, SUPERSEDED }`, plus a count for CARDS, plus elapsedMs and a timestamp. `SUPERSEDED` = a running pass replaced by a new Back-close. Map each existing silent-drop path in `MemorySuggest.kt:55–146`, `MemoryParse.kt:168–222` and the inference exception handling to exactly one outcome. Distinguishing PARSE_FAILED (array or JSON invalid) from ALL_FILTERED (items invalid, grounding below 60%, duplicate) is the key signal, so make the parse function's result say which happened without changing what it accepts.
- Persist only the last outcome (content-free) in SharedPreferences, next to the existing `suggest_on_close` pref (same prefs file), so it survives process death. Expose it as observable state for the UI.
- `Log.w(TAG, "suggestion pass: $outcome n=$count ${elapsedMs}ms")`: content-free only, following the existing pattern at `AssistantController.kt:546`.
- Advanced → Memory: when `suggest_on_close` is on, show "Last suggestion pass: <outcome label> · <elapsed>s · <when>" near the existing memory status line (`AssistantUi.kt:640`). Add English strings (and German, if `values-de/strings.xml` exists) to the existing `strings.xml` under the memory section comment.

## Relevant Files
- `assistant/memory/MemorySuggest.kt`: eligibility, prompt, timeout, RAM `pending`, cancel/delivery logic
- `assistant/memory/MemoryParse.kt`: JSON item validation (behavior unchanged; result must report the parse-fail vs all-filtered distinction)
- `assistant/AssistantController.kt`: `openChat()` ~131, Back-close/pause ~176–182, inference/mutex ~484–571, content-free `Log.w` ~546, suggest pref ~31
- `assistant/AssistantUi.kt`: pause cancel ~68, Advanced memory status ~640/817
- `assistant/AssistantChatState.kt`, `assistant/memory/MemoryTurns.kt`: how cards are appended
- `assistant/memory/MemoryMirrorDatabase.kt`: saved memories (do NOT store pending cards here)
- `ui/LauncherViewModel.kt:216`: controller ownership / scope
- Tests: `app/src/test/.../assistant/memory/MemorySuggestTest.kt`, `MemorySuggestionsTest.kt`, `ConversationReleaseTest.kt`
- `res/values*/strings.xml`
- `tasks.md`: record the change and the verification caveats

## Acceptance Criteria
1. A running suggestion pass is not cancelled by pause/`ON_PAUSE`; the in-flight chat reply still is.
2. The suggestion timeout is 45s; the chat reply timeout is unchanged.
3. Pending cards are written to a JSON file under `noBackupFilesDir`, and a fresh controller/store instance (simulating process death) delivers them at the next `openChat()`.
4. Cards older than 7 days are never delivered, and a corrupt or missing file yields no cards without crashing.
5. A Back-close whose pass produces 0 cards leaves existing pending cards intact. A pass with cards merges them: deduped, newest first, ≤3.
6. Delivered cards are deleted from disk, and cards duplicating an active memory at delivery time are skipped.
7. The pending file is cleared on assistant disable, on `suggest_on_close` off and on memory purge, and kept on dispose and model switch.
8. Every pass, including every former silent-drop path, records exactly one Pass outcome (persisted, logged content-free), and Advanced → Memory shows the last one when suggestions are on.
9. No prompt, transcript, model output or card text appears in logs or in the outcome line.
10. Parser acceptance and the grounding threshold are behaviorally unchanged (existing `MemorySuggestTest` passes without edits to its expectations).
11. `testDebugUnitTest`, `lintDebug` and `assembleDebug` pass.

## Tests to Add/Run
- Update `MemorySuggestionsTest`: pause no longer cancels a running pass (replace the old expectation); submit cancel → `CANCELLED_SUBMIT` and pending untouched; repeated Back with an empty transcript keeps pending; merge, dedupe, cap and order; a new store/controller instance delivers persisted cards; delivered → file gone; disable / toggle-off / purge clear it; dispose and switch keep it; timeout at 45s → `TIMEOUT`.
- New `PendingSuggestionStoreTest` (JVM, temp dir): round-trip, 7-day expiry boundary, corrupt JSON → empty + deleted, atomic write, cap 3.
- Outcome mapping test: one case per outcome, including PARSE_FAILED vs ALL_FILTERED.
- Run: `bash ./gradlew :app:testDebugUnitTest`, `bash ./gradlew :app:lintDebug`, `bash ./gradlew :app:assembleDebug` (JDK 21; set `ANDROID_USER_HOME=/Users/susuresh/.android`). Report pass/fail counts.
- No device or emulator commands, no visual checks.

## Scope Guardrails
- Do not change the prompt, the parser's acceptance rules, the grounding threshold (60%), eligibility thresholds or the cap of 3 per pass.
- Do not add a Room table or migration; do not touch `MemoryMirrorDatabase`, sync or the outbox.
- Do not change engine lifecycle, mutex, `ConversationRelease` drain, the chat reply timeout or the inference backend.
- Do not change when passes are triggered (Back-close only, opt-in, default OFF).
- Never log or display prompt, transcript, model output or card content.
- No version bump, release build, signing, device install, commit or push.
- Do not touch the `!` action path, Web/Wikipedia/Health sources or the slash commands.

## Open Questions & Risks
- The pass keeps running in the background after HOME. Android may still kill the process; the result is then lost (accepted, and visible only as a missing outcome).
- The parser is unchanged on purpose. If outcomes show PARSE_FAILED or ALL_FILTERED dominating, a follow-up should loosen the wrapper (fences/prose) or the grounding.
- On-device behavior (Titan GPU, 5558) is unverified by this work; the user tests manually.
- The pending file is plain JSON (not Keystore-encrypted); it is acceptable in app-private, no-backup storage per the user's decision.

## Implementation Task List
- [ ] Read `MemorySuggest.kt`, `MemoryParse.kt` and the relevant `AssistantController`/`AssistantUi` sections and their existing tests.
- [ ] Add `PendingSuggestionStore` and its JVM tests.
- [ ] Replace the RAM pending cards with the store (load/merge/clear), with dedupe again at delivery.
- [ ] Back-close: stop wiping pending cards; merge only when cards are produced.
- [ ] Remove the pause cancel for suggestion passes (keep the reply cancel).
- [ ] Raise the suggestion timeout to 45s.
- [ ] Add the clear hooks (disable, toggle-off, purge); verify dispose and switch keep the file.
- [ ] Add `PassOutcome` mapping for every path, persist it in prefs, add the content-free `Log.w`.
- [ ] Add the Advanced → Memory "Last suggestion pass" line and its strings.
- [ ] Update/add tests in `MemorySuggestionsTest`, plus the outcome mapping tests.
- [ ] Run unit tests, lint and the debug build; record the results and caveats in `tasks.md`.
