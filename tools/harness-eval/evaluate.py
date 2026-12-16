#!/usr/bin/env python3
"""evaluate.py: run the Grace harness on a task split and score it (stdlib only).

python3 tools/harness-eval/evaluate.py --worktree <path> --split dev|heldout --model gemma4-e4b|gemma4-e2b|qwen3 \
    [--tasks id,...] [--live-budget N] [--device emulator-5590] [--replay-overlay <dir>] [--judge-cache <dir>] \
    [--backend cpu|gpu] [--harness current|vanilla] --out <dir>

Writes <out>/traces/<task>.json (every pass's input/output, calls, sources, timings) and <out>/metrics.json
(metrics + `valid` + Tavily live calls + per-task rows; the objective is always recomputed from these).
The Tavily key is read from the main checkout's .env only when --live-budget > 0 and reaches the runner only through
the TAVILY_API_KEY environment variable. It is never written anywhere.
"""

from __future__ import annotations

import argparse
import json
import os
import subprocess
import sys
import time
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import judge  # noqa: E402
import schema  # noqa: E402
import scorer  # noqa: E402

REPO = HERE.parents[1]
DATA_ROOT = Path.home() / ".local/share/grace-launcher/harness-eval"
MANIFEST = HERE / "manifest.json"
JDK21 = Path("/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home")
SDK = Path.home() / "Library/Android/sdk"
HOST_TEST = "com.galaxyrio.gracelauncher.assistant.eval.HostEvalTest"
MODELS = {  # name -> (AssistantModel enum name, catalog filename)
    "gemma4-e4b": ("Gemma4E4B", "gemma-4-E4B-it.litertlm"),
    "gemma4-e2b": ("Gemma4", "gemma-4-E2B-it.litertlm"),
    "qwen3": ("Qwen3_1_7B", "Qwen3-1.7B_dynamic_wi4b32_afp32.litertlm"),
    "qwen2.5": (
        "Qwen2_5_1_5B",
        "Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv4096.litertlm",
    ),
}
HOST_TIMEOUT_S = 6 * 3600


def parse_args(argv=None) -> argparse.Namespace:
    p = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    p.add_argument("--worktree", type=Path, required=True)
    p.add_argument("--split", choices=["dev", "heldout"], required=True)
    p.add_argument("--model", choices=sorted(MODELS), required=True)
    p.add_argument("--tasks", help="comma-separated task ids (dev only)")
    p.add_argument("--live-budget", type=int, default=0)
    p.add_argument("--device", help="adb serial; only emulator-5590 is allowed")
    p.add_argument("--out", type=Path, required=True)
    p.add_argument("--replay-overlay", type=Path)
    p.add_argument("--judge-cache", type=Path, help="default: <out>/judge-cache")
    p.add_argument(
        "--backend",
        choices=["cpu", "gpu"],
        default="gpu",
        help="host backend (G0 choice: gpu)",
    )
    p.add_argument("--harness", choices=["current", "vanilla"], default="current")
    p.add_argument("--data-root", type=Path, default=DATA_ROOT)
    p.add_argument("--manifest", type=Path, default=MANIFEST)
    p.add_argument(
        "--no-judge",
        action="store_true",
        help="skip judge criteria (they stay unscored); never valid",
    )
    a = p.parse_args(argv)
    if a.tasks and a.split != "dev":
        p.error("--tasks is dev-only")
    if a.device and a.device != "emulator-5590":
        p.error("only emulator-5590 is allowed")
    if a.device and a.harness != "current":
        p.error("the device runner only runs the current harness")
    if a.live_budget < 0:
        p.error("--live-budget must be >= 0")
    # The Gradle test JVM runs in app/, so every path handed to it must be absolute.
    for k in (
        "worktree",
        "out",
        "replay_overlay",
        "judge_cache",
        "data_root",
        "manifest",
    ):
        if getattr(a, k):
            setattr(a, k, getattr(a, k).resolve())
    if a.device and a.live_budget:
        p.error("device runs are replay-only")
    return a


def tavily_key() -> str:
    """The key from the main checkout's .env. Never logged or written."""
    for line in (REPO / ".env").read_text().splitlines():
        if line.strip().startswith("TAVILY_API_KEY="):
            return line.split("=", 1)[1].strip().strip("\"'")
    raise SystemExit("TAVILY_API_KEY missing from .env")


def select_tasks(tasks: list[dict], ids: str | None) -> list[dict]:
    if not ids:
        return tasks
    want = [i for i in ids.split(",") if i]
    missing = sorted(set(want) - {t["id"] for t in tasks})
    if missing:
        raise SystemExit(f"unknown task ids: {missing}")
    return [t for t in tasks if t["id"] in set(want)]


def gradle_env(key: str | None) -> dict:
    env = dict(os.environ)
    if JDK21.is_dir():
        env["JAVA_HOME"] = str(JDK21)
    if SDK.is_dir():
        env.setdefault("ANDROID_HOME", str(SDK))
    env.pop("TAVILY_API_KEY", None)
    if key:
        env["TAVILY_API_KEY"] = key
    return env


def host_command(
    a: argparse.Namespace, split_dir: Path, bundle: Path, task_ids: list[str] | None
) -> list[str]:
    props = {
        "harnessEval": split_dir,
        "hostModelPath": bundle,
        "hostBackend": a.backend,
        "evalOut": a.out.resolve(),
        "evalHarness": a.harness,
        "evalLiveBudget": a.live_budget,
    }
    if task_ids:
        props["evalTasks"] = ",".join(task_ids)
    if a.replay_overlay:
        props["evalOverlay"] = a.replay_overlay.resolve()
    return [
        "bash",
        "./gradlew",
        "--console=plain",
        "-q",
        ":app:testDebugUnitTest",
        "--tests",
        HOST_TEST,
        "--rerun",
        *[f"-P{k}={v}" for k, v in props.items()],
    ]


def run_host(
    a: argparse.Namespace, split_dir: Path, task_ids: list[str] | None
) -> tuple[int, str]:
    enum, filename = MODELS[a.model]
    bundle = a.data_root / "models" / f"{enum}-{filename}"
    if not bundle.is_file():
        raise SystemExit(f"model bundle missing: {bundle}")
    key = tavily_key() if a.live_budget > 0 else None
    cmd = host_command(a, split_dir, bundle, task_ids)
    log = a.out / "runner.log"
    with open(log, "w") as f:
        rc = subprocess.run(
            cmd,
            cwd=a.worktree,
            env=gradle_env(key),
            stdout=f,
            stderr=subprocess.STDOUT,
            timeout=HOST_TIMEOUT_S,
        ).returncode
    return rc, str(log)


def read_traces(out: Path, tasks: list[dict]) -> dict[str, dict | None]:
    traces = {}
    for t in tasks:
        f = out / "traces" / f"{t['id']}.json"
        try:
            traces[t["id"]] = json.loads(f.read_text())
        except (OSError, ValueError):
            traces[t["id"]] = None
    return traces


def score_all(
    tasks: list[dict],
    traces: dict,
    cache_dir: Path,
    use_judge: bool = True,
    judge_fn=None,
) -> list[dict]:
    """Scores every task. Judge calls (cache misses) run at most MAX_PARALLEL at a time; a judge failure is an infra row."""
    outcomes: dict[str, tuple[dict | None, str | None]] = {}

    def one(task):
        trace = traces.get(task["id"])
        if (
            trace is None
            or not use_judge
            or not any(c["kind"] == "judge" for c in task["criteria"])
        ):
            return task["id"], (None, None)
        try:
            return task["id"], (
                scorer.judge_task(task, trace, cache_dir, judge_fn),
                None,
            )
        except judge.JudgeError as e:
            return task["id"], (None, str(e))

    if judge_fn is None and use_judge:
        env = None

        def shared_env():
            nonlocal env
            env = env or judge.judge_env()
            return env

        judge_fn = lambda payload, ids: judge.judge_once(payload, ids, env=shared_env())  # noqa: E731
    with ThreadPoolExecutor(judge.MAX_PARALLEL) as ex:
        for tid, res in ex.map(one, tasks):
            outcomes[tid] = res
    return [
        scorer.score_task(t, traces.get(t["id"]), *outcomes[t["id"]]) for t in tasks
    ]


def finalize(
    a: argparse.Namespace,
    tasks: list[dict],
    rc: int,
    started: float,
    split_dir: Path,
    device: bool = False,
) -> dict:
    traces = read_traces(a.out, tasks)
    cache = a.judge_cache or a.out / "judge-cache"
    rows = score_all(tasks, traces, cache, use_judge=not a.no_judge)
    run_json = a.out / "run.json"
    run = json.loads(run_json.read_text()) if run_json.is_file() else {}
    manifest = scorer.verify_manifest(a.split, split_dir, a.manifest)
    metrics = scorer.aggregate(rows, int(run.get("tavily_live_calls", 0)))
    reasons = []
    if rc != 0:
        reasons.append(f"runner exit {rc}")
    if metrics["infra_errors"]:
        reasons.append(f"{metrics['infra_errors']} infra errors")
    if run.get("replay_misses"):
        reasons.append(f"{run['replay_misses']} replay misses")
    if manifest["status"] == "mismatch":
        reasons.append("manifest mismatch")
    if a.no_judge and any(c["kind"] == "judge" for t in tasks for c in t["criteria"]):
        reasons.append("judge criteria unscored")
    result = {
        **metrics,
        "valid": not reasons,
        "invalid_reasons": reasons,
        "manifest": manifest,
        "run": {
            **run,
            "split": a.split,
            "model": a.model,
            "harness": a.harness,
            "device": a.device or "host",
            "backend": "cpu" if device else a.backend,
            "wall_seconds": round(time.time() - started, 1),
        },
        "rows": rows,
    }
    (a.out / "metrics.json").write_text(json.dumps(result, indent=2))
    return result


def main(argv=None) -> int:
    a = parse_args(argv)
    started = time.time()
    split_dir = a.data_root / a.split
    tasks = select_tasks(schema.load_tasks(split_dir / "tasks.jsonl", a.split), a.tasks)
    a.out.mkdir(parents=True, exist_ok=True)
    for stale in (
        (a.out / "traces").glob("*.json") if (a.out / "traces").is_dir() else []
    ):
        stale.unlink()  # a rerun must never score an earlier run's traces
    (a.out / "run.json").unlink(missing_ok=True)
    ids = [t["id"] for t in tasks] if a.tasks else None
    if a.device:
        import device

        rc = device.run_device(a, split_dir, tasks)
    else:
        rc, _ = run_host(a, split_dir, ids)
    result = finalize(a, tasks, rc, started, split_dir, device=bool(a.device))
    print(
        json.dumps(
            {
                k: result[k]
                for k in (
                    "valid",
                    "invalid_reasons",
                    "tasks",
                    "pooled",
                    "all_pass",
                    "infra_errors",
                    "recovered_runtime_errors",
                    "tavily_live_calls",
                )
            }
        )
    )
    return 0 if result["valid"] else 1


if __name__ == "__main__":
    sys.exit(main())
