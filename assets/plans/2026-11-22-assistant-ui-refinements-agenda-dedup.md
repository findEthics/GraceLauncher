# Assistant UI refinements + Home agenda dedup

## Overview
Five small refinements, one debug build:
1. Offline-assistant keyboard shortcuts: Ctrl+O = open/close the + tools menu, Ctrl+I = remove all selected chips.
2. Slash-command suggestion list: capped at 5 rows, scrollable, highlighted row kept visible; composer never covered (on Titan `/history` was unreachable and the composer was squashed).
3. + tools menu (chip selector): slash-style highlight on focused/hovered row + 1dp Material border.
4. + button: ChatGPT-style thin rounded plus, tinted `colorScheme.primary`.
5. Home agenda / date popup: collapse duplicate calendar rows (same holiday from several calendars showed 3×).

Paths below are relative to `app/src/main/java/com/galaxyrio/gracelauncher/` unless they start with `app/`.

## Business & UX Decisions
- **Ctrl+I removes ALL chips** (source chip + memory chip) in one press — same effect as tapping each chip's ×. Draft text untouched. With no chips it is a consumed no-op. Reason: max two chips; "clear modes" is the useful action.
- **Ctrl+O behaves exactly like pressing +** (opens the tools menu); if the menu is already open, Ctrl+O closes it.
- **Case-insensitive**: matched by physical key (O / I), Shift/CapsLock irrelevant. Alt or Meta held → not a shortcut (pass through). Key repeats consumed, no repeated action. Both DOWN and UP of a handled shortcut consumed.
- **Scope = whole chat overlay**: works with composer focused, while the + menu popup has focus, and when the chat is open but composer unfocused (activity fallback). Not active when chat overlay is closed (Home keyboard routing unchanged).
- **No busy gating**: + button and chips are currently not gated while busy, so shortcuts aren't either (consistency).
- Shortcuts documented in Advanced help (English `assistant_chat_hint`; no locale overrides that string, so all fall back to English).
- **Slash list**: max 5 visible rows, scrolls by touch; Up/Down/Tab/Shift+Tab keep the highlighted row scrolled into view; composer always fully visible below it. All other slash behavior (filtering, order, Enter/IME/Escape semantics, colors) unchanged.
- **Chip menu highlight**: the keyboard-focused / hovered / pressed row gets `colorScheme.secondaryContainer` (same as highlighted slash row). Checked state still shown only by the checkbox. Menu container `surfaceContainer` (the non-highlighted slash color; M3 default). Border 1.dp `colorScheme.outlineVariant`, following existing 28.dp shape. Placement, shape, items, order, test tags unchanged.
- **+ icon**: ChatGPT-like thin plus with round line caps, ~24dp, tinted `MaterialTheme.colorScheme.primary` (same accent as slash command names). Theme colors are dynamic/seed-based, never hard-code.
- **Agenda duplicates**: two rows are duplicates when `title.trim()` (case-insensitive, `Locale.ROOT`), `startsAt`, `endsAt` and `isAllDay` are all equal, regardless of calendar/event id. Keep the first row in existing sort order. Accepted trade-off: two genuinely separate same-named same-time events collapse. Applies in the loader so both Home lines and the 14-date popup benefit. Recurring occurrences (same id, different start) are kept.

## Technical Decisions

### 1. Shortcuts
- One pure decision function (JVM-testable), e.g. in a new small file `assistant/ChatShortcuts.kt` or inside `AssistantChatState.kt`:
  ```kotlin
  internal enum class ChatShortcut { TOOLS, CLEAR_CHIPS }
  internal fun chatShortcut(keyCode: Int, ctrl: Boolean, alt: Boolean, meta: Boolean): ChatShortcut? =
      if (!ctrl || alt || meta) null else when (keyCode) {
          KeyEvent.KEYCODE_O -> ChatShortcut.TOOLS
          KeyEvent.KEYCODE_I -> ChatShortcut.CLEAR_CHIPS
          else -> null
      }
  ```
  Use keyCode, never `unicodeChar` (Ctrl zeroes/changes it; keyCode is case-independent). For the Compose path map `event.key.nativeKeyCode` / `event.nativeKeyEvent.keyCode` with `event.isCtrlPressed/isAltPressed/isMetaPressed`.
- Hoist `toolsExpanded` (currently `remember` in `AssistantUi.kt` ~line 170) into `AssistantChatState` as RAM-only `var toolsMenuOpen by mutableStateOf(false)` so the activity fallback can toggle it. Reset it wherever chat state is cleared (`clear()`).
- Add to `AssistantChatState`:
  ```kotlin
  fun applyShortcut(s: ChatShortcut) = when (s) {
      ChatShortcut.TOOLS -> toolsMenuOpen = !toolsMenuOpen
      ChatShortcut.CLEAR_CHIPS -> { source = ChatSource.NONE; memoryChip = null; toolsMenuOpen = false }
  }
  ```
- Call sites (all share the function; real app: activity consumes first so no double-handling):
  1. `AssistantController.hardwareKey` (`AssistantController.kt` ~185–211, called from `MainActivity.dispatchKeyEvent`): when `chat.visible`, compute shortcut; on ACTION_DOWN with repeatCount==0 apply; consume DOWN (incl. repeats) and UP for O/I with Ctrl. Place BEFORE the existing `!event.isCtrlPressed` early-typing branch. Track the consumed keyCode (like existing `shortcutKey`) so the UP is swallowed.
  2. Composer `onPreviewKeyEvent` (`AssistantUi.kt` ~305–331): same check first (covers compose-rule tests that don't go through MainActivity).
  3. `DropdownMenu` content: `Modifier.onPreviewKeyEvent` on the menu modifier (the menu is a separate Popup window, so activity `dispatchKeyEvent` does NOT see its keys).
- After a shortcut closes the menu, return focus to the composer (reuse the composer's existing FocusRequester if present; if none exists, add one only if focus is demonstrably lost).
- Removing a chip via Ctrl+I must use the same state mutations as the chip × (`chat.source = NONE`, `chat.memoryChip = null`) — no new side effects.

### 2. Slash list
- Replace the plain `Column` (`AssistantUi.kt` ~276–294) with a `LazyColumn` (own `rememberLazyListState()`, NOT the transcript's `scroll` at ~156) and `Modifier.heightIn(max = SlashListMaxHeight)`.
  ```kotlin
  // 5 rows: 48.dp min row height, 4.dp spacing, 4.dp vertical padding each side.
  private val SlashListMaxHeight = 5 * 48.dp + 4 * 4.dp + 8.dp // 264.dp
  ```
  Keep `verticalArrangement = Arrangement.spacedBy(4.dp)`, the 4.dp vertical padding, row surfaces/colors/test tags unchanged.
- Keep highlighted row visible:
  ```kotlin
  LaunchedEffect(slashSelected, slashRows.size) {
      val visible = slashListState.layoutInfo.visibleItemsInfo
      val fully = visible.filter { it.offset >= 0 && it.offset + it.size <= slashListState.layoutInfo.viewportEndOffset }
      if (fully.none { it.index == slashSelected }) {
          if (fully.isNotEmpty() && slashSelected > fully.last().index) {
              slashListState.scrollToItem(slashSelected, -(slashListState.layoutInfo.viewportSize.height - (visible.lastOrNull()?.size ?: 0)))
          } else slashListState.scrollToItem(slashSelected)
      }
  }
  ```
  (Implementer may simplify, e.g. `bringIntoViewRequester` per row in a scrollable Column — any approach is fine as long as the highlighted row ends fully visible and list stays ≤ 264.dp.) Reset scroll to top when the row list changes (new filter).
- Composer must stay laid out below the list with its full height (the list is capped, so the existing column order suffices; verify the composer isn't given a weight that lets it shrink).

### 3. Chip menu
- `DropdownMenu(... containerColor = MaterialTheme.colorScheme.surfaceContainer, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant))`. If the project's material3 version lacks `containerColor`/`border` params, use `Modifier.border(1.dp, outlineVariant, RoundedCornerShape(28.dp))` on the menu modifier instead (check the BOM/material3 version first).
- For each `DropdownMenuItem`: own `MutableInteractionSource`; `val hi = focused || hovered || pressed` via `collectIsFocusedAsState()` etc.; pass `interactionSource`, and `Modifier.background(if (hi) colorScheme.secondaryContainer else Color.Transparent, RoundedCornerShape(20.dp))` (20.dp = slash row shape). Factor into one small local helper used by both source and memory rows. Keep checkboxes, semantics, test tags, onClick logic (now writing `chat.toolsMenuOpen = false`).

### 4. + icon
- New `app/src/main/res/drawable/ic_assistant_add.xml`: 24dp vector, two strokes (horizontal + vertical, e.g. M12,5 V19 / M5,12 H19), `strokeWidth="2"`, `strokeLineCap="round"`, `fillColor` none, `strokeColor="#FFFFFFFF"` (tinted at use).
- In `AssistantUi.kt` ~335–341 replace `Text("+")` with `Icon(painterResource(R.drawable.ic_assistant_add), contentDescription = <existing description/semantics if any, else reuse existing tools string>, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))`. Keep the IconButton, its onClick (`chat.toolsMenuOpen = true`), test tag and accessibility label unchanged. No material-icons dependency.

### 5. Agenda dedup
- `data/ScheduleEvent.kt`: add
  ```kotlin
  fun distinctScheduleEvents(events: List<ScheduleEvent>): List<ScheduleEvent> =
      events.distinctBy { listOf(it.title.trim().lowercase(Locale.ROOT), it.startsAt, it.endsAt, it.isAllDay) }
  ```
  (Adjust to actual field types; `title` may be nullable — treat null as "".)
- `data/CalendarRepository.kt`: apply after building the list (~40–54), before returning. Nothing else changes (query, window, all-day UTC→local, keys in `HomeScreen.kt:493–495`).

## Relevant Files
- `assistant/AssistantUi.kt` — composer (~261–361): chips FlowRow, slash Column, OutlinedTextField + `onPreviewKeyEvent`, + IconButton, DropdownMenu; `toolsExpanded` (~170), `enter`/`onEnter` registration (~178); Advanced help block `AssistantSettings` (~733, ~777).
- `assistant/AssistantChatState.kt` — `source`, `memoryChip`, `onEnter`, `clear()`.
- `assistant/AssistantController.kt` — `hardwareKey` (~185–211).
- `MainActivity.kt` (~102–108) — `dispatchKeyEvent` order (magic → assistant → homeAppNavigation). Do not reorder.
- `assistant/SlashCommands.kt` — commands list (unchanged).
- `app/src/main/res/values/strings.xml` — `assistant_chat_hint` (~528).
- `data/ScheduleEvent.kt`, `data/CalendarRepository.kt`.
- Tests: `app/src/test/java/com/galaxyrio/gracelauncher/ScheduleTimingTest.kt`, `app/src/test/.../assistant/SlashCommandsTest.kt`, `app/src/androidTest/.../assistant/AssistantUiTest.kt`.
- `tasks.md` — record implemented vs verified.

## Acceptance Criteria
1. With chat open, Ctrl+O and Ctrl+Shift+O (and CapsLock) open the + menu; pressed again close it. Works with composer focused, menu focused, and composer unfocused.
2. Ctrl+I / Ctrl+Shift+I removes both source and memory chips, closes menu if open, leaves draft unchanged; no-op without chips. Alt/Meta+O/I do nothing special. Holding the key triggers once.
3. With chat closed, Ctrl+O/I don't open chat or menus; idle-Home routing (Space, `!`, `@#+?`) unchanged.
4. Typing `/` shows at most 5 rows at once; list scrolls; navigating Down to the last row (`/history`) brings it fully into view; composer remains fully visible and usable at all times. Filtering/Enter/IME/Escape/Tab semantics unchanged (existing slash tests still pass).
5. Chip menu: focused/hovered row background = `secondaryContainer`; container `surfaceContainer`; 1.dp `outlineVariant` border; shape/placement/items/tags unchanged.
6. + button is a vector thin rounded plus tinted `colorScheme.primary`; no new dependency; tag/a11y label unchanged.
7. Advanced help English text mentions Ctrl+O (opens + menu) and Ctrl+I (removes selected chips).
8. Agenda: rows identical by trimmed case-insensitive title + start + end + allDay appear once on Home and in the date popup; recurring occurrences with different starts and same-title-different-time events remain.
9. JVM tests, lintDebug, assembleDebug, assembleDebugAndroidTest pass; new/affected AssistantUiTest cases pass on emulator-5590.

## Tests to Add/Run
- JVM (`app/src/test`):
  - `ScheduleTimingTest` (or new `ScheduleDedupTest`): three identical all-day rows with different ids → 1; title differing only by case/whitespace → 1; same title different start → 2; recurring same id different starts → kept; order preserved (first kept). Existing `recurringOccurrencesWithTheSameProviderIdAreNotDeduplicated` must still pass.
  - New `ChatShortcutsTest`: Ctrl+O → TOOLS, Ctrl+I → CLEAR_CHIPS, with shift still matches, no ctrl → null, ctrl+alt / ctrl+meta → null, other keys → null. Plus `applyShortcut` state test if `AssistantChatState` is JVM-constructible (TOOLS toggles; CLEAR_CHIPS clears source+memoryChip+menu, keeps draft).
- androidTest `AssistantUiTest` (add): 
  - `ctrlOTogglesToolsMenuAndCtrlIClearsChips` (send via `performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.O) } }`, also with Shift; select Web + a memory chip, Ctrl+I → both gone, draft intact).
  - `slashListIsCappedAndScrollsToLastRow` (type `/`, press Down until last, assert `/history` row displayed and composer displayed).
- Run:
  - `bash ./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest` with `ANDROID_USER_HOME=/Users/susuresh/.android` and JDK 21.
  - On **emulator-5590** only: verify built debug + androidTest cert is `f1849f41…`, then `adb -s emulator-5590 install -r <debug apk>` and `adb -s emulator-5590 install -t -r <androidTest apk>`; run filtered `adb -s emulator-5590 shell am instrument -w -e class com.galaxyrio.gracelauncher.assistant.AssistantUiTest ...` (whole class is fine). Never `connectedDebugAndroidTest`. Known pre-existing: 3 AssistantUiTest cases also fail on clean HEAD (see `tasks.md`) — report them separately, don't fix. If 5590 isn't running, start AVD `grace-model-matrix-api36` with a visible window (no wipe); if that fails, report INCOMPLETE.
- Report pass/fail counts.

## Scope Guardrails
- No version bump, no release/signed build, no commit/push, no other devices (5558, Titan, 5580/5582 untouched). Don't change signing config or keys; on cert mismatch stop and report.
- Don't change slash command list/order/semantics, chip semantics (exclusive source, one memory chip), menu item order/tags, chip FlowRow, transcript, inference, sources, memory, Notes, Health.
- Don't change `MainActivity.dispatchKeyEvent` order or Magic/Home keyboard routing; Ctrl shortcuts only when `chat.visible`.
- Don't change calendar query, 24h window, all-day UTC→local logic, date popup span, or Room/DB.
- No material-icons dependency; no hard-coded colors.
- Only the English `assistant_chat_hint` text changes among strings (plus any new contentDescription string only if none exists — prefer reusing).

## Open Questions & Risks
- Root cause of the 3× agenda rows on Titan is inferred (multiple holiday calendars), not confirmed on-device; dedup covers it either way. Same-named same-time distinct events will collapse (accepted).
- DropdownMenu is a separate popup window: keys there bypass activity dispatch — hence the menu-level `onPreviewKeyEvent`. Focus return after closing via shortcut may need a FocusRequester.
- Material3 version may lack `DropdownMenu(border/containerColor)` → modifier fallback.
- Visual QA (icon weight, highlight, border, scroll feel) is the user's job on device.

## Implementation Task List
- [ ] Add `distinctScheduleEvents` in `data/ScheduleEvent.kt`, apply in `CalendarRepository`; JVM tests.
- [ ] Add `ChatShortcut` + `chatShortcut()`; hoist `toolsExpanded` → `AssistantChatState.toolsMenuOpen` (+ reset in `clear()`), add `applyShortcut`; JVM tests.
- [ ] Wire shortcuts: `AssistantController.hardwareKey` (chat visible, consume down/repeat/up), composer `onPreviewKeyEvent`, DropdownMenu `onPreviewKeyEvent`; refocus composer after menu closes via shortcut.
- [ ] Slash list → capped (264.dp) LazyColumn with own state; keep highlighted row visible; reset on filter change.
- [ ] Chip menu: container + 1.dp outlineVariant border; focused/hovered row secondaryContainer highlight (20.dp shape).
- [ ] + icon: `res/drawable/ic_assistant_add.xml`, `Icon(..., tint = primary)`.
- [ ] Update English `assistant_chat_hint` with Ctrl+O/Ctrl+I sentence.
- [ ] AssistantUiTest: two new cases.
- [ ] Run JVM, lint, debug + androidTest builds; install -r on 5590 and run AssistantUiTest; report.
- [ ] Update `tasks.md` (implemented vs verified, test counts, 5590 install hash).

---

# Follow-up 1 (approved 2026-11-22): bolder +, local commits, signed release 1.2.16/24 on 5558

Parts 1–5 above are implemented (uncommitted) and reviewed. This follow-up only does the items below; the guardrails above still apply except where this section explicitly overrides them (version bump, release build, commits, 5558 install are now in scope).

## Decisions
- **Bold +**: `app/src/main/res/drawable/ic_assistant_add.xml` `android:strokeWidth="2"` → `"3"`. Nothing else changes (24dp, round caps, primary tint, path).
- **Version**: bump `versionName` 1.2.15 → **1.2.16**, `versionCode` 23 → **24** (app `build.gradle.kts`).
- **Commits (local only, never push; no tool attribution; repo git profile already set)**:
  - **Commit 1 (app)**: all `app/` changes — source, res, JVM + androidTest tests, new files (`ChatShortcuts.kt`, `ChatShortcutsTest.kt`, `ic_assistant_add.xml`), the stroke tweak and version bump. Message e.g. `Assistant shortcuts, capped slash list, menu/+ styling, agenda dedup (1.2.16)`.
  - **Commit 2 (docs)**, after release + smoke: `tasks.md`, `AGENTS.md` (prepend a concise "Current state (2026-11-22, signed release 1.2.16/24)" bullet in the existing style: source commit, APK size/SHA-256/cert, checks, 5558 status, open items), `assets/plans/2026-11-22-assistant-ui-refinements-agenda-dedup.md`, `assets/plans/2026-11-22-wikipedia-smoke-diagnosis.md`.
  - **Never stage/commit** `handoffs/handoff-20261122-000419-assistant-memory-share.md` (leave it modified). Don't commit anything under `app/build/`, `.env`, signing files.
- **Release**: build from Commit 1 with a clean `app/` tree (`git status -- app` empty). Follow the same procedure as the 1.2.15 release (reference: `assets/plans/2026-11-22-release-1.2.15.md` and `app/build/reports/release-1.2.15/summary.md`, plus AGENTS.md "Task tracking and release signing"): JDK 21 `bash ./gradlew :app:assembleRelease` (R8), 16KB `zipalign -P 16`, sign with `~/.local/share/grace-launcher/signing/grace-launcher-current.p12` using `--ks-pass file:...grace-launcher-current.password` and NO `--key-pass`, then verify: apksigner v2/v3 (`--min-sdk-version 24`), cert SHA-256 `7c928de3824f4c6d91056d5e5615c5cb5414fece82643c0930c0ca600f583a0b`, `zipalign -c -P 16`, badging (package, 1.2.16/24, not debuggable), DEX keeps (LiteRT JNI callbacks/`onMessage`, `MobileActionTools`, `WebSearchTools.search_web`, `WikipediaTools` methods), SHA-256. Artifacts + logs + `summary.md` in `app/build/reports/release-1.2.16/` (APK name `GraceLauncher-1.2.16-signed.apk`). Never log passwords/`.env`. On cert mismatch: stop, report.
- **Install**: emulator-5558 only, `adb -s emulator-5558 install -r` (never uninstall/clear; keeps data, model, Health token). Confirm installed base.apk SHA-256 matches. If 5558 isn't running, start AVD `Notes_Automation_Phone_API36` with a visible window (no wipe); if impossible, report INCOMPLETE.
- **Smoke on 5558 (functional, no visual judgement)**: Home loads; agenda area renders (no crash); Space opens chat; Ctrl+O opens + menu and Ctrl+O again closes it; with Shift (capital O) same; select Web via menu, Ctrl+Shift+I removes chip; type `/` and Down to `/history` → row present/selected and composer still present (UI dump); one plain chat reply completes; Back closes chat; logcat has 0 FATAL/ANR/SIGABRT markers for the package since install. Use `adb shell input keycombination` (API 33+) or `sendevent`-equivalent for Ctrl combos; record method. If a key combo can't be injected, record it as unverified rather than failing the release.
- **No Notes APK rebuild**; Notes app untouched. Titan, 5590, 5580/5582/others untouched.

## Acceptance Criteria (follow-up)
1. `ic_assistant_add.xml` strokeWidth = 3; nothing else in the icon changed.
2. JVM tests + lintDebug + assembleDebug pass after the tweak (rerun these only; no 5590 instrumentation rerun required).
3. Commit 1 contains only `app/` changes listed above; `git status -- app` clean afterwards; not pushed.
4. Signed `GraceLauncher-1.2.16-signed.apk` exists with all verification logs PASS and cert `7c928de3…`, built from Commit 1.
5. 5558 runs 1.2.16/24 (installed hash matches), smoke results recorded pass/fail/unverified per step.
6. Commit 2 contains tasks.md, AGENTS.md, both plan files; the handoff file remains uncommitted/modified.

## Task List (follow-up)
- [ ] strokeWidth 2 → 3.
- [ ] Bump version to 1.2.16/24.
- [ ] Run `:app:testDebugUnitTest :app:lintDebug :app:assembleDebug` (JDK 21, `ANDROID_USER_HOME=/Users/susuresh/.android`).
- [ ] Commit 1 (app only).
- [ ] assembleRelease → zipalign → sign → verify; write `release-1.2.16/summary.md`.
- [ ] Install -r on 5558; hash check; smoke; logcat crash scan.
- [ ] Update tasks.md + AGENTS.md; Commit 2 (docs + plans, not handoff).
- [ ] Report commits (hashes), APK size/SHA-256, check results, smoke results.
