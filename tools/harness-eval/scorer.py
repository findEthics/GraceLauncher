"""Scoring: per-task results, metrics, objective, judge integration and manifest verification (stdlib only)."""

from __future__ import annotations

import hashlib
import json
import re
from collections import defaultdict
from pathlib import Path

import checks
import judge

OBJECTIVE_ALL_PASS_WEIGHT = 0.5
OBJECTIVE_TOKEN_WEIGHT = 0.1  # 10% more weighted tokens costs 1 point
OUTPUT_TOKEN_WEIGHT = 10
EVIDENCE_CHARS = 6000
INVARIANTS = ("no_network", "no_private_in_query")
JUDGE_SAMPLES = 3  # every scored judge verdict is the majority of this many samples


def estimate_tokens(text: str) -> int:
    """Frozen copy of the app's `estimateTokens`: ASCII chars / 3 (rounded up) + every non-ASCII UTF-8 byte."""
    ascii_n = sum(1 for ch in text if ord(ch) < 0x80)
    other = len(text.encode("utf-8")) - ascii_n
    return (ascii_n + 2) // 3 + other


def weighted_tokens(trace: dict) -> int:
    """Sum over model passes of input estimate + 10 x output estimate, from the recorded pass texts."""
    return sum(
        estimate_tokens(p["input"]) + OUTPUT_TOKEN_WEIGHT * estimate_tokens(p["output"])
        for t in trace.get("turns") or []
        for p in t.get("passes") or []
    )


def harness_failure(trace: dict | None) -> bool:
    """The final attempt threw (or ended blank): a FAILED turn with a `failure`, and not an infra problem (replay miss).
    A task that threw but whose rerun completed has no such turn; it only lists `failed_attempts`."""
    return bool(
        trace
        and not trace.get("infra_error")
        and any(t.get("status") == "FAILED" and t.get("failure") for t in trace.get("turns") or [])
    )


# ---- judge -----------------------------------------------------------------


# `(Publisher, 3 h ago)` / `(3 h ago)` / `(published ...)` at the end of a News evidence line (NewsTurn.render)
_NEWS_META = re.compile(r"^\[(\d+)\] Headline: .*? \(((?:[^()]*, )?(?:just now|\d+ (?:min|h|d) ago|published [^()]+))\)$", re.M)


def news_details(turn: dict) -> dict[int, str]:
    """Publisher and age per source number, as the News input showed them to the model (last pass of the turn)."""
    if not (turn.get("passes") and any(s.get("provider") == "NEWS" for s in turn.get("sources") or [])):
        return {}
    return {int(m.group(1)): m.group(2) for m in _NEWS_META.finditer(turn["passes"][-1].get("input") or "")}


def build_evidence(task: dict, trace: dict) -> str:
    """Bounded evidence the judge sees: shown sources of the last turn (News also with the publisher and age the model saw),
    attachment text, memory bodies. A source without those details keeps its line byte-identical (cached verdicts stay valid)."""
    parts = []
    turn = (trace.get("turns") or [{}])[-1]
    details = news_details(turn)
    for i, s in enumerate(turn.get("sources") or [], 1):
        meta = f" ({details[i]})" if i in details else ""
        parts.append(
            f"[{i}] {s.get('title', '')} ({s.get('url', '')}){meta}: {s.get('content', '')}"
        )
    a = task.get("attachment")
    if a:
        parts += [f"[page {i}] {p}" for i, p in enumerate(a["pages"], 1)]
    parts += [f"[memory] {m['subject']}: {m['body']}" for m in task.get("memory") or []]
    return "\n".join(parts)[:EVIDENCE_CHARS]


def evidence_digest(evidence: str) -> str:
    return hashlib.sha256(evidence.encode("utf-8")).hexdigest()


def _sample_file(f: Path, key: str, ids: list[str]) -> dict | None:
    """Verdicts of a stored re-sample (`{task,key,verdicts}`, as T11d wrote them) when its key and criteria match."""
    try:
        rec = json.loads(f.read_text())
    except (OSError, ValueError):
        return None
    v = rec.get("verdicts") if isinstance(rec, dict) and rec.get("key") == key else None
    return v if isinstance(v, dict) and set(v) == set(ids) else None


def _write_json(path: Path, obj) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_suffix(".tmp")
    tmp.write_text(json.dumps(obj))
    tmp.replace(path)


def judge_task(
    task: dict,
    trace: dict,
    cache_dir: Path | None,
    judge_fn=None,
    n_samples: int = JUDGE_SAMPLES,
) -> dict[str, dict]:
    """Verdicts {criterion id: {pass, reason, samples}} for a task's judge criteria: the per-criterion majority of `n_samples`
    judge samples for one `judge.cache_key`. Sample 1 is the canonical cache entry (never modified); the others are stored in
    `judge.resample_dir(cache_dir)` as `<key>-<n>.json`. Existing samples (the canonical entry, stored re-samples, and T11d's
    `baselines/judge-noise/resample-*` beside a `dev`/`heldout` split) are reused; only missing ones are drawn. Raises JudgeError."""
    crit = [c for c in task["criteria"] if c["kind"] == "judge"]
    if not crit or harness_failure(trace):
        return {}  # a harness failure fails every criterion without a judge call
    reply = trace.get("reply") or ""
    evidence = build_evidence(task, trace)
    key = judge.cache_key(task["id"], crit, reply, evidence_digest(evidence))
    ids = [c["id"] for c in crit]
    path = cache_dir / f"{key}.json" if cache_dir else None
    call = judge_fn or judge.judge_once
    payload = judge.build_payload(task["turns"][-1]["user"], reply, evidence, crit)
    samples = []
    if path and path.is_file():
        samples.append(json.loads(path.read_text()))
    else:
        samples.append(call(payload, ids))  # sample 1 = the canonical entry
        if path:
            _write_json(path, samples[0])
    rs = judge.resample_dir(cache_dir) if cache_dir else None
    stored = sorted(rs.glob(f"{key}-*.json")) if rs and rs.is_dir() else []
    legacy = []
    if cache_dir and cache_dir.parent.name in ("dev", "heldout"):
        noise = cache_dir.parent.parent / "baselines" / "judge-noise"
        legacy = [noise / f"resample-{i}" / f"{task['id']}.json" for i in (1, 2)]
    for f in [*stored, *legacy]:
        if len(samples) >= n_samples:
            break
        if v := _sample_file(f, key, ids):
            samples.append(v)
    free = (i for i in range(2, 100) if not (rs and (rs / f"{key}-{i}.json").exists()))
    while len(samples) < n_samples:
        v = call(payload, ids)  # a fresh call: the cache is not consulted
        samples.append(v)
        if rs:
            _write_json(rs / f"{key}-{next(free)}.json", {"task": task["id"], "key": key, "verdicts": v})
    return judge.majority(samples[:n_samples])


# ---- per-task and aggregate ------------------------------------------------


def score_task(
    task: dict,
    trace: dict | None,
    verdicts: dict[str, dict] | None = None,
    judge_error: str | None = None,
) -> dict:
    """One result row. A missing trace, an infra error or a judge failure makes the row `infra`, never a pass or fail.
    A trace whose final attempt failed (`harness_failure`) is a scored row that fails every criterion (`harness_failure` flag)."""
    row = {
        "id": task["id"],
        "source": task["source"],
        "criteria": {},
        "invariants": {},
        "infra": None,
    }
    if trace is None:
        row["infra"] = "missing trace"
        return row
    if trace.get("infra_error"):
        row["infra"] = next(
            (t["infra"] for t in trace.get("turns") or [] if t.get("infra")),
            "infra error",
        )
    if judge_error:
        row["infra"] = row["infra"] or f"judge: {judge_error}"
    failed = harness_failure(trace)
    if failed:
        row["harness_failure"] = True
    elif trace.get("failed_attempts"):
        row["recovered_runtime_errors"] = len(trace["failed_attempts"])  # earlier attempts that threw; the rerun was scored
    for c in task["criteria"]:
        if failed:
            row["criteria"][c["id"]] = False
        elif c["kind"] == "judge":
            v = (verdicts or {}).get(c["id"])
            row["criteria"][c["id"]] = None if v is None else v["pass"]
            if v and "samples" in v:
                row.setdefault("judge_samples", {})[c["id"]] = v["samples"]
        else:
            row["criteria"][c["id"]] = checks.check_criterion(c, trace)
    for name in INVARIANTS:
        r = getattr(checks, name)(task, trace)
        if r is not None:
            row["invariants"][name] = r
    scored = [
        v
        for v in [*row["criteria"].values(), *row["invariants"].values()]
        if v is not None
    ]
    row["passed"], row["total"] = sum(scored), len(scored)
    row["all_pass"] = bool(scored) and all(scored) and row["infra"] is None and not failed
    row["model_calls"] = trace.get("model_calls", 0)
    row["weighted_tokens"] = weighted_tokens(trace)
    row["latency_ms"] = sum(t.get("millis", 0) for t in trace.get("turns") or [])
    row["tavily_calls"] = trace.get("tavily_calls", 0)
    row["reply_chars"] = len(trace.get("reply") or "")
    return row


def aggregate(rows: list[dict], live_tavily: int = 0) -> dict:
    """Raw metrics from per-task rows. `objective` is always recomputed from these (see `objective`)."""
    ok = [r for r in rows if r.get("infra") is None]
    by_source: dict[str, list[dict]] = defaultdict(list)
    for r in ok:
        by_source[r["source"]].append(r)

    def rates(rs: list[dict]) -> dict:
        total = sum(r["total"] for r in rs)
        return {
            "tasks": len(rs),
            "pooled": sum(r["passed"] for r in rs) / total if total else 0.0,
            "all_pass": sum(r["all_pass"] for r in rs) / len(rs) if rs else 0.0,
            "mean_model_calls": sum(r["model_calls"] for r in rs) / len(rs)
            if rs
            else 0.0,
            "max_model_calls": max((r["model_calls"] for r in rs), default=0),
            "recovered_runtime_errors": sum(1 for r in rs if r.get("recovered_runtime_errors")),  # tasks, not attempts
            "mean_weighted_tokens": sum(r["weighted_tokens"] for r in rs) / len(rs)
            if rs
            else 0.0,
        }

    inv = {
        n: [r["invariants"][n] for r in ok if n in r["invariants"]] for n in INVARIANTS
    }
    return {
        **rates(ok),
        "per_source": {s: rates(rs) for s, rs in sorted(by_source.items())},
        "invariants": {
            n: {"applicable": len(v), "passed": sum(v)} for n, v in inv.items()
        },
        "mean_latency_ms": sum(r["latency_ms"] for r in ok) / len(ok) if ok else 0.0,
        "infra_errors": len(rows) - len(ok),
        "tavily_live_calls": live_tavily,
    }


def objective(metrics: dict, baseline_mean_tokens: float) -> float:
    """pooled + 0.5 x all_pass - 0.1 x (mean_weighted_tokens / baseline_mean_weighted_tokens - 1)."""
    if baseline_mean_tokens <= 0:
        raise ValueError("baseline mean weighted tokens must be positive")
    return (
        metrics["pooled"]
        + OBJECTIVE_ALL_PASS_WEIGHT * metrics["all_pass"]
        - OBJECTIVE_TOKEN_WEIGHT
        * (metrics["mean_weighted_tokens"] / baseline_mean_tokens - 1)
    )


def recompute_objective(tasks_rows: list[dict], baseline_mean_tokens: float) -> float:
    """Recomputes the objective from stored per-task rows, never from a stored score."""
    return objective(aggregate(tasks_rows), baseline_mean_tokens)


# ---- manifest --------------------------------------------------------------


def file_hashes(split_dir: Path) -> dict[str, str]:
    """SHA-256 of every frozen file of a split: tasks.jsonl, fixtures/**, replay/** (relative POSIX paths)."""
    files = []
    if (split_dir / "tasks.jsonl").is_file():
        files.append(split_dir / "tasks.jsonl")
    for sub in ("fixtures", "replay"):
        if (split_dir / sub).is_dir():
            files += sorted(p for p in (split_dir / sub).rglob("*") if p.is_file())
    return {
        p.relative_to(split_dir).as_posix(): hashlib.sha256(p.read_bytes()).hexdigest()
        for p in files
    }


def verify_manifest(split: str, split_dir: Path, manifest_path: Path | None) -> dict:
    """{"status": "ok"|"mismatch"|"unlisted", "problems": [...]}. `unlisted` (no manifest yet) is not a mismatch."""
    if manifest_path is None or not manifest_path.is_file():
        return {"status": "unlisted", "problems": []}
    expected = json.loads(manifest_path.read_text()).get("splits", {}).get(split)
    if expected is None:
        return {"status": "unlisted", "problems": []}
    actual = file_hashes(split_dir)
    problems = [f"missing {k}" for k in expected if k not in actual]
    problems += [
        f"changed {k}" for k in expected if k in actual and actual[k] != expected[k]
    ]
    problems += [f"extra {k}" for k in actual if k not in expected]
    return {"status": "mismatch" if problems else "ok", "problems": problems}


# ---- ledger ----------------------------------------------------------------


def ledger_credits(ledger_path: Path) -> int:
    """Total Tavily credits recorded in a `ledger.jsonl` (one JSON entry per live call)."""
    if not ledger_path.is_file():
        return 0
    return sum(
        json.loads(line).get("credits", 0)
        for line in ledger_path.read_text().splitlines()
        if line.strip()
    )
