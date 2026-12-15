# Capability Map: Grace Harness Optimization

Status: approved 2026-12-12 (module boundaries, dependency direction, build order).

Origin: evaluation of "Don't Train the Model, Evolve the Harness" (Niklaus, Hugging Face, 2026;
`assets/don-t-train-the-model-evolve-the-harness.pdf`), which applies Meta-Harness
(Lee et al., 2026, arXiv 2603.28052) to a frozen model. Verdict: applicable only in a narrowed,
staged form; the verifier is the guaranteed value, loop gains on 1.5-4B on-device models are unproven.

| Module id | Responsibility | Depends on |
|---|---|---|
| `turn-engine` | Behavior-preserving extraction of the in-scope model-facing turn logic (prompts, budgets, context rolling, evidence serialization; chat, Web, Wikipedia, News, source-N, memory-aware, text-attachment turns) from `AssistantController` into Android-free Kotlin with an injected model runner and backends; host LiteRT (`litertlm-jvm` 0.18.0) usable from JVM tests | - |
| `grace-eval` | Frozen benchmark: dev/held-out tasks, fixtures, Tavily/Wikipedia record-replay, scorer (code checks + project-local `harness-judge` agent), host runner, emulator-5590 runner, vanilla floor, baselines, ablations, noise and parity checks, go/no-go report | `turn-engine` |
| `harness-loop` | Meta-Harness-style search: Python scaffold adapted from MIT `meta_harness.py`, repo-local `harness-proposer` agent + protocol file, worktree/patch archive, hard gates, promotion rule, pilot + main run, final held-out/transfer/emulator report | `grace-eval` |

Build order: `turn-engine` -> `grace-eval` -> **G1: user go/no-go** -> `harness-loop`.

Module specs (repo root): `SPEC-turn-engine.md`, `SPEC-grace-eval.md`, `SPEC-harness-loop.md`.

Boundary interfaces:
- `turn-engine` -> `grace-eval`: Android-free turn API plus model-runner and backend interfaces
  (contract defined in `SPEC-turn-engine.md`).
- `grace-eval` -> `harness-loop`: an evaluate command that takes a harness worktree + split and
  emits per-task traces and a metrics JSON (contract defined in `SPEC-grace-eval.md`).
