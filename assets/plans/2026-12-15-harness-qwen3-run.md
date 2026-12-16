# Harness loop run 20261216-qwen3 (target Qwen3 1.7B, host GPU)

## Overview
Run the harness-optimization loop with **Qwen3 1.7B** (`Qwen3_1_7B`, host GPU) as the target, run ID `20261216-qwen3`. The loop must first be made target-selectable (it is E4B-only today). Base = Grace 1.3.2 release `9612d1b` (pushed on `origin/work/from-7587164`) plus tooling commit **T**; T becomes `config.base`, and app main code stays identical to `9612d1b` (`896751b` only adds docs).

Approved spec: `docs/harness-optimization/SPEC-harness-target-model.md` (R1–R5). Read it first. It is authoritative; this plan adds execution detail.
Related: `docs/harness-optimization/SPEC-harness-loop.md`, `SPEC-grace-eval.md`, `assets/plans/2026-12-13-grace-harness-optimization.md` (D8–D10, defect 4), `docs/harness-optimization/runs/20261214-e4b/summary.md`, `handoffs/handoff-20261215-135540-harness-frontier-landing.md`.
Executor skills: `test-driven-development` (T1).

## Business & UX Decisions
- **Candidate scope = Qwen-only, final-only transfer check.** Candidates edit only Qwen-gated code (`ModelPrompts.kt` Qwen branches, or new code reached only for Qwen). This is enforced by proposer protocol text, with no diff audit. It keeps E4B/E2B safe without slowing every promotion. E4B/E2B are measured on held-out in the final only.
- **Not-landable flag:** if the final E4B or E2B held-out frontier objective drops by more than `min_delta` (0.01) vs base, the summary marks the frontier "not landable as-is". This catches leakage from shared code.
- **Device: emulator-5590 switched to Qwen3, no restore.** 5590 is the only debug-cert matrix AVD. Switching deletes E4B (~4 GB), which the user accepts. 5558 (release cert, Qwen3) and the physical Titan are off-limits.
- **Attachment smoke parameterized** (`-e model`, default Gemma4E4B), matching `MemoryQualityTest`, so all three final suites run on Qwen3.
- **Baseline ×2, keep min_delta 0.01.** Measure Qwen3 dev twice (second run replay-only) to confirm GPU determinism. Drift ≥0.01 → stop and ask. No noise re-study.
- **Budgets:** Tavily 400 credits for the whole run (baseline + loop + final), 40 per evaluation. Judge soft cap 1,500 calls for the whole run. Stop and ask before exceeding either. Never self-issue `--budget-note`.
- **Base = tooling commit T**, because final worktrees are created from `config.base` and need the Qwen3-capable androidTests.
- **Benchmark frozen:** no edits to tasks, rubrics, `manifest.json`, the judge or existing judge-cache entries. Defect 4 stays.
- Landing a winner and any push are separate, later decisions.

## Technical Decisions
Paths: `L`=`tools/harness-loop/loop.py`, `E`=`tools/harness-eval/evaluate.py`, `D`=`~/.local/share/grace-launcher/harness-eval`. Line numbers are explorer findings at `896751b`; re-locate before editing.

### T1 tooling changes (all defaults reproduce 20261214-e4b behaviour)
1. **`init --target-model {gemma4-e4b,gemma4-e2b,qwen3}`** (default `gemma4-e4b`) → `config.models.search` (today fixed at `L:231-237`). Ordinary iterations already pass `cfg["models"]["search"]` to evaluate (`L:673-674,1181-1186`).
2. **`init --baseline <dir>`** (default `<data-root>/baselines/current-1`, today fixed at `L:1977`). Same validation (truthy `metrics.json`, `valid`). Copies `traces/` + `metrics.json` into `candidates/00-base/eval` as today, and **also `ledger.jsonl` if present**. Tavily usage (`L:466-476`) must **include** the `00-base` ledger (today excluded). `current-1` has no ledger, so E4B usage is unchanged.
3. **`init --baseline-overlay <dir>`** (optional): copy its `tavily/*.json` into the new empty `<run>/overlay` (created at `L:1988-1992`), so loop evaluations replay baseline live results.
4. **Proposer text:** `tools/harness-loop/proposer-protocol.md:3-5,37` and `tools/harness-eval/opencode/agents/harness-proposer.md:37-39` name E4B. Make the copied run prompt name the configured target and its `--model` value. For a non-E4B target, append a scope paragraph: edits limited to code paths reached only when the selected model is that target's family (for Qwen3: `ModelPrompts.kt` Qwen branches or new Qwen-gated code), never shared or Gemma paths. Simplest acceptable approach: placeholders substituted at init copy time (`L:1986-1987`). E4B output must be byte-identical to today's text (test it).
5. **Final** (`L:479,488-490,1577-1580,1696`): host held-out stays all three models for base and frontier. Device held-out uses `--model <target>`; matrix `-e models <TargetEnum>`; attachment `-e model <TargetEnum>`; memory `-e model <TargetEnum>`. Mapping comes from E's existing name→enum table (`E:37-40`); don't duplicate it if it can be imported.
6. **Not-landable flag** in the final summary/state: for each transfer model (models other than the target among E4B/E2B), if `frontier_objective − base_objective < −min_delta`, record `landable=false` with the reasons, and print "not landable as-is" in the summary.
7. **`E --device`** guard (`E:73-78`) accepts any mapped model (still emulator-5590 and current harness only) and forwards it.
8. **`tools/harness-eval/device.py`** passes `-e model <enum>` to `DeviceEvalTest` (instrument args at `:108-125`). Serial stays `emulator-5590`, and the cert check (`f1849f41…`), `install -r` / `install -t -r` stay unchanged.
9. **Kotlin androidTest** (no main-code change):
   - `app/src/androidTest/java/com/galaxyrio/gracelauncher/assistant/eval/DeviceEvalTest.kt:36-42`: read `InstrumentationRegistry.getArguments().getString("model")`, resolve with `AssistantModel.valueOf`, default `Gemma4E4B`. Unknown name → fail clearly. Still requires an already-installed verified bundle; never download or switch.
   - `app/src/androidTest/java/com/galaxyrio/gracelauncher/assistant/AttachmentModelSmokeTest.kt:46-50`: same pattern, requiring that model to be selected and ready.
   - Follow `MemoryQualityTest.kt:84-91` as the reference pattern.
10. `tools/harness-eval/baselines.py:389,682` (E4B hard-code) stays **unchanged**. Baselines use `evaluate.py` directly (T2).

### T2 baseline flow (facts)
- `E` requires `--worktree`, `--out`; `--live-budget` defaults to 0. A replay miss with budget 0 → infra failure, `metrics.valid=false`, exit 1. Live responses persist to `<--replay-overlay>/tavily/<key>.json`; the ledger is `<out>/ledger.jsonl` (`{kind,key,credits}`).
- `L` `ensure_worktree` skips `git worktree add` if `<path>/.git` exists (`L:877-887`), so pre-creating the worktree at T is compatible with init.
- Dev judge cache: `D/dev/judge-cache` (cache keys include task, rubric, reply, evidence digest, judge model and prompt version; reuse is safe, and existing entries must not be edited).

### Judge-call accounting (soft cap 1,500)
- Baselines: count judge-call/cache entries created per evaluate run (from evaluate output if reported; otherwise count new files in `D/dev/judge-cache` and `judge-cache-resamples` before/after).
- Loop: `loop.py status` judge-call totals.
- Final: count new files in `D/heldout/judge-cache*` before/after. Keep a running total in the run notes.

### Long-running commands
Baselines, `run --phase …` and `final` can take hours. Run them with the shell tool's background mode, or `nohup … > <log> 2>&1 &`, and check logs and `loop.py status`. Don't let a foreground timeout kill them. If interrupted, use `loop.py resume`.

## Relevant Files
- `tools/harness-loop/loop.py`: init args/config/baseline/ledger/overlay, proposer copy, usage sum, final model selection, not-landable flag.
- `tools/harness-loop/proposer-protocol.md`: target placeholders and scope paragraph.
- `tools/harness-loop/tests/test_loop.py`, `test_final.py`, `conftest.py`: new and updated tests (`test_final.py:331-344,408-413,657-660` assert E4B device/matrix today; keep them as default-path tests, add Qwen3 variants).
- `tools/harness-eval/evaluate.py`: device guard.
- `tools/harness-eval/device.py`: `-e model` forwarding.
- `tools/harness-eval/opencode/agents/harness-proposer.md`: target wording.
- `tools/harness-eval/tests/test_evaluate.py:14-32` (device currently rejects Qwen3 → update to the new contract, keep the non-5590/other-harness rejections), plus device.py tests where they exist.
- `app/src/androidTest/.../assistant/eval/DeviceEvalTest.kt`, `.../assistant/AttachmentModelSmokeTest.kt`.
- `docs/harness-optimization/SPEC-harness-target-model.md` (approved spec, committed in T), this plan file (committed in T).
- Not touched: `tools/harness-eval/{scorer,judge,checks,baselines}.py`, tasks/rubrics/manifest, `app/src/main/**`, `app/src/test/**` (HostEvalTest/HostTurnModel already multi-model).

## Acceptance Criteria
- **T1:** both pytest suites pass; every new test was seen failing first (red→green recorded per R1 bullet); `assembleDebugAndroidTest` compiles; E4B default paths are unchanged (existing tests pass without changed expectations, except `test_evaluate.py` device-guard rejection of Qwen3, which the spec changes); one commit T on `work/from-7587164` containing only the T1 files + spec + this plan; no push.
- **T2:** worktree `../GraceLauncher-harness-20261216-qwen3` at T; baseline `-1` valid with Tavily ≤40; `-2` valid with 0 misses and 0 credits; |Δobjective| <0.01 (else stopped and asked); `init` done with target qwen3; `loop.py status` shows target qwen3, baseline ledger credits counted, incumbent = baseline-1 objective; `heldout/` and `authoring/` still 0755.
- **T3:** pilot and main complete (or early stop) without error; frontier recorded; Tavily ≤400; running judge total ≤1,500; permissions still 0755.
- **T4:** 5590 on Qwen3 (matrix prepare PASS, or failure reported); final complete: host held-out base vs frontier for Qwen3/E4B/E2B with deltas, Qwen3 device held-out (matched subset if misses), matrix/attachment/memory on Qwen3 with instrumentation status codes recorded; not-landable flag evaluated; summary written at `docs/harness-optimization/runs/20261216-qwen3/summary.md` (uncommitted) with Tavily credits, judge calls and timing.
- User-owned: no visual QA is required by this plan.

## Tests to Add/Run
T1 (implementer runs and owns the results):
- RED→GREEN tests (pytest, fixtures in existing `conftest.py`):
  - `init` with `--target-model qwen3` writes `models.search="qwen3"`; default stays `gemma4-e4b`.
  - `init --baseline <tmp>` reads that dir, not `current-1`; copies `ledger.jsonl`; usage includes its credits.
  - `init --baseline-overlay` seeds `<run>/overlay/tavily/*`.
  - Proposer prompt for qwen3 names Qwen3 + `--model qwen3` + scope paragraph; for E4B it is identical to the source text.
  - Ordinary iteration evaluate argv uses `--model qwen3`.
  - Final with target qwen3: device argv `--model qwen3`; matrix `-e models Qwen3_1_7B`; attachment and memory `-e model Qwen3_1_7B`; host models still all three.
  - Not-landable flag: E4B drop >0.01 → `landable=false`; within → true.
  - `evaluate.py` device accepts qwen3 on 5590; still rejects a non-5590 serial or a non-current harness.
  - `device.py` instrument argv contains `-e model Qwen3_1_7B`.
- Commands:
  - `uv run --project tools/harness-loop pytest -q`
  - `uv run --project tools/harness-eval pytest -q`
  - `ANDROID_USER_HOME=/Users/susuresh/.android JAVA_HOME=/opt/homebrew/opt/openjdk@21 bash ./gradlew :app:assembleDebugAndroidTest` (compile only; no device).
- Never run `HostEvalTest` directly.
- T2–T4: the evidence is the run's own outputs (metrics `valid`, ledgers, `loop.py status`, final outputs, instrumentation results). Planner reviews; no reruns.

## Scope Guardrails
- Never read or print `.env` or `auth.json`. Never commit anything under `D`. Keep `D/heldout` and `D/authoring` at drwxr-xr-x.
- Benchmark frozen (see above). Don't fix defect 4. Don't modify `baselines/current-1` or `g1-report.md`.
- Don't reuse or remove existing worktrees (`GraceLauncher-audit-*`, `GraceLauncher-harness-20261214-e4b*`).
- Commit T must exclude the pre-existing dirty files `handoffs/handoff-20261122-000419-assistant-memory-share.md` and `.agents/`.
- No `app/src/main` changes in T. No push. No commit of run data or summary.
- Devices: only emulator-5590, only in T4. Never install anything on or uninstall from 5558. Never touch the physical Titan. Don't restore E4B on 5590.
- JDK 21 (`/opt/homebrew/opt/openjdk@21`), `ANDROID_USER_HOME=/Users/susuresh/.android` for any Gradle call.

## Open Questions & Risks
- Device replay misses: Qwen3 on emulator CPU may issue different queries than host GPU → invalid device run. Report the matched subset as in 20261214-e4b; don't rerun without asking.
- `ModelMatrixTest` live Web calls use the embedded key outside the run ledger. Report them as unledgered.
- GPU nondeterminism may push baseline drift ≥0.01 → stop and ask (do not adjust `min_delta`).
- Proposer is Copilot Opus 5.5 (D8 config, unchanged). Iteration defaults: pilot 5, main ≤20, early stop after 6 non-promotions.
- 5590 free space: switching needs ~1 GB plus 200 MB headroom. If insufficient, stop and ask.

## Implementation Task List
Serial; each task is a separate dispatch; dependents wait for planner review.

- [x] **T1 — Tooling (TDD) + commit T.** Technical Decisions §T1 items 1–9; tests per "Tests to Add/Run". Commit message, e.g. "Make harness loop target model selectable". Report T's SHA, red/green evidence and suite results.
  - Status (2026-12-16): complete; T `72e6bac`; target-model tooling and checks recorded.
- [x] **T2 — Worktree, Qwen3 baseline ×2, init** (needs T1). From the main checkout:
  - Status (2026-12-16): complete; baseline 1.2349 ×2, drift 0; run initialized.
  - `git worktree add --detach ../GraceLauncher-harness-20261216-qwen3 <T>`
  - Baseline 1: `python3 tools/harness-eval/evaluate.py --worktree ../GraceLauncher-harness-20261216-qwen3 --model qwen3 --split dev --live-budget 40 --replay-overlay D/baselines/qwen3-<T7>-overlay --judge-cache D/dev/judge-cache --data-root D --out D/baselines/qwen3-<T7>-1` (backend default gpu; use the evaluator's documented invocation, e.g. `uv run --project tools/harness-eval` if required).
  - Baseline 2: same command with `--live-budget 0`, `--out …-2`.
  - Compare the loop objective of `-1` vs `-2` (use loop.py's objective function on both metrics files).
  - `python3 tools/harness-loop/loop.py init --run 20261216-qwen3 --base <T> --target-model qwen3 --baseline D/baselines/qwen3-<T7>-1 --baseline-overlay D/baselines/qwen3-<T7>-overlay` (same invocation style as the evaluator).
  - Then `loop.py status`.
  - Gates: baseline 1 invalid / Tavily >40 / drift ≥0.01 → stop and report.
  - Report: objectives, misses, credits, judge calls, status output.
- [x] **T3 — Loop** (needs T2): `loop.py run --run 20261216-qwen3 --phase pilot`, then `--phase main`, in the background with logs. `status` after each phase; stop if the judge running total would exceed 1,500, Tavily reaches its cap, or there is an error (use `resume` only for interruptions). Report per-iteration scores, promotions, frontier, credits, judge calls.
  - Status (2026-12-16): complete; frontier 19, dev 1.3574; promotions 1,6,8,11,17,19.
- [x] **T4 — Device prepare, final, summary** (needs T3):
  - Status (2026-12-16): complete; host Qwen3 +0.0683, landable=true; device invalid, matched subset only; prep 4/6 accepted; final suites PASS; 5590 base T/Qwen3, E4B deleted; [summary](../../docs/harness-optimization/runs/20261216-qwen3/summary.md).
  - Prepare: in a clean T checkout (the run worktree reset to T, or a fresh build), run `assembleDebug assembleDebugAndroidTest` with JDK 21 / ANDROID_USER_HOME, verify both certs are `f1849f41…`, then `adb -s emulator-5590 install -r` (app) and `install -t -r` (test).
  - Check 5590 free space, then `adb -s emulator-5590 shell am instrument -w -e modelMatrix true -e models Qwen3_1_7B -e class com.galaxyrio.gracelauncher.assistant.ModelMatrixTest com.galaxyrio.gracelauncher.test/androidx.test.runner.AndroidJUnitRunner`. Record the result.
  - Then `loop.py final --run 20261216-qwen3`. If it reports an insufficient Tavily estimate, stop and ask.
  - Write the summary per Acceptance T4 (template: `docs/harness-optimization/runs/20261214-e4b/summary.md`), uncommitted.
  - Report: deltas, landable flag, device results/status codes, final state of 5590.
