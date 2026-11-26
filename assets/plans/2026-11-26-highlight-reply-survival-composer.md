# Unified highlight, Web-reply survival, Lumen-style composer

## Overview
Three independent Grace Launcher improvements:
1. **Unified selection highlight**: one shared highlight style (the one the `@`/`#`/`+` magic panels and the assistant `/` popup already use) applied to app search results, Home Tab/arrow focus rows, drawer rows and the assistant `+` menu rows.
2. **Assistant replies survive screen-off/HOME**: Web (news) summaries currently die because Activity `ON_PAUSE` cancels the reply. Only Back and Stop should cancel.
3. **Assistant composer restyled like the Lumen gallery app**: a filled pill text field in a bottom strip with tighter margins.

Paths below are relative to `app/src/main/java/com/galaxyrio/gracelauncher/` unless they start with `app/`.

## Business & UX Decisions

### 1. Highlight
- **Canonical highlight** = today's magic/slash row: `MaterialTheme.colorScheme.secondaryContainer` background, `RoundedCornerShape(20.dp)`. This style becomes the launcher-wide standard.
- **Applies to:** app search results, Home favourite/folder rows focused by Tab/arrows, drawer rows (details-selected highlight that uses the same row code), and the assistant `+` source/memory menu rows. Magic panels and the `/` popup keep their look but use the shared helper.
- **Not applied to:** settings screens (selection there is shown by switches, radios and segments), folder/shortcut popup rows, agenda rows (the user declined these).
- **Unselected rows on Home and in app search stay transparent** over the wallpaper. Only the highlighted row gets the opaque container. Magic panels and the `/` popup keep their `surfaceContainer` cards for unselected rows. Reason: Home's minimal look over the wallpaper must not change.
- **Corner radius 20dp** for the highlighted row, replacing `LauncherLayout.RowShape` (18dp) where the highlight is drawn. The existing 100ms colour fade (`animateColorAsState(tween(100))`) on Home rows is kept.
- **Text colour on a highlighted row = `onSecondaryContainer`** (labels, notification lines, any text or tinted monochrome glyph in the row). Reason: Home text uses the wallpaper-derived `appearance.text` (often white), which can be unreadable on an opaque container. App icon bitmaps are never tinted. Unhighlighted rows keep `appearance.text`.
- **App search, which row is highlighted:** if a result row has keyboard focus, highlight that row. Otherwise highlight the first result, which is the Enter/IME-action target. The old first-result marker (bold `FontWeight.Bold` + 5dp circular dot) is **removed** and the highlight replaces it. **No arrow-key selection model is added** (Enter still opens `results.firstOrNull()`). Keep `semantics { selected = ... }` true on the highlighted row.

### 2. Reply survival
- Facts: no inference timeout exists. `assistant/AssistantUi.kt:65–70` calls `assistant.pause()` on `Lifecycle.Event.ON_PAUSE`, and `AssistantController.pause()` (`assistant/AssistantController.kt:197`) calls `cancel()`. Screen timeout pauses the Activity, and so does HOME (onNewIntent pauses the Activity first), so both kill the reply. A Web turn takes 2–4 full local inference passes, so it is long enough to hit the screen timeout.
- **Decision:** only **Back** (close chat) and **Stop** cancel a reply from user navigation. The existing programmatic cancels stay as they are: disable, model switch or delete, incoming Ask Grace share, and controller/ViewModel close.
- **Keep the screen on while a reply is busy** (`keepScreenOn`), so screen timeout cannot interrupt it.
- **Partial wakelock held for the duration of a reply job, capped at 5 minutes**, so a manual power-off doesn't stall the CPU mid-reply. Adds the normal `WAKE_LOCK` permission.
- **No UX change to progress**: the "..." placeholder and fully buffered Web output stay as-is (the user declined stage status text and streaming).
- After HOME, or after leaving for another app, the reply keeps running in `viewModelScope`. Reopening chat shows the finished (or still running) reply. Process death still loses it (accepted).

### 3. Composer
- The composer is already a Material3 `OutlinedTextField` (`assistant/AssistantUi.kt:334–424`) with 28dp corners in a 12dp-padded column. No line is drawn by hand. The user wants it to look like the Lumen gallery bottom search bar.
- Lumen reference (`/Users/susuresh/genie/lumen/lumen-gallery/app/src/main/java/app/lumen/MainActivity.kt:497–509`):
  ```kotlin
  Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
      Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
          .padding(horizontal = 16.dp, vertical = 8.dp)) {
          TextField(..., shape = CircleShape,
              colors = TextFieldDefaults.colors(focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent), ...)
      }
  }
  ```
- **Decision: mirror Lumen, including the bottom strip.** The composer uses an M3 `TextField` (filled) with transparent focused, unfocused and disabled indicators and the default container (`surfaceContainerHighest`, so no `containerColor` override). It sits in a full-width `Surface(color = surfaceContainer)` strip whose background extends behind the navigation bar. The field itself is padded by the bottom/horizontal `safeDrawing` insets (which include the IME), plus `16.dp` horizontal and `8.dp` vertical padding.
- **Shape stays `RoundedCornerShape(28.dp)`**, not `CircleShape`: at one line (56dp) it looks the same as CircleShape, and it stays sane when the field grows to 5 lines.
- **Keep:** multiline (`maxLines = 5`), Shift+Enter newline, Enter/IME Send, `+` tools button as the leading icon (with its DropdownMenu), Stop as the trailing icon while busy, **no placeholder** (the composer stays visually unlabelled, with an accessible content description of "Message"), all keyboard/Back/slash handling, and `colorScheme.primary` tint on `+`.

### Deliverable
Code, JVM tests, lint, debug build and androidTest build only. **No** version bump, signed release, device or emulator install, `tasks.md` release entry, or commit.

## Technical Decisions

### 1. Shared highlight helper
Create one small file, e.g. `ui/components/SelectionHighlight.kt`:
```kotlin
object SelectionHighlight {
    val Shape = RoundedCornerShape(20.dp)
}

@Composable
fun selectionHighlightColor(): Color = MaterialTheme.colorScheme.secondaryContainer

@Composable
fun onSelectionHighlightColor(): Color = MaterialTheme.colorScheme.onSecondaryContainer
```
(The exact API is the implementer's call. Keep it minimal: a shape, a colour and an on-colour, plus optionally a `Modifier.selectionHighlight(active: Boolean, animate: Boolean = false)` if that removes duplication. Don't build a framework.)

Call sites:
- `magic/MagicCommandWindow.kt:458–465`: the selected row colour and shape come from the helper. Unselected `surfaceContainer` stays as it is.
- `assistant/AssistantUi.kt:317–324` (`/` popup): same.
- `assistant/AssistantUi.kt:154–159` (`highlightWhenActive`, `+` menu rows): use the helper colour and shape. Keep the focused/hovered/pressed trigger.
- `ui/components/LauncherComponents.kt:262–275, 317–320` (Home favourites/folder rows, also used by the drawer `ui/drawer/AppDrawerScreen.kt:157–173`): change `primaryContainer.copy(alpha = 0.12f)` to the helper colour, keep `animateColorAsState(tween(100))`, clip and background with the helper shape, and switch the row text colour to `onSecondaryContainer` while highlighted (animate it too if trivial). Keep the existing ripple. Check whether `LauncherLayout.RowShape` (`ui/components/LauncherLayout.kt:28`) is used elsewhere. Change only the highlight drawing, not unrelated uses of RowShape.
- `ui/search/AppSearchScreen.kt:161–168, 195–208` (`SearchResultRow`): remove the bold and the dot. Track focus per row (`onFocusChanged` or a `MutableInteractionSource` with `collectIsFocusedAsState`) and hoist "any row focused" so the first row only highlights when no row is focused. A highlighted row gets the helper background, the helper shape and `onSecondaryContainer` text. `semantics { selected = highlighted }`.

### 2. Reply survival
- `AssistantController.pause()`: remove the `cancel()` call. Keep `shortcutKey = null` and any other non-cancel side effects. The download behaviour is unchanged (downloads already were not cancelled). Grep every caller of `pause()` and confirm none relied on it cancelling. If a caller (for example Settings' separate controller) needs cancel-on-dispose, it already uses `close()`.
- **Busy state for keepScreenOn:** in the launcher-level chat UI (where the ON_PAUSE observer lives, `assistant/AssistantUi.kt` ~65 / `ui/LauncherScreen.kt:528`), read the controller's existing observable busy/reply-in-progress state and set `LocalView.current.keepScreenOn = busy` inside a `DisposableEffect(busy)`, resetting it to false on dispose. Use the existing busy state. Don't add a new one unless none exists.
- **Wakelock:** in `AssistantController`, around the reply job launched at `assistant/AssistantController.kt:269` (`job = scope.launch { ... }`):
  ```kotlin
  private val wakeLock by lazy {
      (app.getSystemService(Context.POWER_SERVICE) as PowerManager)
          .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "GraceLauncher:assistantReply")
          .apply { setReferenceCounted(false) }
  }
  // in the job:
  wakeLock.acquire(5 * 60_000L) // shortcut: 5 min cap; a longer reply continues without CPU guarantee
  try { ...existing body... } finally { if (wakeLock.isHeld) wakeLock.release() }
  ```
  Release must happen on every exit path (success, failure, cancellation). Not reference-counted, so a new reply replacing an old one can't leak. Also release in `close()` as a safety net. Add `<uses-permission android:name="android.permission.WAKE_LOCK" />` to `app/src/main/AndroidManifest.xml`. Never log reply content.
- Covers all reply kinds that go through this job (plain chat, Web, Wikipedia, Health). The legacy action path, if it goes through a different job, is out of scope.

### 3. Composer
- In `assistant/AssistantUi.kt`, replace `OutlinedTextField` with `TextField` and keep every existing parameter (value/onValueChange logic, modifier chain incl. `focusRequester`, `onFocusChanged`, semantics, key handling, `testTag("assistant_chat_input")`, `shape = RoundedCornerShape(28.dp)`, `maxLines = 5`, keyboard options and actions, leadingIcon, trailingIcon). Add:
  ```kotlin
  colors = TextFieldDefaults.colors(
      focusedIndicatorColor = Color.Transparent,
      unfocusedIndicatorColor = Color.Transparent,
      disabledIndicatorColor = Color.Transparent,
  ),
  ```
- Insets: today the full-screen parent uses `safeDrawingPadding().imePadding()` (`assistant/AssistantUi.kt:219–220`), and the composer column has `12.dp` padding on all sides (`:299`). Restructure so that:
  - the transcript and other content keep top/horizontal safe-drawing insets as today (status bar and cutout respected).
  - the composer is wrapped in `Surface(color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth())`, which is laid out edge-to-edge at the bottom (no bottom inset on the parent), and inside it a column with `windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))` followed by `.padding(horizontal = 16.dp, vertical = 8.dp)`. `safeDrawing` includes the IME, so the separate `imePadding()` must not double-apply. Make sure the IME inset is applied exactly once.
  - The slash popup, memory chips and anything else currently stacked above the field in the composer column stay directly above the strip (outside it), unchanged in behaviour.
- Preserve test tags and semantics: `assistant_chat_window`, `assistant_chat_input` (content description "Message"), `assistant_tools` ("Chat tools"), `assistant_tools_menu`, `assistant_stop`, and the source/memory option tags.

## Relevant Files
- `magic/MagicCommandWindow.kt` (458–465): canonical highlight today.
- `assistant/AssistantUi.kt`: ON_PAUSE observer (65–70), `highlightWhenActive` (154–159), full-screen parent insets (219–220), composer column (299), slash popup (317–324), composer field (334–424), tools menu (375–405).
- `assistant/AssistantController.kt`: `pause()` (197), reply job (269), `cancel()` (690–700), `close()` (703–706).
- `ui/LauncherScreen.kt` (528, 644–645): observer install, HOME → `chat.minimize()`.
- `ui/LauncherViewModel.kt` (216, 627–628): controller in `viewModelScope`, close on clear.
- `ui/components/LauncherComponents.kt` (262–275, 317–320), `ui/components/LauncherLayout.kt` (28), `ui/drawer/AppDrawerScreen.kt` (157–173), `ui/home/HomeScreen.kt` (158–182, 268–291), `ui/home/HomeAppNavigation.kt`.
- `ui/search/AppSearchScreen.kt` (161–168, 184, 195–208), `ui/components/LauncherSearchBar.kt` (51).
- `app/src/main/AndroidManifest.xml`: add WAKE_LOCK.
- Tests: `app/src/androidTest/java/com/galaxyrio/gracelauncher/assistant/AssistantUiTest.kt` (composer tags 107–126, 288–311, 331–356, 466–599). Grep androidTest and test for app-search first-result bold/dot or `selected` assertions and for any test asserting that pause cancels.

## Acceptance Criteria
1. A single shared helper defines the highlight shape (20dp), colour (`secondaryContainer`) and on-colour (`onSecondaryContainer`). The magic panels, the `/` popup, the `+` menu rows, Home/drawer launcher rows and app search results all use it. No call site still hard-codes `primaryContainer.copy(alpha = 0.12f)` for row highlight.
2. App search: the first result has the highlight background when no row is focused. A keyboard-focused result row has it instead, and the first row loses it. The bold first-result text and the 5dp dot are gone. The highlighted row has `semantics.selected = true`, and Enter still opens the first result.
3. Home/drawer: a highlighted row has an opaque `secondaryContainer` background with 20dp corners and the 100ms fade, and its text uses `onSecondaryContainer`. Unhighlighted rows are transparent with `appearance.text`. App icons are untouched.
4. Settings screens, folder/shortcut popups and agenda rows are unchanged.
5. `AssistantController.pause()` no longer cancels a reply. Back (closeChat) and Stop still cancel. The disable/switch/delete/share/close cancels are unchanged.
6. While a reply is busy, the launcher view has `keepScreenOn = true`, and it returns to false when the reply finishes or the chat UI is disposed.
7. A partial wakelock tagged `GraceLauncher:assistantReply` is acquired with a 5-minute timeout when a reply job starts, and released on success, failure and cancellation, and in `close()`. The manifest declares `WAKE_LOCK`.
8. The composer is an M3 `TextField` (not Outlined) with transparent indicators, the default container, 28dp corners and maxLines 5, inside a full-width `surfaceContainer` strip whose background reaches the bottom screen edge. The field has 16dp horizontal and 8dp vertical padding plus the safeDrawing horizontal/bottom insets, with the IME applied once. There's no placeholder. The `+` leading and Stop trailing icons and all listed test tags and semantics are preserved.
9. JVM tests, lint, `assembleDebug` and `assembleDebugAndroidTest` pass.

## Tests to Add/Run
- **JVM:** if `AssistantController.pause()` is reachable from existing JVM tests or fakes, add a test that pause leaves a running reply job active (and that `cancel()` still cancels). If the controller isn't JVM-testable without a device, skip this and say so.
- **androidTest (compile; run on a device only if one is already available per AGENTS.md rules, otherwise just build):**
  - App search: the first result row reports `selected = true`. After moving focus to the second row, the second is selected and the first isn't. Update or remove any existing assertion on the bold or the dot.
  - `AssistantUiTest`: the existing composer tests must keep compiling. Update any that assume `OutlinedTextField`-specific semantics.
- **Run:** `bash ./gradlew :app:testDebugUnitTest`, `bash ./gradlew :app:lintDebug`, `bash ./gradlew :app:assembleDebug`, `bash ./gradlew :app:assembleDebugAndroidTest`. Set `ANDROID_USER_HOME=/Users/susuresh/.android` when building. Report pass/fail for each.
- No visual or screenshot verification. The user does visual QA.

## Scope Guardrails
- No version bump, no signed release, no device or emulator installs or instrumentation that mutate retained emulators (5558/5590/Titan), no commit or push.
- Don't add arrow-key selection to app search. Don't add streaming, stage status text or any inference timeout to Web replies.
- Don't touch settings components, the agenda, folder/shortcut popups, or the magic panels' unselected card styling.
- Don't change the ripple/indication behaviour of rows beyond the highlight colour and shape.
- Don't change the Back → close/clear behaviour, HOME → minimize behaviour, downloads, memory-suggestion jobs or action dispatch guards.
- Don't add a foreground service. Don't log assistant input or output.
- Keep `strings.xml` conventions. No new strings are expected.
- Home row geometry: changing 18dp → 20dp applies only to the highlight clip and background. Don't alter row padding or height.

## Open Questions & Risks
- With pause no longer cancelling, a reply can run while another app is in the foreground and compete for GPU/CPU. Accepted.
- Wakelock cap of 5 minutes: a very long reply after power-off may stall once the cap passes. Accepted (`shortcut:` comment).
- Opaque `secondaryContainer` on Home over the wallpaper is a visible style change. The user approved it, and visual QA is the user's.
- Inset restructuring could double- or under-apply the IME inset. The implementer must reason this through carefully. The user verifies visually.
- Whether `LauncherComponents` row text and notification lines have one colour parameter or several: change all text in the highlighted row.

## Implementation Task List
- [ ] Add the shared highlight helper (`ui/components/SelectionHighlight.kt` or similar).
- [ ] Switch the magic panel rows, `/` popup and `+` menu `highlightWhenActive` to the helper.
- [ ] Update the Home/drawer launcher rows: helper colour, 20dp highlight shape, `onSecondaryContainer` text while highlighted, fade kept.
- [ ] Update app search `SearchResultRow`: remove bold/dot, highlight the first row or the focused row, `semantics.selected`.
- [ ] Remove `cancel()` from `AssistantController.pause()`, grep callers, and keep other side effects.
- [ ] Add `keepScreenOn` tied to the existing reply-busy state at launcher chat level.
- [ ] Add a partial wakelock around the reply job (5 min, non-reference-counted, released in `finally` and `close()`), plus the manifest permission.
- [ ] Restyle the composer: `TextField` with transparent indicators, a `surfaceContainer` bottom strip edge-to-edge, 16/8dp padding plus safeDrawing insets, IME applied once, everything else preserved.
- [ ] Add or adjust tests (JVM pause test if feasible, app-search selected androidTest, keep AssistantUiTest compiling).
- [ ] Run the JVM tests, lint, assembleDebug and assembleDebugAndroidTest, and report results.
- [ ] Add a short "implemented, not visually verified" note under Pending/implemented in `tasks.md` (no release entry).
