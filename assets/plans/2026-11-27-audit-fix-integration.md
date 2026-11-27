# Audit fixes — Integration: merge A/B/C, rebuild signed 1.2.19, 5558 smoke, then deploy 004

## Overview
Three parallel groups fixed the 15 audit findings on separate branches from `02d203d` (signed release 1.2.19/27):
- `fix/audit-a` @ `ecf3954` — memory atomic outbox, purged-ID replay (`004_purge_hardening.sql`), subject-key limit, full-partial download publish, stored conflict result (findings 1, 2, 9, 10, 11). Plan `assets/plans/2026-11-27-audit-fix-a-memory-server.md`.
- `fix/audit-b` @ `87c97b4` — memory-free network history, Health token race, Health anomaly budget, News title cap / 72 h cutoff / future dates, Tavily entity decoding, dead Wikipedia code (3, 4, 5, 6, 7, 8, 15 + `&#10;`). Plan `…-audit-fix-b-assistant-sources.md`.
- `fix/audit-c` @ `8f96fec` — agenda DST range, midnight instant events, zone-aware formatter (12, 13, 14). Plan `…-audit-fix-c-agenda.md`.
Worktrees: `/Users/susuresh/genie/grace-launcher/GraceLauncher-audit-{a,b,c}`. Main repo `/Users/susuresh/genie/grace-launcher/GraceLauncher`, branch `work/from-7587164`, HEAD `02d203d`. Read the main repo's `AGENTS.md` first (signing, R8, 5558 rules are binding) and mirror `assets/plans/2026-11-27-release-1.2.19.md` for build/sign/check steps.

This plan has **two parts. Do Part 1 only, then stop and report.** Part 2 (live database deploy) runs only when the planner re-invokes you after the user confirms.

## Business & UX Decisions
- **Version stays 1.2.19 / 27** (user decision). The new signed APK goes to `app/build/reports/release-1.2.19-fixes/` (don't overwrite `release-1.2.19/`). Same-version `install -r` on 5558 is allowed.
- Same release key as before (cert `7c928de3…`).
- 5558 smoke runs **before** 004 is applied — this proves the app works against the old server.
- 004 is applied to the live project only after explicit user confirmation, via the Supabase MCP. The memory tables live in the **shared live project `health-dashboard` (ref `unumezfkbqgqawamnapr`)** — treat it as production.
- Commits local only; no push.

## Part 1 — merge, verify, release build, 5558 smoke
1. **Merge** into `work/from-7587164` in the main repo: `git merge --no-ff fix/audit-a`, then `fix/audit-b`, then `fix/audit-c` (clean messages, no tool attribution, existing identity). Groups touched disjoint files; if any conflict appears, stop and report. Do not stage `handoffs/handoff-20261122-000419-assistant-memory-share.md` or `.agents/` (pre-existing, unrelated). Also commit the four audit plan files under `assets/plans/2026-11-27-audit-fix-*.md` (this file included) in a small separate commit or with the first merge.
2. **Verify** from the merged clean tree (JDK 21): `bash ./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleRelease`; pytest `cd server/supabase/grace_memory/tests && uv sync && uv run pytest -q` (Docker). Record counts. Any failure: stop.
3. **Align + sign + artifact checks** exactly as in `2026-11-27-release-1.2.19.md` steps 3–4 (zipalign -P 16; apksigner with `~/.local/share/grace-launcher/signing/grace-launcher-current.p12`, alias `grace-launcher`, `--ks-pass file:…/grace-launcher-current.password`, omit `--key-pass`; verify v2+v3 cert `7c928de3824f4c6d91056d5e5615c5cb5414fece82643c0930c0ca600f583a0b`; `zipalign -c -P 16 -v 4`; badging 1.2.19/27 non-debuggable; DEX keeps incl. `search_web`, Wikipedia tool methods, `onMessage`, `MobileActionTools`; size + SHA-256). Output `app/build/reports/release-1.2.19-fixes/GraceLauncher-1.2.19-signed.apk` with logs beside it. Never print passwords or `.env`.
4. **Install on 5558:** must be running (else stop; never start/create/wipe AVDs). Confirm installed cert `7c928de3…` (mismatch → stop; never uninstall/clear). `adb -s emulator-5558 install -r <apk>`; installed base.apk SHA-256 = artifact; `dumpsys` 1.2.19/27. Note logcat start time.
5. **Smoke on 5558** (adb input + `uiautomator dump`; no instrumentation; never `connectedDebugAndroidTest`; use the selected model, don't switch/download):
   - a. Chat: plain message → reply.
   - b. News: `/news` → "What are the top news headlines today?" → cards + `News · …` status; record status.
   - c. Web: select Web, one news question → Web cards; check the excerpt text has no literal `&#10;`/`&amp;` (record what you see).
   - d. Health: select Health (token is provisioned on 5558), ask "How did I sleep this week?" → Live/Cached card + reply. Never log raw Health replies or the token; record only PASS/FAIL and card state.
   - e. Memory against the **old** server: remember a clearly labeled test fact (e.g. `/remember GRACE-TEST audit 2026-11-27 favourite colour teal`), sync (Advanced → Memory → Sync memory now), confirm synced state; recall it in chat; Forget it; remember a second test fact and Purge it; sync; confirm both are gone locally and sync shows no stuck/failed ops. Record every step. Leave no test memories behind (list any that remain).
   - f. Agenda: on Home open the date/agenda popup; it opens and closes without crash.
   - g. Back closes chat; crash markers (`FATAL EXCEPTION`, `SIGABRT`, `ANR in`) for the package since install = 0.
6. **Evidence:** `app/build/reports/release-1.2.19-fixes/summary.md` (merge SHAs, test/pytest counts, artifact facts, each smoke step PASS/FAIL/NOT VERIFIED with UI-tree evidence, crash count, model, device state). Do not update tasks.md/AGENTS.md yet (done after Part 2). **Stop and report.**

## Part 2 — apply 004 to the live project (only when re-invoked after user confirmation)
1. Use the Supabase MCP through the `execute` (Code Mode) tool: `tools.supabase.*`. If these tools are not available to you, stop and report (don't use psql or any other route).
2. Project: `unumezfkbqgqawamnapr` (`health-dashboard`). Confirm via `tools.supabase.list_projects` that it's the only/expected project, and that `SUPABASE_URL` in `.env` starts with `https://unumezfkbqgqawamnapr` (compare in code; never print `.env` or keys).
3. Read-only pre-checks with `tools.supabase.execute_sql` (SELECT only): `grace_memory.memory_entries` columns, `pg_get_functiondef` of `grace_memory.memory_remember`; save output to `app/build/reports/release-1.2.19-fixes/db-before.txt`. Confirm `remember_result` doesn't already exist and the live function matches 003's (structurally).
4. Apply: `tools.supabase.apply_migration({project_id, name: "grace_memory_004_purge_hardening", query: <exact contents of server/supabase/grace_memory/004_purge_hardening.sql>})`. On any error: stop, report, don't retry blindly.
5. Verify (SELECT only): column exists; function def now contains the tombstone `bad_entry` check and stored-result logic; grants/owner unchanged vs before; save `db-after.txt`. Run `tools.supabase.get_advisors` (security) and record new warnings, if any.
6. Re-smoke memory on 5558 (new server): remember a labeled test fact → sync → purge → sync; confirm clean, no stuck ops; leave no test data.
7. Docs: `tasks.md` entry (audit fixes implemented vs verified; 004 applied; open items) and AGENTS.md "Current state (2026-11-27, signed release 1.2.19/27 + audit fixes)" bullet at the top in the existing style; update `APPLY-CHECKLIST.md` only if it says 004 is unapplied. Docs-only commit. No push.

## Acceptance Criteria
- I1. Three merges on `work/from-7587164`, no conflicts; plan files committed; excluded paths untouched.
- I2. JVM, lint, assembleRelease, pytest PASS from the merged clean tree.
- I3. Signed APK in `release-1.2.19-fixes/` with all artifact checks PASS; 1.2.19/27; cert `7c928de3…`.
- I4. 5558 runs it (hash match, data kept); smoke a–g reported with evidence; 0 crash markers; no leftover test memories.
- I5 (Part 2). 004 applied to `unumezfkbqgqawamnapr` only; before/after evidence saved; memory re-smoke PASS; docs commit.

## Scope Guardrails
- No code changes in this plan. If a check fails, stop and report — don't fix.
- Never: push; commit `.env`/`local.properties`/handoff/`.agents/`; print secrets; touch 5590, Titan or other emulators; uninstall/clear apps; switch/download models; run any non-SELECT SQL except the single `apply_migration` in Part 2; run Part 2 without being re-invoked for it; delete branches/worktrees.

## Open Questions & Risks
- Live memory smoke writes to production (self-cleaning test facts). Health dashboard shares the database.
- `remember_result` appears in recall/history/export JSON after 004 (app ignores it).
- Postgres 17 live vs 16 in pytest.

## Implementation Task List
Part 1:
- [ ] Merge A, B, C (+ plan files commit).
- [ ] JVM, lint, assembleRelease, pytest.
- [ ] Align, sign, artifact checks.
- [ ] Install -r on 5558; hash/version.
- [ ] Smoke a–g; summary.md; stop and report.
Part 2 (only when re-invoked):
- [ ] MCP pre-checks, apply 004, verify, advisors.
- [ ] Memory re-smoke on 5558.
- [ ] tasks.md, AGENTS.md, docs commit.

## Part 1b — blank Web reply A/B check (user-approved, before Part 2)
Part 1 smoke: the Web question about Marc Márquez retiring showed one card (`[1] Marc Marquez to retire from MotoGP`) but no answer text after ~3 min; a second Web question worked. Find out whether the audit merge caused it. **No code changes.**
1. Read-only: inspect the saved Part 1 UI dumps and logcat around that turn (`app/build/reports/release-1.2.19-fixes/`) for an error, a fail-closed notice, or a still-running state. Record findings (no raw model output beyond what's needed to classify; never Health data or tokens).
2. **Fixes build (currently installed, `e02667d9…`):** fresh chat each attempt (clear chat), select Web with `/web`, ask exactly `Is Marc Marquez retiring from MotoGP?` (type via adb without URL-encoding artifacts like `%3F`; verify the composer text in the UI tree before sending). Wait up to 180 s per attempt. 3 attempts. Record per attempt: answer text non-blank Y/N, cards count, any notice text, time to finish.
3. If **all 3 pass**: record "not reproduced", stop here (keep the fixes build installed).
4. If **any fail**: `adb -s emulator-5558 install -r app/build/reports/release-1.2.19/GraceLauncher-1.2.19-signed.apk` (original 1.2.19, SHA-256 `9b5bb60b5708be4c008a40192702a222a7be89020a7474b7c6a2201e0fd302e6`; same cert, same version; verify installed hash). Repeat step 2 exactly (3 attempts). Then reinstall the fixes build `app/build/reports/release-1.2.19-fixes/GraceLauncher-1.2.19-signed.apk` with `install -r` and verify installed hash = `e02667d9…`.
5. Verdict: "fixes regression" (fixes fail, original passes), "pre-existing" (both fail at similar rate), or "flaky/not reproduced". Crash markers since Part 1 install = 0. Append a `## Part 1b` section to `release-1.2.19-fixes/summary.md`. Stop and report. Don't run Part 2.

## Part 1c — exact-sequence replay, then Part 2 (user-approved 2026-11-27; this is the user's confirmation to apply 004)
1. On the installed fixes build (`e02667d9…`), replay the Part 1 order in **one chat**: clear chat → `/news` + "What are the top news headlines today?" (wait for finish) → Health + "How did I sleep this week?" (wait; don't record raw Health text) → `/web` + `latest news about the MotoGP Marquez retirement` (the original failing wording; check composer text first). Wait up to 180 s. Repeat the whole sequence 3 times (clear chat between). Record per run: Web answer non-blank Y/N, cards, notice, Stop-button state, time.
2. If any Web turn is blank: install the original 1.2.19 (`9b5bb60b…`, `install -r`, verify hash), run the same 3 sequences, reinstall the fixes build (`install -r`, verify `e02667d9…`). Verdict: fixes regression / pre-existing / flaky. **If "fixes regression": stop and report; don't run Part 2.**
3. Otherwise, run **Part 2** steps 1–7 as written above (apply 004 to `unumezfkbqgqawamnapr` via Supabase MCP, before/after evidence, advisors, memory re-smoke, docs). In `tasks.md`/AGENTS.md include the Part 1b/1c blank-Web result. Commit the updated integration plan file with the docs commit. No push.
4. Append `## Part 1c` and `## Part 2` sections to `release-1.2.19-fixes/summary.md`. Report.

## Part 1c outcome + go-ahead (user decision 2026-11-27)
Part 1c (6 runs per build) didn't reproduce the blank Web reply; Web results/status lines vary on both builds. Verdict: **no regression** (user). Open items to record (not fix now): Part 1 blank Web reply unreproduced; lone `</think>` leaked once on Qwen3 (`ModelText.stripThinking` doesn't strip an unmatched closing tag; code untouched by the audit); `N results` status line missing in some Web runs on both builds (possibly below the fold). **Do not run more Web replays.** Next: write `## Part 1c` in summary.md (short), then run **Part 2 steps 1–7 only**, keeping it short: one memory re-smoke pass, no repeats.
