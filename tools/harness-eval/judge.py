"""Judge client: one isolated `opencode run --agent harness-judge` call per task (stdlib only).

Isolation: OPENCODE_CONFIG_DIR points at tools/harness-eval/opencode (no plugins/MCP/instructions),
OPENCODE_DISABLE_CLAUDE_CODE=1, OPENCODE_DB=:memory:, --standalone, neutral empty cwd.
"""

from __future__ import annotations

import hashlib
import json
import os
import shutil
import signal
import subprocess
import tempfile
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

CONFIG_DIR = Path(__file__).resolve().parent / "opencode"
JUDGE_MODEL = "zllm-openai/openai/gpt-6-luna#xhigh"
JUDGE_AGENT = "harness-judge"
PROMPT_VERSION = (
    "v1"  # bump when agents/harness-judge.md changes: part of the cache key
)
TMP_ROOT = Path("/private/var/folders/d4/g73rwlh56w3b712vq80zl2y40000gn/T/opencode")
MAX_RETRIES = 2
MAX_PARALLEL = 4
DEFAULT_TIMEOUT_S = 300


class JudgeError(RuntimeError):
    """Persistent judge failure: the evaluation is invalid, never a silent pass/fail."""


def cache_key(
    task_id: str,
    criteria: list[dict],
    reply: str,
    evidence_digest: str,
    model: str = JUDGE_MODEL,
    prompt_version: str = PROMPT_VERSION,
) -> str:
    """SHA-256 of (task id, criterion id + text, reply, evidence digest, judge model, prompt version)."""
    blob = json.dumps(
        [
            task_id,
            [[c["id"], c["rubric"]] for c in criteria],
            reply,
            evidence_digest,
            model,
            prompt_version,
        ],
        ensure_ascii=False,
        separators=(",", ":"),
    )
    return hashlib.sha256(blob.encode("utf-8")).hexdigest()


def resample_dir(cache_dir: Path) -> Path:
    """Where samples 2-3 of a verdict are stored: beside the cache in use, so a slice cache never writes under the harness data."""
    return cache_dir.with_name(cache_dir.name + "-resamples")


def majority(samples: list[dict[str, dict]]) -> dict[str, dict]:
    """Per-criterion majority of the samples (odd count). The reason comes from the first sample that agrees; `samples` lists every pass."""
    out = {}
    for cid in samples[0]:
        votes = [s[cid]["pass"] for s in samples]
        win = sum(votes) * 2 > len(votes)
        reason = next(s[cid]["reason"] for s in samples if s[cid]["pass"] == win)
        out[cid] = {"pass": win, "reason": reason, "samples": votes}
    return out


def build_payload(task: str, reply: str, evidence: str, criteria: list[dict]) -> str:
    return json.dumps(
        {
            "task": task,
            "evidence": evidence,
            "output": reply,
            "criteria": [{"id": c["id"], "text": c["rubric"]} for c in criteria],
        },
        ensure_ascii=False,
    )


def extract_text(ndjson: str) -> str:
    """Concatenates the `text` parts of an `opencode run --format json` event stream."""
    out = []
    for line in ndjson.splitlines():
        try:
            ev = json.loads(line)
        except ValueError:
            continue
        if ev.get("type") == "text":
            out.append(ev.get("part", {}).get("text", ""))
    return "".join(out)


def parse_response(text: str, criterion_ids: list[str]) -> dict[str, dict]:
    """Validates {"criteria":[{"id","pass","reason"}]} covering exactly the requested ids; returns id -> verdict."""
    obj = json.loads(text.strip())
    rows = obj["criteria"]
    if not isinstance(rows, list):
        raise ValueError("criteria is not a list")
    got: dict[str, dict] = {}
    for r in rows:
        if (
            not isinstance(r.get("id"), str)
            or not isinstance(r.get("pass"), bool)
            or not isinstance(r.get("reason"), str)
        ):
            raise ValueError(f"bad criterion row: {r!r}")
        if r["id"] in got:
            raise ValueError(f"duplicate id {r['id']}")
        got[r["id"]] = {"pass": r["pass"], "reason": r["reason"]}
    if set(got) != set(criterion_ids):
        raise ValueError(f"ids {sorted(got)} != {sorted(criterion_ids)}")
    return got


def judge_env(extra: dict | None = None) -> dict:
    env = {
        k: v for k, v in os.environ.items() if k in ("PATH", "HOME", "TMPDIR", "LANG")
    }
    env["OPENCODE_CONFIG_DIR"] = str(CONFIG_DIR)
    env["OPENCODE_DISABLE_CLAUDE_CODE"] = "1"
    env["OPENCODE_DB"] = ":memory:"
    env["ZLLM_TOKEN"] = (
        os.environ.get("ZLLM_TOKEN")
        or subprocess.check_output(
            ["ztoken", "token", "-n", "opencode"], text=True, timeout=30
        ).strip()
    )
    env.update(extra or {})
    return env


def run_opencode(
    args: list[str], env: dict, cwd: Path, timeout: int
) -> tuple[int, str, str]:
    """Runs opencode in its own process group; kills the whole group on timeout."""
    p = subprocess.Popen(
        ["opencode", *args],
        cwd=cwd,
        env=env,
        text=True,
        start_new_session=True,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
    )
    try:
        out, err = p.communicate(timeout=timeout)
    except subprocess.TimeoutExpired:
        os.killpg(p.pid, signal.SIGKILL)
        p.communicate()
        raise
    return p.returncode, out, err


def judge_once(
    payload: str,
    criterion_ids: list[str],
    timeout: int = DEFAULT_TIMEOUT_S,
    env: dict | None = None,
) -> dict[str, dict]:
    """One judge call with at most MAX_RETRIES retries; raises JudgeError when all attempts fail."""
    TMP_ROOT.mkdir(parents=True, exist_ok=True)
    env = env or judge_env()
    last = ""
    for _ in range(MAX_RETRIES + 1):
        cwd = Path(tempfile.mkdtemp(prefix="judge-", dir=TMP_ROOT))
        try:
            rc, out, err = run_opencode(
                [
                    "run",
                    "--standalone",
                    "--agent",
                    JUDGE_AGENT,
                    "-m",
                    JUDGE_MODEL,
                    "--format",
                    "json",
                    payload,
                ],
                env,
                cwd,
                timeout,
            )
            if rc != 0:
                last = f"exit {rc}"
                continue
            return parse_response(extract_text(out), criterion_ids)
        except (subprocess.TimeoutExpired, ValueError, KeyError, TypeError) as e:
            last = type(e).__name__
        finally:
            shutil.rmtree(cwd, ignore_errors=True)
    raise JudgeError(f"judge failed after {MAX_RETRIES + 1} attempts ({last})")


def judge_many(
    jobs: list[tuple[str, list[str]]], timeout: int = DEFAULT_TIMEOUT_S
) -> list[dict[str, dict] | JudgeError]:
    """Runs (payload, criterion_ids) jobs, at most MAX_PARALLEL at once; a failure is returned, not raised."""
    env = judge_env()

    def one(job):
        try:
            return judge_once(job[0], job[1], timeout, env)
        except JudgeError as e:
            return e

    with ThreadPoolExecutor(MAX_PARALLEL) as ex:
        return list(ex.map(one, jobs))
