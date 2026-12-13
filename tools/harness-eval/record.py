#!/usr/bin/env python3
"""record.py: record-by-running for the grace-eval benchmark (stdlib only).

    python3 tools/harness-eval/record.py run   [--batch 12] [--budget 250] [--only prefix,...]   # resumable, detachable
    python3 tools/harness-eval/record.py status

Runs the shipped harness (commit-A engine) on host Gemma 4 E4B over the candidate tasks in authoring/candidates.jsonl with a live
Tavily/Wikipedia budget. Recordings go to authoring/record/overlay, traces to authoring/record/out/traces, every live Tavily call to
authoring/record/out/ledger.jsonl (the credit total across all runs). The key comes only from .env (via evaluate.tavily_key) and reaches
the Gradle child through the TAVILY_API_KEY environment variable; it is never written anywhere.
"""

from __future__ import annotations

import argparse
import json
import shutil
import subprocess
import sys
import time
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import evaluate  # noqa: E402
import scorer  # noqa: E402

AUTH = evaluate.DATA_ROOT / "authoring"
REC = AUTH / "record"
OUT = REC / "out"
STATUS = REC / "status.json"
ORDER = ["none", "mem", "att", "hatt", "news", "wiki", "hwiki", "srcn", "web", "hweb"]  # Tavily-heavy last
CANDIDATES = AUTH / "candidates.jsonl"  # `run --file candidates-hard.jsonl` records the T10a2 batch into the same overlay/traces/ledger


def candidates() -> list[dict]:
    return [json.loads(l) for l in CANDIDATES.read_text().splitlines() if l.strip()]


def stage() -> None:
    REC.mkdir(parents=True, exist_ok=True)
    (REC / "fixtures").mkdir(exist_ok=True)
    shutil.copy(AUTH / "news/archive-full.json", REC / "fixtures/news-archive.json")
    (REC / "tasks.jsonl").write_text(
        "".join(json.dumps(t, ensure_ascii=False) + "\n" for t in candidates())
    )


def done_ids() -> set[str]:
    """Tasks with a clean trace (no infra error, no failure) from an earlier batch."""
    ok = set()
    for f in (OUT / "traces").glob("*.json") if (OUT / "traces").is_dir() else []:
        t = json.loads(f.read_text())
        if not t.get("infra_error") and not any(
            x.get("failure") for x in t.get("turns", [])
        ):
            ok.add(t["task"])
    return ok


def credits() -> int:
    return scorer.ledger_credits(OUT / "ledger.jsonl")


def write_status(**kw) -> None:
    STATUS.write_text(
        json.dumps({**kw, "credits": credits(), "ts": time.strftime("%FT%T")}, indent=1)
    )


def cmd_run(a) -> int:
    global CANDIDATES
    CANDIDATES = AUTH / a.file
    stage()
    todo = [
        t["id"]
        for t in sorted(
            candidates(),
            key=lambda t: (
                ORDER.index(t["id"].split("-")[0])
                if t["id"].split("-")[0] in ORDER
                else 99
            ),
        )
    ]
    if a.only:
        pre = tuple(a.only.split(","))
        todo = [i for i in todo if i.startswith(pre)]
    have = done_ids()
    todo = [i for i in todo if i not in have]
    key = evaluate.tavily_key()
    bundle = evaluate.DATA_ROOT / "models/Gemma4E4B-gemma-4-E4B-it.litertlm"
    OUT.mkdir(parents=True, exist_ok=True)
    for n in range(0, len(todo), a.batch):
        batch = todo[n : n + a.batch]
        left = a.budget - credits()
        if left <= 0:
            write_status(state="budget_exhausted", remaining=len(todo) - n)
            print("budget exhausted; stopping", flush=True)
            return 2
        props = {
            "harnessEval": REC,
            "hostModelPath": bundle,
            "hostBackend": "gpu",
            "evalOut": OUT,
            "evalHarness": "current",
            "evalLiveBudget": left,
            "evalOverlay": REC / "overlay",
            "evalTasks": ",".join(batch),
        }
        cmd = [
            "bash",
            "./gradlew",
            "--console=plain",
            "-q",
            ":app:testDebugUnitTest",
            "--tests",
            evaluate.HOST_TEST,
            "--rerun",
            *[f"-P{k}={v}" for k, v in props.items()],
        ]
        write_status(state="running", batch=batch, remaining=len(todo) - n)
        with open(REC / "gradle.log", "a") as log:
            rc = subprocess.run(
                cmd,
                cwd=evaluate.REPO,
                env=evaluate.gradle_env(key),
                stdout=log,
                stderr=subprocess.STDOUT,
            ).returncode
        print(
            f"batch {n // a.batch + 1}: rc={rc} credits={credits()} first={batch[0]}",
            flush=True,
        )
        if rc != 0:
            write_status(state="batch_failed", batch=batch)
            print("batch failed; see", REC / "gradle.log", flush=True)
            return rc
    write_status(state="done", remaining=0)
    return 0


def cmd_status(_a) -> int:
    have = done_ids()
    print(
        json.dumps(
            {
                "traced_clean": len(have),
                "candidates": len(candidates()),
                "credits": credits(),
            }
        )
    )
    if STATUS.is_file():
        print(STATUS.read_text())
    return 0


def main(argv=None) -> int:
    p = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    sub = p.add_subparsers(dest="cmd", required=True)
    r = sub.add_parser("run")
    r.add_argument("--batch", type=int, default=12)
    r.add_argument(
        "--budget",
        type=int,
        default=250,
        help="total Tavily credits for recording (hard cap)",
    )
    r.add_argument("--only", help="comma-separated task id prefixes")
    r.add_argument("--file", default="candidates.jsonl", help="candidate file under authoring/")
    r.set_defaults(fn=cmd_run)
    s = sub.add_parser("status")
    s.set_defaults(fn=cmd_status)
    a = p.parse_args(argv)
    return a.fn(a)


if __name__ == "__main__":
    sys.exit(main())
