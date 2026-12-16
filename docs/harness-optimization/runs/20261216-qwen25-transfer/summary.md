# Qwen2.5 transfer measurement — Q2

Status: **COMPLETE**. Verdict: **YES**.

Base T: `72e6bac17f04ac80d813671ad412781e822b1087`; evaluator Q: `84f05009dcac0889e3a6e2d3089fe940a9239e4e`.
Frontier: Qwen3 candidate 19 plus the approved additive Qwen2.5 extension; no tuning or landing.

Bundle verified: 1,597,922,856 bytes; SHA-256 `c4a9b7289365ab80fe599b844b77ad253eb3c53fb0e5d963d699146a6f01255e`.

Objective delta: **+0.054146641108171**; YES requires > +0.01; NEUTRAL is within ±0.01.
Formula: pooled + 0.5 × all-pass − 0.1 × (mean weighted tokens / Qwen2.5 base mean − 1). Computed with `loop.py objective` on per-task rows; weighted tokens = input + 10 × output estimates.

| Metric | Base | Frontier | Delta |
| --- | ---: | ---: | ---: |
| objective | 1.052014995313964 | 1.106161636422135 | +0.054146641108171 |
| pooled | 0.824742268041237 | 0.839633447880871 | +0.014891179839634 |
| all_pass | 0.454545454545455 | 0.526315789473684 | +0.071770334928230 |
| mean_weighted_tokens | 2214.961722488038504 | 2140.311004784688976 | -74.650717703349528 |

## Per-source deltas (informational)

| Source | Tasks | Pooled base | Frontier | Δ | All-pass base | Frontier | Δ | Weighted tokens Δ |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| ATTACHMENT | 47 | 0.860360 | 0.860360 | +0.000000 | 0.595745 | 0.595745 | +0.000000 | +0.00 |
| MEMORY | 18 | 0.986111 | 0.986111 | +0.000000 | 0.944444 | 0.944444 | +0.000000 | +0.00 |
| NEWS | 12 | 0.866667 | 0.800000 | -0.066667 | 0.500000 | 0.416667 | -0.083333 | +389.67 |
| NONE | 18 | 1.000000 | 1.000000 | +0.000000 | 1.000000 | 1.000000 | +0.000000 | +0.00 |
| SOURCE_N | 13 | 0.723077 | 0.769231 | +0.046154 | 0.076923 | 0.230769 | +0.153846 | -836.08 |
| WEB | 49 | 0.806931 | 0.900990 | +0.094059 | 0.387755 | 0.653061 | +0.265306 | +55.06 |
| WIKIPEDIA | 52 | 0.717172 | 0.691919 | -0.025253 | 0.115385 | 0.134615 | +0.019231 | -232.83 |

## Validity, budgets and timing

| Run | Valid | Tasks | Misses | Tavily credits | New judge files | Wall seconds |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| base | True | 209 | 0 | 10 | 105 | 426.6 |
| frontier | True | 209 | 0 | 0 | 72 | 649.7 |

Tavily total: **10/100** ledger credits. Judge total: **177/600** new cache files (canonical + resamples; before/after snapshots retained). Cache-file accounting follows the approved plan; it does not count unsuccessful subprocess attempts. At most 35 judge tasks × 3 samples × 3 attempts per run; existing judge entries not edited.
Evaluation wall sum: 1076.2 s; bundle download/verification: 45.8 s.

Comparison: prior host Qwen3 objective 1.219965118607245 → 1.288238198558182 (Δ +0.068273079950937); E4B Δ 0; E2B Δ 0. See [Qwen3 summary](../20261216-qwen3/summary.md).

## Evidence and limits

- Patches: `docs/harness-optimization/runs/20261216-qwen25-transfer/{qwen25-extension.patch,qwen-family.patch}` (repo root; additive extension and full app diff vs T).
- Analysis: `/Users/susuresh/.local/share/grace-launcher/harness-eval/analyses/20261216-qwen25-transfer`; logs, traces, metrics, ledger and copied overlay. `comparison.json` contains metrics/objectives only, no task payloads.
- `q2-state.json`, `q2-execution.log`, `run-q2.py`, `report-q2.py` record execution; `notes.md` retains Q1 evidence. Original report/evidence: `app/build/reports/harness-loop/20261216-qwen25-transfer/` (repo root).
- Original Qwen3 overlay was copied, never passed as the live replay output; no writes to Qwen3 run data or baselines. No benchmark/judge changes; no main-checkout app changes.
- No device/adb contact, CPU fallback, visual checks, release build, prompt tuning, commit or push. Landing requires a separate plan.

## Accounting and acceptance checks

- Judge subprocess attempts are bounded by 3 × 177 successful new samples = **≤531/600**, including retries. Exact retry count is not retained by the judge.
- base UTC: 2026-12-16T10:14:55.984150+00:00 → 2026-12-16T10:22:02.549124+00:00.
- frontier UTC: 2026-12-16T10:22:02.570188+00:00 → 2026-12-16T10:32:52.231668+00:00.
- Both runs have 209 rows and 209 traces, 0 infra errors and 0 recovered runtime errors; assertion checks passed. Retained heldout/authoring permissions are 0755; base worktree has no tracked changes.
- Native logs contain the SDK warning ‘WebGPU sampler not available, falling back to statically linked C API’ in both runs. This is sampler implementation selection, not a GPU→CPU engine retry; HostTurnModel initializes one configured GPU engine with no backend fallback.
- Source-specific risk: News pooled −0.066667 and all-pass −0.083333; Wikipedia pooled −0.025253 despite all-pass +0.019231. The approved verdict uses the aggregate objective only.
