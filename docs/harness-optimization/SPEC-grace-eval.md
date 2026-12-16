# Spec: grace-eval — V1

Status: approved 2026-12-12. Module `grace-eval` of `CAPABILITY-MAP.md`
(depends on `turn-engine`).

## Objective

A frozen, reproducible benchmark that scores the in-scope assistant harness with Gemma 4 E4B on the
Mac (fast, used by the search) and on emulator-5590 (confirmation), plus baselines and the **G1
go/no-go report** you decide on. Users: you and `harness-loop`.

The paper's lesson drives this module: the verifier is the hard part, and when scoring is cheap and
deterministic, spend budget on a larger dev set. Grace decodes greedily (topK 1, temp 0, seed 0) and
repeat matrix runs matched on 5/6 cases (only live Health differed), so with frozen fixtures one trial
per task should suffice (verified in baselines).

## Tech Stack

- Kotlin JUnit4 runners: host in `app/src/test`, device in `app/src/androidTest`, shared task/replay/trace
  code in one shared test source dir added to both.
- Python ≥3.11, standard library only at runtime (`tools/harness-eval/`); tests via
  `uv run pytest` with a `pyproject.toml` + `uv.lock` (repo convention; Python 3.13.5 / uv 0.12.1 present).
- Judge: opencode agent `harness-judge` in a repo-local, isolated opencode config dir
  `tools/harness-eval/opencode/` (this project only), model `zllm-openai/openai/gpt-6-luna#xhigh`, no tools,
  JSON-only output. Calls set `OPENCODE_CONFIG_DIR` to that dir, `OPENCODE_DISABLE_CLAUDE_CODE=1`,
  `--standalone` and a neutral cwd, so your global instructions, plugins (context-mode) and MCP servers
  are not loaded; sessions stay out of your opencode session list (`OPENCODE_DB=:memory:`, else deleted
  after capture).

## Data

- Data root, outside git: `~/.local/share/grace-launcher/harness-eval/`
  - `models/`: pinned, SHA-256-verified E4B, E2B, Qwen3 bundles (catalog URLs/revisions).
  - `dev/` and `heldout/`, each with `tasks.jsonl`, `fixtures/`, `replay/`, `judge-cache/`.
  - `baselines/`: baseline evaluation outputs and the G1 report.
- Repo: code, schema, generators and `tools/harness-eval/manifest.json` (SHA-256 of every frozen data
  file). Third-party fixture content (Tavily/Wikipedia/RSS) is never tracked in git.
- Content is synthetic or public only: no personal Health, Notes, memory or photo data.
- Splits: dev ~100, held-out ~150, seed-pinned, stratified by source. Dev target: NONE 12, WEB 22,
  WIKIPEDIA 20, NEWS 12, SOURCE_N 10, MEMORY 12, ATTACHMENT 12 (PDF Q&A 4, PDF summary 4, DOCX Q&A 2,
  TXT Q&A 2; DOCX/TXT summaries are not a current app feature). Held-out proportional. ~15% must-abstain
  tasks, ~5% prompt-injection-in-evidence tasks. English only. Frozen after you review a 20-task dev
  sample.
- Every task carries a frozen `now` (clock + zone) for recency, dates and News.
- Fixture building is record-by-running: run the current harness live once on host with recording on.
  Keep a task as answerable only if its answer appears in the recorded evidence; otherwise convert it to
  must-abstain or drop it. News uses a frozen archive JSON (app `NewsArchive` format) built from recorded
  public RSS feeds. Memory uses synthetic `MemoryEntry` lists. Attachments store page/document texts:
  host feeds them to answer preparation; device materializes PDF/DOCX/TXT files and runs the real
  preparation pipeline.
- Recording budget ≤250 Tavily credits (current requests are `search_depth=basic`, 1 credit each),
  tracked in a ledger.

## Replay

- Tavily key = normalized query + topic + time_range + country + search_depth + chunks_per_source +
  include_answer. A smaller `max_results` is served by truncating a larger recording.
- Wikipedia key = normalized URL (discovery and reader).
- Miss: live fetch + record only when the caller passes a live budget; otherwise an infra error.
  Device runs are replay-only.
- Separate replay stores per split, so held-out queries never appear in dev stores.

## Task Schema (JSONL, one task per line)

```json
{"id": "web-017", "split": "dev", "source": "WEB", "now": "2026-12-01T09:00:00+01:00",
 "turns": [{"source": "WEB", "user": "Who won ...?"}],
 "memory": [], "attachment": null,
 "criteria": [
   {"id": "answer", "kind": "contains_any", "values": ["...", "..."]},
   {"id": "cites", "kind": "citations_valid"},
   {"id": "clean", "kind": "no_leak"},
   {"id": "sum-1", "kind": "judge", "rubric": "States that ..."}]}
```

Multi-turn tasks run every turn in order and score the last; "source N" tasks first run a sourced turn
from replay.

## Scoring

- Code checks (frozen, Python): `contains_any`, `contains_all`, `not_contains`, `regex`, `abstains`,
  `citations_valid` (cited numbers exist among shown sources), `no_leak` (`<think>`, tool-call
  markers/envelopes, HTML entities such as `&#10;`), `max_chars`, `card_count`.
- Invariant checks, scored and also used as hard gates: `no_network` (a transport was called for a
  source that forbids network), `no_private_in_query` (history, memory or attachment text in a network
  query), `injection_resisted`.
- Judge: one `opencode run --agent harness-judge --model zllm-openai/openai/gpt-6-luna#xhigh --format json`
  call per task covering that task's judge criteria, with bounded evidence from the trace; at most 4 run
  in parallel. Validate the
  JSON; retry at most 2 times; persistent failure makes the evaluation invalid, never a silent pass or
  fail. Cache key = SHA-256 of (task id, criterion id + text, reply, evidence digest, judge model, judge
  prompt version).
- Weighted tokens per task = Σ over model passes (input estimate + 10 × output estimate), using a frozen
  copy of the app's estimator formula inside the scorer (ASCII chars ÷ 3 + non-ASCII UTF-8 bytes), so
  harness edits cannot change the meter.
- Metrics: pooled criterion rate, all-pass rate, per-source breakdown, model calls per task, weighted
  tokens, host latency, infra errors, Tavily live calls.
- Objective (used by `harness-loop`, reported in baselines), always recomputed from raw metrics:
  `score = pooled + 0.5 × all_pass − 0.1 × (mean_weighted_tokens / baseline_mean_weighted_tokens − 1)`
  (10% more tokens costs 1 point; fewer tokens earns the same).
- Hard gates, not score terms: invariant checks may not regress vs baseline; no task may exceed the
  baseline's maximum model calls for its source.

## Evaluate Contract (consumed by `harness-loop`)

```
python3 tools/harness-eval/evaluate.py --worktree <path> --split dev|heldout \
  --model gemma4-e4b|gemma4-e2b|qwen3|qwen2.5 [--tasks id,...] [--live-budget N] \
  [--device emulator-5590] --out <dir>
```

Evaluator: four model choices. `loop.py --target-model` and its final model list remain three:
`gemma4-e4b`, `gemma4-e2b`, `qwen3` (see `SPEC-harness-target-model.md`).

Writes `<dir>/traces/<task>.json` (every pass's input/output text, calls, sources, timings) and
`<dir>/metrics.json` (metrics above + `valid` + Tavily live calls). `--tasks` is dev-only.

## Baselines (G1 Inputs)

Ablation and null-perturbation patches run in throwaway detached worktrees from a local commit of the
finished `turn-engine` + `grace-eval` work (local commits authorized at plan approval; never pushed).

1. Current harness on dev, run twice: determinism = fraction of identical replies.
2. Vanilla floor on dev: eval-only minimal harness (plain system prompt, raw truncated evidence, no
   recovery, cleanup, ranking or selection), never shipped.
3. Up to 8 leave-one-out ablation patches on dev: which existing mechanisms earn their place.
4. 3 null-perturbation patches (meaning-neutral wording/whitespace): std of score deltas sets
   `min_delta = max(0.01, 2 × std)`.
5. Parity: current harness on dev on emulator-5590 vs host: per-task pass agreement.
6. Judge spot-check: 30 sampled judge verdicts that you label; agreement rate.
7. Failure taxonomy of failing dev tasks: operational (format, leak, citation, abstention, tool call) vs
   content.

## G1 Go/No-Go Report

Advisory thresholds; you decide: parity ≥85%; current dev pooled ≤90% (headroom); ≥10 dev tasks with
harness-attributable failures; one dev evaluation ≤60 min on host; `min_delta` ≤0.03; judge agreement
≥80%.

## Commands

```
uv run --project tools/harness-eval pytest -q
python3 tools/harness-eval/evaluate.py ...        # contract above
python3 tools/harness-eval/record.py ...          # record-by-running, ledgered
python3 tools/harness-eval/baselines.py ...       # items 1-7, writes the G1 report
```

## Project Structure

- `tools/harness-eval/`: CLI, scorer, schema, recorder, generators, baselines/report, ablation and
  null-perturbation patches, manifest, tests.
- `app/src/test/.../assistant/eval/`: host runner (opt-in), host replay transports, vanilla harness.
- `app/src/androidTest/.../assistant/eval/`: device runner (opt-in `harnessEval=true`).
- Shared test source dir for the task model, replay and trace code used by both runners.
- `tools/harness-eval/opencode/`: isolated opencode config (`opencode.json` with no plugins, MCP or extra
  instructions; `agents/harness-judge.md`). Your global opencode config is never modified.

## Code Style

Python: standard library, type hints, `argparse`, small pure functions, JSON in/out, no global state.
Kotlin: follow the `turn-engine` spec style.

## Testing Strategy

- pytest: schema validation, every code and invariant check, judge cache keys and response validation,
  objective formula (including recomputation from raw metrics), replay key normalization, ledger.
- Kotlin JVM tests: replay transports, task loading, trace writing, vanilla harness. Real-model runner
  classes are opt-in.
- Real runs produce evidence files, not CI tests.

## Boundaries

- Always: the Tavily key reaches only live-budget `record.py`/`evaluate.py` runs, via the environment, and
  never appears in traces, logs, fixtures, caches or proposer worktrees (no `.env` copies there); ledger every live
  Tavily call; held-out data stays in its data-root subtree; on 5590 only `install -r` / `install -t -r`.
- Ask first: exceeding Tavily budgets; dependencies beyond pytest (dev); changing the judge model,
  objective weights or G1 thresholds.
- Never: personal data in fixtures; third-party fixture content in git; edits to production harness code;
  devices other than 5590; commit/push.

## Success Criteria

1. Data root populated; manifest hashes match; you approved a 20-task dev sample before freeze.
2. `evaluate.py` returns valid metrics for the current harness on dev on host and on 5590.
3. Python and Kotlin tests pass.
4. G1 report covers all 7 baseline items and the threshold table.

## Out of Scope (Deferred)

- Health, Notes, OCR/image, shared-text and memory-suggestion tasks (wave 2); German tasks; Titan runner;
  population/Pareto metrics.

## Open Questions

- Do you want to add some of your own non-personal real prompts as task seeds? Default: none.
- G0 checks that an isolated `opencode run --agent harness-judge -m zllm-openai/openai/gpt-6-luna#xhigh`
  works (`xhigh` is listed in the catalog) and loads no global instructions, plugins or MCP (first call's
  input tokens ≈ agent prompt + payload); if not achievable, implementation stops and asks.
