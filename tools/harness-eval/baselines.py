#!/usr/bin/env python3
"""baselines.py: G1 baselines for the grace-eval benchmark (stdlib only; resumable, detachable).

    nohup python3 tools/harness-eval/baselines.py run --commit <commit-B> > baselines.log 2>&1 &
    python3 tools/harness-eval/baselines.py status
    python3 tools/harness-eval/baselines.py report       # rewrite g1-report.md from the finished steps
    python3 tools/harness-eval/baselines.py spotcheck    # write review/judge-spotcheck.md + baselines/judge-verdicts.json
    python3 tools/harness-eval/baselines.py rescore      # T11c: re-score every finished step from its traces with the fixed judge
    python3 tools/harness-eval/baselines.py recheck      # T11c: re-judge the 30 spot-check items against the final labels

SPEC-grace-eval "Baselines (G1 Inputs)", items 1-7, all on the dev split, host Gemma 4 E4B, replay only (no Tavily key is read):
 1. determinism   current harness twice (`current-1`, `current-2`): share of identical replies.
 2. vanilla       eval-only floor harness.
 3. ablate-*      leave-one-out patches (patches/ablate-*.patch), each in a throwaway detached worktree from <commit>.
 4. null-*        meaning-neutral patches (patches/null-*.patch): min_delta = max(0.01, 2 x sqrt(std of score deltas vs current-1 ^2 + sigma_judge^2)), sigma_judge from judge_noise.py (T11d).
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
import math
import random
import re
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
VANILLA_CREDITS = 40  # of the 250-credit recording budget, 148 were spent before T11
PATCH_CREDITS = 6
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


def min_delta(deltas: list[float], sigma_judge: float = 0.0) -> float:
    """max(0.01, 2 x sqrt(sigma_null^2 + sigma_judge^2)): sigma_null is the sample std of the null-perturbation score deltas (one delta gives 0),
    sigma_judge the std of one run's score under re-sampled judge verdicts (T11d). Independent noise sources add in variance."""
    return max(0.01, 2 * math.hypot(statistics.stdev(deltas) if len(deltas) > 1 else 0.0, sigma_judge))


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
            v(m.get("failing"), "{}") + (m.get("failing_note") or ""),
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
            "Judge agreement (final labels)",
            f">= {THRESHOLDS['judge_agreement']:.0%}",
            v(m.get("judge_agreement"), "{:.1%}") + (m.get("judge_note") or ""),
            ok(m.get("judge_agreement"), lambda x: x >= THRESHOLDS["judge_agreement"]),
        ),
    ]


def final_labels(verdicts: list[dict], user: dict[int, bool], adjudication: dict[str, dict]) -> dict[int, bool]:
    """The final label per spot-check item: the shared label where the judge and the user agreed, else the adjudicated one."""
    return {
        v["n"]: adjudication[str(v["n"])]["label"] == "PASS" if v["judge_pass"] != user[v["n"]] else v["judge_pass"]  # a disputed item must have an adjudicated label
        for v in verdicts
    }


def judge_agreement(verdicts: list[dict], user: dict[int, bool], adjudication: dict[str, dict]) -> dict:
    """Judge vs the final labels (the G1 measure). Also the raw judge-vs-user and user-vs-final agreement, and the judge's errors by criterion."""
    judge = {v["n"]: v["judge_pass"] for v in verdicts}
    final = final_labels(verdicts, user, adjudication)
    errors: dict[str, list[int]] = {}
    for v in verdicts:
        if judge[v["n"]] != final[v["n"]]:
            errors.setdefault(v["criterion"], []).append(v["n"])
    n = len(judge)
    return {
        "items": n,
        "final": sum(judge[i] == final[i] for i in judge) / n,
        "raw": sum(judge[i] == user[i] for i in judge) / n,
        "user_final": sum(user[i] == final[i] for i in judge) / n,
        "disputed": sorted(i for i in judge if judge[i] != user[i]),
        "errors": errors,
    }


def recheck_section(rc: dict, ja: dict) -> list[str]:
    """T11c re-check of the 30 items with the fixed judge; the items the fix was designed from, not an independent agreement figure."""
    changed = ", ".join(f"{r['n']} ({r['task']}/{r['criterion']}: {'PASS' if r['old'] else 'FAIL'} -> {'PASS' if r['new'] else 'FAIL'})" for r in rc["items"] if r["old"] != r["new"]) or "none"
    miss = ", ".join(f"{r['n']} ({r['task']}/{r['criterion']})" for r in rc["items"] if r["new"] != r["final"]) or "none"
    return [
        "## Judge re-check after the T11c fix (final labels)",
        "",
        f"- original judge vs final labels (T11b): {round(ja['final'] * ja['items'])}/{ja['items']} = {ja['final']:.1%}",
        f"- fixed judge vs final labels: {rc['agree']}/{len(rc['items'])} = {rc['agree'] / len(rc['items']):.1%}; this is a re-check on the items the fix was designed from, not an independent agreement figure",
        f"- verdicts changed by the fix: {changed}",
        f"- items still differing from the final labels: {miss}",
        "- Item 5 (`hweb-024`) stays a known judge error, accepted by the user: a reply that copies one source's unit-swapped outlier for one of several named measures still passes `disagree`.",
        "- Verdicts changed by the re-score outside `disagree` and News: none.",
        "",
    ]


def judge_section(ja: dict, findings: list[str]) -> list[str]:
    errs = "; ".join(f"`{k}` {len(v)} (items {', '.join(map(str, v))})" for k, v in sorted(ja["errors"].items()))
    return [
        "## Judge agreement (T11b, original judge)",
        "",
        f"- judge vs final labels: {round(ja['final'] * ja['items'])}/{ja['items']} = {ja['final']:.1%} (G1 threshold >= {THRESHOLDS['judge_agreement']:.0%})",
        f"- raw judge vs user: {round(ja['raw'] * ja['items'])}/{ja['items']}; user vs final labels: {round(ja['user_final'] * ja['items'])}/{ja['items']}",
        f"- disputed items ({len(ja['disputed'])}): {', '.join(map(str, ja['disputed']))}; final labels and rationales in `review/judge-adjudication.json`",
        f"- judge errors by criterion: {errs}",
        *[f"- {f}" for f in findings],
        "",
    ]


def noise_note(jn: dict, tid: str) -> str:
    """Marks a failing task whose judge criterion flips in the T11d re-samples as a judge-noise failure (a stable judge FAIL otherwise)."""
    fl = [p for ps in jn["flipped_pairs"].values() for p in ps if p.startswith(tid + "/")]
    if fl:
        return f"; judge-noise failure: {', '.join(sorted(set(fl)))} flips in {len(fl)} of {len(jn['flipped_pairs'])} re-samples"
    return ""


def judge_noise_section(jn: dict) -> list[str]:
    """T11d: flip rate per judged criterion of current-1 over the re-samples, the 3 scores and sigma_judge."""
    L = [
        "## Judge noise (T11d)",
        "",
        f"{jn['calls']} judge calls ({len(jn['failed_calls'])} failed) re-judged every judged task of current-1 {len(jn['flipped_pairs'])} more times, bypassing the cache; unchanged judge, prompt and parsing. Re-samples are stored under `baselines/judge-noise/`; the cache holds the canonical verdicts.",
        "",
        "| Criterion | Re-sampled verdicts | Flips | Flip rate | Flipped (task/criterion@re-sample) |",
        "|---|---|---|---|---|",
    ]
    tot_v = tot_f = 0
    for c, d in sorted(jn["per_criterion"].items()):
        tot_v, tot_f = tot_v + d["verdicts"], tot_f + d["flips"]
        L.append(f"| {c} | {d['verdicts']} | {d['flips']} | {d['flips'] / d['verdicts']:.1%} | {', '.join(d['pairs']) or '-'} |" if d["verdicts"] else f"| {c} | 0 | 0 | n/a | - |")
    L += [
        f"| all | {tot_v} | {tot_f} | {tot_f / tot_v:.1%} | |" if tot_v else "| all | 0 | 0 | n/a | |",
        "",
        "- news-022 `relevant`: " + ", ".join(f"{k} {'PASS' if v else 'FAIL'}" for k, v in jn["news-022_relevant"].items()),
        f"- scores of current-1: {', '.join(f'{k} {v:.4f}' for k, v in jn['scores'].items())}; sigma_judge = {jn['sigma_judge']:.4f}",
        "- A flip that moves one task out of and another into failing cancels in the score, so sigma_judge can be 0 while verdicts flip.",
        "",
    ]
    return L


def read_user_labels(spotcheck: Path) -> dict[int, bool]:
    """`N: PASS|FAIL` under each `## N.` heading of review/judge-spotcheck.md."""
    out = {}
    for m in re.finditer(r"^## (\d+)\. .*?^- `N: (PASS|FAIL)`", spotcheck.read_text(), re.M | re.S):
        out[int(m.group(1))] = m.group(2) == "PASS"
    return out


# ---- running -----------------------------------------------------------------------------------------------------


def only_misses(m: dict) -> bool:
    """True when a run is invalid solely because replay-only inference wrote queries the frozen fixtures lack (those rows are `infra`)."""
    return all(r.endswith(("infra errors", "replay misses")) for r in m.get("invalid_reasons", [])) and m.get("infra_errors") == (m.get("run") or {}).get("replay_misses")


def step_done(step_dir: Path) -> bool:
    """Valid run; a device run (replay-only, so CPU sampling can miss the fixtures) also counts when only replay misses invalidate it."""
    try:
        m = json.loads((step_dir / "metrics.json").read_text())
    except (OSError, ValueError):
        return False
    return bool(m.get("valid")) or ((m.get("run", {}).get("device") is not None or step_dir.name == "current-cpu") and only_misses(m))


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
    if not m.get("valid") and not step_done(out):
        raise RuntimeError(f"step {name} is not valid: {m.get('invalid_reasons')}")
    return m


def live(a, credits: int) -> list[str]:
    """Harness variants may issue search queries the frozen replay lacks; they are fetched live (key from .env, never logged) and recorded
    in a shared overlay, so no frozen fixture changes. Credits are per run; the ledger of each run is in its output directory."""
    return ["--live-budget", str(credits), "--replay-overlay", str(a.out / "overlay")]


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
        steps["vanilla"] = run_eval("vanilla", base, a, ["--harness", "vanilla", *live(a, VANILLA_CREDITS)])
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
                steps[name] = run_eval(name, w, a, live(a, PATCH_CREDITS))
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
                verdicts = scorer.judge_task(t, tr, cache, no_judge, n_samples=1)  # the canonical verdicts only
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


# ---- T11c: re-score from the stored traces with the fixed judge --------------------------------------------------


OLD = "metrics-pre-t11c.json"  # the T11b-era metrics of a step, kept beside the re-scored metrics.json


def rescored(old: dict, rows: list[dict], manifest: dict) -> dict:
    """Old metrics with rows and aggregates recomputed; run facts, validity and the Tavily count are kept."""
    return {**old, **scorer.aggregate(rows, old.get("tavily_live_calls", 0)), "manifest": manifest, "rows": rows}


def recheck_items(verdicts: list[dict], new: dict[int, bool], final: dict[int, bool]) -> dict:
    """Per spot-check item: the original judge verdict, the fixed judge's, and the final label."""
    items = [{"n": v["n"], "task": v["task"], "criterion": v["criterion"], "run": v["run"], "old": v["judge_pass"], "new": new[v["n"]], "final": final[v["n"]]} for v in verdicts]
    return {"items": items, "agree": sum(i["new"] == i["final"] for i in items)}


def cmd_rescore(a) -> int:
    """Re-scores every finished step from its stored traces with the current rubrics/evidence/manifest. No model run, no Tavily."""
    import evaluate

    tasks = schema.load_tasks(a.data_root / "dev" / "tasks.jsonl", "dev")
    manifest = scorer.verify_manifest("dev", a.data_root / "dev", HERE / "manifest.json")
    if manifest["status"] != "ok":
        raise SystemExit(f"manifest check failed: {manifest['problems'][:3]}")
    cache = a.data_root / "dev" / "judge-cache"
    for d in sorted(p for p in a.out.iterdir() if (p / "metrics.json").is_file() and (p / "traces").is_dir()):
        old_f, cur_f = d / OLD, d / "metrics.json"
        if not old_f.is_file():
            shutil.copy(cur_f, old_f)
        old = json.loads(old_f.read_text())
        ids = {r["id"] for r in old["rows"]}
        mine = [t for t in tasks if t["id"] in ids]
        rows = evaluate.score_all(mine, evaluate.read_traces(d, mine), cache)
        new = rescored(old, rows, manifest)
        cur_f.write_text(json.dumps(new, indent=2))
        print(f"[{d.name}] pooled {old['pooled']:.4f} -> {new['pooled']:.4f}, all-pass {old['all_pass']:.4f} -> {new['all_pass']:.4f}, infra {old['infra_errors']} -> {new['infra_errors']}", flush=True)
    return 0


def cmd_recheck(a) -> int:
    """Re-judges the 30 spot-check items with the fixed judge (traces + cache) and compares with the final labels."""
    import evaluate

    tasks = {t["id"]: t for t in schema.load_tasks(a.data_root / "dev" / "tasks.jsonl", "dev")}
    verdicts = json.loads((a.out / "judge-verdicts.json").read_text())
    user = read_user_labels(a.data_root / "review" / "judge-spotcheck.md")
    adj = json.loads((a.data_root / "review" / "judge-adjudication.json").read_text())["final"]
    cache = a.data_root / "dev" / "judge-cache"
    new = {}
    for v in verdicts:
        t = tasks[v["task"]]
        trace = json.loads((a.out / v["run"] / "traces" / f"{v['task']}.json").read_text())
        rows = evaluate.score_all([t], {t["id"]: trace}, cache)
        new[v["n"]] = rows[0]["criteria"][v["criterion"]]
    rc = recheck_items(verdicts, new, final_labels(verdicts, user, adj))
    (a.out / "judge-recheck.json").write_text(json.dumps(rc, indent=1))
    print(f"{rc['agree']}/{len(rc['items'])} items match the final labels; changed:", [i["n"] for i in rc["items"] if i["old"] != i["new"]])
    return 0


def score_of(m: dict, base_tokens: float) -> float:
    return scorer.objective(scorer.aggregate(m["rows"]), base_tokens)


def live_credits(out: Path) -> int:
    return sum(json.loads(l)["credits"] for f in out.glob("*/ledger.jsonl") if not f.parent.name.endswith("-failed-nolive") for l in f.read_text().splitlines() if l.strip())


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
    adj_file = a.data_root / "review" / "judge-adjudication.json"
    labels_file = a.data_root / "review" / "judge-spotcheck.md"
    ja = None
    if adj_file.is_file() and (a.out / "judge-verdicts.json").is_file():
        adj = json.loads(adj_file.read_text())
        ja = judge_agreement(json.loads((a.out / "judge-verdicts.json").read_text()), read_user_labels(labels_file), adj["final"])
    rc_file = a.out / "judge-recheck.json"
    rc = json.loads(rc_file.read_text()) if rc_file.is_file() else None
    old_cur = json.loads((a.out / "current-1" / OLD).read_text()) if (a.out / "current-1" / OLD).is_file() else None
    L = [
        "# G1 report: Grace harness benchmark",
        "",
        f"Host Gemma 4 E4B ({cur['run'].get('backend')}), replay only, dev split of {cur['tasks']} tasks. Judge agreement: {'measured (T11b), judge fixed and runs re-scored (T11c)' if rc else 'measured (T11b)' if ja else 'pending the user labels'}.",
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
    jn_file = a.out / "judge-noise" / "summary.json"
    jn = json.loads(jn_file.read_text()) if jn_file.is_file() else None
    sj = jn["sigma_judge"] if jn else 0.0
    md = min_delta(deltas, sj) if deltas else None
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
        "judge_agreement": ja["final"] if ja else None,
    }
    if old_cur:
        old_failing = taxonomy(tasks, old_cur["rows"], load_traces(a.out / "current-1"))
        of = old_failing["operational"] + old_failing["content"]
        gone, new = sorted(set(of) - set(failing)), sorted(set(failing) - set(of))
        measured["failing_note"] = f" (T11c re-score; {len(of)} before the judge fix. judge errors fixed: {', '.join(gone) or 'none'}; newly failing under the fixed judge: {', '.join(new) or 'none'})"
    if jn:
        noisy = [t for t in failing if noise_note(jn, t)]
        measured["failing_note"] = (measured.get("failing_note") or "") + f" (T11d: judge-noise failures, flip in the re-samples: {', '.join(noisy) or 'none'})"
    if rc:
        measured["judge_note"] = f" (original judge, T11b; fixed judge re-check {rc['agree']}/{len(rc['items'])} on the items it was designed from)"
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
        f"- null-perturbation score deltas: {[round(d, 4) for d in deltas]}; sigma_null = {statistics.stdev(deltas) if len(deltas) > 1 else 0.0:.4f}; sigma_judge = {sj:.4f}{' (T11d)' if jn else ' (not measured)'}; min_delta = max(0.01, 2 x sqrt(sigma_null^2 + sigma_judge^2)) = {md:.4f}"
        if md is not None
        else "- min_delta: no null run finished",
        "",
    ]
    if old_cur:
        L += [
            "## Re-scored baselines (T11c): old (T11b judge) vs new (fixed judge)",
            "",
            "Every run is re-scored from its stored traces; no model re-run. Only `disagree` (WEB) and News judge verdicts changed. Score uses each run's own pooled/all-pass and the current-1 token baseline. Invalid runs (device/CPU replay misses, discarded `-failed-nolive`) are shown for completeness.",
            "",
            "| Run | Pooled old -> new | All-pass old -> new | Score old -> new |",
            "|---|---|---|---|",
        ]
        for d in sorted(p for p in a.out.iterdir() if (p / OLD).is_file()):
            o, n = json.loads((d / OLD).read_text()), json.loads((d / "metrics.json").read_text())
            L.append(f"| {d.name} | {o['pooled']:.4f} -> {n['pooled']:.4f} | {o['all_pass']:.4f} -> {n['all_pass']:.4f} | {score_of(o, base_tokens):.4f} -> {score_of(n, base_tokens):.4f} |")
        L.append("")
    if jn:
        L += judge_noise_section(jn)
    L += ["## Parity (5590 CPU vs host)", ""]
    if par:
        L += [
            f"- all-pass agreement {par['agree']}/{par['tasks']} = {par['rate']:.1%}; criterion agreement {par['criterion_rate']:.1%}",
            f"- disagreeing tasks: {', '.join(par['disagree']) or 'none'}",
        ]
        cpu = load("current-cpu")
        if cpu:
            gw, cw = cur["run"].get("wall_seconds", 0), cpu["run"].get("wall_seconds", 0)
            pc, pd = parity(cur["rows"], cpu["rows"]), parity(cpu["rows"], dev["rows"])
            L += [
                "",
                "## GPU or CPU as the host backend (plan decision 16)",
                "",
                f"- host CPU run: pooled {cpu['pooled']:.4f}, all-pass {cpu['all_pass']:.4f}, wall {cw} s ({cpu['run'].get('replay_misses')} replay misses, as on the device; the GPU run has none)",
                f"- speed: GPU {gw:.0f} s vs CPU {cw:.0f} s = {cw / gw:.1f}x (rule: at least 2x)" if gw else "- speed: n/a",
                f"- GPU vs host CPU all-pass agreement {pc['agree']}/{pc['tasks']} = {pc['rate']:.1%} (disagree: {', '.join(pc['disagree']) or 'none'})",
                f"- 5590 (CPU) vs host CPU all-pass agreement {pd['agree']}/{pd['tasks']} = {pd['rate']:.1%}",
                f"- GPU repeats identically: {det:.1%} identical replies over two runs" if det is not None else "- GPU repeatability: not run",
            ]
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
            f"- `{tid}` ({t['source']}): failed {', '.join(failing_kinds(t, row))}" + (noise_note(jn, tid) if jn else "")
        )
    L += [
        "",
        "## Tavily credits",
        "",
        f"- baseline runs used {live_credits(a.out)} live credits (vanilla floor and variant runs whose queries missed the frozen replay); recording used 148 of the 250 budget.",
        "",
    ]
    if ja:
        L += judge_section(ja, json.loads(adj_file.read_text()).get("findings", []))
    if ja and rc:
        L += recheck_section(rc, ja)
    else:
        L += ["## Open items", "", "- Judge agreement (T11b): `review/judge-spotcheck.md` awaits the user's labels.", ""]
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
        ("rescore", cmd_rescore),
        ("recheck", cmd_recheck),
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
