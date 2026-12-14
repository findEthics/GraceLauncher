import json
import subprocess
import sys
from pathlib import Path

import pytest

HERE = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(HERE))
sys.path.insert(0, str(HERE.parent / "harness-eval"))
import loop  # noqa: E402

G1 = (
    "## Vanilla\n\n(score = pooled + 0.5 x all-pass - 0.1 x (tokens / current tokens - 1))\n\n"
    "- null-perturbation score deltas: [0.0]; min_delta = max(0.01, 2 x sqrt(sigma_null^2 + sigma_judge^2)) = 0.0100\n"
)


def task(i: int) -> dict:
    return {
        "id": f"web-{i:03d}", "split": "dev", "source": "WEB", "now": "2026-12-01T09:00:00+01:00",
        "turns": [{"source": "WEB", "user": f"Question number {i}?"}], "memory": [], "attachment": None,
        "criteria": [{"id": "a", "kind": "contains_any", "values": [f"Zorblax{i}Answer"]}],
    }


def row(i: int, ok: bool, calls: int = 1, tokens: int = 100) -> dict:
    return {
        "id": f"web-{i:03d}", "source": "WEB", "criteria": {"a": ok}, "invariants": {"no_network": True},
        "infra": None, "passed": 2 if ok else 1, "total": 2, "all_pass": ok, "model_calls": calls, "weighted_tokens": tokens,
        "latency_ms": 1, "tavily_calls": 0, "reply_chars": 5,
    }


def git(cwd, *a):
    return subprocess.run(["git", *a], cwd=cwd, check=True, text=True, capture_output=True).stdout


@pytest.fixture
def env(tmp_path):
    """A throwaway repo (base commit with allowlist files + mutable tests + loop.py), a data root with a dev split and baselines."""
    repo = tmp_path / "repo"
    repo.mkdir()
    git(repo, "init", "-q")
    git(repo, "config", "user.email", "t@t")
    git(repo, "config", "user.name", "t")
    for p in loop.ALLOWLIST + loop.MUTABLE_TESTS:
        f = repo / p
        f.parent.mkdir(parents=True, exist_ok=True)
        f.write_text("package x\n" if p in loop.ALLOWLIST else "package x\nclass T { @Test fun a() {}\n @Test fun b() {} }\n")
    (repo / "app/src/main/java/other.kt").parent.mkdir(parents=True, exist_ok=True)
    (repo / "app/src/main/java/other.kt").write_text("frozen\n")
    (repo / "tools/harness-loop").mkdir(parents=True)
    (repo / "tools/harness-loop/loop.py").write_text("# stand-in\n")
    git(repo, "add", "-A")
    git(repo, "commit", "-qm", "base")
    base = git(repo, "rev-parse", "HEAD").strip()
    data = tmp_path / "data"
    (data / "dev").mkdir(parents=True)
    (data / "heldout").mkdir()
    (data / "authoring").mkdir()
    (data / "heldout/tasks.jsonl").write_text("secret\n")
    (data / "dev/tasks.jsonl").write_text("\n".join(json.dumps(task(i)) for i in range(12)) + "\n")
    cur = data / "baselines/current-1"
    (cur / "traces").mkdir(parents=True)
    rows = [row(i, i >= 5) for i in range(12)]  # five failing
    (cur / "metrics.json").write_text(json.dumps({"valid": True, "rows": rows}))
    (data / "baselines/g1-report.md").write_text(G1)
    return {"repo": repo, "data": data, "base": base, "tmp": tmp_path}
