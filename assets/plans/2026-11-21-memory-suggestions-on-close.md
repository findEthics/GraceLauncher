# Spec: Memory Suggestions on Chat Close — V1

Status: implemented (JVM-verified; device QA pending) — see Follow-up 1 at end.

## Overview
Today the assistant only "learns" from memories the user saves explicitly (`/remember` / Save chip); every answer turn then auto-retrieves them. V1 adds opt-in, user-confirmed learning: when chat is closed with Back, one local-model pass reads the user's own messages from that session and proposes up to 3 memories. On next chat open they appear as the existing editable `/remember` Save cards. Nothing is saved without the user pressing Save. Built test-first (TDD: RED → GREEN → refactor).

## Business & UX Decisions
- **Trigger = Back close only** (`closeChat()`). HOME only minimizes (transcript retained), so no pass. Model switch, assistant disable, controller disposal, process death: no pass. Why: Back is the "session ended" signal; avoids per-reply latency.
- **Opt-in toggle, default OFF**: Advanced → Memory, "Suggest memories when chat closes" (DE string too). Why: new background inference + privacy-sensitive; nothing changes until enabled.
- **Input = only the user's own messages** (not assistant replies, not Web/Wikipedia/Health source text). Why: memories stay about the user; model hallucinations and source text can't become "facts about me". **Health-source turns ARE included** (user's explicit choice) — user's own text only, never Health MCP data/cards.
- **RAM-only pending storage**: suggestions live in memory until next open; process death loses them. No DB/prefs/file persistence of transcript or suggestions. Why: keeps the RAM-only transcript promise; no migration.
- **Presentation = reuse existing editable `MemoryCard.Save`** (type/subject/body/date, replacement candidates, Save/Cancel), up to 3, under a notice "Suggested from your last chat". Cards and notice never enter model context. Why: reuses tested UI + save/sync/versioning path.
- **Body = short first-person statement** (≤200 chars, in the user's language), model-written, kept only if it passes a lexical grounding check against the user's messages. User can edit before Save. Why: readable memories without invented facts.
- **One chance**: unsaved cards are discarded when chat is closed again (they're ordinary transcript turns, cleared by `chat.clear()`); the next pass reads only the new session's messages. No carry-over.
- **Busy conflict: user's message wins.** Reopening chat lets a running pass finish (cards appear when ready). Submitting a message cancels the pass (suggestions lost). Leaving the launcher (`ON_PAUSE`) cancels it too. Pass timeout 20 s. No progress indicator.
- **Silent failure**: model unavailable/disabled, timeout, invalid output, nothing grounded → no cards, no error text.

## Technical Decisions

### Eligibility (pure function)
From the transcript snapshot taken **before** `chat.clear()`:
- Take `ChatTurn.request` of user turns only.
- Skip memory-command turns (`/remember /save /recall /forget /delete /purge /erase /history`, and turns created via memory chips — i.e. turns with `memory = true` / memory card), blank text, and text that is only a slash command.
- Source-command remainders count (the submitted text after `/web `, `/wiki `, `/health ` is what's stored as request — verify; strip a leading source command if present).
- Keep newest messages first within ~1,500 estimated tokens (`assistant/TokenEstimate.kt`), then restore chronological order.
- If total eligible text < 20 chars → no pass.

### Model pass
- Same engine via existing `inferChat(prompt, emptyList(), …, INSTRUCTIONS)` pattern used by `inferSubject` (greedy, tool-free, no history). New instruction constant, e.g. `MEMORY_SUGGEST_INSTRUCTIONS`, in `MemoryParse.kt` (or new `MemorySuggest.kt`).
- Prompt: list of the user's messages; ask for a JSON array (max 3) of flat objects `{"type": fact|preference|event|place|note, "subject": "≤6 words", "body": "short first-person statement ≤200 chars, same language as the user", "date": "YYYY-MM-DD" (events only, optional)}`; only durable facts/preferences/plans the user stated about themselves; `[]` if none. Say "output only JSON".
- `withTimeout(20_000)`. Strip `<think>` as existing `ModelText.kt` does.

### Parsing & filtering (pure, strict)
- Strict JSON array of flat string objects. Extract/adapt the existing private `parseFlatStringJson` in `MemoryParse.kt` (rejects duplicate keys, non-string values, trailing content) into an array-capable parser; don't add a JSON dependency. Any parse error → empty list. Unknown keys → drop that item.
- Per item: type ∈ the 5 `MemoryTypes`; subject non-blank, ≤200 chars (reuse subject validation rules); body non-blank ≤200 chars; `date` accepted only for `event` and only valid ISO date, else ignored (event without valid date still allowed — follow `parseRemember` event rules).
- **Grounding check**: tokenize like existing lexical recall (reuse the tokenizer in `MemoryRecall.kt`/`MemorySelect.kt` if present), lowercase, tokens ≥3 chars, drop a small EN+DE stopword/pronoun set (i, my, me, ich, mein, mir, the, and, und, der, die, das, …). Require ≥1 content word and ≥60% of body content words present in the eligible user text. Fail → drop.
- **Dedupe**: drop items whose normalized subject (subjectKey normalization) + normalized body equals an active memory; drop duplicates among suggestions. Keep first 3.
- Build each card through the existing `saveCard(...)` path so replacement candidates/defaults behave exactly like `/remember`.

### Coordinator (testable without Android)
Extract a small pure-Kotlin coordinator in `assistant/memory/` (e.g. `MemorySuggestions.kt`) with injected `infer: suspend (String) -> String?`, active-entries provider, and a scope/dispatcher, owning:
- `onClose(snapshot, enabled)` → cancels any previous job, drops any undisplayed pending, starts new pass if eligible.
- `onOpen()` / completion callback → if chat is open, deliver cards to chat; else hold as pending (RAM).
- `onSubmit()` → cancels running job.
- `onPause()` → cancels running job.
`AssistantController` wires: `closeChat()` (snapshot before `chat.clear()`), chat open, `submit…()` entry, `ON_PAUSE` cancel path; delivery inserts the notice + cards into `AssistantChatState` as memory turns with `inContext = false` (reuse `chat.memory(...)` semantics). The notice must not render as if the user typed it; reuse existing notice styling (e.g. context-roll notice pattern) or a non-request header — implementer's choice, keep it minimal. Card Save/Cancel uses the existing turn-ID action path (`AssistantController.kt` ~321–345) unchanged.
- Engine mutex is shared; a running pass must not block a user submit — submit cancels the pass first.

### Preference
- Key `suggest_on_close` (boolean, default `false`) in existing `offline_assistant` SharedPreferences, exposed like `show_home_button` (`mutableStateOf` + listener + setter `putBoolean(...).apply()`). Switch row in `MemorySettings()` (`AssistantUi.kt` ~465) with one-line help text (EN + DE).

### Commands
Run from repo root with `ANDROID_USER_HOME=/Users/susuresh/.android`, JDK 21:
- Focused: `bash ./gradlew :app:testDebugUnitTest --tests 'com.galaxyrio.gracelauncher.assistant.memory.MemorySuggest*'`
- Full JVM: `bash ./gradlew :app:testDebugUnitTest`
- Lint: `bash ./gradlew :app:lintDebug`
- Build: `bash ./gradlew :app:assembleDebug`

### Code style
Follow surrounding Kotlin in `assistant/memory/`: small internal top-level functions, sealed `MemoryCard`, suspend lambdas for inference injection (see `MemoryTurnsTest.kt` `noModel` pattern). Comments only for non-obvious why.

## Relevant Files
Main = `app/src/main/java/com/galaxyrio/gracelauncher/`, Tests = `app/src/test/java/com/galaxyrio/gracelauncher/`.
- Main `assistant/AssistantController.kt` — prefs `offline_assistant` (:25–27, listener :56–69), `closeChat()` (~:130), pause cancel (~:131), submit (~:163), `inferSubject`/`inferChat` (:263–272, :417–440), memory turn creation (:275–298), card actions (:321–345).
- Main `assistant/AssistantChatState.kt` — `ChatTurn` (:11–21), `clear()` (:50), `begin` (:51–55), `memory(...)` (:67–68).
- Main `assistant/AssistantUi.kt` — `MemorySettings()` (:465–486), switch bindings (:625–630), notice + card rendering (:171, :197, :382, :417–458), Back → close (:142).
- Main `assistant/memory/MemoryParse.kt` — `parseRemember`, `validateSubjectJson` (:41), private `parseFlatStringJson` (:83–128), subject instructions.
- Main `assistant/memory/MemoryTurns.kt` — `start` (:46), `saveCard`, `MemoryCard.Save` (:15–17).
- Main `assistant/memory/MemorySelect.kt`, `MemoryRecall.kt`, `MemoryTypes.kt`, `MemoryCommand.kt`, `MemoryRuntime.kt`.
- Main `assistant/TokenEstimate.kt`, `assistant/ModelText.kt`, `assistant/SlashCommands.kt`.
- Tests `assistant/memory/MemoryParseTest.kt`, `MemoryTurnsTest.kt`, `MemorySyncTest.kt` (`FakeStore`), `assistant/MemoryPrivacyGateTest.kt`.
- `app/src/main/res/values/strings.xml` (memory section :677–735), `values-de/strings.xml` (:425–482).
- `docs/assistant-features.md` — update memory/learning sections to mention the toggle (small edit).

## Acceptance Criteria
1. Toggle "Suggest memories when chat closes" exists in Advanced → Memory, EN + DE strings, default OFF, persisted in `offline_assistant`/`suggest_on_close`.
2. Toggle OFF → closing chat never runs inference for suggestions (test).
3. Toggle ON + Back close with eligible user text ≥20 chars + model available → exactly one tool-free inference with only user messages (no assistant replies, no source cards/Health data, no memory-command turns) in the prompt (test asserts prompt content).
4. HOME minimize, model switch, disable, controller close → no pass.
5. Output parsing is strict; invalid JSON/extra keys/non-strings/trailing text → no cards; max 3 cards; invalid type/oversized fields dropped; date only for events.
6. Ungrounded bodies (< 60% content-word overlap or 0 content words) dropped; EN and DE examples covered.
7. Exact duplicates of active memories and of each other dropped; near-duplicates show existing replacement candidates via `saveCard`.
8. Next chat open shows notice + up to 3 editable Save cards; if pass finishes while chat is open, they appear then. Cards/notice are `inContext = false` and never appear in model history.
9. Save on a suggested card persists via the existing save path (outbox/sync unchanged); Cancel discards.
10. Submitting a message while the pass runs cancels it; `ON_PAUSE` cancels it; 20 s timeout → no cards.
11. Closing chat again discards unsaved suggestion cards; the following pass reads only the new session's messages.
12. No transcript or suggestion text persisted to disk/prefs/DB/logs; no raw model output logged.
13. Full JVM suite and `lintDebug` pass (no new lint errors); `assembleDebug` passes.
14. `docs/assistant-features.md` learning/memory section mentions the opt-in toggle in ≤3 lines.

## Tests to Add/Run
TDD: write each failing test first, confirm RED (record the failure), implement minimum to GREEN, refactor. Report RED→GREEN per group.
- `MemorySuggestTest.kt` (new, JVM):
  - eligibility: filters assistant replies, memory commands/chip turns, blank/slash-only; includes Health-source and `/web text` user text; 20-char minimum; token budget keeps newest.
  - prompt: contains only eligible user text; no reply text.
  - parser: valid array; `[]`; invalid JSON; trailing content; duplicate keys; non-string; unknown keys; >3 items capped; bad type; oversized subject/body; date on non-event ignored; invalid date.
  - grounding: grounded EN keep, ungrounded EN drop, grounded DE keep, stopword-only body drop.
  - dedupe vs active entries and intra-list.
- `MemorySuggestionsTest.kt` (coordinator, `kotlinx-coroutines-test` if already available; else `runBlocking` with fake lambdas): toggle off → no infer; close → pending; open → delivered; finish while open → delivered; submit cancels; pause cancels; timeout → none; second close drops pending and starts new pass; infer null/throw → none.
- Run focused tests during the loop; at end run full `:app:testDebugUnitTest`, `:app:lintDebug`, `:app:assembleDebug`; report pass/fail counts.
- No device/emulator runs, no visual verification (user does UI/device QA).

## Scope Guardrails / Boundaries
- **Always**: tests first; reuse `saveCard`/`MemoryCard.Save`/existing save+sync path; keep everything RAM-only; EN + DE strings in existing memory sections of the single `strings.xml` per locale.
- **Ask first (stop and report)**: any DB/Room schema change or migration; new dependency; changing existing `/remember`, recall-block, sync, or slash/popup behavior; changing engine lifecycle/backends.
- **Never**: persist/log transcripts, suggestions, or raw model output; send assistant replies or source/Health MCP data into the suggestion prompt; auto-save without user Save; touch signing, versionCode/versionName, release builds, emulators/devices; commit or push; edit `tasks.md`/`AGENTS.md`.
- Don't break: Back close/clear, HOME minimize retention, Space-to-open, chip/source reset on clear, context rolling, memory-aware replies.

## Open Questions & Risks
- Small models (esp. Qwen2.5) may produce poor/no JSON → silent no-ops; quality is unverified until device QA.
- Health-turn inclusion means health statements can become synced memories once the user taps Save (user decision; card is editable/cancelable).
- Pass may be cancelled often if the user leaves the launcher right after Back (ON_PAUSE) — accepted.
- Engine mutex contention: ensure cancellation releases promptly; real-device latency unverified.
- Existing known issue: Back sometimes retains transcript on device (`tasks.md:366`) — may affect trigger reliability; not in scope to fix.

## Out of Scope (Deferred)
- Per-reply or on-demand `/suggest` — V1 chose close-time only.
- Persisting suggestions across process death — privacy promise.
- Carry-over of ignored suggestions.
- Ask Grace share target, morning briefing, memory-aware `@ # +`, Notes/To-dos access — separate specs.

## Implementation Task List
- [ ] Read listed files; confirm `ChatTurn` request text for source-command and memory turns.
- [ ] RED/GREEN: eligibility + prompt builder (`MemorySuggest.kt`).
- [ ] RED/GREEN: strict array parser (adapt `parseFlatStringJson`), field validation.
- [ ] RED/GREEN: grounding check + dedupe + cap 3; card build via `saveCard`.
- [ ] RED/GREEN: coordinator (close/open/submit/pause/timeout/second-close).
- [ ] Preference `suggest_on_close` + Advanced → Memory switch + EN/DE strings.
- [ ] Wire into `AssistantController` (snapshot before clear, open delivery, submit/pause cancel) and notice rendering in `AssistantUi`.
- [ ] Update `docs/assistant-features.md` (≤3 lines).
- [ ] Run full JVM suite, lint, assembleDebug; report RED→GREEN evidence and results.

## Follow-up 1 (approved 2026-11-21)
1. **Cancel only on model-using submits.** Change: a running suggestion pass is cancelled only by submits that will run inference (ordinary chat, Web/Wikipedia/Health, source-N, `/remember`/Save chip since it may call the model for subject). App-only memory commands (`/recall`, `/forget`, `/purge`, `/history` and their chips/aliases, card actions) must NOT cancel it. TDD: RED test first in `MemorySuggestionsTest`/a new pure helper, then GREEN.
2. **Close the "no pass" gap with a test.** Prove HOME minimize, model switch, assistant disable and controller `close()` never start a pass. Prefer extracting the minimal pure decision (e.g. a small function/enum mapping close reasons → start pass?) used by `AssistantController`, and test it; don't build an Android controller harness. If that's impossible without large refactor, stop and report.
3. **Install debug build on emulator-5590 for user QA** (user-authorized). `ANDROID_USER_HOME=/Users/susuresh/.android`, `bash ./gradlew :app:assembleDebug`; verify APK cert SHA-256 = `f1849f419e633e9f078b53a0095d6e963683da46fe439b25e705e9b267665ce2` and the installed package cert matches before install; `adb -s emulator-5590 install -r <apk>` only. Never uninstall, clear data, `connectedDebugAndroidTest`, touch other emulators, or change models. If 5590 isn't running, start AVD `grace-model-matrix-api36` with a visible window (no wipe); if it can't start, stop and report. After install: confirm versionName/versionCode and APK SHA-256 matches installed base.apk; launch HOME once and check logcat for crash markers (FATAL/AndroidRuntime) for the app only. No UI automation/visual QA.
4. **Update `tasks.md`**: add a concise dated entry (implemented vs verified: JVM counts, lint/build, 5590 install SHA, device QA pending, known risks: small-model JSON quality, Health statements may become synced memories after Save, compile-RED only for initial TDD). Update `docs/assistant-features.md` only if behavior text changed.
5. Run focused tests, then full `:app:testDebugUnitTest`, `:app:lintDebug`. Report RED→GREEN, counts, install evidence. No commit/push.

## Follow-up 2 (approved 2026-11-21) — fixes from device diagnosis
Evidence: `app/build/reports/memory/suggest-diagnosis-20261121/summary.md` (+ `stages.jsonl`, use last 11 rows; raw outputs are in the ignored report folder — copy only the needed JSON shapes into test fixtures, not personal data beyond the test sentences).

1. **Null/absent date.** In the suggestion array parser, accept `"date": null` (JSON null) and a missing `date` on any item; treat null as absent. Keep rejecting other non-string values (numbers, booleans, nested objects/arrays) for that item. Do not change shared `/remember` subject parsing (`validateSubjectJson`/`parseFlatStringJson` object behavior for existing callers must stay identical — existing tests unchanged and green).
2. **Event date fallback.** For `type=event` with no valid date: scan the item body, then the eligible user texts, for explicit ISO dates `\b\d{4}-\d{2}-\d{2}\b` that are valid calendar dates; if exactly one distinct date is found across those, use it as occurredAt; zero or several → leave empty. Non-events never get a date.
3. **Per-item tolerance.** Valid JSON array required; malformed JSON / trailing content / non-array → no cards. Within a valid array, an invalid item (unknown key, non-string non-null value, bad type, oversize/blank fields) drops only that item; remaining items continue to grounding/dedupe/cap 3.
4. **One Back closes chat with IME open.** Today the first Back with the soft keyboard visible only hides the IME (consumed before `AssistantUi.kt` BackHandler ~:143). Make a single Back close chat (same `closeChat()` path → ChatEnd.BACK) even when the IME is showing. Only this case changes: all other Back/Escape/HOME behaviors (slash popup, Magic panels, settings, search, other editors outside chat) unchanged. Implement via a supported API (e.g. key-pre-IME interception on the chat composer's view / `OnBackInvokedDispatcher` priority / Compose equivalent); **no reflection, timing heuristics, or IME-visibility guessing that would also close chat when the user hides the keyboard by other means**. If no clean approach works on API 36 with predictive back, STOP and report options instead of shipping a hack. Hardware-keyboard (no IME) Back must keep closing chat in one press.
5. **TDD.** Behavioral RED first (assertions failing against current code), then GREEN:
   - JVM regression fixtures: exact device shapes — vegetarian/meetings 2-item array with `date:null` → 2 grounded cards; bicycle/spare-key 2-item `date:null` → cards; dentist event without date + body "2026-12-03" → occurredAt 2026-12-03; event with two different ISO dates → no date; mixed array (1 valid, 1 with numeric field, 1 unknown key) → 1 card; malformed/trailing → 0; non-event with date string → date ignored.
   - Existing MemoryParse/MemoryTurns tests stay green unchanged.
   - Back-with-IME: add the smallest automated check feasible (JVM for any pure decision; otherwise an androidTest run ONLY via filtered `adb shell am instrument` on 5590 — never `connectedDebugAndroidTest`), else document manual adb evidence.
6. **Verify.** Full `:app:testDebugUnitTest`, `:app:lintDebug`, `:app:assembleDebug`. Install on 5590 with the same rules as Follow-up 1 (cert `f1849f41…5ce2` check, `install -r`, SHA match, crash-marker check). Device rerun via adb + `uiautomator dump` (evidence into `app/build/reports/memory/suggest-fix-20261121/`, ignored; no raw model output in logcat/tracked files):
   - A1 vegetarian/meetings (None and Web) → ≥1 card; A2 dentist → event card with date 2026-12-03 visible; A3 German tea typed via UI (`adb shell input text` can't do Unicode — use an available supported method, e.g. clipboard/`cmd`-based injection, or document if impossible); single Back with IME open → chat closes and cards arrive on reopen; toggle OFF (restore ON after) → no cards.
   - Do NOT press Save (Health token syncs to real Supabase). Record pre/post `/recall`; leave prefs as found.
7. Update `tasks.md` dated entry (implemented vs verified, evidence path) and `docs/assistant-features.md` only if Back behavior text needs it. No commit/push.
