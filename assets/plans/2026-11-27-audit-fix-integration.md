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
