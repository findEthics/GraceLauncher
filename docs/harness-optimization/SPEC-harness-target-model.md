# Spec: Harness loop target model + run 20261216-qwen3 — V1

Status: implemented (2026-12-16); T `72e6bac`; Q `84f0500` adds `qwen2.5` to the evaluator.

Related: `SPEC-harness-loop.md` (loop contract, E4B-only today), `SPEC-grace-eval.md` (evaluator, already multi-model on host), `assets/plans/2026-12-13-grace-harness-optimization.md` (D8–D10, defect 4), `runs/20261214-e4b/summary.md`.

## Objective

Run the harness-optimization loop against **Qwen3 1.7B** (`Qwen3_1_7B`, host GPU) instead of Gemma 4 E4B, with run ID `20261216-qwen3`. Base: Grace 1.3.2 release `9612d1b` (pushed, `origin/work/from-7587164`) plus a separate tooling commit **T** (the run's `config.base`; app main code identical to `9612d1b`).

Today E4B is hard-coded in: `loop.py` init (`models.search`, `baselines/current-1`), proposer protocol/agent text, final device/matrix/memory/attachment, `evaluate.py` device guard, `device.py`, `DeviceEvalTest`, `AttachmentModelSmokeTest`, `baselines.py`. V1 makes the target selectable, defaulting to E4B so the previous behaviour stays unchanged.

Success = a complete run (baseline ×2, pilot, main, final) with a Qwen3 frontier, held-out deltas for Qwen3 (target) and E4B/E2B (transfer), a Qwen3 device check on 5590 and a summary. Landing a winner in the app is a later, separate plan.

## Requirements

### R1 Tooling (commit T, TDD, before the run)
- `loop.py init --target-model {gemma4-e4b,gemma4-e2b,qwen3}` (default `gemma4-e4b`) → `config.models.search`; state/config record it.
- `loop.py init --baseline <dir>` (default `<data-root>/baselines/current-1`). The Qwen3 run must **never** read or overwrite `current-1`.
- Proposer prompt/agent text name the configured target and, for a non-E4B target, the Qwen-only edit scope (R3). Static copies remain per run.
- Final: host held-out base/frontier for all three models (unchanged). Device held-out, `ModelMatrixTest -e models <enum>`, `AttachmentModelSmokeTest`, `MemoryQualityTest -e model <enum>` use the **target** model.
- `evaluate.py --device` accepts the target model; `device.py` forwards `-e model <enum>` to `DeviceEvalTest`.
- `DeviceEvalTest` and `AttachmentModelSmokeTest` take `-e model <enum>`, default `Gemma4E4B` (same pattern as `MemoryQualityTest`). Never download or switch models.
- Final summary: if E4B or E2B held-out frontier drops by more than `min_delta` vs base, mark the frontier **"not landable as-is"**.
- Defaults reproduce the 20261214-e4b behaviour; existing tests stay green.

### R2 Baseline
- Create the loop worktree `../GraceLauncher-harness-20261216-qwen3` at T first (`git worktree add --detach`). `init` later skips creation because `.git` exists.
- Baseline 1: `evaluate.py --worktree <wt> --model qwen3 --split dev --live-budget 40 --replay-overlay <D>/baselines/qwen3-<T7>-overlay --judge-cache <D>/dev/judge-cache --out <D>/baselines/qwen3-<T7>-1`. Replay misses are paid live, at most 40 credits. If the run is still invalid (misses > budget, or GPU/infra failure): stop and ask.
- Baseline 2: the same command with `--live-budget 0` and the same overlay, out `-2`. It must be valid with 0 misses.
- `min_delta` stays `0.01` (from `g1-report.md`). If |objective₂ − objective₁| ≥ 0.01: stop and ask. Init uses `-1`.
- R1 addition: `init --baseline <dir>` also copies `<dir>/ledger.jsonl` (if present) into `candidates/00-base/eval/`, with Tavily usage **including** it, and seeds the run overlay from a sibling overlay (`init --baseline-overlay <dir>`, optional). This puts baseline spend inside the 400 cap and lets loop evaluations replay the baseline's live results. `current-1` has no ledger, so the E4B default is unchanged.

### R3 Candidate scope
- Edits limited to Qwen-gated code: `ModelPrompts.kt` Qwen branches, or new code reached only when the model is Qwen. Enforced by protocol text only, with no diff audit.
- E4B/E2B transfer is measured only in the final (held-out, host GPU); no gate during the loop.

### R4 Budgets
- Tavily: 400-credit cap covering baseline + loop + final, 40 per iteration. If the final estimate exceeds the remaining cap: stop and ask (no self-issued `--budget-note`).
- Judge: soft cap of 1,500 calls for the whole run, checked with `loop.py status` after each phase; stop and ask before exceeding it.

### R5 Device (final only)
- emulator-5590 (`grace-model-matrix-api36`, debug cert `f1849f41…`). A prepare step installs the T debug build and runs `ModelMatrixTest -e models Qwen3_1_7B`, which switches to Qwen3 (deletes E4B, downloads ~1 GB, no token) before the device held-out.
- 5590 is left on Qwen3 afterwards, with no E4B restore.
- Never touch 5558 (no debug install, no uninstall) or the physical Titan.

## Commands
- Loop tests: `uv run --project tools/harness-loop pytest -q`
- Eval tests: `uv run --project tools/harness-eval pytest -q`
- Android test compile: `ANDROID_USER_HOME=/Users/susuresh/.android JAVA_HOME=/opt/homebrew/opt/openjdk@21 bash ./gradlew :app:assembleDebugAndroidTest` (in the worktree). Never run `HostEvalTest` directly; only via `evaluate.py`.
- Run: `loop.py init --run 20261216-qwen3 --base <T> --target-model qwen3 --baseline <D>/baselines/qwen3-<T7>-1 --baseline-overlay <D>/baselines/qwen3-<T7>-overlay` → `run --phase pilot` → `run --phase main` → `final`.

## Project Structure
- `tools/harness-loop/` (loop.py, proposer-protocol.md, tests/)
- `tools/harness-eval/` (evaluate.py, device.py, baselines.py, opencode/agents/harness-proposer.md, tests/)
- `app/src/androidTest/.../assistant/eval/DeviceEvalTest.kt`, `.../assistant/AttachmentModelSmokeTest.kt`
- Run data: `~/.local/share/grace-launcher/harness-eval/` (never committed; `heldout/` and `authoring/` stay 0755).
- Worktree: `../GraceLauncher-harness-20261216-qwen3` (created by init). Existing harness/audit worktrees are not reused or removed.
- Run report: `docs/harness-optimization/runs/20261216-qwen3/summary.md`.

## Testing Strategy
- pytest RED→GREEN per R1 bullet: init target/baseline config, proposer text substitution, final model selection (device/matrix/attachment/memory args), evaluate device guard, device.py `-e model`, E4B defaults unchanged, not-landable flag.
- Kotlin androidTest changes: compile check only (no device run in T).

## Boundaries
- Always: TDD for tooling; T committed separately on `work/from-7587164`, without the unrelated dirty files (`handoffs/handoff-20261122-…`, `.agents/`); JDK 21; `ANDROID_USER_HOME=/Users/susuresh/.android`.
- Ask first: exceeding the Tavily or judge cap; baseline repeat drift ≥0.01; any device other than 5590; any push.
- Never: edit tasks, rubrics, `manifest.json`, the judge or existing judge-cache entries; fix defect 4; read or print `.env`/`auth.json`; commit run data; touch 5558 or Titan; overwrite `baselines/current-1`.

## Success Criteria
1. T: all loop and eval pytest pass; new tests were red first; androidTest compiles; E4B defaults unchanged.
2. Baseline ×2 valid; drift <0.01 (or the user decided).
3. Pilot + main complete; frontier recorded; Tavily ≤400, judge ≤1,500.
4. Final: Qwen3/E4B/E2B host held-out deltas; Qwen3 device held-out (matched subset if replay misses) + matrix/attachment/memory on Qwen3; not-landable flag evaluated.
5. Summary written; no push.

## Out of Scope (Deferred)
- Landing the frontier in the app (separate plan).
- A diff-level Qwen-only audit, or a per-promotion E4B/E2B gate (rejected for V1).
- Restoring E4B on 5590.
- Fixing defect 4 or any benchmark change.
- Refitting `min_delta` for Qwen3.

## Open Questions
- None blocking. Risk: Qwen3 on the emulator CPU may issue different Tavily queries than on the host GPU, causing device replay misses (the last run had 20 and accepted the matched subset). If that happens, report the matched subset the same way.
