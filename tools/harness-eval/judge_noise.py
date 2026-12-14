#!/usr/bin/env python3
"""judge_noise.py: T11d judge-noise measure on the `current-1` dev run (stdlib only; judge calls only, no model or Tavily).

    nohup python3 tools/harness-eval/judge_noise.py run > judge-noise.log 2>&1 &

Re-judges every judged task of baselines/current-1 N more times with the unchanged judge (prompt, model, parsing), bypassing the judge cache
(it is neither read nor written). Re-samples go to baselines/judge-noise/resample-<i>/<task>.json; `summary.json` holds the flip rates and the
scores of current-1 under the canonical verdicts (the cache) and under each re-sample (only the judge verdicts replaced).
"""

from __future__ import annotations

import argparse
import json
import statistics
import sys
import time
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import evaluate  # noqa: E402
import judge  # noqa: E402
import schema  # noqa: E402
import scorer  # noqa: E402

DATA_ROOT = Path.home() / ".local/share/grace-launcher/harness-eval"
RUN = "current-1"
MAX_FAIL_RATE = 0.05


# ---- pure helpers (tested) ---------------------------------------------------------------------------------------


def flips(canonical: dict[str, dict], sample: dict[str, dict]) -> list[tuple[str, str]]:
    """(task, criterion) pairs whose pass differs; pairs missing from the sample (failed call) are left out."""
    return [
        (t, c)
        for t, v in sorted(canonical.items())
        for c, x in sorted(v.items())
        if c in sample.get(t, {}) and sample[t][c]["pass"] != x["pass"]
    ]


def sigma_judge(scores: list[float]) -> float:
    """Sample std (as `baselines.min_delta` uses for the null deltas; it takes this as `sigma_judge`) of the scores under the canonical and the re-sampled verdicts."""
    return statistics.stdev(scores) if len(scores) > 1 else 0.0


# ---- run ---------------------------------------------------------------------------------------------------------


def judged_jobs(
    tasks: list[dict], traces: dict
) -> list[tuple[dict, str, str, list[str]]]:
    """(task, cache key, payload, criterion ids) of every judged task with a trace, built exactly as `scorer.judge_task` does."""
    out = []
    for t in tasks:
        crit = [c for c in t["criteria"] if c["kind"] == "judge"]
        tr = traces.get(t["id"])
        if not crit or tr is None or scorer.harness_failure(tr):
            continue
        evidence = scorer.build_evidence(t, tr)
        key = judge.cache_key(
            t["id"], crit, tr.get("reply") or "", scorer.evidence_digest(evidence)
        )
        payload = judge.build_payload(
            t["turns"][-1]["user"], tr.get("reply") or "", evidence, crit
        )
        out.append((t, key, payload, [c["id"] for c in crit]))
    return out


def call(payload: str, ids: list[str], env: dict) -> dict | str:
    """One re-sample call: judge_once (its own retries), then one more try; the error text when both fail."""
    err = ""
    for _ in range(2):
        try:
            return judge.judge_once(payload, ids, env=env)
        except judge.JudgeError as e:
            err = str(e)
    return err


def cmd_run(a) -> int:
    out = a.out / "judge-noise"
    tasks = schema.load_tasks(a.data_root / "dev" / "tasks.jsonl", "dev")
    manifest = scorer.verify_manifest(
        "dev", a.data_root / "dev", HERE / "manifest.json"
    )
    if manifest["status"] != "ok":
        raise SystemExit(f"manifest check failed: {manifest['problems'][:3]}")
    run_dir = a.out / RUN
    traces = evaluate.read_traces(run_dir, tasks)
    jobs = judged_jobs(tasks, traces)
    cache = a.data_root / "dev" / "judge-cache"
    canonical = {}
    for t, key, _, _ in jobs:
        f = cache / f"{key}.json"
        if not f.is_file():
            raise SystemExit(f"canonical verdict missing for {t['id']} ({key[:12]})")
        canonical[t["id"]] = json.loads(f.read_text())
    env = judge.judge_env()
    work = [(i, j) for i in range(1, a.samples + 1) for j in jobs]
    print(
        f"{len(jobs)} judged tasks x {a.samples} re-samples = {len(work)} judge calls",
        flush=True,
    )

    def one(item):
        i, (t, key, payload, ids) = item
        f = out / f"resample-{i}" / f"{t['id']}.json"
        if f.is_file() and "verdicts" in json.loads(f.read_text()):  # resume
            return item, json.loads(f.read_text())
        r = call(payload, ids, env)
        rec = {
            "task": t["id"],
            "key": key,
            **({"verdicts": r} if isinstance(r, dict) else {"error": r}),
        }
        f.parent.mkdir(parents=True, exist_ok=True)
        f.write_text(json.dumps(rec, indent=1))
        print(
            f"[{time.strftime('%H:%M:%S')}] resample-{i} {t['id']}: {'ok' if 'verdicts' in rec else 'FAILED ' + r}",
            flush=True,
        )
        return item, rec

    with ThreadPoolExecutor(judge.MAX_PARALLEL) as ex:
        results = list(ex.map(one, work))
    failed = [(i, j[0]["id"]) for (i, j), rec in results if "verdicts" not in rec]
    samples = {i: {} for i in range(1, a.samples + 1)}
    for (i, j), rec in results:
        if "verdicts" in rec:
            samples[i][j[0]["id"]] = rec["verdicts"]
    # score current-1 under each verdict set; a failed call keeps the canonical verdict for that task
    base_tokens = json.loads((run_dir / "metrics.json").read_text())[
        "mean_weighted_tokens"
    ]

    def score(verdicts: dict[str, dict]) -> float:
        rows = []
        for t in tasks:
            tr = traces.get(t["id"])
            v = verdicts.get(t["id"])
            rows.append(scorer.score_task(t, tr, v))
        return scorer.objective(scorer.aggregate(rows), base_tokens)

    canon_score = score(canonical)
    scores = {"canonical": canon_score}
    flip_list = {}
    for i, s in samples.items():
        merged = {**canonical, **s}
        scores[f"resample-{i}"] = score(merged)
        flip_list[i] = flips(canonical, s)
    # flip rate per criterion over all (task, criterion, re-sample) verdicts obtained
    per_crit: dict[str, dict] = {}
    for t, v in canonical.items():
        for c in v:
            d = per_crit.setdefault(c, {"verdicts": 0, "flips": 0, "pairs": []})
            for i, s in samples.items():
                if c in s.get(t, {}):
                    d["verdicts"] += 1
                    if s[t][c]["pass"] != v[c]["pass"]:
                        d["flips"] += 1
                        d["pairs"].append(f"{t}/{c}@resample-{i}")
    news022 = {
        "canonical": canonical.get("news-022", {}).get("relevant", {}).get("pass")
    }
    for i, s in samples.items():
        news022[f"resample-{i}"] = s.get("news-022", {}).get("relevant", {}).get("pass")
    summary = {
        "calls": len(work),
        "failed_calls": [{"resample": i, "task": t} for i, t in failed],
        "criteria_judged": sum(len(v) for v in canonical.values()),
        "per_criterion": per_crit,
        "flipped_pairs": {
            f"resample-{i}": [f"{t}/{c}" for t, c in fl] for i, fl in flip_list.items()
        },
        "news-022_relevant": news022,
        "scores": scores,
        "sigma_judge": sigma_judge(list(scores.values())),
    }
    (out / "summary.json").write_text(json.dumps(summary, indent=1))
    print(json.dumps(summary, indent=1), flush=True)
    if len(failed) > MAX_FAIL_RATE * len(work):
        print(
            f"STOP: {len(failed)}/{len(work)} judge calls failed (> {MAX_FAIL_RATE:.0%})",
            flush=True,
        )
        return 2
    return 0


def main(argv=None) -> int:
    p = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    p.add_argument("cmd", choices=["run"])
    p.add_argument("--data-root", type=Path, default=DATA_ROOT)
    p.add_argument("--out", type=Path, help="default: <data root>/baselines")
    p.add_argument("--samples", type=int, default=2)
    a = p.parse_args(argv)
    a.data_root = a.data_root.resolve()
    a.out = (a.out or a.data_root / "baselines").resolve()
    return cmd_run(a)


if __name__ == "__main__":
    sys.exit(main())
