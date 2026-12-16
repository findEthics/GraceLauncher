# Spec: harness-loop — V1

Status: approved 2026-12-12. Module `harness-loop` of `CAPABILITY-MAP.md`
(depends on `grace-eval`). Runs only after you pass G1.

## Objective

Run a Meta-Harness-style search (Lee et al., 2026; as applied by Niklaus, 2026) that improves the
in-scope Grace harness for a frozen target model on the `grace-eval` dev split under hard gates. Deliver a
frontier patch plus a report with held-out, cross-model transfer and emulator results. Merging the
winner into the app is a separate, later plan.

Target selection: `SPEC-harness-target-model.md` supersedes the E4B defaults below. It covers
`--target-model`, `--baseline`, `--baseline-overlay`, baseline ledger credits counting toward the
whole-run Tavily cap, and the final not-landable flag for transfer regressions.

## Tech Stack

- Python ≥3.11 standard-library scaffold `tools/harness-loop/`, adapted from the MIT-licensed
  `legal_agent_bench/meta_harness.py` in `JoelNiklaus/harness-optimization` (keep its license notice).
- Git worktree; opencode CLI v2.4.2 `opencode run --agent <name> --model <provider/model#variant>
  --format json --auto`.
- Repo-local agents in the isolated opencode config `tools/harness-eval/opencode/` (this project only; same
  isolation as the judge): `harness-proposer` (Claude Opus 5.5 via
  `zllm-bedrock/bedrock/anthropic.claude-opus-5-5`) and `harness-judge` (from `grace-eval`).
- Standalone `opencode run` sessions are outside any subagent budget guard (the budget plugin is
  currently disabled and never covered root sessions). You approved this for this experiment only, so
  the scaffold enforces its own caps.

## Preconditions

- G1 = go, and the `turn-engine`, `grace-eval` and `harness-loop` work is in local commits (authorized at
  plan approval; never pushed). Candidates are diffs against that base; a worktree cannot see
  uncommitted files.

## Loop

- Run dir `<data root>/runs/<run-id>/`: `config.json` (models, budgets, formula, `min_delta`, mutable
  allowlist), `state.json`, `frontier.json`, Tavily ledger, snapshots of the opencode config and
  `proposer-prompt.md` (hash-checked before each iteration; pilot edits logged), and
  `candidates/<n>-<name>/` with `patch.diff`, `pending_eval.json`, the proposer's JSON event stream,
  gate logs and evaluation output.
- One iteration:
  1. Reset the worktree `../GraceLauncher-harness-<run-id>` to base + incumbent patch.
  2. Launch the proposer (cwd = worktree; 90-min wall-clock cap; process-group kill on timeout).
  3. Capture the diff, run the gates, evaluate dev (host, E4B), apply the promotion rule.
- Gates (any failure rejects the candidate and is logged):
  1. The diff touches only allowlisted files, the mutable tests (no `@Test` removed), new non-test files
     under `assistant/`, or new test files.
  2. Leakage audit clean: the proposer's event stream never references held-out paths, IDs or `--split heldout`,
     and the diff's added lines contain no dev task IDs or answer-key strings (≥6 chars). Heuristic
     detection, as in the reference code, not isolation.
  3. Full `:app:testDebugUnitTest` and `:app:lintDebug` pass.
  4. Evaluation valid (no infra errors).
  5. Invariant checks not regressed vs baseline.
  6. No task exceeds the baseline's per-source maximum model calls.
- Promotion: `score(candidate) > score(incumbent) + min_delta` (from G1). Both scores are recomputed from
  stored raw metrics under the current formula; this avoids the paper's stale-weight promotion bug.
- Mutable allowlist (whole files): `ModelPrompts.kt`; the engine's prompt, budget and evidence files;
  `WebTurn.kt`; `WebSearch.kt`; `WikipediaSearch.kt`; `WikipediaContent.kt` (transports are separate,
  frozen files); `ModelText.kt`; `TokenEstimate.kt`; `NewsTurn.kt`; `NewsQuery.kt`; `SourceReference.kt`;
  `memory/MemoryRecall.kt`; `AttachmentAnswers.kt`; `AssistantChatState.kt` (context rolling/replay).
- Mutable tests (the approved short list of wording pins): `ModelPromptRegressionTest`,
  `WebToolTextTest`, `AssistantChatStateTest`, `WebFollowUpTest`, `NewsTurnTest`. The proposer may update
  expected wording but not remove test methods; every changed assertion is listed in the candidate report.
- Everything else is frozen: all other existing tests (including those pinning untrusted-evidence
  fencing, fail-closed citations, Wikipedia licensing/attribution and memory privacy),
  `AssistantTurnEngineTest`, build files, resources, transports, `AssistantController.kt`, eval and loop
  tooling, and the agents.
- Proposer protocol (`tools/harness-loop/proposer-protocol.md`, copied into the run dir as
  `proposer-prompt.md` and sent as each round's message):
  - Read the run archive and diagnose one failure mode.
  - Add exactly one mechanism on top of the incumbent.
  - No task-specific hints: no task IDs, fixture strings or answer keys.
  - Never read held-out data.
  - No extra model calls; keep every invariant.
  - Add unit tests for the mechanism.
  - Check fix and regression dev slices (≥5 tasks each) with `evaluate.py --tasks` (replay-only; the
    proposer's environment has no Tavily key).
  - Write `pending_eval.json` with `{iteration, name, hypothesis, changes, fix_tasks, regression_tasks,
    observed}`.
- Ops:
  - Each iteration's state is saved, so `resume` picks up safely after a crash.
  - Transient failures (network, timeouts) are retried up to 2 times.
  - Clean stop on proposer auth failures, an exhausted Tavily ledger (≤400 credits per run) or repeated
    gate infrastructure failures.

## Phases

- Pilot: 5 iterations. The scaffold pauses after each (`awaiting_review`) so the proposer prompt can be
  refined; every refinement is logged.
- G2: you approve the main run.
- Main: up to 20 iterations; stop early after 6 consecutive non-promotions; 3-h cap per iteration.
- Final (base vs frontier):
  - Host, held-out: E4B, plus E2B and Qwen3 for transfer.
  - Emulator-5590, held-out: E4B, replay-only.
  - On 5590 with the frontier build: `ModelMatrixTest` (`models=Gemma4E4B`), `AttachmentModelSmokeTest`,
    `MemoryQualityTest` (report).

## Outputs

- `frontier.patch` (cumulative diff vs base) and `summary.md` in
  `app/build/reports/harness-loop/<run-id>/`. The summary covers:
  - the dev frontier curve and every candidate (mechanism, gates, score);
  - promoted mechanisms with their dev deltas;
  - held-out, transfer and device deltas (pooled, all-pass, tokens, calls);
  - regression-suite results, Tavily credits and wall-clock time.
- A `tasks.md` evidence entry (repo convention).

## Commands

```
uv run --project tools/harness-loop pytest -q
python3 tools/harness-loop/loop.py init --run <id> --base <commit>
python3 tools/harness-loop/loop.py run --run <id> --phase pilot|main
python3 tools/harness-loop/loop.py resume|status --run <id>
python3 tools/harness-loop/loop.py final --run <id>
```

## Project Structure

- `tools/harness-loop/`: scaffold, gates, promotion, state machine, report, license notice, tests.
- `tools/harness-eval/opencode/agents/harness-proposer.md`: model and permissions (edit/read/shell in the
  worktree; held-out path denied; no web, subagents or skills).
- `tools/harness-loop/proposer-protocol.md`: the protocol.

## Code Style

Python standard library, type hints, `argparse` subcommands, small functions, JSON state on disk,
subprocess calls with explicit timeouts and process groups.

## Testing Strategy

- pytest covers:
  - the diff allowlist audit, leakage audit and each gate;
  - the promotion rule, including a stale-weight regression case;
  - `min_delta` handling, early stop and resume after a simulated crash at each step;
  - the ledger stop and the worktree reset.
- A dry-run mode with a stub proposer and stub evaluate exercises full iterations without models.

## Boundaries

- Always: the scaffold, not the proposer, decides promotion; caps enforced; secrets never enter the
  proposer's worktree or environment, and the scaffold scrubs known secret values from archived event
  streams; held-out data is read only by `final`.
- Ask first: raising budgets or iteration caps; proposer prompt changes after the pilot; any device
  other than 5590.
- Never: auto-merge or commit candidates; push; modify the base commit; let a candidate edit frozen
  files; install on 5558 or Titan.

## Success Criteria

1. Scaffold tests and the dry run pass.
2. Pilot: 5 iterations archived, gates enforced, leakage audit clean, pauses honored.
3. Main run completes or stops early by rule; `frontier.json` lineage is consistent with the archive.
4. Final report contains every Outputs section with actual numbers.

## Out of Scope (Deferred)

- Landing frontier mechanisms in the app (follow-up plan: TDD, review, signed release).
- Population/Pareto search; multi-model objective; Titan in the loop; proposer edits to the frozen
  fencing/citation/licensing/privacy tests; wave-2 sources.

## Open Questions

- Proposer provider: `zllm-bedrock` (default) or `github-copilot/claude-opus-5.5`.
