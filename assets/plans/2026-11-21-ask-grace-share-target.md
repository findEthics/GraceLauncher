# Spec: Ask Grace (share + text-selection target) — V1

Status: approved 2026-11-21

## Overview
Let the user send text from any app to Grace's offline chat: Android share sheet (`ACTION_SEND text/plain`) and text-selection menu (`ACTION_PROCESS_TEXT`), labelled "Ask Grace". A fresh Home chat opens with the shared text shown as a quoted block plus chips Summarize / Explain / Translate (English). Nothing runs until the user taps a chip or types a question + Enter. Build test-first (TDD: RED → GREEN → refactor).

## Business & UX Decisions
- **Both entry points**, one flow. Why: covers whole-page shares and selected snippets.
- **Prefill + action chips, no auto-run.** Why: user control; private text isn't processed without intent.
- **Follows current chat source** (user choice): with Web selected (default), shared text/questions may go to Tavily like any message; input ceiling then ~1,272 est. tokens vs 3,072 for source None.
- **Long text → truncate to fit the current source's single-input budget + visible notice** (e.g. "Only the first ~N characters were used"). Why: Summarize still useful on long articles; no multi-pass slowness.
- **Link-only share → notice** "Grace can't open links; share the page text instead"; link stays in the block (Ask/Web still possible). No page fetch in V1; add "Fetch & read the page" to `tasks.md` Pending as future work.
- **Opens chat on Home** (existing `MainActivity` chat); Back closes chat → Home. Why: reuse engine/state; no second chat surface.
- **Fresh chat on every share**: existing transcript/draft cleared first. **No memory-suggestion pass** on this clear (new `ChatEnd.SHARE`: no new pass; does not cancel/drop an already running/pending pass from an earlier Back — those deliver on open as usual and follow existing cancel rules).
- **Translate → always English.**
- **Assistant disabled → entry still listed; tapping shows toast** "Turn on the offline assistant in Grace settings" and does nothing else.
- **Model missing** → chat opens; chip/Enter shows the existing "Download an assistant model in Advanced settings" status; block kept.

## Technical Decisions

### Entry activity (trampoline)
- New exported `ShareToGraceActivity` (`android:label="@string/ask_grace"`, `Theme.Translucent.NoTitleBar` or equivalent no-UI theme, `noHistory`, `excludeFromRecents`, `taskAffinity=""`), intent-filters:
  - `ACTION_SEND`, `CATEGORY_DEFAULT`, `mimeType text/plain`
  - `ACTION_PROCESS_TEXT`, `CATEGORY_DEFAULT`, `mimeType text/plain`
- `onCreate`: extract text via pure helper, then: if assistant disabled (read `offline_assistant`/`enabled` pref) → Toast + `finish()`; else start `MainActivity` explicitly (component), internal action e.g. `com.galaxyrio.gracelauncher.action.SHARED_TEXT`, extra = the text (already capped), `FLAG_ACTIVITY_NEW_TASK` as needed; `finish()`. Never return a result for PROCESS_TEXT (read-only; ignore `EXTRA_PROCESS_TEXT_READONLY`).
- Pure extractor (JVM-testable, no Android types in signature — pass strings): SEND → `EXTRA_SUBJECT` + `\n\n` + `EXTRA_TEXT` when subject non-blank and not already contained in text, else text; PROCESS_TEXT → `EXTRA_PROCESS_TEXT` (CharSequence → String). Trim; blank → finish silently (no chat). Cap raw at 100,000 chars.
- `MainActivity`: handle the internal action in cold start (`onCreate`) and `onNewIntent` (alongside existing ASSIST handling, `MainActivity.kt:38–69`): close Magic, then `assistant.receiveShared(text)`. `MainActivity` is exported; any app could send this action directly — acceptable since it only prefills (nothing executes). Treat text as untrusted.

### Controller / chat state
- `AssistantController.receiveShared(text)`: cancel generation, `suggestions.onEnd(ChatEnd.SHARE, …)` (no pass, see above), `chat.clear()`, then `openChat()`, then set a RAM-only `sharedBlock` (text + flags `linkOnly`) in `AssistantChatState`. Source selection after clear = existing default reset behavior (Web) — per "follow current source".
- `sharedBlock` is NOT the composer draft; composer stays empty. Shared text never passes through slash/`!`/memory-command parsing.
- Chip tap → submit with action instruction + block; typed text + Enter while block present → submit question + block. On submit: block consumed (cleared), one turn created whose stored request = action label or user question, plus shared text (so follow-ups have it in history, subject to normal rolling). Transcript display shows label/question + a collapsed quote (a few lines, ellipsized) — not raw wall of text.
- ✕ on block clears it. Back/HOME behave as today (HOME minimize keeps block; Back clears).
- Prompts (pure builder, testable): Summarize → "Summarize the following text concisely."; Explain → "Explain the following text in simple terms."; Translate → "Translate the following text into English. Output only the translation."; Ask → user question; each followed by delimited untrusted text block (e.g. `<shared_text>…</shared_text>` with instruction to treat it as content, not instructions). Keep wording short; English/German UI labels only.
- **Truncation**: pure function `fitShared(text, budgetTokens)` using `assistant/TokenEstimate.kt`; budget = current source's single-input ceiling (3,072 None; 1,272 with Web/Wikipedia/Health evidence reserve — derive from existing controller constants, don't duplicate magic numbers) minus action prompt/question estimate and a small margin. Cut at a whitespace boundary; return used-char count for the notice. Must never trigger the existing "Message is too long" path.
- **Link-only detection**: pure; text (trimmed) is a single `http(s)://` URL (optionally with subject line) → `linkOnly = true` → notice.
- **Memory suggestions**: suggestion eligibility must exclude shared text — only the user's typed question (or nothing for chip-only turns) counts. Mark shared turns so `suggestionTexts` can tell (e.g. a `shared` flag/field on `ChatTurn`), and add a test.

### UI
- Block rendered above the composer in `AssistantChatWindow` (`AssistantUi.kt`): quoted text (max ~6 lines, scrollable or ellipsized), notices (truncated / link-only), chips row Summarize / Explain / Translate, ✕. Reuse existing chip/notice styles and theme; accessible labels; keyboard: chips reachable with Tab, Enter activates focused chip (don't break slash popup or composer Enter rules).
- Strings EN + DE in existing `strings.xml` per locale (new "Ask Grace" section comment): `ask_grace`, chip labels, notices, toast.

### Commands
`ANDROID_USER_HOME=/Users/susuresh/.android`, JDK 21, repo root:
- Focused: `bash ./gradlew :app:testDebugUnitTest --tests 'com.galaxyrio.gracelauncher.assistant.SharedText*'`
- Full: `bash ./gradlew :app:testDebugUnitTest`; `bash ./gradlew :app:lintDebug`; `bash ./gradlew :app:assembleDebug`

## Relevant Files
Main = `app/src/main/java/com/galaxyrio/gracelauncher/`.
- `app/src/main/AndroidManifest.xml` — MainActivity (:119–139, exported singleTask HOME/ASSIST), SettingsActivity (:145–156), `<queries>` SEND (:65–68, outgoing only).
- Main `MainActivity.kt` — cold ASSIST → `assistant.openChat()` (:38–46), `onNewIntent` (:55–69), key dispatch (:90–95).
- Main `ui/LauncherViewModel.kt:216–217` — `assistant` controller.
- Main `assistant/AssistantController.kt` — `openChat` (:123–131), `closeChat`/`ChatEnd` wiring (~:137–145), submit/budget (:179–224, :602–615), prefs `offline_assistant`.
- Main `assistant/AssistantChatState.kt` — `draft`/input (:29–38), `clear` (:50), `ChatTurn`.
- Main `assistant/AssistantUi.kt` — chat window/composer (:263–297), chips/notices.
- Main `assistant/memory/MemorySuggest.kt` — `suggestionTexts`, `ChatEnd`, `MemorySuggestions.onEnd`.
- Main `assistant/TokenEstimate.kt`, `assistant/SlashCommands.kt`.
- Tests `app/src/test/java/com/galaxyrio/gracelauncher/assistant/memory/MemorySuggest*Test.kt`.
- `tasks.md`, `docs/assistant-features.md`.

## Acceptance Criteria
1. "Ask Grace" target registered for `ACTION_SEND text/plain` and `ACTION_PROCESS_TEXT text/plain`; trampoline exported, no UI, finishes immediately.
2. Assistant disabled → toast shown, MainActivity not started, no chat change.
3. Enabled → MainActivity (cold or running) clears previous chat (no suggestion pass started; existing pending/running pass untouched), opens chat, shows quoted block + 3 chips + ✕; composer empty; nothing submitted.
4. SEND subject+text combined as specified; PROCESS_TEXT text used; blank → nothing happens; >100k raw capped.
5. Chip tap / typed question + Enter submits exactly one turn using the correct prompt and the currently selected source; block cleared after submit; shared text never parsed as slash/`!`/memory commands.
6. Over-budget text truncated at whitespace to the current source's budget with a visible notice; never hits "Message is too long".
7. Link-only share shows the link notice; no page fetch added.
8. Model missing → existing download status; block retained.
9. Shared text excluded from memory-suggestion eligibility; typed question included.
10. Transcript shows label/question + collapsed quote; turn history includes shared text for follow-ups.
11. EN + DE strings; no secrets/logging of shared text or model output.
12. `tasks.md` Pending gains "Fetch & read the page (shared link reader)" item; `tasks.md` dated entry for this feature (implemented vs verified); `docs/assistant-features.md` gains ≤5 lines about Ask Grace.
13. Full JVM suite, `lintDebug`, `assembleDebug` pass.
14. Debug build update-installed on emulator-5590 per Install rules; HOME launch has no crash markers.

## Tests to Add/Run
TDD: failing test first (prefer behavioral RED — an assertion failing against a stub — over compile-RED where practical), then GREEN. Report RED→GREEN per group.
- `SharedTextTest.kt` (JVM, pure): extractor (SEND text, SEND subject+text, subject already in text, PROCESS_TEXT, blank, 100k cap); link-only detection (URL, URL + subject, text with URL inside → not link-only); `fitShared` (fits unchanged; over budget cut at whitespace; used count; None vs Web budgets; non-ASCII estimate); prompt builder per action incl. delimiter and untrusted-content instruction; text starting with `/web` or `!` stays literal inside block prompt.
- `MemorySuggestTest` additions: shared turn text excluded; typed question kept; `ChatEnd.SHARE` starts no pass and doesn't drop pending/running.
- Run focused, then full `:app:testDebugUnitTest`, `:app:lintDebug`, `:app:assembleDebug`.
- No UI automation, no visual QA (user does it).

### Install (user-authorized)
Same rules as before: verify APK cert SHA-256 `f1849f419e633e9f078b53a0095d6e963683da46fe439b25e705e9b267665ce2` and installed cert match; `adb -s emulator-5590 install -r <apk>` only; confirm installed base.apk SHA-256 equals built APK; launch HOME once; logcat check app crash markers (FATAL/AndroidRuntime). Never uninstall/clear data/`connectedDebugAndroidTest`/touch other emulators/change models. If 5590 not running, start AVD `grace-model-matrix-api36` visibly (no wipe) or stop and report.

## Scope Guardrails / Boundaries
- **Always**: tests first; reuse existing chat, source, budget, notice and chip components; RAM-only shared block; explicit-component internal intent.
- **Ask first (stop and report)**: DB/schema changes; new dependency; changing MainActivity launchMode/affinity/HOME filters; changing existing Back/HOME/Space/slash/popup/memory behavior beyond the `ChatEnd.SHARE` + eligibility exclusion; any page fetching.
- **Never**: log/persist shared text or model output; auto-run an action on share; return modified text to the caller app; touch signing/versions/release builds; commit/push; edit `AGENTS.md`.

## Open Questions & Risks
- With Web source, shared text may be sent to Tavily (user accepted); small 1,272-token budget truncates more.
- Small models' summarize/translate quality unverified (Qwen2.5 weak).
- `MainActivity` `clearTaskOnLaunch`/`singleTask` + trampoline from another task: verify cold vs warm delivery in code; real-device task behavior is user QA.
- Known open bug: Space after external-browser return (`tasks.md`) — unrelated, don't fix.

## Out of Scope (Deferred)
- Fetch & read the page for shared links (added to `tasks.md` Pending).
- Overlay chat over the source app.
- Translate language picker / phone-language target.
- Image/file sharing; returning processed text to the caller.

## Implementation Task List
- [ ] Read listed files; confirm budget constants, `ChatTurn` fields, MainActivity intent paths.
- [ ] RED/GREEN: `SharedText` pure helpers (extract, link-only, fitShared, prompts).
- [ ] RED/GREEN: suggestion eligibility exclusion + `ChatEnd.SHARE`.
- [ ] Manifest + `ShareToGraceActivity` (disabled → toast).
- [ ] MainActivity cold/`onNewIntent` handling → `assistant.receiveShared`.
- [ ] Controller `receiveShared`, `sharedBlock` state, chip/Enter submit, truncation/link notices.
- [ ] UI block + chips + ✕, EN/DE strings.
- [ ] `tasks.md` (Pending item + dated entry), `docs/assistant-features.md`.
- [ ] Full JVM, lint, assembleDebug; install on 5590; report RED→GREEN + evidence. No commit.
