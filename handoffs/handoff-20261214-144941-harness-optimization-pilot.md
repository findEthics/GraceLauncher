## Context
- Mastermind (planner and reviewer only, never implements) runs the approved plan `assets/plans/2026-12-13-grace-harness-optimization.md`. The plan builds a frozen `grace-eval` benchmark, then runs a loop in which a proposer agent evolves Grace's model-facing harness for Gemma 4 E4B.
- This session covered the T11b review, then G1 ("fix the judge, then go"), T11c (judge fix), T11d (judge noise) and D8 (loop scaffold, commit C, pilot round 1).

## Current state
- **Repo:**
  - branch `harness-optimization`, HEAD `1c0e1cb` = commit C, "Add harness optimization loop" (local, not pushed);
  - its parent is `1c48dc8` = commit B;
  - nothing is staged.
- **Plan:**
  - The Status block (search "Status 2026-12-13") is current up to the pilot round 1 review.
  - T11b–T14 are ticked. T14b (batched benchmark fixes, dispatch D8b) and T15 are open.
- **Benchmark (frozen):**
  - Dev current: pooled 0.9807, all-pass 0.9209, 11 failing. `min_delta` 0.0100.
  - Judge vs final labels: 29/30 on the re-check, 83.3% originally. Item 5 is a known judge error.
  - T11d judge noise: 2 of 44 verdicts flipped. The flips cancelled, so σ_judge = 0.
- **Commit C:** 18 files, all under `tools/`:
  - the T10b–T11d eval files;
  - `tools/harness-loop/**`;
  - the proposer agent;
  - the Copilot entry in `tools/harness-eval/opencode/opencode.json`.
  Tests: harness-eval 119, harness-loop 42.
- **Proposer route:** `github-copilot/claude-opus-5.5` (user exception; zllm-bedrock Opus 5.5 is policy-blocked with HTTP 400).
  - The proposer runs with `OPENCODE_DISABLE_PROJECT_CONFIG=1` and the normal opencode data dir.
  - Its sessions are archived and deleted after capture.
- **Loop run `20261214-e4b`:** status `awaiting_review` after pilot round 1.
  - Frontier: candidate `01-wiki-final-cite-reminder`. It adds "End every factual sentence with its source number" to `NO_SEARCH_WIKI` in `WebTurn.kt`, plus `WikiFinalCitationTest.kt`.
  - Score 1.4412 → 1.4525 (+0.0114). 0 Tavily credits, 1 judge call, 487 s.
  - Mastermind review:
    - 4 real gains: hwiki-006, hwiki-026, hwiki-057 and wiki-030 now cite their source.
    - 1 real regression: hwiki-039 drops the "evidence lacks Tanganyika's depth" caveat.
    - 1 scorer defect: wiki-057 abstains with "does not explicitly state", which is not in `checks.DEFAULT_ABSTAIN`.
  - The loop's worktree is `../GraceLauncher-harness-20261214-e4b` (detached at `1c0e1cb`).
- **User decisions this session:** all are recorded in the plan's Status block except the round-2 one below.
  - G1: fix the judge, then go. Accept 29/30. Measure the judge noise first.
  - Providers: the user prefers zllm-bedrock to Copilot. Only the 2026-12-14 planner session stayed on Copilot, plus the proposer as an approved exception.
    - Opus 5.5 is policy-blocked on zllm-bedrock (HTTP 400). Sonnet 5.5 works there.
    - `mastermind-implementer-sonnet-5-5` runs on zllm-bedrock.
    - The explorer and the judge run on zllm-openai.
    - The judge must not change, because the benchmark is frozen.
  - `loop.py final` stays a placeholder in commit C. T15 writes and tests it, then makes local commit D.
  - Pilot 1: keep the promotion. Add a general abstention rule to `proposer-prompt.md` before round 2.
  - The benchmark stays frozen through the pilots. Mastermind logs defects in the Status block, and T14b fixes them together before G2.
  - **New, not in the plan yet:** round 2 is executed by a fresh implementer subagent, not by the user.

## Pending tasks
- for round 2 i want the next mastermid planner session to use another implementer sub agent to go execute instead of relying on me
- Record that decision in the plan's Status block and dispatch table (for example, D8c = pilot round 2). The plan currently says the user runs rounds 2–5. Ask the user whether rounds 3–5 are dispatched the same way.
- Before dispatch, snapshot state the same way as `/private/var/folders/d4/g73rwlh56w3b712vq80zl2y40000gn/T/opencode/d8-baseline/`:
  - git HEAD, status and worktrees;
  - hashes of the judge cache, `baselines/*/metrics*.json`, `dev|heldout/tasks.jsonl`, `membership.json`, `manifest.json` and `~/.config/opencode`;
  - ledger line counts;
  - a copy of `tasks.md`;
  - the hash of `tasks-previous.md`;
  - the hash of the run's `proposer-prompt.md`.
- Dispatch pilot round 2 to a fresh `mastermind-implementer-sonnet-5-5` (D8 session `ses_d8b7cfb09ffeBvOB8UoaTN6Akz` is finished; don't reuse it):
  1. In `~/.local/share/grace-launcher/harness-eval/runs/20261214-e4b/proposer-prompt.md`, add this just above `## Before you finish` (line 70), unless it's already there. Not under `## Rules`, which lists only scaffold-enforced rules. At handoff the file was unchanged: sha `7a34aea8…`, the same as `state.json`'s `prompt_sha`.
     ```
     ## Review notes

     - Pilot 1: do not trade abstention for citations. When the evidence lacks something the question asks for, the reply must still say so.
     ```
  2. From the main checkout, run `python3 tools/harness-loop/loop.py run --run 20261214-e4b --phase pilot --prompt-note "pilot 1 review: keep abstention when adding citation rules"`. It takes about 8 min and stops at `awaiting_review`. A prompt-hash change without `--prompt-note` stops the run.
  3. Report the candidate's mechanism, gates, score and delta, ledger, wall time and files changed.
  - Constraints:
    - no commits or pushes, no device or emulator work;
    - Tavily at most 400 credits per loop run;
    - never print or log secrets, or copy `.env` or `auth.json`;
    - don't modify `~/.config/opencode/`;
    - benchmark frozen: no edits to tasks, checks, the judge or existing cache entries;
    - `heldout/` and `authoring/` permissions restored afterwards;
    - the never-stage list applies; `tasks.md` is append-only; don't touch `tasks-previous.md`;
    - wait with one long-timeout command.
- Review round 2 the way round 1 was reviewed:
  - diff the frontier and the candidate task by task (newly pass/fail, which criterion, judge vs check);
  - read the changed replies;
  - weigh the judge-noise risk (one judged flip moves the score by up to about 0.005, and `min_delta` is 0.0100);
  - log any new defects in the Status block's defect log;
  - relay the result, then stop for the user's review.
- After the pilots: D8b (T14b) fixes the logged defects by rule (entry 1: `checks.abstains` lacks "state" forms), re-freezes and re-scores the run's base and frontier from their traces. Then the user decides G2.
- After G2: the main run (at most 20 rounds), then D9 (T15). T15 writes and tests `loop.py final`, makes local commit D, runs `final`, and writes the summary and `frontier.patch`.
- Unchecked risks:
  - the candidate hasn't run on a device;
  - the proposer's own `heldout/` permission rule was never exercised (the `chmod` lock was verified);
  - whether the proposer's shell can read files outside its allowed dirs (for example, opencode's auth store) is untested;
  - the live Tavily path in the loop is untested (0 credits used);
  - `review/dev-sample.md` wasn't regenerated after T10b;
  - the held-out split wasn't re-scored after T11c.

## Key files / paths
- Plan: `assets/plans/2026-12-13-grace-harness-optimization.md`. It has the Status block, the dispatch table, the T14b/T15 blocks and the Scope Guardrails (about line 618).
- Workflow rules and approval gates: `handoffs/handoff-20261213-091713-grace-harness-optimization.md`.
- Loop code:
  - `tools/harness-loop/loop.py`, with commands `init`, `run`, `resume`, `status`, `smoke`, and the `final` placeholder;
  - `tools/harness-loop/proposer-protocol.md`;
  - `tools/harness-eval/opencode/agents/harness-proposer.md`.
- Run data: `~/.local/share/grace-launcher/harness-eval/runs/20261214-e4b/`:
  - `state.json`, `proposer-prompt.md`, `history.md`, `frontier.json`;
  - `candidates/<NN-name>/{patch.diff,report.md,eval/metrics.json,eval/traces}`.
- Benchmark artifacts under `~/.local/share/grace-launcher/harness-eval/`:
  - G1 report: `baselines/g1-report.md`, with a copy at `app/build/reports/harness-eval/g1/summary.md`;
  - `review/judge-adjudication.json`;
  - `baselines/judge-recheck.json`;
  - `baselines/judge-noise/`.
- Tests: `uv run --directory tools/harness-eval pytest -q` and `uv run --directory tools/harness-loop pytest -q`.
