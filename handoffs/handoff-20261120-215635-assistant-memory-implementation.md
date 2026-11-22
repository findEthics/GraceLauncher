## Objective
- Grace Launcher assistant memory (ledger, chat, bridge) and its UI follow-ups (memory chips, `/` command popup, manual sync, collapsible Advanced help) are shipped. The latest signed release is 1.2.14/22: it fixes the slash-popup Enter bug seen on the Titan, is smoke-tested on 5558 and pushed. The user still has to confirm the fix on a physical Titan. google-tasks stays DEFERRED; do not build it.

## Important Details
- **Repo:** `/Users/susuresh/genie/grace-launcher/GraceLauncher`, branch `work/from-7587164`, remote `origin` = `git@github-personal:findEthics/GraceLauncher.git`. HEAD `9db06cc` is level with upstream.
  - Uncommitted: `assets/plans/2026-11-21-slash-enter-titan-fix.md` (untracked) and this handoff (modified). Not committed, by design.
  - Local author `finds_ethics.0j@icloud.com`; don't change git config. Commit messages carry no tool/AI attribution.
  - `.claude/settings.local.json` is excluded via `.git/info/exclude`.
- **Build env:** JDK 21 at `/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home` (the default `java` is 17). Builds need `ANDROID_USER_HOME=/Users/susuresh/.android` so the debug cert is `f1849f41…`. Release cert is `7c928de3…`; signing files are `~/.local/share/grace-launcher/signing/grace-launcher-current.{p12,password}`; pass `--ks-pass file:` only and omit `--key-pass`.
- **Release procedure:** `assembleRelease` from a clean HEAD → `zipalign -P 16` → `apksigner` → verify v2/v3, cert, P16, badging, DEX keeps, SHA-256 → `install -r` on 5558 → smoke → evidence commit → `git push origin work/from-7587164` (no force) only after the smoke passes. Template: `assets/plans/2026-11-20-commit-release-1.2.13-smoke-push.md`.
- **Roles:** this session ran as the Mastermind coordinator. It interviews one question at a time, gets explicit greenlight and then the model choice, delegates fact-finding to `mastermind-explorer` and implementation to `mastermind-implementer-sonnet-5-5` (the user's chosen model each time; initial prompt = plan path only), and does a lightweight diff review after each report, offering the user options on any discrepancy. The user asked to use the TDD/spec-driven skills where applicable.
- **Source of truth:**
  - Specs: `docs/memory/`.
  - Decision record: `assets/plans/2026-11-20-assistant-memory-research-design.md`.
  - Phase plans: `assets/plans/2026-11-20-memory-p1…p4b`.
  - Follow-up plan: `assets/plans/2026-11-20-memory-chips-slash-commands-sync.md` (incl. "Follow-up 1").
  - Release plan: `assets/plans/2026-11-20-commit-release-1.2.13-smoke-push.md`.
  - Titan fix plan: `assets/plans/2026-11-21-slash-enter-titan-fix.md`.
- **Approved spec deviations (carried forward):**
  - Gate H hash = lowercase hex SHA-256 of the trimmed full `hc_` token, no pepper.
  - `_caller_user_id` joins `public.personal_owner` + `public.users(is_active)`.
  - Owner role `grace_memory_owner` is NOLOGIN BYPASSRLS with column grants.
  - Privacy gate: memory is never in a tool-enabled pass; an extra tool-free pass runs if the tool pass made no call and memory is non-empty.
  - Wikipedia with no tool call and no sources keeps "unable".
  - Source-N follow-ups get the memory block.
  - Date→event detection is English-only.
  - `subject_key` uses a shared fold table plus ß→ss (`app/src/test/resources/memory/subject_key_vectors.json`).
- **UX decisions (implemented):**
  - **Chips:** Save / Recall / Forget (soft: INVALIDATED, `memory_forget`) / Purge (chain purge + tombstone, confirm), with DE labels.
  - **Recall chip:** one-shot; empty submit runs `/recall` (10 newest).
  - **`/` popup:** shows only while the composer is `^/[A-Za-z]*$`.
    - Fixed rows: /web, /wikipedia, /health (only with a token), /remember, /recall, /forget, /purge, /history.
    - Hidden aliases: /save, /delete, /erase, /wiki.
    - Keys: Up/Down clamp; Tab wraps; Enter or tap applies the row; Escape hides the popup until the next edit.
    - Applying a row selects the chip and clears the text; `/history` inserts its text instead. Rows are single-line.
  - **Typed source prefix:** `/web|/wikipedia|/wiki|/health text` selects the source and sends the rest.
  - **"Sync memory now"** (Advanced → Offline assistant → Memory): re-queues `changeSeq == 0` orphans (plus FORGET for invalidated ones), then syncs. A Health token save also triggers a sync.
  - **Collapsible help** (shared `HelpSection`, collapsed by default): "How to use memory" (incl. 4 tombstone-safe Supabase SQL queries), "How to use the assistant", and Keyboard shortcuts "How to use keyboard commands".
  - The 5 rewritten help texts are EN-only; DE falls back to English. The user accepted this.
- **Titan Enter bug: root cause and fix** (1.2.14):
  - Chat applied the slash row only in the raw-key `onPreviewKeyEvent`. IME Send (`KeyboardActions.onSend`), an IME-committed `"\n"` and the Activity-level fallback (`AssistantController.kt:149–152`) all bypassed it.
  - The magic `@`/`#` panels route every path to one `submit()`.
  - Fix: a single `enter` lambda in `AssistantChatWindow` that applies the highlighted row when the popup has rows and calls `send()` otherwise. It is wired to the raw key, `onSend`, `onValueChange` (single newline via `magic.isSingleNewlineInsertion`, only while the popup is open), and `AssistantChatState.onEnter`, registered via SideEffect and cleared via DisposableEffect for the Activity fallback.
  - The exact Titan event (most likely IME Send) is unproven.
- **Hard rules still in force:**
  - No commits or pushes unless the user asks; never force-push.
  - Never use the service-role key or update `mcp_tokens.last_used_at`. Never touch `public.user_memories` or `~/genie/health_app/hf-health-dashboard`.
  - Never log or commit tokens, `.env` values or the Supabase host. Never edit `grace_launcher.db`.
  - Never run `connectedDebugAndroidTest` (5590 holds retained models). Never uninstall, clear or wipe emulators.
  - Never revoke the shared hc_ token (`~/.local/share/grace-launcher/health-mcp/valid.token`; used by 5558, 5590 and the Titan).
  - Max 2 bounded repairs per emulator failure, then stop.
- **Device approvals:** 5590 is for debug (Gemma4E4B selected) and 5558 for release. The Titan is the user's own install; the agent needs new approval to touch it.
- **Accepted pre-existing test failures on 5590**, caused by E4B and the 1080x1440 window: `AssistantUiTest` `offlineAssistantExposesGemma4…`, `wikipediaFailuresKeepSourceCredits…`, `webCardsKeepFullText…`; `LauncherSettingsIntegrationTest.graceSettingsOpensFullScreen…`.

## Work State
### Completed
- **Memory phases 0–4b:** ledger SQL + pytest, chat core, bridge (35/35), Android wiring, Gate A live smoke, 5590 debug smoke + `MemoryQualityTest`, 5558 1.2.12 release smoke. Evidence: `app/build/reports/memory/`.
- **Follow-up (chips/slash/sync/help/SQL) and Follow-up 1** (single-line rows, `HelpSection`, collapsibles, bullet strings):
  - JVM 486/486, pytest 165, lint and builds PASS.
  - Coordinator reviews were clean; DE translation gap accepted.
- **1.2.13/21:** commits `5f367b9`, `15e4406`, `9356fcd` (incl. the `README.zh-CN.md` deletion and old plans/handoffs, by user decision) and `0d9de15`. APK SHA-256 `dac2d5b9…466a`. 5558 smoke 8/8 PASS. Pushed.
- **1.2.14/22 Titan Enter fix:**
  - Commit `63876d5`: 5 files, +46/−10; magic code unchanged apart from an import.
  - New tests went RED on 5590 before the fix and GREEN after: `slashImeSendAppliesHighlightedRowInsteadOfSubmitting`, `slashSingleNewlineInsertionAppliesRow`, `slashActivityEnterFallbackUsesRegisteredHandler`.
  - JVM 486/486; lint and both debug builds PASS; 5590 `AssistantUiTest` 29 run, only the 3 accepted failures.
  - Release: `app/build/reports/release-1.2.14/GraceLauncher-1.2.14-signed.apk`, 59,753,501 B, SHA-256 `ec5bdab8ed5b0e83fdfac99fabfbfd58ee6daeeb3bef194ee347cdc4b37767b5`, built from clean `63876d5`. v2/v3, cert, P16 and DEX keeps PASS; badging 1.2.14/22, non-debuggable.
  - 5558 `install -r`; smoke PASS: `/wi`+Enter gave the Wikipedia chip with nothing sent, plain chat worked, Web worked on the second query, 0 crash markers.
  - Evidence commit `9db06cc`; pushed, upstream level. Coordinator review was clean.

### Active
- (none). Waiting for the user to install 1.2.14 on the Titan and test `/wi` + Enter.

### Blocked
- **Unverified / open:**
  - The Titan behaviour of the Enter fix (the 5558 smoke used a raw adb Enter, which doesn't reproduce the Titan IME path; only Compose tests cover it).
  - Native ELF 16KB alignment.
  - Visual QA (user's job).
  - German replies and DE help translations.
  - Health reply content.
  - Memory-aware reply fidelity (weak).
  - The Recall chip was smoke-tested only with an empty list.
- **Smoke caveats:**
  - Wikipedia gave a wrong Tokyo population (3.8M), with a partial-evidence notice.
  - In the 1.2.14 smoke, the first Web query got a "request was rejected" warning (the model produced no valid query); a rephrased query worked.
  - 5558's Room DB may still hold an invalidated test note until its next sync.
  - A server-rejected note is re-queued and dropped on each "Sync memory now", and the outcome may say synced.
  - A manual-SQL purge can be undone by a queued REMEMBER.
- **Possible follow-up:** Tab or arrow keys on the Titan might also arrive via the IME (e.g. a committed `"\t"`); this is not handled in chat. The magic panel handles a single inserted Tab.
- **TDD evidence gaps:** Phase 1 shared RED; Phase 3 per-slice RED not captured; follow-up JVM REDs were compile failures; `test_07` had no RED.

## Next Move
1. The user installs the 1.2.14 APK on the Titan and confirms that `/wi` + Enter applies the chip. If it still fails, plan a content-free key/IME trace on the Titan (needs approval).
2. **Pending, needs approval:**
   - Commit the Titan fix plan file.
   - Native ELF 16KB check.
   - DE translations of the 5 help texts.
   - Handling IME-delivered Tab/arrow keys in chat if reported.
   - Diagnosing the accepted 5590 test failures.
   - Improving memory-aware reply fidelity and German subject language (new plan).

## Relevant Files
- `assets/plans/2026-11-21-slash-enter-titan-fix.md`: Titan Enter fix plan (untracked).
- `assets/plans/2026-11-20-memory-chips-slash-commands-sync.md`, `assets/plans/2026-11-20-commit-release-1.2.13-smoke-push.md`: follow-up and release-procedure plans.
- `docs/memory/*.md`, `assets/plans/2026-11-20-memory-p1…p4b`: specs and phase plans.
- `server/supabase/grace_memory/`: migrations 001–003, `manual-delete.sql`, `APPLY-CHECKLIST.md`, pytest `tests/`.
- `tools/memory-bridge/`: desktop MCP bridge.
- `app/src/main/java/com/galaxyrio/gracelauncher/assistant/AssistantUi.kt`: composer, `enter` lambda, slash popup, chips, `HelpSection`, settings.
- `assistant/AssistantChatState.kt` (`onEnter` handler), `assistant/AssistantController.kt` (Activity Enter fallback ~:149–152), `assistant/SlashCommands.kt`, `assistant/memory/`.
- `magic/MagicCommandWindow.kt`, `magic/MagicState.kt` (`isSingleNewlineInsertion`): reference Enter pattern.
- `app/src/main/res/values{,-de}/strings.xml`: memory, chip and help strings.
- `app/src/androidTest/.../assistant/AssistantUiTest.kt`: slash/Enter tests incl. the 3 new IME-path tests.
- `app/build.gradle.kts`: version 1.2.14/22.
- `app/build/reports/release-1.2.14/`, `release-1.2.13/`, `memory/`: evidence (git-ignored).
- `tasks.md`, `AGENTS.md`: current state (1.2.14 bullet) and open items.
