# Audit fixes — Group A: memory sync, server SQL, model download (findings 1, 2, 9, 10, 11)

## Overview
A read-only ponytail audit (2026-11-27) found 15 issues; the user approved fixing all of them in parallel. This plan is **Group A**. Groups B (assistant sources) and C (agenda) run at the same time in other worktrees on disjoint files. All findings are from static reading, not reproduced; your first job for each is a test that proves it (RED), then the fix (GREEN). If a test shows a finding is **not real**, don't change code for it; report it as "not reproduced" with the test as evidence.

**Work only in the worktree `/Users/susuresh/genie/grace-launcher/GraceLauncher-audit-a`** (branch `fix/audit-a`, based on commit `02d203d` = release 1.2.19). `.env` and `local.properties` there are symlinks to the main repo's ignored files — never print, read into logs, or commit them. Read that worktree's `AGENTS.md` first (build/JDK rules). Do not touch the main repo directory or the other worktrees.

## Business & UX Decisions
- Purge/Forget must be reliable: deleted memories must never come back (findings 1, 2). User priority: Must fix.
- Server fixes go into a **new migration `server/supabase/grace_memory/004_purge_hardening.sql`** (user decision): `CREATE OR REPLACE FUNCTION`, additive schema changes only (e.g. `ADD COLUMN IF NOT EXISTS`), never edit 001–003. The app must keep working against the **old** server (004 not yet applied) and the new one.
- Fix 2 uses the **existing `bad_entry` error** (user decision): the app already treats HTTP 400 `bad_entry` as a permanent rejection and drops the queued op (`assistant/memory/MemoryHttp.kt:117–119,157`; `MemorySync.kt:96–116`), so old and new app builds keep syncing. No new error code.
- Fix 11: the server **stores** the conflict result on the row and returns the same result on a retry of the same ID (user decision).
- **You do not deploy SQL** to the live Supabase project; a later integration step does that after the user confirms.

## Findings and required fixes
Paths relative to `app/src/main/java/com/galaxyrio/gracelauncher/` unless they start with `server/`.

1. **Purge/Forget not atomic with the outbox** (`assistant/memory/MemorySync.kt:46–51`). Confirmed change updates the local mirror, then separately enqueues the server op. Process death in between → server keeps it, no local record, a later pull restores it.
   - Fix: write mirror change + outbox insert in **one Room transaction** (`withTransaction` / `@Transaction` DAO method, following existing DAO patterns). No DB schema change expected; if one becomes necessary, stop and report (DB changes need a version bump + migration + exported schema — ask first).
   - Test: inject a failure between the two writes (e.g. an outbox DAO that throws on insert) → mirror change rolled back (both or neither). Use whatever existing memory test harness exists (Room in-memory JVM test or androidTest — check `app/src/test/.../memory/` and `app/src/androidTest/.../memory/`); prefer JVM.
2. **Purged ID can be re-uploaded** (`server/supabase/grace_memory/003_functions.sql:72–79`; `MemorySync.kt:125–129`). Remember rejects another owner's tombstone but accepts the same owner's. Remember X → purge X → replay old remember X → content back on server.
   - Fix (004): remember for any tombstoned ID raises `bad_entry` regardless of owner.
   - Tests: update `server/supabase/grace_memory/tests/test_06_hardening.py:114–118` (currently asserts same-user replay succeeds) to expect `bad_entry`; keep cross-user case (`:103–109`). Add an app-side JVM test that a `bad_entry` on a replayed remember drops the op and leaves no local resurrection.
9. **Normalized subject key can exceed server limit** (`assistant/memory/MemoryTurns.kt:87–97`; `MemorySync.kt:109–111`; `003_functions.sql:62–64`). Subject of 101 "ß" passes local length check; normalized key is 202 chars; server rejects (>200); sync drops it and may show Synced.
   - Fix: on the phone, validate the **normalized key length ≤ 200** (same normalization the server uses; there's a drift-tested subject-key vector file `app/src/test/resources/memory/subject_key_vectors.json` — reuse it) before saving; reject with the existing validation path/message.
   - Test: 101×"ß" rejected locally; 100×"ß" (key 200) accepted; add the boundary to vectors if the vectors test covers server parity.
10. **Full-size partial download deleted on HTTP 416** (`assistant/ModelFiles.kt:116–117,137–153,216–217`). App dies after last byte but before publish; restart sends `Range: bytes=<size>-`; server answers 416 → whole multi-GB partial deleted.
   - Fix: before issuing a Range request, if partial length == expected length, verify SHA-256 and publish (rename + sidecar) without network; if hash mismatch, delete and restart as today.
   - Test: JVM test with a fake/temporary file of expected size and matching digest → published, zero HTTP calls; mismatched digest → deleted. Use small test fixtures (expected size/hash injectable — if the code hard-wires catalog sizes, add the minimal seam needed).
11. **Lost response hides a conflict on retry** (`003_functions.sql:82–87,104–116`; `MemorySync.kt:100–104`). Remember B replacing invalidated A → server returns conflict:true, response lost; retry returns conflict:false.
   - Fix (004): store the conflict result on the memory row (new nullable column, `ADD COLUMN IF NOT EXISTS`) when first created; repeated remember for the same owned ID returns the stored value.
   - Test: extend the existing lost-response pytest to the conflicting-replacement case (retry returns conflict:true).

## Technical Decisions
- pytest: `cd server/supabase/grace_memory/tests && uv sync && uv run pytest -q` (Docker + `postgres:16`; conftest applies all `[0-9][0-9][0-9]_*.sql` in order, so 004 is picked up automatically). No live credentials needed. If Docker isn't running, stop and report (don't start/install Docker silently).
- Mirror `manual-delete.sql` / `MemorySql.kt` drift test: if 004 changes anything mirrored there, keep them in sync (a drift test exists).
- Smallest change; keep existing error handling; no new dependencies.

## Relevant Files
- `assistant/memory/MemorySync.kt`, `MemoryTurns.kt`, `MemoryHttp.kt`, memory DAO/DB files under `assistant/memory/`.
- `assistant/ModelFiles.kt`.
- `server/supabase/grace_memory/003_functions.sql` (read only), new `004_purge_hardening.sql`, `tests/test_06_hardening.py`, `tests/conftest.py`, `APPLY-CHECKLIST.md` (add 004 to the apply order).
- Tests under `app/src/test/java/com/galaxyrio/gracelauncher/assistant/memory/` and `.../assistant/`.

## Acceptance Criteria
- A1. Each of 1, 2, 9, 10, 11: RED test seen failing first, then GREEN; or "not reproduced" with evidence.
- A2. `004_purge_hardening.sql` exists, only CREATE OR REPLACE / additive DDL; 001–003 unchanged; `APPLY-CHECKLIST.md` lists 004.
- A3. Full `bash ./gradlew :app:testDebugUnitTest` and `:app:lintDebug` PASS in the worktree; full pytest PASS.
- A4. App works with old server (no new error code; `bad_entry` reused).
- A5. One or more local commits on `fix/audit-a` (clean message, no tool attribution, existing git identity). No push. Worktree `git status` clean afterwards (ignore the two symlinks, which are git-ignored).

## Tests to Add/Run
As listed per finding, plus full JVM suite, lint, full pytest. No device/emulator work in this group (no adb at all). No visual checks.

## Scope Guardrails
- Only the files needed for findings 1, 2, 9, 10, 11. **Do not touch** `AssistantController.kt`, `WebTurn.kt`, `Health*.kt`, `News*.kt`, `Wikipedia*.kt`, `data/`, `ui/` (other groups own them), `tasks.md`, `AGENTS.md` (integration step updates docs), `app/build.gradle.kts` version.
- Never: deploy SQL, call Supabase, use adb/emulators, push, commit `.env`/`local.properties`, add dependencies, change Room schema without stopping to ask.

## Open Questions & Risks
- If Fix 1 needs a Room schema change → stop and report.
- Fix 11's stored column on existing live rows will be NULL; retry for those old rows should fall back to current behavior (document it).

## Implementation Task List
- [ ] Read worktree AGENTS.md, this plan; locate memory test harness.
- [ ] Finding 1: RED → GREEN.
- [ ] Finding 9: RED → GREEN.
- [ ] Finding 10: RED → GREEN.
- [ ] Findings 2 + 11: pytest RED (update test_06, extend lost-response) → write 004 → GREEN; app-side bad_entry replay test.
- [ ] Full JVM, lint, pytest.
- [ ] Commit on `fix/audit-a`; report RED→GREEN log per finding, commands + results, commit SHA(s), files touched.
