## Objective
- Continue improving Grace Launcher's offline assistant (Android, Kotlin/Compose) via the Mastermind workflow: interview → approved spec in `assets/plans/` → separate implementation-model choice → implementer subagent → planner review. Next session picks up pending items from the task tracker (`tasks.md`).

## Important Details
- Repo: `/Users/susuresh/genie/grace-launcher/GraceLauncher` (git; local identity `findEthics` / `finds_ethics.0j@icloud.com`). Read `AGENTS.md` for build/signing/emulator rules.
- Workflow contract (user-mandated): planner never implements; facts via `mastermind-explorer`; implementation via `mastermind-implementer-*` (Sonnet 4.6 / Sonnet 5.5 / GPT-6.1 Sol — ask each time); one interview question per turn via `question` tool; explicit greenlight before writing plan; separate spec approval then model choice; planner spot-reviews `git diff` after every implementer report and relays a review note; offer options on discrepancies.
- User asked to plan with `spec-driven-development` (assumptions surfaced, Boundaries Always/Ask/Never, Out of Scope (Deferred), spec approval gate) and implement with `test-driven-development` (behavioral RED → GREEN; compile-RED was flagged as weaker evidence).
- User prefers concise output; no commits/pushes unless asked (user asked for local commit once; done). No visual QA by agents — user does it.
- Build env: JDK 21, `ANDROID_USER_HOME=/Users/susuresh/.android` (debug cert `f1849f419e633e9f078b53a0095d6e963683da46fe439b25e705e9b267665ce2`). Commands: `bash ./gradlew :app:testDebugUnitTest`, `:app:lintDebug`, `:app:assembleDebug`.
- Device rules: emulator-5590 (AVD `grace-model-matrix-api36`, Gemma4E4B selected/ready) is the user-authorized QA target this session; `adb -s emulator-5590 install -r` only; never uninstall/clear data/`connectedDebugAndroidTest`/touch other emulators/change models. 5590 has a Health token → saving memories syncs to real Supabase; avoid pressing Save in tests (or use `GRACE-TEST` + `/purge`).
- Memory-suggestion decisions: opt-in toggle `offline_assistant/suggest_on_close` default off; Back-close only (ChatEnd.BACK starts pass; HOME no-op; MODEL_SWITCH/DISABLE/DISPOSE cancel+drop; SHARE no new pass, leaves existing pass); reads only user's own messages (Health-source turns included, shared text excluded); RAM-only; ≤3 editable `MemoryCard.Save` cards with "Suggested from your last chat"; short first-person body with ≥60% content-word grounding; dedupe vs active memories; one chance (dropped on next close); model-using submits cancel pass, `/recall /forget /purge /history` don't; 20 s timeout; null/absent date accepted, event ISO-date fallback (exactly one distinct date), per-item tolerance; single Back closes chat even with IME open (`onInterceptKeyBeforeSoftKeyboard`).
- Ask Grace decisions: `ShareToGraceActivity` (exported, no UI) for `ACTION_SEND` + `ACTION_PROCESS_TEXT` text/plain → explicit `MainActivity` action `com.galaxyrio.gracelauncher.action.SHARED_TEXT` → `AssistantController.receiveShared` (fresh chat, no suggestion pass); quoted block + Summarize/Explain/Translate(always English) chips + ✕; nothing runs until chip/typed question; follows current source (Web may send to Tavily — accepted); truncation to current source budget (3,072 None / 1,272 with evidence) + notice; link-only notice (no page fetch); assistant disabled → toast; Back → Home.
- Deferred backlog from brainstorm: morning briefing, memory-aware `@ # +`, Notes/To-dos read access, custom `!` macros, letter speed dial, focus modes, context-aware Home, notification triage, backup/export/import, download fixes, Space/T/Back bugs; "Fetch & read the page" added to `tasks.md` Pending.

## Work State
### Completed
- `docs/assistant-features.md`: 4 Mermaid diagrams (overview, slash/chips, memory sequence, learning) — Mermaid CLI renders PASS; later updated for suggestions/Ask Grace.
- Memory suggestions on close (base + Follow-up 1 + Follow-up 2) and Ask Grace implemented; JVM 548/548, lintDebug + assembleDebug PASS (implementer-reported).
- Device diagnosis report: `app/build/reports/memory/suggest-diagnosis-20261121/summary.md` (root causes: `date:null` rejected whole array; event date missing; IME ate first Back) — all fixed in Follow-up 2; rerun evidence `app/build/reports/memory/suggest-fix-20261121/` (A1 card arrives with single Back, A2 event shows 2026-12-03, ASCII German place card, toggle OFF no cards).
- 5590 runs debug 1.2.14/22, SHA-256 `7734f8d4…2399`, no crash markers.
- Local commit `65f0df5` "Add memory suggestions on chat close and Ask Grace share target" (not pushed).

### Active
- (none)

### Blocked
- Not verified: predictive-back gesture with IME open; umlaut input via UI; whether vegetarian case yields a second card (may be scrolled); submit-cancels-running-pass timing; live dedupe/replacement with saved memory; real share-sheet/selection delivery (cold/warm) for Ask Grace; chip output quality; German UI; visual QA; signed release; Titan install.
- Uncommitted leftovers not from this session: `handoffs/handoff-20261120-215635-assistant-memory-implementation.md` (modified), `assets/plans/2026-11-21-slash-enter-titan-fix.md` (untracked) — user not yet asked whether to commit.

## Next Move
1. next session will continue with implementing pending items from the tasks tracher
2. Ask user whether to commit the two leftover files above; user to do device/visual QA of suggestions + Ask Grace on 5590.

## Relevant Files
- `tasks.md`: task tracker ("Pending" section) — source for next session's work.
- `AGENTS.md`: build, signing, emulator, release rules.
- `assets/plans/2026-11-21-memory-suggestions-on-close.md`: spec + Follow-ups 1–2.
- `assets/plans/2026-11-21-ask-grace-share-target.md`: Ask Grace spec.
- `assets/plans/2026-11-21-memory-suggestions-device-diagnosis.md`: device test plan.
- `assets/plans/2026-11-21-assistant-features-diagram.md`: diagram doc plan.
- `docs/assistant-features.md`: feature diagrams.
- `app/src/main/java/com/galaxyrio/gracelauncher/assistant/memory/MemorySuggest.kt`: suggestion pipeline + `MemorySuggestions` coordinator + `ChatEnd`.
- `app/src/main/java/com/galaxyrio/gracelauncher/assistant/memory/MemoryParse.kt`: `parseTolerantJsonArray`, subject parsing.
- `app/src/main/java/com/galaxyrio/gracelauncher/assistant/SharedText.kt`, `ShareToGraceActivity.kt`, `MainActivity.kt`: Ask Grace.
- `app/src/main/java/com/galaxyrio/gracelauncher/assistant/AssistantController.kt`, `AssistantChatState.kt`, `AssistantUi.kt`: wiring/UI.
- `app/src/test/java/com/galaxyrio/gracelauncher/assistant/memory/MemorySuggestTest.kt`, `MemorySuggestionsTest.kt`, `assistant/SharedTextTest.kt`: tests.
- `app/build/reports/memory/suggest-diagnosis-20261121/`, `app/build/reports/memory/suggest-fix-20261121/`: ignored device evidence.
