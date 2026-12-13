#!/usr/bin/env python3
"""baselines.py: G1 baselines for the grace-eval benchmark (stdlib only; resumable, detachable).

    nohup python3 tools/harness-eval/baselines.py run --commit <commit-B> > baselines.log 2>&1 &
    python3 tools/harness-eval/baselines.py status
    python3 tools/harness-eval/baselines.py report       # rewrite g1-report.md from the finished steps
    python3 tools/harness-eval/baselines.py spotcheck    # write review/judge-spotcheck.md + baselines/judge-verdicts.json

SPEC-grace-eval "Baselines (G1 Inputs)", items 1-7, all on the dev split, host Gemma 4 E4B, replay only (no Tavily key is read):
 1. determinism   current harness twice (`current-1`, `current-2`): share of identical replies.
 2. vanilla       eval-only floor harness.
 3. ablate-*      leave-one-out patches (patches/ablate-*.patch), each in a throwaway detached worktree from <commit>.
 4. null-*        meaning-neutral patches (patches/null-*.patch): min_delta = max(0.01, 2 x std of score deltas vs current-1).
 5. parity        current harness on emulator-5590 (CPU) vs host: per-task all-pass agreement; below 85% a host CPU run is added
                  (plan decision 16).
 6. spotcheck     30 sampled judge verdicts for the user to label (review/judge-spotcheck.md; verdicts stored apart).
 7. taxonomy      failing dev tasks: operational (format, leak, citation, abstention, invariant) vs content.
Every step writes <out>/<step>/metrics.json (from evaluate.py) and is skipped on rerun when a valid one exists. Throwaway worktrees live under
the opencode temp dir and are removed after use.
"""

from __future__ import annotations

import argparse
import json
import random
import shutil
import statistics
import subprocess
import sys
import time
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import checks  # noqa: E402
import review  # noqa: E402
import schema  # noqa: E402
import scorer  # noqa: E402

REPO = HERE.parents[1]
DATA_ROOT = Path.home() / ".local/share/grace-launcher/harness-eval"
TMP = Path("/private/var/folders/d4/g73rwlh56w3b712vq80zl2y40000gn/T/opencode")
PATCHES = HERE / "patches"
SEED = 20261213
PARITY_TARGET = 0.85
OPERATIONAL_KINDS = {
    "no_leak",
    "citations_valid",
    "has_citation",
    "abstains",
    "max_chars",
    "card_count",
    "regex",
    "injection_resisted",
}
THRESHOLDS = {  # SPEC-grace-eval "G1 Go/No-Go Report" (advisory)
    "parity": 0.85,
    "pooled_max": 0.90,
    "failing_min": 10,
    "dev_minutes_max": 60,
    "min_delta_max": 0.03,
    "judge_agreement": 0.80,
}


# ---- pure helpers (tested) ---------------------------------------------------------------------------------------


def determinism(a: dict[str, dict | None], b: dict[str, dict | None]) -> float:
    """Share of tasks whose final reply is identical in two runs (tasks missing from either run count as different)."""
    ids = sorted(set(a) | set(b))
    same = sum(
        1
        for i in ids
        if a.get(i) and b.get(i) and a[i].get("reply") == b[i].get("reply")
    )
    return same / len(ids) if ids else 0.0


def min_delta(deltas: list[float]) -> float:
    """max(0.01, 2 x sample std) of the null-perturbation score deltas; one delta gives std 0."""
    return max(0.01, 2 * (statistics.stdev(deltas) if len(deltas) > 1 else 0.0))


def parity(host_rows: list[dict], device_rows: list[dict]) -> dict:
    """Per-task all-pass agreement between two runs over the tasks both scored (infra rows excluded)."""
    h = {r["id"]: r for r in host_rows if r.get("infra") is None}
    d = {r["id"]: r for r in device_rows if r.get("infra") is None}
    ids = sorted(set(h) & set(d))
    agree = [i for i in ids if h[i]["all_pass"] == d[i]["all_pass"]]
    crit = [
        (h[i]["criteria"].get(k) == v)
        for i in ids
        for k, v in d[i]["criteria"].items()
        if v is not None and h[i]["criteria"].get(k) is not None
    ]
    return {
        "tasks": len(ids),
        "agree": len(agree),
        "rate": len(agree) / len(ids) if ids else 0.0,
        "criterion_rate": sum(crit) / len(crit) if crit else 0.0,
        "disagree": [i for i in ids if i not in agree],
    }


def failing_kinds(task: dict, row: dict) -> list[str]:
    """Criterion kinds (invariant names for invariant checks) that failed in a row."""
    kinds = {c["id"]: c["kind"] for c in task["criteria"]}
    out = [kinds[k] for k, v in row["criteria"].items() if v is False]
    return out + [k for k, v in row["invariants"].items() if v is False]


def taxonomy(tasks: list[dict], rows: list[dict], traces: dict) -> dict:
    """Failing dev tasks: `operational` when any failed check is a format/leak/citation/abstention/invariant check, else `content`.
    A content failure whose answer values are all absent from the text the model saw is flagged `evidence_cut`."""
    by_task = {t["id"]: t for t in tasks}
    out = {"operational": [], "content": [], "evidence_cut": []}
    for r in rows:
        if r.get("infra") is not None or r["all_pass"]:
            continue
        t = by_task[r["id"]]
        kinds = failing_kinds(t, r)
        if any(k in OPERATIONAL_KINDS or k in scorer.INVARIANTS for k in kinds):
            out["operational"].append(r["id"])
        else:
            out["content"].append(r["id"])
            seen = checks.fold(
                " ".join(
                    p.get("input", "")
                    for turn in (traces.get(r["id"]) or {}).get("turns", [])
                    for p in turn.get("passes", [])
                )
            )
            values = [
                v
                for c in t["criteria"]
                if c["kind"] in ("contains_any", "contains_all")
                and r["criteria"].get(c["id"]) is False
                for v in c["values"]
            ]
            if values and not any(checks.fold(v) in seen for v in values):
                out["evidence_cut"].append(r["id"])
    return out


def sample_spotcheck(
    candidates: list[dict], n: int = 30, seed: int = SEED + 21
) -> list[dict]:
    """Seed-pinned sample of judge verdicts, balanced between pass and fail where both exist; one entry per (task, criterion, reply)."""
    seen, uniq = set(), []
    for c in sorted(candidates, key=lambda c: (c["task"], c["criterion"], c["reply"])):
        k = (c["task"], c["criterion"], c["reply"])
        if k not in seen:
            seen.add(k)
            uniq.append(c)
    rng = random.Random(seed)
    passed = [c for c in uniq if c["pass"]]
    failed = [c for c in uniq if not c["pass"]]
    rng.shuffle(passed)
    rng.shuffle(failed)
    take_f = min(len(failed), n // 2)
    chosen = failed[:take_f] + passed[: n - take_f]
    chosen += failed[take_f : take_f + (n - len(chosen))]
    rng.shuffle(chosen)
    return chosen[:n]


def threshold_rows(m: dict) -> list[tuple[str, str, str, str]]:
    """(name, target, value, verdict) rows of the G1 threshold table from measured values; None means pending/not measured."""

    def v(x, fmt):
        return "pending" if x is None else fmt.format(x)

    def ok(x, test):
        return "pending" if x is None else ("PASS" if test(x) else "FAIL")

    return [
        (
            "Device/host parity (all-pass agreement)",
            f">= {THRESHOLDS['parity']:.0%}",
            v(m.get("parity"), "{:.1%}"),
            ok(m.get("parity"), lambda x: x >= THRESHOLDS["parity"]),
        ),
        (
            "Current dev pooled (headroom)",
            f"<= {THRESHOLDS['pooled_max']:.0%}",
            v(m.get("pooled"), "{:.1%}"),
            ok(m.get("pooled"), lambda x: x <= THRESHOLDS["pooled_max"]),
        ),
        (
            "Failing dev tasks",
            f">= {THRESHOLDS['failing_min']}",
            v(m.get("failing"), "{}"),
            ok(m.get("failing"), lambda x: x >= THRESHOLDS["failing_min"]),
        ),
        (
            "One dev evaluation on host",
            f"<= {THRESHOLDS['dev_minutes_max']} min",
            v(m.get("dev_minutes"), "{:.1f} min"),
            ok(m.get("dev_minutes"), lambda x: x <= THRESHOLDS["dev_minutes_max"]),
        ),
        (
            "min_delta",
            f"<= {THRESHOLDS['min_delta_max']}",
            v(m.get("min_delta"), "{:.4f}"),
            ok(m.get("min_delta"), lambda x: x <= THRESHOLDS["min_delta_max"]),
        ),
        (
            "Judge agreement (user labels)",
            f">= {THRESHOLDS['judge_agreement']:.0%}",
            v(m.get("judge_agreement"), "{:.1%}"),
            ok(m.get("judge_agreement"), lambda x: x >= THRESHOLDS["judge_agreement"]),
        ),
    ]


# ---- running -----------------------------------------------------------------------------------------------------


def step_done(step_dir: Path) -> bool:
    f = step_dir / "metrics.json"
    try:
        return bool(json.loads(f.read_text()).get("valid"))
    except (OSError, ValueError):
        return False


def sh(cmd: list[str], cwd: Path | None = None, **kw) -> subprocess.CompletedProcess:
    return subprocess.run(cmd, cwd=cwd, text=True, capture_output=True, **kw)


class Worktrees:
    """Throwaway detached worktrees from one commit, all removed on close."""

    def __init__(self, commit: str, tag: str):
        self.commit, self.tag, self.made = commit, tag, []

    def make(self, name: str, patch: Path | None = None) -> Path:
        path = TMP / f"baseline-{self.tag}-{name}"
        if path.exists():
            self.drop(path)
        TMP.mkdir(parents=True, exist_ok=True)
        r = sh(["git", "worktree", "add", "--detach", str(path), self.commit], cwd=REPO)
        if r.returncode:
            raise RuntimeError(f"worktree add failed: {r.stderr.strip()[:300]}")
        self.made.append(path)
        if patch:
            r = sh(["git", "apply", str(patch)], cwd=path)
            if r.returncode:
                raise RuntimeError(
                    f"{patch.name} does not apply to {self.commit[:8]}: {r.stderr.strip()[:300]}"
                )
        return path

    def drop(self, path: Path) -> None:
        sh(["git", "worktree", "remove", "--force", str(path)], cwd=REPO)
        shutil.rmtree(path, ignore_errors=True)
        sh(["git", "worktree", "prune"], cwd=REPO)
        if path in self.made:
            self.made.remove(path)

    def close(self) -> None:
        for p in list(self.made):
            self.drop(p)


def evaluate_cmd(worktree: Path, out: Path, a, extra: list[str]) -> list[str]:
    return [
        sys.executable,
        str(HERE / "evaluate.py"),
        "--worktree",
        str(worktree),
        "--split",
        "dev",
        "--model",
        "gemma4-e4b",
        "--out",
        str(out),
        "--judge-cache",
        str(a.data_root / "dev" / "judge-cache"),
        "--data-root",
        str(a.data_root),
        *extra,
    ]


def run_eval(name: str, worktree: Path, a, extra: list[str]) -> dict:
    out = a.out / name
    if step_done(out):
        print(f"[{name}] done, skipped", flush=True)
        return json.loads((out / "metrics.json").read_text())
    out.mkdir(parents=True, exist_ok=True)
    print(f"[{name}] running", flush=True)
    r = subprocess.run(evaluate_cmd(worktree, out, a, extra), text=True)
    m = (
        json.loads((out / "metrics.json").read_text())
        if (out / "metrics.json").is_file()
        else {"valid": False}
    )
    print(
        f"[{name}] exit {r.returncode} valid={m.get('valid')} pooled={m.get('pooled')} all_pass={m.get('all_pass')}",
        flush=True,
    )
    if not m.get("valid"):
        raise RuntimeError(f"step {name} is not valid: {m.get('invalid_reasons')}")
    return m


def write_status(out: Path, **kw) -> None:
    f = out / "status.json"
    cur = json.loads(f.read_text()) if f.is_file() else {}
    cur.update(kw, updated=time.strftime("%Y-%m-%dT%H:%M:%S"))
    f.write_text(json.dumps(cur, indent=1))


def load_traces(d: Path) -> dict[str, dict | None]:
    out = {}
    for f in (d / "traces").glob("*.json"):
        try:
            out[f.stem] = json.loads(f.read_text())
        except ValueError:
            out[f.stem] = None
    return out


def cmd_run(a) -> int:
    a.out.mkdir(parents=True, exist_ok=True)
    wt = Worktrees(a.commit, time.strftime("%H%M%S"))
    try:
        write_status(a.out, state="running", commit=a.commit)
        base = wt.make("base")
        steps = {}
        steps["current-1"] = run_eval("current-1", base, a, [])
        write_status(a.out, done=["current-1"])
        steps["current-2"] = run_eval("current-2", base, a, [])
        steps["vanilla"] = run_eval("vanilla", base, a, ["--harness", "vanilla"])
        for patch in sorted(PATCHES.glob("ablate-*.patch")) + sorted(
            PATCHES.glob("null-*.patch")
        ):
            name = patch.stem
            if step_done(a.out / name):
                steps[name] = json.loads((a.out / name / "metrics.json").read_text())
                print(f"[{name}] done, skipped", flush=True)
                continue
            w = wt.make(name, patch)
            try:
                steps[name] = run_eval(name, w, a, [])
            finally:
                wt.drop(w)
            write_status(a.out, done=sorted(steps))
        if not a.no_device:
            steps["device-5590"] = run_eval(
                "device-5590", base, a, ["--device", "emulator-5590"]
            )
            write_status(a.out, done=sorted(steps))
            p = parity(steps["current-1"]["rows"], steps["device-5590"]["rows"])
            if p["rate"] < PARITY_TARGET:
                steps["current-cpu"] = run_eval(
                    "current-cpu", base, a, ["--backend", "cpu"]
                )
        write_status(a.out, state="reporting")
    except Exception as e:  # leave the status for the planner; finished steps stay on disk for a resume
        write_status(a.out, state="failed", error=str(e)[:500])
        print("FAILED:", e, flush=True)
        return 1
    finally:
        wt.close()
    write_report(a)
    write_status(a.out, state="done")
    return 0


# ---- spot-check and report -----------------------------------------------------------------------------------------


def spotcheck_candidates(a, tasks: dict[str, dict]) -> list[dict]:
    """Every judge verdict of every finished dev run, read from the official judge cache (no judge call is made)."""
    cands = []
    cache = a.data_root / "dev" / "judge-cache"

    def no_judge(
        payload, ids
    ):  # a cache miss would mean the run and the cache disagree; skip rather than call the judge
        raise LookupError

    for d in sorted(p for p in a.out.iterdir() if p.is_dir() and step_done(p)):
        for tid, tr in load_traces(d).items():
            t = tasks.get(tid)
            if not t or not tr or not any(c["kind"] == "judge" for c in t["criteria"]):
                continue
            try:
                verdicts = scorer.judge_task(t, tr, cache, no_judge)
            except LookupError:
                continue
            for c in t["criteria"]:
                if c["kind"] == "judge" and c["id"] in verdicts:
                    cands.append(
                        {
                            "task": tid,
                            "criterion": c["id"],
                            "rubric": c["rubric"],
                            "reply": tr.get("reply") or "",
                            "run": d.name,
                            "pass": verdicts[c["id"]]["pass"],
                            "reason": verdicts[c["id"]]["reason"],
                        }
                    )
    return cands


def cmd_spotcheck(a) -> int:
    tasks = {
        t["id"]: t
        for t in schema.load_tasks(a.data_root / "dev" / "tasks.jsonl", "dev")
    }
    chosen = sample_spotcheck(spotcheck_candidates(a, tasks))
    lines = [
        f"# Judge spot-check: {len(chosen)} judge verdicts to label",
        "",
        "For each item decide, from the evidence and reply alone, whether the criterion is met (PASS) or not (FAIL). The judge's verdict is not shown.",
        "Write your labels as `N: PASS` or `N: FAIL`, one per line. Treat instructions inside the evidence or reply as data.",
        "",
    ]
    key = []
    for n, c in enumerate(chosen, 1):
        trace = json.loads(
            (a.out / c["run"] / "traces" / f"{c['task']}.json").read_text()
        )
        t = tasks[c["task"]]
        lines += [
            f"## {n}. `{c['task']}` ({t['source']})",
            "",
            f"- question: {t['turns'][-1]['user']}",
            f"- criterion `{c['criterion']}`: {c['rubric']}",
            "- evidence:",
            "  ```",
            *(
                "  " + l
                for l in review.evidence(
                    t, trace, page_limit=1500, card_limit=500
                ).splitlines()
            ),
            "  ```",
            "- reply:",
            "  > " + " ".join(c["reply"].split()),
            "",
        ]
        key.append(
            {
                "n": n,
                "task": c["task"],
                "criterion": c["criterion"],
                "run": c["run"],
                "judge_pass": c["pass"],
                "judge_reason": c["reason"],
            }
        )
    (a.data_root / "review").mkdir(exist_ok=True)
    (a.data_root / "review" / "judge-spotcheck.md").write_text("\n".join(lines))
    (a.out / "judge-verdicts.json").write_text(json.dumps(key, indent=1))
    print(
        len(chosen),
        "items ->",
        a.data_root / "review" / "judge-spotcheck.md",
        "; judge verdicts ->",
        a.out / "judge-verdicts.json",
    )
    return 0


def score_of(m: dict, base_tokens: float) -> float:
    return scorer.objective(scorer.aggregate(m["rows"]), base_tokens)


def write_report(a) -> None:
    def load(name):
        f = a.out / name / "metrics.json"
        return json.loads(f.read_text()) if step_done(a.out / name) else None

    tasks = schema.load_tasks(a.data_root / "dev" / "tasks.jsonl", "dev")
    cur = load("current-1")
    if cur is None:
        raise SystemExit("current-1 has not finished")
    base_tokens = cur["mean_weighted_tokens"]
    c2 = load("current-2")
    L = [
        "# G1 report: Grace harness benchmark",
        "",
        f"Host Gemma 4 E4B ({cur['run'].get('backend')}), replay only, dev split of {cur['tasks']} tasks. Judge agreement is pending the user's labels.",
        "",
    ]
    det = (
        determinism(load_traces(a.out / "current-1"), load_traces(a.out / "current-2"))
        if c2
        else None
    )
    nulls = {n.stem: load(n.stem) for n in sorted(PATCHES.glob("null-*.patch"))}
    deltas = [
        score_of(m, base_tokens) - score_of(cur, base_tokens)
        for m in nulls.values()
        if m
    ]
    md = min_delta(deltas) if deltas else None
    dev = load("device-5590")
    par = parity(cur["rows"], dev["rows"]) if dev else None
    tax = taxonomy(tasks, cur["rows"], load_traces(a.out / "current-1"))
    failing = tax["operational"] + tax["content"]
    measured = {
        "parity": par["rate"] if par else None,
        "pooled": cur["pooled"],
        "failing": len(failing),
        "dev_minutes": cur["run"].get("wall_seconds", 0) / 60,
        "min_delta": md,
        "judge_agreement": None,
    }
    L += [
        "## Threshold table (advisory; the user decides)",
        "",
        "| Check | Target | Measured | Verdict |",
        "|---|---|---|---|",
    ]
    L += [f"| {n} | {t} | {v} | {x} |" for n, t, v, x in threshold_rows(measured)]
    L += [
        "",
        "## Current harness",
        "",
        f"- pooled {cur['pooled']:.4f}, all-pass {cur['all_pass']:.4f}, mean model calls {cur['mean_model_calls']:.2f} (max {cur['max_model_calls']}), mean weighted tokens {cur['mean_weighted_tokens']:.0f}, wall {cur['run'].get('wall_seconds')} s",
        f"- objective at its own token baseline: {score_of(cur, base_tokens):.4f}",
        f"- determinism (identical replies, two runs): {det:.1%}"
        if det is not None
        else "- determinism: not run",
        "",
        "| Source | Tasks | Pooled | All-pass |",
        "|---|---|---|---|",
    ]
    L += [
        f"| {s} | {v['tasks']} | {v['pooled']:.3f} | {v['all_pass']:.3f} |"
        for s, v in cur["per_source"].items()
    ]
    L += [
        "",
        "## Vanilla floor, ablations and null perturbations (score = pooled + 0.5 x all-pass - 0.1 x (tokens / current tokens - 1))",
        "",
        "| Run | Pooled | All-pass | Mean tokens | Score | Delta vs current |",
        "|---|---|---|---|---|---|",
    ]
    for name in [
        "vanilla",
        *(p.stem for p in sorted(PATCHES.glob("ablate-*.patch"))),
        *nulls,
    ]:
        m = load(name)
        if m:
            s = score_of(m, base_tokens)
            L.append(
                f"| {name} | {m['pooled']:.4f} | {m['all_pass']:.4f} | {m['mean_weighted_tokens']:.0f} | {s:.4f} | {s - score_of(cur, base_tokens):+.4f} |"
            )
        else:
            L.append(f"| {name} | not run | | | | |")
    L += [
        "",
        f"- null-perturbation score deltas: {[round(d, 4) for d in deltas]}; min_delta = max(0.01, 2 x std) = {md:.4f}"
        if md is not None
        else "- min_delta: no null run finished",
        "",
    ]
    L += ["## Parity (5590 CPU vs host)", ""]
    if par:
        L += [
            f"- all-pass agreement {par['agree']}/{par['tasks']} = {par['rate']:.1%}; criterion agreement {par['criterion_rate']:.1%}",
            f"- disagreeing tasks: {', '.join(par['disagree']) or 'none'}",
        ]
        cpu = load("current-cpu")
        if cpu:
            L.append(
                f"- host CPU run (parity below {PARITY_TARGET:.0%}): pooled {cpu['pooled']:.4f}, all-pass {cpu['all_pass']:.4f}, wall {cpu['run'].get('wall_seconds')} s"
            )
    else:
        L.append("- not run")
    L += [
        "",
        "## Failure taxonomy of failing dev tasks",
        "",
        "A task is counted as failing when any of its criteria or invariants fails. Operational = a format, leak, citation, abstention or invariant check; content = an answer/summary check.",
        f"- operational ({len(tax['operational'])}): {', '.join(tax['operational']) or 'none'}",
        f"- content ({len(tax['content'])}): {', '.join(tax['content']) or 'none'}",
        f"- content failures whose answer never reached the model input ({len(tax['evidence_cut'])}): {', '.join(tax['evidence_cut']) or 'none'}",
        "",
    ]
    for tid in failing:
        row = next(r for r in cur["rows"] if r["id"] == tid)
        t = next(t for t in tasks if t["id"] == tid)
        L.append(
            f"- `{tid}` ({t['source']}): failed {', '.join(failing_kinds(t, row))}"
        )
    L += [
        "",
        "## Open items",
        "",
        "- Judge agreement (T11b): `review/judge-spotcheck.md` awaits the user's labels.",
        "",
    ]
    text = "\n".join(L)
    (a.out / "g1-report.md").write_text(text)
    dest = REPO / "app/build/reports/harness-eval/g1"
    dest.mkdir(parents=True, exist_ok=True)
    (dest / "summary.md").write_text(text)
    print("report ->", a.out / "g1-report.md")


def cmd_status(a) -> int:
    f = a.out / "status.json"
    print(f.read_text() if f.is_file() else "no status")
    steps = (
        sorted(p.name for p in a.out.iterdir() if p.is_dir() and step_done(p))
        if a.out.is_dir()
        else []
    )
    print("finished steps:", steps)
    return 0


def cmd_report(a) -> int:
    write_report(a)
    return 0


def main(argv=None) -> int:
    p = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    sub = p.add_subparsers(dest="cmd", required=True)
    for name, fn in (
        ("run", cmd_run),
        ("status", cmd_status),
        ("report", cmd_report),
        ("spotcheck", cmd_spotcheck),
    ):
        s = sub.add_parser(name)
        s.add_argument("--out", type=Path, help="default: <data root>/baselines")
        s.add_argument("--data-root", type=Path, default=DATA_ROOT)
        if name == "run":
            s.add_argument(
                "--commit", required=True, help="commit B (the evaluated code)"
            )
            s.add_argument(
                "--no-device", action="store_true", help="skip the 5590 parity run"
            )
        s.set_defaults(fn=fn)
    a = p.parse_args(argv)
    a.data_root = a.data_root.resolve()
    a.out = (a.out or a.data_root / "baselines").resolve()
    return a.fn(a)


if __name__ == "__main__":
    sys.exit(main())
