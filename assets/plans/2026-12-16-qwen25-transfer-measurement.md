# Qwen2.5 transfer measurement of the 20261216-qwen3 frontier

## Overview
Measure whether the Qwen3 optimizations finalized in harness run `20261216-qwen3` (frontier candidate 19, `qwen3-wiki-topic-anchor`, patch `docs/harness-optimization/runs/20261216-qwen3/frontier.patch`) also improve **Qwen2.5 1.5B** (`AssistantModel.Qwen2_5_1_5B`). If yes, the next app release enables the patch for both Qwen models. Landing is a separate later plan.
Report folder: `app/build/reports/harness-loop/20261216-qwen25-transfer/`.
Context: `assets/plans/2026-12-15-harness-qwen3-run.md`, `docs/harness-optimization/runs/20261216-qwen3/summary.md`, `docs/harness-optimization/SPEC-harness-target-model.md`, `docs/harness-optimization/SPEC-grace-eval.md`.
Executor skill: `test-driven-development` (Q1 tooling and variant tests). No new spec: this is a measurement with a one-entry tooling extension.

## Business & UX Decisions
- **Additive extension:** Qwen2.5 keeps its existing Qwen2.5 retrieval instructions (`ModelPrompts.kt:4-23` at T) and its News "never answer from memory" rule (`:28`). The seven Qwen3 additions are applied **on top**. This is the smallest behaviour change for Qwen2.5, and it matches "the same optimizations for both Qwen models". Gemma models must stay byte-identical.
- **Held-out only** (209 tasks, host GPU), base vs frontier variant. This is comparable with the E4B/E2B/Qwen3 numbers in the qwen3 summary.
- **Verdict rule:** **YES** if frontier − base objective > **+0.01** (`min_delta`) and both runs are valid (0 replay misses after live calls; `metrics.valid=true`). **NEUTRAL** if within ±0.01. **REGRESSION** if below −0.01. Per-source changes are shown for information only. Invalid runs → no verdict; stop and ask.
- **Budgets (user-approved):** Tavily ≤ **100** credits total for both runs; judge soft cap **600** calls. Stop and ask before exceeding either.
- **GPU failure → stop and ask.** No automatic CPU fallback (Qwen2.5 on LiteRT-LM 0.18 host GPU is unverified).
- No devices: emulators, 5558 and Titan are all untouched.

## Technical Decisions
Paths: `D=~/.local/share/grace-launcher/harness-eval`, `T=72e6bac17f04ac80d813671ad412781e822b1087`, `A=app/src/main/java/com/galaxyrio/gracelauncher/assistant`.

### Q1a tooling (main checkout, branch `work/from-7587164`, TDD)
- `tools/harness-eval/evaluate.py:37-41`: add `"qwen2.5": ("Qwen2_5_1_5B", "Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv4096.litertlm")`. The CLI choices derive from it (`:49`). `HostEvalTest.kt:30-33` already resolves any catalog entry by filename suffix, so no Kotlin change is needed.
- `tools/harness-loop/loop.py` imports `MODELS` (`:37`) for `--target-model` choices (`:2774`). Keep the loop's target choices **and** `FINAL_MODELS` (`:488-492`) at the existing three, because a non-Qwen3 target would get E2B proposer text (`:2477-2483`). Use an explicit tuple, not `MODELS`.
- Update the hard-coded three-model expectations only where the new mapping breaks them (`tools/harness-loop/tests/test_final.py:229-237`, `test_target.py:117`). `tools/harness-eval/tests/test_evaluate.py:68-71` already parameterizes over `MODELS`.
- RED test first: `evaluate.py --model qwen2.5` builds a host command with the Qwen2.5 bundle path, and `loop.py --target-model qwen2.5` is rejected.
- Local commit **Q** (e.g. "Add Qwen2.5 to harness evaluator models"). Exclude unrelated dirty/untracked files. No push.

### Q1b variant patch (new worktree, not committed)
- `git worktree add --detach ../GraceLauncher-qwen25-transfer <T>`; `git apply docs/harness-optimization/runs/20261216-qwen3/frontier.patch` (from the main checkout path).
- Extend each Qwen3 check additively to Qwen2.5:
  1. `modelRetrievalInstructions`: Qwen2.5 first gets its existing Qwen2.5 instructions, then the same additions as `qwen3RetrievalInstructions` (first Wikipedia pass → `QWEN3_WIKI_TOPIC_RULE`; later Web passes → `QWEN3_CITATION_RULE`). The Qwen3 path is unchanged.
  2. `modelNewsInstructions`: Qwen2.5 arm = existing memory rule + `"\n" + QWEN3_NEWS_RELEVANCE_RULE`.
  3. `modelSavedInstructions`: Qwen2.5 also gets `QWEN3_SAVED_LEAD_CITATION_RULE`.
  4. `WebTurn.kt` FigureNote check: Qwen3 **or** Qwen2.5.
  5. `Qwen3WikiFinalNote.apply` check: Qwen3 **or** Qwen2.5.
- A small `private`/`internal` helper (e.g. `isQwen(model)`) is fine if it removes duplication. Keep the existing `Qwen3*` names, with no renames. No other code changes.
- Tests: update the patch's assertions that Qwen2.5 is **unchanged** (`ModelPromptRegressionTest`, `Qwen3NewsRelevanceRuleTest`, `Qwen3SavedLeadCitationRuleTest`, `Qwen3WikiFinalNoteTest`; frontier.patch lines ~163-168, 258-260, 283-285, 311-312) so they assert the additive Qwen2.5 behaviour (including that the existing Qwen2.5 rules are still present). Add a Qwen2.5 case to the topic/citation tests. Keep every Gemma-unchanged assertion. Red first, then green.
- Save to the report folder: `qwen25-extension.patch` (diff on top of frontier) and `qwen-family.patch` (full diff vs T, app files only).

### Q2 measurement
- **Bundle:** download `https://huggingface.co/litert-community/Qwen2.5-1.5B-Instruct/resolve/60257f9f1d00ca1f24cc5ce3b829b4139be1ca2b/Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv4096.litertlm` (no token) to `D/models/Qwen2_5_1_5B-Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv4096.litertlm`. Verify size **1,597,922,856** and SHA-256 **`c4a9b7289365ab80fe599b844b77ad253eb3c53fb0e5d963d699146a6f01255e`**. Write the `.sha256` sidecar in the same format as the existing ones. Mismatch → delete and stop.
- **Analysis dir:** `D/analyses/20261216-qwen25-transfer/`. Copy `D/runs/20261216-qwen3/overlay` → `<analysis>/overlay`. The qwen3 run's data must stay unchanged.
- **Base worktree:** `git worktree add --detach ../GraceLauncher-qwen25-base <T>` (clean T).
- **Runs** (sequential, host GPU, from the main checkout with commit Q):
  `python3 tools/harness-eval/evaluate.py --worktree <wt> --split heldout --model qwen2.5 --backend gpu --data-root D --judge-cache D/heldout/judge-cache --replay-overlay <analysis>/overlay --live-budget <remaining of 100> --out <analysis>/{base,frontier}`
  Base first with `--live-budget 100`; frontier with `100 − base ledger credits`. Use JDK 21 + `ANDROID_USER_HOME=/Users/susuresh/.android`. Run in the background with logs. Never run HostEvalTest directly.
- **Objective:** compute with loop.py's objective function and the same weights (from `D/baselines/g1-report.md`). Normalize tokens against the **Qwen2.5 base** run, as the final does per model. Mirror how `loop.py final` computes host base/frontier objectives.
- **Judge accounting:** count new files in `D/heldout/judge-cache*` before/after each run. Never edit existing entries.

## Relevant Files
- `tools/harness-eval/evaluate.py`, `tools/harness-loop/loop.py`, `tools/harness-loop/tests/{test_final,test_target}.py`, `tools/harness-eval/tests/test_evaluate.py` (Q1a).
- Worktree `../GraceLauncher-qwen25-transfer`: `$A/ModelPrompts.kt`, `$A/WebTurn.kt`, `$A/Qwen3WikiFinalNote.kt`, the patch tests under `app/src/test/java/com/galaxyrio/gracelauncher/assistant/` (Q1b).
- Report folder `app/build/reports/harness-loop/20261216-qwen25-transfer/`: `summary.md`, `comparison.json` (objectives/metrics, no task payloads), `notes.md` (commands, timings, hashes). Preserved patches: `docs/harness-optimization/runs/20261216-qwen25-transfer/{qwen25-extension.patch,qwen-family.patch}`.
- Not touched: main-checkout `app/src/**`, benchmark tasks/rubrics/manifest, judge, existing judge-cache entries, `D/runs/**`, `D/baselines/**`.

## Acceptance Criteria
- **Q1:**
  - Both pytest suites pass, and the new tests were seen red first.
  - Commit Q contains only the tooling and tests.
  - Variant worktree: the changed unit test classes went red then green.
  - `testDebugUnitTest` and `lintDebug` pass (JDK 21).
  - Gemma assertions are unchanged.
  - Both patch files are saved in the report folder.
- **Q2:**
  - The bundle's SHA is verified.
  - Base and frontier held-out runs are valid (209 tasks, 0 misses, GPU, no fallback).
  - Tavily ≤100 and judge ≤600.
  - `summary.md` contains:
    - objectives, delta, pooled/all-pass/weighted tokens;
    - a per-source delta table;
    - validity/misses, Tavily and judge counts, wall times;
    - the verdict per the rule;
    - patch paths;
    - a comparison line with the qwen3 summary's Qwen3/E4B/E2B transfer numbers.
  - The qwen3 run data is unchanged.

## Tests to Add/Run
- Q1a:
  - `cd tools/harness-eval && uv run pytest -q`
  - `cd tools/harness-loop && uv run pytest -q` (per-project cwd, as in T1).
- Q1b (in `../GraceLauncher-qwen25-transfer`; environment `JAVA_HOME=/opt/homebrew/opt/openjdk@21 ANDROID_USER_HOME=/Users/susuresh/.android`):
  - `bash ./gradlew :app:testDebugUnitTest --tests 'com.galaxyrio.gracelauncher.assistant.Qwen3*' --tests 'com.galaxyrio.gracelauncher.assistant.ModelPromptRegressionTest'`
  - Then `bash ./gradlew :app:testDebugUnitTest :app:lintDebug`.
- Q2: the run outputs themselves are the evidence. Final verification owner: the implementer per task; the planner reviews without reruns.

## Scope Guardrails
- Never read or print `.env` or `auth.json`. Never commit anything under `D` or `app/build`.
- Keep `D/heldout` and `D/authoring` at 0755.
- Don't modify or remove existing worktrees (the `-qwen3*` and `-20261214-e4b*` worktrees, `audit-*`).
- No device or adb contact. No push. No main-checkout app source changes.
- Don't touch the benchmark or the judge. Defect 4 stays.
- Don't tune prompts for Qwen2.5. This plan measures the additive extension only; failure is a valid result.

## Open Questions & Risks
- Qwen2.5 may fail to init on the LiteRT-LM 0.18 host GPU → stop and ask.
- Qwen2.5 issues many new queries, so Tavily could hit 100 → the run becomes invalid → stop and ask, with no partial verdict.
- AGENTS.md notes Qwen2.5 is "experimental, may misstate facts" (past matrix Nobel failure). Low absolute scores are expected; the verdict is relative.
- The FigureNote/WikiFinalNote reply/tool post-processing is gated per model; enabling it for Qwen2.5 is part of what is measured.

## Implementation Task List
Serial; separate dispatches; planner review between.
- [x] **Q1 — Tooling commit Q + variant patch:** Q1a then Q1b per Technical Decisions. Report Q's SHA, red/green evidence, test/lint results and the patch paths.
  - Status (2026-12-16): complete; Q `84f0500`; additive variant + `qwen-family.patch`/`qwen25-extension.patch` retained; checks recorded.
- [x] **Q2 — Bundle, held-out base + frontier, report** (needs Q1): per Technical Decisions Q2 and Acceptance Criteria. Report the verdict, numbers, budgets, timings and the summary path.
  - Status (2026-12-16): complete; valid 209×2/0 misses; 1.0520→1.1062 (+0.0541), YES; Tavily 10/100, judge 177/600 new samples; [summary](../../docs/harness-optimization/runs/20261216-qwen25-transfer/summary.md).
