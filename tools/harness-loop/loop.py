#!/usr/bin/env python3
"""loop.py: Meta-Harness-style optimization loop for the Grace harness (stdlib only; resumable, detachable).

    python3 tools/harness-loop/loop.py init --run <id> --base <commit>
    python3 tools/harness-loop/loop.py run --run <id> --phase pilot|main [--prompt-note "<why>"] [--dry-run]
    python3 tools/harness-loop/loop.py resume|status --run <id>
    python3 tools/harness-loop/loop.py final --run <id> [--budget-note "<why>"]   # held-out base vs frontier; rerun to resume
    python3 tools/harness-loop/loop.py smoke            # one short isolated proposer session (T13)

Adapted from the structure of `legal_agent_bench/meta_harness.py` (MIT, see LICENSE-meta-harness.md): outer loop, a frontier
whose promotion recomputes both scores from stored raw metrics, and a proposer that writes one candidate per round.
The scaffold, never the proposer, decides promotion. Nothing is ever committed or pushed: a candidate is a patch in a sibling worktree.
"""

from __future__ import annotations

import argparse
import contextlib
import hashlib
import json
import os
import re
import shutil
import signal
import subprocess
import sys
import tempfile
import time
from pathlib import Path
from typing import Callable

HERE = Path(__file__).resolve().parent
REPO = HERE.parents[1]
EVAL = REPO / "tools/harness-eval"
sys.path.insert(0, str(EVAL))
import device as eval_device  # noqa: E402
from evaluate import MODELS  # noqa: E402
import judge  # noqa: E402
import schema  # noqa: E402
import scorer  # noqa: E402

DATA_ROOT = Path.home() / ".local/share/grace-launcher/harness-eval"
TMP = judge.TMP_ROOT
JDK21 = Path("/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home")
SDK = Path.home() / "Library/Android/sdk"
PROPOSER_MODEL = "github-copilot/claude-opus-5.5"
PROPOSER_AGENT = "harness-proposer"
ASSIST = "app/src/main/java/com/galaxyrio/gracelauncher/assistant/"
TESTS = "app/src/test/java/com/galaxyrio/gracelauncher/assistant/"
ALLOWLIST = [  # SPEC-harness-loop mutable allowlist, turned into files by T3's split (plan "Actual split")
    ASSIST + f
    for f in (
        "ModelPrompts.kt",
        "TurnPrompts.kt",
        "TurnBudgets.kt",
        "TurnEvidence.kt",
        "WebTurn.kt",
        "WebSearch.kt",
        "WikipediaSearch.kt",
        "WikipediaContent.kt",
        "ModelText.kt",
        "TokenEstimate.kt",
        "NewsTurn.kt",
        "NewsQuery.kt",
        "SourceReference.kt",
        "memory/MemoryRecall.kt",
        "AttachmentAnswers.kt",
        "AssistantChatState.kt",
    )
]
MUTABLE_TESTS = [
    TESTS + f"{n}.kt"
    for n in (
        "ModelPromptRegressionTest",
        "WebToolTextTest",
        "AssistantChatStateTest",
        "WebFollowUpTest",
        "NewsTurnTest",
    )
]
STEPS = ["reset", "propose", "audit", "tests", "evaluate", "decide"]
INVARIANTS = scorer.INVARIANTS
LEAK_PATTERNS = [
    r"heldout",
    r"authoring",
    r"\.env\b",
    r"TAVILY_API_KEY",
    r"--live-budget",
]  # + the main checkout path
PROTECTED_DIRS = ("heldout", "authoring")
SECRET_ENV = ("ZLLM_TOKEN",)


class Stop(Exception):
    """A clean stop of the run (state `stopped`, reason logged)."""


# ---- small helpers -----------------------------------------------------------------------------------------------


def sha(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def read_json(p: Path, default=None):
    try:
        return json.loads(p.read_text())
    except (OSError, ValueError):
        return default


def write_json(p: Path, obj) -> None:
    p.parent.mkdir(parents=True, exist_ok=True)
    tmp = p.with_name(p.name + ".tmp")
    tmp.write_text(json.dumps(obj, indent=1, sort_keys=True))
    tmp.replace(p)


def git(cwd: Path, *args: str, check: bool = True, **kw) -> subprocess.CompletedProcess:
    r = subprocess.run(["git", *args], cwd=cwd, text=True, capture_output=True, **kw)
    if check and r.returncode:
        raise RuntimeError(f"git {' '.join(args[:3])} failed: {r.stderr.strip()[:300]}")
    return r


def run_group(
    cmd: list[str],
    cwd: Path,
    env: dict,
    timeout: float,
    out: Path,
    err: Path | None = None,
) -> tuple[int, bool]:
    """Runs a command in its own process group, streaming to files; kills the whole group on timeout. Returns (rc, timed_out)."""
    out.parent.mkdir(parents=True, exist_ok=True)
    with open(out, "w") as fo, open(err or os.devnull, "w") as fe:
        p = subprocess.Popen(
            cmd,
            cwd=cwd,
            env=env,
            stdout=fo,
            stderr=fe if err else subprocess.STDOUT,
            text=True,
            start_new_session=True,
        )
        try:
            return p.wait(timeout=max(1.0, timeout)), False
        except subprocess.TimeoutExpired:
            os.killpg(p.pid, signal.SIGKILL)
            p.wait()
            return -9, True


def file_sha(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        while chunk := f.read(1 << 20):
            h.update(chunk)
    return h.hexdigest()


def tree_digest(root: Path, light: bool = False) -> str:
    """SHA-256 over relative path + content of every file (light: size + mtime, for model files)."""
    h = hashlib.sha256()
    if root.is_file():
        files = [root]
        root = root.parent
    else:
        files = (
            sorted(p for p in root.rglob("*") if p.is_file()) if root.is_dir() else []
        )
    for p in files:
        st = p.stat()
        h.update(f"{p.relative_to(root)}\0".encode())
        h.update(
            f"{st.st_size}:{int(st.st_mtime)}".encode() if light else p.read_bytes()
        )
        h.update(b"\n")
    return h.hexdigest()


# ---- config, formula, scores -----------------------------------------------------------------------------------------


def parse_g1(report: Path) -> dict:
    """Score formula weights and `min_delta` from the G1 report (the plan: take them from it, do not guess)."""
    text = report.read_text()
    f = re.search(r"pooled \+ ([0-9.]+) x all-pass - ([0-9.]+) x", text)
    m = re.search(r"min_delta = .*= ([0-9.]+)\s*$", text, re.M)
    if not (f and m):
        raise SystemExit(f"cannot read the formula and min_delta from {report}")
    return {
        "all_pass_weight": float(f.group(1)),
        "token_weight": float(f.group(2)),
        "min_delta": float(m.group(1)),
    }


def objective(rows: list[dict], formula: dict) -> float:
    """pooled + w_a x all_pass - w_t x (mean weighted tokens / baseline - 1), always from per-task rows, under `formula`."""
    m = scorer.aggregate(rows)
    return (
        m["pooled"]
        + formula["all_pass_weight"] * m["all_pass"]
        - formula["token_weight"]
        * (m["mean_weighted_tokens"] / formula["baseline_mean_weighted_tokens"] - 1)
    )


def promotes(cand: float, inc: float, min_delta: float) -> bool:
    return cand > inc + min_delta


def baseline_limits(rows: list[dict]) -> dict:
    """Per-source maximum model calls and per-invariant failure counts of the baseline run (gates 5 and 6)."""
    ok = [r for r in rows if r.get("infra") is None]
    calls: dict[str, int] = {}
    for r in ok:
        calls[r["source"]] = max(calls.get(r["source"], 0), r["model_calls"])
    fails = {
        n: sum(1 for r in ok if r["invariants"].get(n) is False) for n in INVARIANTS
    }
    return {"max_model_calls": calls, "invariant_failures": fails}


def default_config(
    run_id: str, base: str, g1: dict, tokens: float, limits: dict
) -> dict:
    return {
        "run_id": run_id,
        "base": base,
        "models": {
            "search": "gemma4-e4b",
            "proposer": PROPOSER_MODEL,
            "proposer_agent": PROPOSER_AGENT,
            "judge": judge.JUDGE_MODEL,
        },
        "backend": "gpu",
        "allowlist": ALLOWLIST,
        "mutable_tests": MUTABLE_TESTS,
        "caps": {
            "proposer_seconds": 90 * 60,
            "iteration_seconds": 3 * 3600,
            "tests_seconds": 3600,
            "eval_seconds": 2 * 3600,
            "pilot_iterations": 5,
            "main_iterations": 20,
            "early_stop": 6,
            "retries": 2,
            "min_slice": 5,
            "tavily_credits": 400,
            "live_per_iteration": 40,
        },
        "formula": {
            "all_pass_weight": g1["all_pass_weight"],
            "token_weight": g1["token_weight"],
            "baseline_mean_weighted_tokens": tokens,
        },
        "min_delta": g1["min_delta"],
        "baseline": limits,
    }


# ---- candidate audits (pure; tested) ----------------------------------------------------------------------------------


def parse_raw(raw: str) -> list[dict]:
    """`git diff --raw -z` output -> [{status, old_mode, new_mode, path}]."""
    parts = raw.split("\0")
    out, i = [], 0
    while i + 1 < len(parts) and parts[i].startswith(":"):
        meta = parts[i][1:].split()
        out.append(
            {
                "old_mode": meta[0],
                "new_mode": meta[1],
                "status": meta[4][0],
                "path": parts[i + 1],
            }
        )
        i += 2
    return out


def gate_scope(entries: list[dict], cfg: dict) -> list[str]:
    """Gate 1: only allowlisted files, the mutable tests, new non-test files under assistant/, or new test files."""
    problems = []
    for e in entries:
        p, st = e["path"], e["status"]
        if e["new_mode"] not in ("100644", "100755") or (
            st == "M" and e["old_mode"] != e["new_mode"]
        ):
            problems.append(f"{p}: unsupported mode {e['old_mode']}->{e['new_mode']}")
        elif st == "M" and (p in cfg["allowlist"] or p in cfg["mutable_tests"]):
            continue
        elif st == "A" and p.endswith(".kt") and p.startswith(ASSIST) and ".." not in p:
            continue
        elif (
            st == "A"
            and p.endswith(".kt")
            and p.startswith("app/src/test/java/")
            and "/assistant/eval/" not in p
            and ".." not in p
        ):
            continue
        else:
            problems.append(f"{p}: {st} outside the allowed change surface")
    return problems


TEST_FUN = re.compile(
    r"@Test\b(?:\([^)]*\))?\s*(?:@\w+(?:\([^)]*\))?\s*)*(?:suspend\s+)?fun\s+(?:`([^`]+)`|(\w+))"
)


def test_names(text: str) -> list[str]:
    return [a or b for a, b in TEST_FUN.findall(text)]


def gate_tests_kept(before: dict[str, str], after: dict[str, str]) -> list[str]:
    """No `@Test` method of a mutable test file may be removed (wording may change)."""
    out = []
    for path, old in before.items():
        gone = sorted(set(test_names(old)) - set(test_names(after.get(path, ""))))
        if gone:
            out.append(f"{path}: removed tests {gone}")
        elif len(test_names(after.get(path, ""))) < len(test_names(old)):
            out.append(f"{path}: fewer @Test methods than before")
    return out


def added_lines(patch: str) -> list[str]:
    return [
        l[1:]
        for l in patch.splitlines()
        if l.startswith("+") and not l.startswith("+++")
    ]


def gate_added_tests(patch: str, entries: list[dict]) -> list[str]:
    """The candidate must add unit tests: at least one added `@Test` in a test file."""
    count = 0
    cur = ""
    for l in patch.splitlines():
        if l.startswith("+++ "):
            cur = l[6:] if l.startswith("+++ b/") else ""
        elif l.startswith("+") and "@Test" in l and cur.startswith("app/src/test/"):
            count += 1
    return (
        []
        if count
        else ["no added @Test in app/src/test (a mechanism needs unit tests)"]
    )


def gate_pending(pending, dev_ids: set[str], min_slice: int) -> list[str]:
    """pending_eval.json shape, and the fix/regression dev slices (>= min_slice tasks each, all real dev ids)."""
    if not isinstance(pending, dict):
        return ["pending_eval.json missing or not an object"]
    out = [
        f"pending_eval.json: missing {k}"
        for k in (
            "iteration",
            "name",
            "hypothesis",
            "changes",
            "fix_tasks",
            "regression_tasks",
            "observed",
        )
        if k not in pending
    ]
    for k in ("fix_tasks", "regression_tasks"):
        v = pending.get(k)
        if not (isinstance(v, list) and all(isinstance(x, str) for x in v)):
            out.append(f"pending_eval.json: {k} must be a list of task ids")
            continue
        if len(set(v) & dev_ids) < min_slice:
            out.append(f"{k}: needs >= {min_slice} distinct dev task ids")
        if set(v) - dev_ids:
            out.append(f"{k}: unknown ids {sorted(set(v) - dev_ids)[:3]}")
    if not isinstance(pending.get("name"), str) or not re.fullmatch(
        r"[A-Za-z0-9][A-Za-z0-9_-]{0,39}", pending.get("name") or ""
    ):
        out.append("pending_eval.json: name must be a short slug")
    return out


def leak_problems_diff(
    lines: list[str], task_ids: list[str], keys: list[str]
) -> list[str]:
    """Gate 2 (diff part): added lines carry no dev task id, no answer-key string (>= 6 chars) and none of the audit patterns."""
    blob = "\n".join(lines)
    low = blob.casefold()
    out = []
    if task_ids and (
        m := re.search(r"\b(?:" + "|".join(map(re.escape, task_ids)) + r")\b", blob)
    ):
        out.append(f"dev task id in added lines: {m.group(0)}")
    out += [
        f"answer-key string in added lines: {k!r}" for k in keys if k.casefold() in low
    ][:5]
    out += [
        f"audit pattern in added lines: {p}"
        for p in LEAK_PATTERNS
        if re.search(p, blob, re.I)
    ]
    return out


def event_inputs(events_text: str) -> list[str]:
    """What the proposer asked its tools to do (tool inputs only: its prose may quote the protocol, tool outputs may quote tool sources)."""
    out = []
    for line in events_text.splitlines():
        try:
            ev = json.loads(line)
        except ValueError:
            continue
        if ev.get("type") == "tool_use":
            part = ev.get("part", {})
            out.append(
                json.dumps(part.get("state", {}).get("input", {}), ensure_ascii=False)
            )
    return out


def leak_problems_events(events_text: str, main_path: str) -> list[str]:
    """Gate 2 (stream part): no tool input references held-out/authoring paths, `.env`, the key, live budgets or the main checkout."""
    pats = [*LEAK_PATTERNS, re.escape(main_path) + r"(?![\w-])"]
    out = []
    for text in event_inputs(events_text):
        out += [p for p in pats if re.search(p, text, re.I)]
    return [f"proposer tool input matches {p}" for p in sorted(set(out))]


def gate_eval(metrics: dict | None, cfg: dict) -> dict[str, list[str]]:
    """Gates 4 (valid), 5 (invariants not regressed) and 6 (no task above the baseline's per-source model-call maximum)."""
    if not metrics or not metrics.get("valid"):
        return {
            "4": [
                f"evaluation invalid: {(metrics or {}).get('invalid_reasons', 'no metrics')}"
            ],
            "5": [],
            "6": [],
        }
    rows = [r for r in metrics["rows"] if r.get("infra") is None]
    lim = cfg["baseline"]
    g5 = [
        f"{n}: {f} failures vs baseline {lim['invariant_failures'][n]}"
        for n in INVARIANTS
        if (f := sum(1 for r in rows if r["invariants"].get(n) is False))
        > lim["invariant_failures"][n]
    ]
    g6 = [
        f"{r['id']}: {r['model_calls']} model calls > {lim['max_model_calls'].get(r['source'], 0)} ({r['source']})"
        for r in rows
        if r["model_calls"] > lim["max_model_calls"].get(r["source"], 0)
    ]
    return {"4": [], "5": g5, "6": g6}


def judge_calls(*cache_dirs: Path) -> int:
    """Judge calls stored so far: canonical entries plus the re-samples kept beside each cache."""
    return sum(
        len(list(d.glob("*.json")))
        for c in cache_dirs
        for d in (c, judge.resample_dir(c))
        if d.is_dir()
    )


def final_ledgers(run_dir: Path) -> list[Path]:
    """`final`'s ledgers: one per run directory plus the carries of reruns (`final/ledger-carry-<run>.jsonl`)."""
    f = run_dir / "final"
    return [*f.glob("*/ledger.jsonl"), *f.glob("ledger-carry-*.jsonl")]


def ledger_used(run_dir: Path) -> int:
    """Credits spent by every candidate evaluation (including ledgers carried over from evaluation reruns) and by `final`."""
    c = run_dir / "candidates"
    cand = sum(
        scorer.ledger_credits(p)
        for p in [*c.glob("*/eval*/ledger.jsonl"), *c.glob("*/ledger-carry.jsonl")]
    )
    return cand + sum(scorer.ledger_credits(p) for p in final_ledgers(run_dir))


FINAL_MODELS = (
    "gemma4-e4b",
    "gemma4-e2b",
    "qwen3",
)  # `final`'s host order: E4B, then the transfer models
FINAL_PAID_RUNS = 5  # every host run except E4B base, whose searches are recorded
FINAL_SEARCHES_PER_TURN = 2  # the app's per-reply search cap
FINAL_EVAL_SECONDS = 6 * 3600 + 600  # a little above evaluate.py's own 6 h host timeout
FINAL_STATUSES = ("final_running", "final_complete")
DEVICE_STEPS = (
    "device-precheck",
    "device-e4b-base",
    "device-e4b-frontier",
    "device-frontier-tests",
    "device-base-reinstall",
)
FINAL_DEVICE_TEST_SECONDS = 4 * 3600  # per device regression test
# (suite, class, opt-in instrumentation args, report dir under the app's files/ or None)
FINAL_DEVICE_TESTS = (
    (
        "ModelMatrixTest",
        "com.galaxyrio.gracelauncher.assistant.ModelMatrixTest",
        {"modelMatrix": "true", "models": "Gemma4E4B"},
        "model-matrix",
    ),
    (
        "AttachmentModelSmokeTest",
        "com.galaxyrio.gracelauncher.assistant.AttachmentModelSmokeTest",
        {"attachmentModelSmoke": "true"},
        None,
    ),
    (
        "MemoryQualityTest",
        "com.galaxyrio.gracelauncher.assistant.memory.MemoryQualityTest",
        {"memoryQuality": "true"},
        "memory-quality",
    ),
)
SAFE_NAME = re.compile(r"[A-Za-z0-9._-]+")


def runner_failure(rc: int, metrics: dict | None) -> str | None:
    """Why a host run counts as a runner failure (the reason for a CPU rerun), else None. evaluate.py exits 1 for any invalid run, so
    a replay miss, a failed criterion and a judge failure are not runner failures; a crash, timeout, Gradle failure, missing metrics,
    missing trace, or harness failures on at least half the rows is."""
    if rc not in (0, 1):
        return f"evaluate.py exit {rc}"
    if not metrics:
        return "no metrics.json"
    if "runner exit" in " ".join(metrics.get("invalid_reasons", [])):
        return "runner exit (Gradle/test JVM failed)"
    for r in metrics.get("rows", []):
        infra = r.get("infra")
        if infra and "replay miss" not in infra and not infra.startswith("judge:"):
            return f"{r['id']}: {infra}"[:200]
    rows = metrics.get("rows", [])
    if rows and 2 * (hf := sum(1 for r in rows if r.get("harness_failure"))) >= len(
        rows
    ):  # a broken engine, after C2's reruns
        return f"{hf}/{len(rows)} rows are harness failures"
    return None


def tavily_estimate(tasks_path: Path) -> dict:
    """Worst-case Tavily credits for `final`'s paid host runs, from the source metadata of the held-out tasks only.
    A turn can reach Tavily when its source is WEB or NEWS (NEWS falls back to Tavily), including the first turn of SOURCE_N tasks;
    their "source N" follow-up is resolved by the app with no network, so it is not counted."""
    tasks = turns = 0
    for line in tasks_path.read_text().splitlines():
        if not line.strip():
            continue
        t = json.loads(line)
        n = sum(
            1
            for x in (t["turns"][:1] if t["source"] == "SOURCE_N" else t["turns"])
            if x["source"] in ("WEB", "NEWS")
        )
        tasks += bool(n)
        turns += n
    return {
        "tasks": tasks,
        "turns": turns,
        "estimate": FINAL_SEARCHES_PER_TURN * turns * FINAL_PAID_RUNS,
    }


# ---- backends: real and stub ------------------------------------------------------------------------------------------


class Backend:
    """Everything that talks to models, gradle or opencode; the stub below replaces it in the dry run and in tests."""

    def __init__(self, cfg: dict, data_root: Path, run_dir: Path):
        self.cfg, self.data, self.run_dir = cfg, data_root, run_dir

    def proposer_env(self) -> dict:
        env = {
            k: os.environ[k]
            for k in (
                "PATH",
                "HOME",
                "TMPDIR",
                "LANG",
                "ANDROID_HOME",
                "ANDROID_SDK_ROOT",
            )
            if k in os.environ
        }
        env.setdefault("ANDROID_HOME", str(SDK))
        if JDK21.is_dir():
            env["JAVA_HOME"] = str(JDK21)
        elif "JAVA_HOME" in os.environ:
            env["JAVA_HOME"] = os.environ["JAVA_HOME"]
        env.update(
            OPENCODE_CONFIG_DIR=str(self.run_dir / "opencode-config"),
            OPENCODE_DISABLE_CLAUDE_CODE="1",
            OPENCODE_DISABLE_PROJECT_CONFIG="1",  # the worktree sits under ~/genie, whose opencode.json (an MCP entry) would be found
            ZLLM_TOKEN=os.environ.get("ZLLM_TOKEN")
            or subprocess.check_output(
                ["ztoken", "token", "-n", "opencode"], text=True, timeout=30
            ).strip(),
        )
        # No OPENCODE_DB=:memory: here: the Copilot credential lives with the normal data dir, so sessions go to the real DB, are
        # created archived and are deleted after capture (delete_sessions). No TAVILY_API_KEY.
        return env

    def delete_sessions(self, events_text: str, cwd: Path, env: dict) -> None:
        sids = {
            json.loads(l).get("sessionID")
            for l in events_text.splitlines()
            if l.startswith("{")
        } - {None}
        for sid in sids:
            subprocess.run(
                ["opencode", "session", "delete", sid, "--standalone"],
                cwd=cwd,
                env=env,
                capture_output=True,
                timeout=60,
            )

    def propose(
        self, worktree: Path, cand: Path, n: int, prompt: str, timeout: float
    ) -> dict:
        env = self.proposer_env()
        cmd = [
            "opencode",
            "run",
            "--standalone",
            "--archived",
            "--agent",
            self.cfg["models"]["proposer_agent"],
            "-m",
            self.cfg["models"]["proposer"],
            "--format",
            "json",
            "--auto",
            "--title",
            f"harness-{self.cfg['run_id']}-{n}",
            prompt,
        ]
        ev, er = cand / "proposer-events.jsonl", cand / "proposer-stderr.log"
        rc, timed_out = run_group(cmd, worktree, env, timeout, ev, er)
        secrets = [env[k] for k in SECRET_ENV if env.get(k)]
        try:
            import evaluate

            secrets.append(evaluate.tavily_key())
        except (OSError, SystemExit):
            pass
        for f in (ev, er):  # scrub known secret values from the archive
            t = f.read_text(errors="replace")
            for s in secrets:
                t = t.replace(s, "<scrubbed>")
            f.write_text(t)
        try:
            self.delete_sessions(ev.read_text(), worktree, env)
        except (OSError, subprocess.SubprocessError):
            pass
        errors = [
            json.loads(l)["error"]
            for l in ev.read_text().splitlines()
            if l.startswith("{") and '"type":"error"' in l.replace(" ", "")
        ]
        auth = any(
            str(e.get("status")) in ("400", "401", "403")
            or "auth" in str(e.get("type"))
            or "no-route" in str(e.get("type"))
            for e in errors
        )
        return {
            "rc": rc,
            "timed_out": timed_out,
            "auth_failed": auth,
            "errors": [str(e.get("message", e))[:200] for e in errors][:3],
        }

    def run_tests(self, worktree: Path, log: Path, timeout: float) -> bool:
        env = dict(os.environ)
        env.pop("TAVILY_API_KEY", None)
        env["JAVA_HOME"] = str(JDK21) if JDK21.is_dir() else env.get("JAVA_HOME", "")
        env.setdefault("ANDROID_HOME", str(SDK))
        rc, _ = run_group(
            [
                "bash",
                "./gradlew",
                "--console=plain",
                "-q",
                ":app:testDebugUnitTest",
                ":app:lintDebug",
            ],
            worktree,
            env,
            timeout,
            log,
        )
        return rc == 0

    def evaluate(
        self,
        worktree: Path,
        out: Path,
        live: int,
        timeout: float,
        split: str = "dev",
        model: str | None = None,
        backend: str | None = None,
        judge_cache: Path | None = None,
        device: str | None = None,
    ) -> int:
        """The defaults are the loop's dev evaluation; `final` passes the held-out split, a model, a backend and the split's judge cache;
        with `device` evaluate.py runs on that emulator (replay-only, E4B; the host backend flag does not apply)."""
        cmd = [
            sys.executable,
            str(EVAL / "evaluate.py"),
            "--worktree",
            str(worktree),
            "--split",
            split,
            "--model",
            model or self.cfg["models"]["search"],
            "--out",
            str(out),
            "--judge-cache",
            str(judge_cache or self.data / split / "judge-cache"),
            "--data-root",
            str(self.data),
            "--replay-overlay",
            str(self.run_dir / "overlay"),
        ]
        cmd += (
            ["--device", device]
            if device
            else ["--backend", backend or self.cfg["backend"]]
        )
        if live > 0:
            cmd += ["--live-budget", str(live)]
        out.mkdir(parents=True, exist_ok=True)
        return run_group(cmd, REPO, dict(os.environ), timeout, out / "evaluate.log")[0]

    # -- emulator-5590 seam for `final`'s device steps (only install -r / install -t -r, never uninstall or clear) --
    def _adb(self, *args: str, timeout: int = 600) -> tuple[int, bytes, bytes]:
        r = subprocess.run(
            ["adb", "-s", eval_device.SERIAL, *args],
            capture_output=True,
            timeout=timeout,
        )
        return r.returncode, r.stdout, r.stderr

    def device_state(self) -> str:
        try:
            rc, out, _ = self._adb("get-state", timeout=30)
        except (OSError, subprocess.SubprocessError):
            return "unavailable"
        return out.decode(errors="replace").strip() if rc == 0 else "unavailable"

    def device_build(self, worktree: Path) -> None:
        from evaluate import gradle_env

        eval_device.build(
            worktree, gradle_env(None)
        )  # the key, if any, comes only from the worktree's .env

    def device_install(self, worktree: Path) -> None:
        eval_device.install(
            worktree
        )  # certificate check, then install -r / install -t -r

    def instrument(
        self, test_class: str, args: dict, timeout: float
    ) -> tuple[int, str]:
        cmd = [
            "shell",
            "am",
            "instrument",
            "-w",
            *[x for k, v in args.items() for x in ("-e", k, v)],
            "-e",
            "class",
            test_class,
            eval_device.RUNNER,
        ]
        try:
            rc, out, err = self._adb(*cmd, timeout=int(timeout))
        except subprocess.TimeoutExpired:
            return -9, "adb instrument timed out"
        return rc, (out + err).decode(errors="replace")

    def run_as_ls(self, rel: str) -> list[str]:
        rc, out, _ = self._adb(
            "exec-out", "run-as", eval_device.PKG, "ls", "-1", rel, timeout=60
        )
        return out.decode(errors="replace").split() if rc == 0 else []

    def run_as_cat(self, rel: str) -> bytes | None:
        rc, out, _ = self._adb(
            "exec-out", "run-as", eval_device.PKG, "cat", rel, timeout=300
        )
        return out if rc == 0 else None

    def installed_apk_sha256(self) -> str:
        rc, out, _ = self._adb("shell", "pm", "path", eval_device.PKG, timeout=60)
        paths = [
            l.strip()[len("package:") :]
            for l in out.decode(errors="replace").splitlines()
            if l.strip().startswith("package:")
        ]
        base = next((x for x in paths if x.endswith("/base.apk")), None)
        if rc or not base:
            raise RuntimeError("pm path gave no base.apk")
        p = subprocess.Popen(
            ["adb", "-s", eval_device.SERIAL, "exec-out", "cat", base],
            stdout=subprocess.PIPE,
        )
        h = hashlib.sha256()
        while chunk := p.stdout.read(1 << 20):
            h.update(chunk)
        if p.wait():
            raise RuntimeError("adb exec-out cat base.apk failed")
        return h.hexdigest()


class StubBackend(Backend):
    """Dry run: a proposer that edits one allowlisted file and adds a test; an evaluation that fixes failing rows on rounds 1 and 3."""

    TESTDIR = "app/src/test/java/com/galaxyrio/gracelauncher/assistant"

    def propose(self, worktree, cand, n, prompt, timeout):
        f = worktree / ALLOWLIST[0]
        f.write_text(f.read_text() + f"\n// stub mechanism {n}\n")
        t = worktree / self.TESTDIR / f"StubMechanism{n}Test.kt"
        t.write_text(
            f"package com.galaxyrio.gracelauncher.assistant\n\nimport org.junit.Test\n\nclass StubMechanism{n}Test {{\n    @Test fun stub() {{}}\n}}\n"
        )
        ids = sorted(r["id"] for r in self.base_rows())[:12]
        (worktree / ".harness").mkdir(exist_ok=True)
        write_json(
            worktree / ".harness/pending_eval.json",
            {
                "iteration": n,
                "name": f"stub-{n}",
                "hypothesis": "dry run",
                "changes": "none",
                "fix_tasks": ids[:6],
                "regression_tasks": ids[6:12],
                "observed": "none",
            },
        )
        (cand / "proposer-events.jsonl").write_text(
            json.dumps({"type": "text", "part": {"text": "stub"}}) + "\n"
        )
        return {"rc": 0, "timed_out": False, "auth_failed": False, "errors": []}

    def base_rows(self) -> list[dict]:
        return read_json(self.run_dir / "candidates/00-base/eval/metrics.json")["rows"]

    def run_tests(self, worktree, log, timeout):
        log.write_text("stub tests\n")
        return True

    # an in-memory device: a build writes a fake APK, an install makes it the installed one
    installed: str | None = None

    def device_state(self):
        return "device"

    def device_build(self, worktree):
        apk = worktree / eval_device.APK
        apk.parent.mkdir(parents=True, exist_ok=True)
        apk.write_bytes(f"apk of {worktree.name}".encode())

    def device_install(self, worktree):
        self.installed = sha((worktree / eval_device.APK).read_bytes())

    def instrument(self, test_class, args, timeout):
        return 0, "OK (1 test)\n"

    def run_as_ls(self, rel):
        return []

    def run_as_cat(self, rel):
        return None

    def installed_apk_sha256(self):
        return self.installed or ""

    def evaluate(
        self,
        worktree,
        out,
        live,
        timeout,
        split="dev",
        model=None,
        backend=None,
        judge_cache=None,
        device=None,
    ):
        m = read_json(self.run_dir / "candidates/00-base/eval/metrics.json")
        if split == "heldout":  # `final` dry run: the base rows as a valid run
            out.mkdir(parents=True, exist_ok=True)
            m.update(
                valid=True,
                invalid_reasons=[],
                run={"model": model, "backend": backend, "device": device},
                **scorer.aggregate(m["rows"], 0),
            )
            write_json(out / "metrics.json", m)
            return 0
        n = max(
            int(x)
            for x in re.findall(
                r"StubMechanism(\d+)Test",
                " ".join(
                    p.name
                    for p in (worktree / self.TESTDIR).glob("StubMechanism*Test.kt")
                ),
            )
        )
        budget = {1: 4, 3: 8}.get(
            n, 0
        )  # rounds 1 and 3 repair failing rows; round 2 repeats the base
        for r in m["rows"]:
            if budget and not r.get("all_pass") and r.get("infra") is None:
                r["passed"], r["all_pass"], budget = r["total"], True, budget - 1
                r["criteria"] = {
                    k: (True if v is False else v) for k, v in r["criteria"].items()
                }
        out.mkdir(parents=True, exist_ok=True)
        m.update(valid=True, invalid_reasons=[], **scorer.aggregate(m["rows"], 0))
        write_json(out / "metrics.json", m)
        return 0


# ---- the loop ---------------------------------------------------------------------------------------------------------


class Loop:
    def __init__(
        self,
        run_id: str,
        data_root: Path = DATA_ROOT,
        backend_cls=Backend,
        hook: Callable[[str], None] | None = None,
        repo: Path = REPO,
    ):
        self.id, self.data, self.repo = run_id, data_root, repo
        self.run_dir = data_root / "runs" / run_id
        self.state_path = self.run_dir / "state.json"
        self.state = read_json(self.state_path) or {}
        self.cfg = read_json(self.run_dir / "config.json") or {}
        self.worktree = repo.parent / f"{repo.name}-harness-{run_id}"
        self.backend = backend_cls(self.cfg, data_root, self.run_dir)
        self.hook = hook or (lambda step: None)

    # -- state --
    def save(self) -> None:
        write_json(self.state_path, self.state)

    def stop(self, reason: str) -> None:
        self.state.update(status="stopped", stop_reason=reason)
        self.save()
        raise Stop(reason)

    # -- protected data (gate 7) --
    def protected_snapshot(self) -> dict[str, str]:
        d = self.data
        snap = {f"data/{n}": tree_digest(d / n) for n in ("dev", *PROTECTED_DIRS)}
        snap["data/models"] = tree_digest(d / "models", light=True)
        snap["run/overlay"] = tree_digest(self.run_dir / "overlay")
        c = self.run_dir / "candidates"
        snap["run/ledgers"] = sha(
            b"".join(
                p.read_bytes()
                for p in sorted(
                    [*c.glob("*/eval*/ledger.jsonl"), *c.glob("*/ledger-carry.jsonl")]
                )
            )
        )
        snap["run/proposer-prompt.md"] = tree_digest(
            self.run_dir / "proposer-prompt.md"
        )
        snap["run/config.json"] = tree_digest(self.run_dir / "config.json")
        snap["run/opencode-config"] = tree_digest(self.run_dir / "opencode-config")
        return snap

    def lock_protected(self) -> None:
        modes = {}
        for n in PROTECTED_DIRS:
            p = self.data / n
            if p.is_dir():
                modes[str(p)] = p.stat().st_mode & 0o7777
        self.state["chmod_active"] = (
            modes  # recorded first, so a crash can always restore
        )
        self.save()
        for p in modes:
            os.chmod(p, 0)

    def restore_protected(self) -> None:
        for p, mode in (self.state.get("chmod_active") or {}).items():
            if Path(p).exists():
                os.chmod(p, mode)
        if self.state.get("chmod_active"):
            self.state["chmod_active"] = {}
            self.save()

    # -- worktree --
    def ensure_worktree(self) -> None:
        if not (self.worktree / ".git").exists():
            self.worktree.parent.mkdir(parents=True, exist_ok=True)
            git(
                self.repo,
                "worktree",
                "add",
                "--detach",
                str(self.worktree),
                self.cfg["base"],
            )
        excl = Path(git(self.worktree, "rev-parse", "--git-common-dir").stdout.strip())
        excl = (excl if excl.is_absolute() else self.worktree / excl) / "info/exclude"
        excl.parent.mkdir(parents=True, exist_ok=True)
        if "/.harness/" not in (excl.read_text() if excl.exists() else ""):
            excl.write_text(
                (excl.read_text() if excl.exists() else "") + "\n/.harness/\n"
            )

    def reset_to(self, patch: Path | None) -> None:
        """Worktree := base + patch. Keeps ignored build outputs; never touches the main checkout."""
        wt = self.worktree.resolve()
        assert (
            wt != self.repo.resolve()
            and Path(git(wt, "rev-parse", "--show-toplevel").stdout.strip()).resolve()
            == wt
        )
        git(wt, "reset", "--hard", self.cfg["base"])
        git(wt, "clean", "-fd")  # no -x: ignored build outputs stay
        shutil.rmtree(wt / ".harness", ignore_errors=True)
        if patch and patch.is_file() and patch.stat().st_size:
            git(wt, "apply", "--whitespace=nowarn", "--binary", str(patch))

    def capture(self) -> tuple[str, list[dict]]:
        wt = self.worktree
        git(wt, "add", "-A")
        patch = git(
            wt, "diff", "--cached", "--no-renames", "--binary", self.cfg["base"]
        ).stdout
        entries = parse_raw(
            git(
                wt, "diff", "--cached", "--no-renames", "--raw", "-z", self.cfg["base"]
            ).stdout
        )
        return patch, entries

    def file_at(self, rev_or_none: str | None, path: str) -> str:
        if rev_or_none is None:
            f = self.worktree / path
            return f.read_text() if f.is_file() else ""
        r = git(self.worktree, "show", f"{rev_or_none}:{path}", check=False)
        return r.stdout if r.returncode == 0 else ""

    # -- frontier --
    def frontier(self) -> dict:
        return read_json(self.run_dir / "frontier.json")

    def incumbent(self) -> dict:
        f = self.frontier()
        return f["entries"][-1]

    def rows_of(self, entry: dict) -> list[dict]:
        return read_json(self.run_dir / entry["eval"] / "metrics.json")["rows"]

    # -- checks before an iteration --
    def check_inputs(self, prompt_note: str | None) -> None:
        prompt = self.run_dir / "proposer-prompt.md"
        new = sha(prompt.read_bytes())
        old = self.state.get("prompt_sha")
        if new != old:
            if not prompt_note:
                self.stop(
                    f"proposer-prompt.md changed ({old[:8]} -> {new[:8]}) without --prompt-note"
                )
            with open(self.run_dir / "prompt-log.jsonl", "a") as f:
                f.write(
                    json.dumps(
                        {
                            "time": time.strftime("%Y-%m-%dT%H:%M:%S"),
                            "old": old,
                            "new": new,
                            "note": prompt_note,
                        }
                    )
                    + "\n"
                )
            self.state["prompt_sha"] = new
            self.save()
        if sha((self.run_dir / "config.json").read_bytes()) != self.state["config_sha"]:
            self.stop("config.json changed after init")
        if tree_digest(self.run_dir / "opencode-config") != self.state["opencode_sha"]:
            self.stop("opencode config snapshot changed")
        if used := ledger_used(self.run_dir):
            self.state["tavily_used"] = used
        if self.state.get("tavily_used", 0) >= self.cfg["caps"]["tavily_credits"]:
            self.stop("Tavily ledger exhausted")
        if self.state.get("infra_streak", 0) >= 2:
            self.stop("repeated gate infrastructure failures")

    # -- iteration --
    def new_iteration(self, phase: str) -> None:
        n = len(self.state["iterations"]) + 1
        cand = self.run_dir / "candidates" / f"{n:02d}-pending"
        cand.mkdir(parents=True, exist_ok=True)
        self.state["current"] = {
            "n": n,
            "phase": phase,
            "dir": str(cand.relative_to(self.run_dir)),
            "step": "reset",
            "started": time.time(),
            "gates": {},
            "reject": None,
        }
        self.state["status"] = "running"
        self.save()

    def deadline_left(self) -> float:
        cur = self.state["current"]
        return cur["started"] + self.cfg["caps"]["iteration_seconds"] - time.time()

    def run_iteration(self, resumed: bool = False) -> dict:
        cur = self.state["current"]
        cur["resumed_propose"] = resumed
        while cur["step"] != "done":
            step = cur["step"]
            getattr(self, f"step_{step}")(cur)
            nxt = STEPS[STEPS.index(step) + 1] if step != STEPS[-1] else "done"
            cur["step"] = nxt
            self.save()
            self.hook(step)
        cur.pop("resumed_propose", None)
        rec = self.state["iterations"][-1]
        self.state["current"] = None
        self.save()
        return rec

    def cand_dir(self, cur) -> Path:
        return self.run_dir / cur["dir"]

    def prepare(self, cur) -> None:
        """Worktree := base + incumbent patch, plus a fresh .harness/ with the context the proposer reads."""
        self.ensure_worktree()
        inc = self.incumbent()
        self.reset_to(self.run_dir / inc["patch"] if inc.get("patch") else None)
        git(self.worktree, "add", "-A")
        cur["inc_tree"] = git(self.worktree, "write-tree").stdout.strip()
        (self.worktree / ".harness").mkdir()
        write_json(
            self.worktree / ".harness/context.json",
            {
                "iteration": cur["n"],
                "history": str(self.run_dir / "history.md"),
                "incumbent_eval": str(self.run_dir / inc["eval"]),
                "dev_dir": str(self.data / "dev"),
                "replay_overlay": str(self.run_dir / "overlay"),
                "pending_eval": ".harness/pending_eval.json",
            },
        )

    def step_reset(self, cur) -> None:
        self.prepare(cur)

    def step_propose(self, cur) -> None:
        cand, caps = self.cand_dir(cur), self.cfg["caps"]
        prompt = (self.run_dir / "proposer-prompt.md").read_text()
        before = self.protected_snapshot()
        result = None
        for attempt in range(caps["retries"] + 1):
            if attempt or cur.get("resumed_propose"):
                self.prepare(
                    cur
                )  # a retry or a resume restarts from a clean base + incumbent
            self.lock_protected()
            try:
                result = self.backend.propose(
                    self.worktree,
                    cand,
                    cur["n"],
                    prompt,
                    min(caps["proposer_seconds"], self.deadline_left()),
                )
            finally:
                self.restore_protected()
            if result["auth_failed"]:
                self.stop(f"proposer auth/route failure: {result['errors']}")
            if (
                result["rc"] == 0
                or result["timed_out"]
                or (self.worktree / ".harness/pending_eval.json").exists()
            ):
                break
        after = self.protected_snapshot()
        changed = sorted(k for k in before if before[k] != after[k])
        cur["proposer"] = {k: result[k] for k in ("rc", "timed_out")}
        if changed:
            cur["gates"]["7"] = [
                f"protected data changed during the proposer session: {changed}"
            ]
            self.save()
            self.stop(f"gate 7: protected data changed {changed}")
        cur["gates"]["7"] = []
        patch, entries = self.capture()
        (cand / "patch.diff").write_text(patch)
        write_json(cand / "entries.json", entries)
        delta = git(
            self.worktree,
            "diff",
            "--cached",
            "--no-renames",
            "--binary",
            cur["inc_tree"],
        ).stdout
        (cand / "delta.diff").write_text(delta)
        pend = self.worktree / ".harness/pending_eval.json"
        if pend.exists():
            shutil.copy(pend, cand / "pending_eval.json")
        scratch = cand / "harness-scratch"
        shutil.rmtree(scratch, ignore_errors=True)
        shutil.copytree(
            self.worktree / ".harness",
            scratch,
            ignore=lambda d, fs: [
                f
                for f in fs
                if (Path(d) / f).is_file() and (Path(d) / f).stat().st_size > 5_000_000
            ],
        )
        cur["slice_judge_calls"] = len(list(scratch.rglob("judge-cache*/*.json")))
        name = (read_json(pend) or {}).get("name") if pend.exists() else None
        if isinstance(name, str) and re.fullmatch(
            r"[A-Za-z0-9][A-Za-z0-9_-]{0,39}", name
        ):
            new = self.run_dir / "candidates" / f"{cur['n']:02d}-{name}"
            if new != cand and not new.exists():
                cand.rename(new)
                cur["dir"] = str(new.relative_to(self.run_dir))
        if result["timed_out"] and not pend.exists():
            cur["reject"] = {
                "gate": "1",
                "problems": ["proposer timed out without pending_eval.json"],
            }

    def reject(self, cur, gate: str, problems: list[str]) -> None:
        cur["gates"][gate] = problems
        if problems and not cur["reject"]:
            cur["reject"] = {"gate": gate, "problems": problems}

    def step_audit(self, cur) -> None:
        if cur["reject"]:
            return
        cand = self.cand_dir(cur)
        patch, entries = (
            (cand / "patch.diff").read_text(),
            read_json(cand / "entries.json"),
        )
        dev = schema.load_tasks(self.data / "dev/tasks.jsonl", "dev")
        ids = {t["id"] for t in dev}
        p1 = gate_pending(
            read_json(cand / "pending_eval.json"), ids, self.cfg["caps"]["min_slice"]
        )
        if not entries:
            p1.append("no changes")
        p1 += gate_scope(entries, self.cfg)
        before = {
            p: self.file_at(self.cfg["base"], p) for p in self.cfg["mutable_tests"]
        }
        after = {
            p: (self.worktree / p).read_text() if (self.worktree / p).is_file() else ""
            for p in self.cfg["mutable_tests"]
        }
        p1 += gate_tests_kept(before, after) + gate_added_tests(patch, entries)
        self.reject(cur, "1", p1)
        keys = read_json(self.run_dir / "leak-strings.json", [])
        events = (
            (cand / "proposer-events.jsonl").read_text(errors="replace")
            if (cand / "proposer-events.jsonl").exists()
            else ""
        )
        p2 = leak_problems_diff(
            added_lines(patch), sorted(ids), keys
        ) + leak_problems_events(events, str(self.repo))
        self.reject(cur, "2", p2)

    def step_tests(self, cur) -> None:
        if cur["reject"]:
            return
        cand = self.cand_dir(cur)
        self.reset_to(cand / "patch.diff")
        ok = self.backend.run_tests(
            self.worktree,
            cand / "gate3.log",
            min(self.cfg["caps"]["tests_seconds"], self.deadline_left()),
        )
        self.reject(
            cur,
            "3",
            [] if ok else ["testDebugUnitTest/lintDebug failed (see gate3.log)"],
        )

    def step_evaluate(self, cur) -> None:
        if cur["reject"]:
            return
        cand, caps = self.cand_dir(cur), self.cfg["caps"]
        self.reset_to(cand / "patch.diff")
        metrics, tried = None, 0
        before_cache = judge_calls(self.data / "dev/judge-cache")
        while tried <= caps["retries"]:
            remaining = max(0, caps["tavily_credits"] - ledger_used(self.run_dir))
            out = cand / ("eval" if tried == 0 else f"eval-retry{tried}")
            if (
                out / "ledger.jsonl"
            ).is_file():  # a rerun must not forget credits already spent
                with open(cand / "ledger-carry.jsonl", "a") as f:
                    f.write((out / "ledger.jsonl").read_text())
            shutil.rmtree(out, ignore_errors=True)
            rc = self.backend.evaluate(
                self.worktree,
                out,
                min(caps["live_per_iteration"], remaining),
                min(caps["eval_seconds"], max(60, self.deadline_left())),
            )
            metrics = read_json(out / "metrics.json")
            reasons = (
                " ".join((metrics or {}).get("invalid_reasons", []))
                if metrics
                else "no metrics"
            )
            if metrics and metrics.get("valid"):
                break
            if "manifest mismatch" in reasons:
                self.stop("frozen benchmark changed (manifest mismatch)")
            if (
                "replay misses" in reasons
                and "infra errors" not in reasons
                and "runner exit" not in reasons
            ):
                break  # not transient: the candidate needs searches the ledger could not pay for
            tried += 1
        cur["eval_dir"] = str((out.relative_to(self.run_dir)))
        cur["judge_calls"] = (
            judge_calls(self.data / "dev/judge-cache")
            - before_cache
            + cur.get("slice_judge_calls", 0)
        )
        used = ledger_used(self.run_dir)
        self.state["tavily_used"] = used
        gates = gate_eval(metrics, self.cfg)
        for g, problems in gates.items():
            self.reject(cur, g, problems)
        infra = bool(gates["4"]) and not any("replay misses" in p for p in gates["4"])
        self.state["infra_streak"] = (
            self.state.get("infra_streak", 0) + 1 if infra else 0
        )
        if used >= caps["tavily_credits"]:
            self.state["ledger_exhausted"] = True

    def step_decide(self, cur) -> None:
        cand = self.cand_dir(cur)
        pend = read_json(cand / "pending_eval.json") or {}
        inc = self.incumbent()
        f = self.cfg["formula"]
        inc_score = objective(self.rows_of(inc), f)
        rec = {
            "n": cur["n"],
            "phase": cur["phase"],
            "dir": cur["dir"],
            "name": pend.get("name", "none"),
            "hypothesis": str(pend.get("hypothesis", ""))[:300],
            "gates": cur["gates"],
            "reject": cur["reject"],
            "incumbent": inc["n"],
            "incumbent_score": inc_score,
            "score": None,
            "delta": None,
            "promoted": False,
            "tavily_credits": 0,
            "judge_calls": cur.get("judge_calls", cur.get("slice_judge_calls", 0)),
            "wall_seconds": round(time.time() - cur["started"], 1),
            "eval_dir": cur.get("eval_dir"),
        }
        if not cur["reject"]:
            rows = read_json(self.run_dir / cur["eval_dir"] / "metrics.json")["rows"]
            rec["score"] = objective(rows, f)
            rec["delta"] = rec["score"] - inc_score
            if promotes(rec["score"], inc_score, self.cfg["min_delta"]):
                rec["promoted"] = True
                fr = self.frontier()
                fr["entries"].append(
                    {
                        "n": cur["n"],
                        "name": rec["name"],
                        "patch": f"{cur['dir']}/patch.diff",
                        "eval": cur["eval_dir"],
                        "score": rec["score"],
                        "time": time.strftime("%Y-%m-%dT%H:%M:%S"),
                    }
                )
                write_json(self.run_dir / "frontier.json", fr)
        ev_ledger = ledger_used(self.run_dir)
        rec["tavily_credits"] = ev_ledger - self.state.get("tavily_before", 0)
        self.state["tavily_before"] = ev_ledger
        self.state["iterations"].append(rec)
        self.state["consecutive_non_promotions"] = (
            0
            if rec["promoted"]
            else self.state.get("consecutive_non_promotions", 0) + 1
        )
        self.write_candidate_report(cur, rec)
        self.write_history()

    # -- reports --
    def write_candidate_report(self, cur, rec: dict) -> None:
        cand = self.cand_dir(cur)
        entries = read_json(cand / "entries.json", [])
        patch = (
            (cand / "patch.diff").read_text() if (cand / "patch.diff").exists() else ""
        )
        mut = [
            l
            for l in patch.splitlines()
            if l[:1] in "+-" and l[:3] not in ("+++", "---")
        ]
        lines = [
            f"# Candidate {rec['n']}: {rec['name']}",
            "",
            f"- hypothesis: {rec['hypothesis']}",
            f"- files: {[e['path'] for e in entries]}",
            f"- gates: {json.dumps(rec['gates'])}",
            f"- rejected: {rec['reject']}",
            f"- score {rec['score']} vs incumbent {rec['incumbent_score']} (delta {rec['delta']}), min_delta {self.cfg['min_delta']}, promoted {rec['promoted']}",
            "",
            "## Changed assertions in mutable tests (added/removed lines)",
            "",
        ]
        cur_file = ""
        for l in patch.splitlines():
            if l.startswith("+++ b/"):
                cur_file = l[6:]
            elif (
                cur_file in self.cfg["mutable_tests"]
                and l[:1] in "+-"
                and l[:3] not in ("+++", "---")
                and "assert" in l
            ):
                lines.append(f"    {l}")
        (cand / "report.md").write_text("\n".join(lines) + "\n")

    def write_history(self) -> None:
        inc = self.incumbent()
        rows = self.rows_of(inc)
        m = scorer.aggregate(rows)
        by_task = {
            t["id"]: t for t in schema.load_tasks(self.data / "dev/tasks.jsonl", "dev")
        }
        failing = [
            f"- {r['id']} ({r['source']}): failed {[k for k, v in r['criteria'].items() if v is False] + [k for k, v in r['invariants'].items() if v is False]}"
            for r in rows
            if r.get("infra") is None and not r["all_pass"] and r["id"] in by_task
        ]
        out = [
            f"# Run {self.id} history",
            "",
            f"Incumbent: candidate {inc['n']} ({inc['name']}), score {objective(rows, self.cfg['formula']):.4f}, pooled {m['pooled']:.4f}, all-pass {m['all_pass']:.4f}, mean weighted tokens {m['mean_weighted_tokens']:.0f}.",
            f"Promotion needs a score above the incumbent's by more than {self.cfg['min_delta']}. Incumbent eval dir: {self.run_dir / inc['eval']} (metrics.json, traces/<task>.json).",
            "",
            "## Failing dev tasks of the incumbent",
            "",
            *failing,
            "",
            "## Candidates",
            "",
            "| n | name | outcome | score | delta | dir |",
            "|---|---|---|---|---|---|",
        ]
        for r in self.state["iterations"]:
            outcome = (
                "PROMOTED"
                if r["promoted"]
                else (
                    f"rejected gate {r['reject']['gate']}: {r['reject']['problems'][0][:80]}"
                    if r["reject"]
                    else "not promoted"
                )
            )
            out.append(
                f"| {r['n']} | {r['name']} | {outcome} | {r['score'] if r['score'] is None else round(r['score'], 4)} | {r['delta'] if r['delta'] is None else round(r['delta'], 4)} | {r['dir']} |"
            )
        out += [
            "",
            "Each candidate directory holds report.md, pending_eval.json (hypothesis and observed slice results), delta.diff and patch.diff.",
        ]
        (self.run_dir / "history.md").write_text("\n".join(out) + "\n")

    # -- phases --
    def phase_counts(self) -> tuple[int, int]:
        its = self.state["iterations"]
        return sum(1 for r in its if r["phase"] == "pilot"), sum(
            1 for r in its if r["phase"] == "main"
        )

    def run(self, phase: str, prompt_note: str | None = None) -> int:
        self.refuse_during_final()
        if self.state.get("current"):
            raise SystemExit("an iteration is unfinished: use `resume`")
        if self.state["status"] == "stopped":
            raise SystemExit(
                f"run is stopped ({self.state.get('stop_reason')}); resolve it, then `resume` or edit state with the planner"
            )
        pilot, main = self.phase_counts()
        caps = self.cfg["caps"]
        if phase == "pilot" and pilot >= caps["pilot_iterations"]:
            raise SystemExit("pilot finished (5 iterations)")
        if phase == "main" and pilot < caps["pilot_iterations"]:
            raise SystemExit("main needs the pilot finished and G2 approval")
        self.restore_protected()
        try:
            while True:
                self.check_inputs(prompt_note)
                prompt_note = None
                if self.state.get("ledger_exhausted"):
                    self.stop("Tavily ledger exhausted")
                if (
                    phase == "main"
                    and self.state.get("consecutive_non_promotions", 0)
                    >= caps["early_stop"]
                ):
                    return self.finish(
                        f"early stop: {caps['early_stop']} rounds without a promotion",
                        "main_complete",
                    )
                pilot, main = self.phase_counts()
                if phase == "main" and main >= caps["main_iterations"]:
                    return self.finish(
                        "main run reached 20 iterations", "main_complete"
                    )
                self.new_iteration(phase)
                rec = self.run_iteration()
                print(
                    json.dumps(
                        {
                            k: rec[k]
                            for k in (
                                "n",
                                "name",
                                "promoted",
                                "score",
                                "delta",
                                "reject",
                            )
                        }
                    ),
                    flush=True,
                )
                if phase == "pilot":
                    pilot, _ = self.phase_counts()
                    self.state["status"] = (
                        "pilot_complete"
                        if pilot >= caps["pilot_iterations"]
                        else "awaiting_review"
                    )
                    self.save()
                    return 0
        except Stop as e:
            print("STOPPED:", e, flush=True)
            return 2
        finally:
            self.restore_protected()

    def finish(self, reason: str, status: str) -> int:
        self.state.update(status=status, stop_reason=reason)
        self.save()
        return 0

    def resume(self) -> int:
        self.refuse_during_final()
        self.restore_protected()
        if self.state["status"] == "stopped":
            self.state.update(
                status="running",
                stop_reason=None,
                infra_streak=0,
                ledger_exhausted=self.state.get("ledger_exhausted", False),
            )
            self.save()
        if not self.state.get("current"):
            raise SystemExit(
                f"nothing to resume (status {self.state['status']}); use `run`"
            )
        try:
            self.check_inputs(None)
            rec = self.run_iteration(resumed=True)
            print(
                json.dumps(
                    {
                        k: rec[k]
                        for k in ("n", "name", "promoted", "score", "delta", "reject")
                    }
                ),
                flush=True,
            )
            pilot, _ = self.phase_counts()
            if rec["phase"] == "pilot":
                self.state["status"] = (
                    "pilot_complete"
                    if pilot >= self.cfg["caps"]["pilot_iterations"]
                    else "awaiting_review"
                )
            else:
                self.state["status"] = (
                    "awaiting_review"  # a resumed main iteration ends the invocation; `run --phase main` continues
                )
            self.save()
            return 0
        except Stop as e:
            print("STOPPED:", e, flush=True)
            return 2
        finally:
            self.restore_protected()

    def status(self) -> dict:
        s = self.state
        return {
            "run": self.id,
            "target_model": self.cfg["models"]["search"],
            "status": s.get("status"),
            "stop_reason": s.get("stop_reason"),
            "current": s.get("current"),
            "incumbent": self.incumbent()["n"] if self.frontier() else None,
            "iterations": [
                {
                    k: r[k]
                    for k in (
                        "n",
                        "name",
                        "phase",
                        "promoted",
                        "score",
                        "delta",
                        "tavily_credits",
                        "judge_calls",
                        "wall_seconds",
                    )
                }
                for r in s.get("iterations", [])
            ],
            "tavily_used": ledger_used(self.run_dir),
            "tavily_cap": self.cfg["caps"]["tavily_credits"],
            "judge_calls": sum(r["judge_calls"] for r in s.get("iterations", [])),
            "final": {
                n: (r.get("backend"), r.get("valid"))
                for n, r in s["final"]["steps"].items()
            }
            if s.get("final")
            else None,
        }

    def refuse_during_final(self) -> None:
        if self.state.get("status") in FINAL_STATUSES:
            raise SystemExit(
                f"run is in `final` ({self.state['status']}): use only `final` and `status`"
            )

    # -- final (T15): base vs frontier on the held-out split --
    def final_worktree(self, kind: str) -> Path:
        return self.repo.parent / f"{self.repo.name}-harness-{self.id}-final-{kind}"

    def final_patch_file(self) -> Path | None:
        e = self.incumbent()
        return self.run_dir / e["patch"] if e.get("patch") else None

    def scratch_tree(self, cwd: Path, base: str, *steps: list[str]) -> str:
        """Tree of `base` after `steps`, built in a scratch index so nothing is staged in `cwd`."""
        with tempfile.TemporaryDirectory() as tmp:
            env = {**os.environ, "GIT_INDEX_FILE": str(Path(tmp) / "index")}
            for args in (["read-tree", base], *steps, ["write-tree"]):
                r = subprocess.run(
                    ["git", *args], cwd=cwd, env=env, capture_output=True, text=True
                )
                if r.returncode:
                    raise RuntimeError(
                        f"git {args[0]} failed: {r.stderr.strip()[:200]}"
                    )
            return r.stdout.strip()

    def final_prepare_worktrees(self) -> None:
        """Two fresh detached sibling worktrees: base, and base + the last frontier entry's patch (applied and checked). An existing one
        is reused only if its HEAD is the base and its tree (tracked + untracked, ignored build outputs aside) equals base + patch (base:
        base); otherwise the run stops. Kept at the end for D9a2."""
        fin, base, patch = (
            self.state["final"],
            self.cfg["base"],
            self.final_patch_file(),
        )
        want = {
            "base": self.scratch_tree(self.repo, base),
            "frontier": self.scratch_tree(
                self.repo, base, ["apply", "--cached", "--binary", str(patch)]
            ),
        }
        for kind in ("base", "frontier"):
            wt = self.final_worktree(kind).resolve()
            if wt in (self.repo.resolve(), self.worktree.resolve()):
                self.final_stop(
                    f"final worktree {wt} would be the main checkout or the loop worktree"
                )
            if not wt.exists():
                try:
                    git(self.repo, "worktree", "add", "--detach", str(wt), base)
                    if kind == "frontier":
                        git(wt, "apply", "--whitespace=nowarn", "--binary", str(patch))
                except RuntimeError as e:
                    self.final_stop(f"cannot prepare {wt}: {e}")
            top = git(wt, "rev-parse", "--show-toplevel", check=False)
            if top.returncode or Path(top.stdout.strip()).resolve() != wt:
                self.final_stop(f"{wt} is not a git worktree root")
            if git(wt, "rev-parse", "HEAD").stdout.strip() != base:
                self.final_stop(f"{wt}: HEAD is not the run's base {base[:12]}")
            if self.scratch_tree(wt, base, ["add", "-A"]) != want[kind]:
                self.final_stop(
                    f"{wt}: content differs from {'base + the frontier patch' if kind == 'frontier' else 'the base'}"
                )
            fin["worktrees"][kind] = str(wt)
        self.save()

    def final_stop(self, reason: str) -> None:
        """Stops `final` without leaving `final_running`: the same command resumes it."""
        self.state["final"]["stop_reason"] = reason
        self.save()
        raise Stop(reason)

    def final_steps(self) -> list[tuple[str, Callable[[], dict | None]]]:
        """The ordered steps; a step returns its result dict (saved in state["final"]["steps"]). Host runs, then the emulator-5590 steps
        (precheck, held-out base and frontier, the frontier build's regression tests, base reinstall + hash check), then the summary."""
        host = [
            (f"host-{m}-{k}", lambda m=m, k=k: self.step_final_host(m, k))
            for m in FINAL_MODELS
            for k in ("base", "frontier")
        ]
        dev = [
            ("device-precheck", self.step_final_device_precheck),
            ("device-e4b-base", lambda: self.step_final_device_eval("base")),
            ("device-e4b-frontier", lambda: self.step_final_device_eval("frontier")),
            ("device-frontier-tests", self.step_final_device_tests),
            ("device-base-reinstall", self.step_final_base_reinstall),
        ]
        return [*host, *dev, ("summary", self.step_final_summary)]

    def final_done(self, name: str) -> bool:
        fin = self.state["final"]
        r = fin["steps"].get(name)
        if r is not None and name == "device-base-reinstall":
            return not fin.get(
                "device_dirty"
            )  # done only while the base build is what is installed
        if r is not None and name == "device-precheck":
            return self.device_checked or all(
                self.final_done(n) for n in DEVICE_STEPS[1:]
            )  # rechecked once per invocation that has device work
        # a host result from a backend the model has since left (GPU failed) is stale: it reruns on the new backend
        return r is not None and r.get("backend") in (
            None,
            fin["backend"].get(r.get("model"), self.cfg["backend"]),
        )

    def final_credits(self, name: str) -> int:
        f = self.run_dir / "final"
        return scorer.ledger_credits(f / name / "ledger.jsonl") + sum(
            scorer.ledger_credits(c) for c in f.glob(f"ledger-carry-{name}-*.jsonl")
        )

    def final_run_host(
        self, model: str, kind: str, backend: str | None, device: str | None = None
    ) -> dict:
        """One held-out evaluation of the base or frontier worktree: on the host, or (device) on that emulator, replay-only."""
        fin = self.state["final"]
        name = f"device-e4b-{kind}" if device else f"host-{model}-{kind}"
        out, f = self.run_dir / "final" / name, self.run_dir / "final"
        if (
            out / "ledger.jsonl"
        ).is_file():  # an earlier attempt's credits stay counted; the move is atomic, so a crash cannot double them
            k = len(list(f.glob(f"ledger-carry-{name}-*.jsonl")))
            os.replace(out / "ledger.jsonl", f / f"ledger-carry-{name}-{k}.jsonl")
        shutil.rmtree(out, ignore_errors=True)
        live = 0 if device else max(0, fin["budget"]["cap"] - ledger_used(self.run_dir))
        t0 = time.time()
        rc = self.backend.evaluate(
            Path(fin["worktrees"][kind]),
            out,
            live,
            FINAL_EVAL_SECONDS,
            split="heldout",
            model=model,
            backend=backend,
            judge_cache=self.data / "heldout/judge-cache",
            **({"device": device} if device else {}),
        )
        metrics = read_json(out / "metrics.json")
        return {
            "model": model,
            "kind": kind,
            "backend": backend,
            **({"device": device} if device else {}),
            "out": str(out.relative_to(self.run_dir)),
            "rc": rc,
            "live_budget": live,
            "valid": bool(metrics and metrics.get("valid")),
            "invalid_reasons": (metrics or {}).get(
                "invalid_reasons", ["no metrics.json"]
            ),
            "runner_failure": runner_failure(rc, metrics),
            "credits": self.final_credits(name),
            "wall_seconds": round(time.time() - t0, 1),
        }

    def step_final_host(self, model: str, kind: str) -> dict | None:
        fin = self.state["final"]
        name = f"host-{model}-{kind}"
        backend = fin["backend"].get(model, self.cfg["backend"])
        res = self.final_run_host(model, kind, backend)
        if (
            res["runner_failure"] and backend != "cpu"
        ):  # plan: a model that fails on GPU runs its base and frontier on CPU
            out = self.run_dir / res["out"]
            log = "\n".join(
                f"== {n} ==\n{(out / n).read_text(errors='replace')[-4000:]}"
                for n in ("evaluate.log", "runner.log")
                if (out / n).is_file()
            )
            (self.run_dir / "final" / f"{name}-{backend}-failed.log").write_text(log)
            fin["gpu_failures"].append(
                {
                    "step": name,
                    "model": model,
                    "backend": backend,
                    "reason": res["runner_failure"],
                    "wall_seconds": res["wall_seconds"],
                }
            )
            fin["backend"][model] = "cpu"
            self.save()
            print(
                json.dumps(
                    {
                        "step": name,
                        "runner_failure": res["runner_failure"],
                        "model": model,
                        "rerun_backend": "cpu",
                    }
                ),
                flush=True,
            )
            return None  # the step loop reruns this model's base, then its frontier, on CPU
        return res

    # -- final: emulator-5590 steps --
    device_checked = False
    worktrees_ok = (
        False  # recovery builds from the final worktrees only after they were validated
    )
    reinstall_tried = False

    def final_remove_env(self) -> None:
        """Deletes any leftover .env in both final worktrees (never opened)."""
        for kind in ("base", "frontier"):
            (self.final_worktree(kind) / ".env").unlink(missing_ok=True)

    @contextlib.contextmanager
    def keyed_env(self, wt: Path):
        """The main checkout's .env sits in the worktree root only while the body (the keyed build) runs. Copied as bytes, never read."""
        src = self.repo / ".env"
        if not src.is_file():
            self.final_stop(
                f"the main checkout has no .env: cannot build the keyed APK for {wt.name}"
            )
        try:
            shutil.copyfile(src, wt / ".env")
            yield
        finally:
            (wt / ".env").unlink(missing_ok=True)

    def final_dirty(self) -> None:
        """Called before anything installs a build on the emulator: the base build must be put back before `final` exits."""
        self.state["final"]["device_dirty"] = True
        self.save()

    def final_keyed_build(self, kind: str) -> Path:
        wt = Path(self.state["final"]["worktrees"][kind])
        try:
            with self.keyed_env(wt):
                self.backend.device_build(wt)
        except (subprocess.SubprocessError, RuntimeError, OSError) as e:
            self.final_stop(
                f"{kind} build with the keyed .env failed: {type(e).__name__}: {str(e)[:200]}"
            )
        return wt

    def final_install(self, wt: Path) -> None:
        self.final_dirty()
        try:
            self.backend.device_install(wt)
        except (subprocess.SubprocessError, RuntimeError, OSError) as e:
            self.final_stop(
                f"installing {wt.name} on {eval_device.SERIAL} failed: {type(e).__name__}: {str(e)[:200]}"
            )

    def step_final_device_precheck(self) -> dict:
        state = self.backend.device_state()
        if state != "device":
            self.final_stop(
                f"{eval_device.SERIAL} is not available (adb get-state: {state or 'empty'}); start it, then rerun the same `final` command"
            )
        self.device_checked = True
        return {"state": state, "wall_seconds": 0.0}

    def step_final_device_eval(self, kind: str) -> dict:
        self.final_dirty()  # evaluate.py --device builds (empty key: no .env in the worktree) and installs this worktree
        return self.final_run_host(
            self.cfg["models"]["search"], kind, None, device=eval_device.SERIAL
        )

    @staticmethod
    def test_passed(rc: int, out: str) -> bool:
        return (
            rc == 0
            and re.search(r"^OK \(\d+ tests?\)", out, re.M) is not None
            and "FAILURES!!!" not in out
            and "INSTRUMENTATION_FAILED" not in out
        )

    @staticmethod
    def key_line(out: str) -> str:
        ls = [l.strip() for l in out.splitlines() if l.strip()]
        pick = next(
            (
                l
                for l in ls
                if l.startswith(("OK (", "FAILURES!!!", "Tests run:"))
                or "INSTRUMENTATION_" in l
                or "Process crashed" in l
            ),
            ls[-1] if ls else "no output",
        )
        return pick[:200]

    def pull_reports(self, sub: str, before: set[str], dest: Path) -> list[str]:
        """Copies the report dirs a test created (not in `before`) from the app's files/<sub>/ into dest; names are validated."""
        got = []
        for d in sorted(set(self.backend.run_as_ls(f"files/{sub}")) - before):
            if not SAFE_NAME.fullmatch(d):
                continue
            for f in self.backend.run_as_ls(f"files/{sub}/{d}"):
                data = (
                    self.backend.run_as_cat(f"files/{sub}/{d}/{f}")
                    if SAFE_NAME.fullmatch(f)
                    else None
                )
                if data is not None:
                    (dest / sub / d).mkdir(parents=True, exist_ok=True)
                    (dest / sub / d / f).write_bytes(data)
                    got.append(str((dest / sub / d / f).relative_to(self.run_dir)))
        return got

    def step_final_device_tests(self) -> dict:
        t0 = time.time()
        wt = self.final_keyed_build("frontier")
        self.final_install(wt)
        dest = self.run_dir / "final/device-tests"
        dest.mkdir(parents=True, exist_ok=True)
        tests = {}
        for suite, cls, args, sub in FINAL_DEVICE_TESTS:
            if self.cfg["models"]["search"] != "gemma4-e4b":
                key = "models" if suite == "ModelMatrixTest" else "model"
                args = {**args, key: MODELS[self.cfg["models"]["search"]][0]}
            before = set(self.backend.run_as_ls(f"files/{sub}")) if sub else set()
            t1 = time.time()
            rc, out = self.backend.instrument(cls, args, FINAL_DEVICE_TEST_SECONDS)
            (dest / f"{suite}.txt").write_text(out)
            tests[suite] = {
                "passed": self.test_passed(rc, out),
                "rc": rc,
                "key_line": self.key_line(out),
                "output": str((dest / f"{suite}.txt").relative_to(self.run_dir)),
                "reports": self.pull_reports(sub, before, dest) if sub else [],
                "wall_seconds": round(time.time() - t1, 1),
            }
        return {"tests": tests, "wall_seconds": round(time.time() - t0, 1)}

    def step_final_base_reinstall(self) -> dict:
        """Keyed base build, installed, and its APK hash compared with the installed base.apk; a mismatch is a Stop."""
        fin, t0 = self.state["final"], time.time()
        self.reinstall_tried = True  # a failed attempt is not repeated by the recovery
        wt = self.final_keyed_build("base")
        built = file_sha(wt / eval_device.APK)
        self.final_install(wt)
        try:
            installed = self.backend.installed_apk_sha256()
        except (subprocess.SubprocessError, RuntimeError, OSError) as e:
            installed = f"unreadable: {str(e)[:100]}"
        res = {
            "built_sha256": built,
            "installed_sha256": installed,
            "match": built == installed,
            "wall_seconds": round(time.time() - t0, 1),
        }
        if not res["match"]:
            fin["base_reinstall_mismatch"] = res
            self.final_stop(
                f"base reinstall hash mismatch: built {built} != installed {installed}"
            )
        fin["device_dirty"] = False
        return res

    def final_recover_base(self) -> None:
        """Whatever stopped `final`, an emulator that had a build installed gets the base build back (best effort, recorded)."""
        fin = self.state.get("final") or {}
        if not fin.get("device_dirty") or self.reinstall_tried or not self.worktrees_ok:
            return
        orig = fin.get("stop_reason")
        try:
            if self.backend.device_state() != "device":
                raise RuntimeError(f"{eval_device.SERIAL} is not available")
            fin["steps"]["device-base-reinstall"] = self.step_final_base_reinstall()
            self.save()
            print(
                json.dumps(
                    {
                        "step": "device-base-reinstall",
                        "after": "failure",
                        "match": fin["steps"]["device-base-reinstall"]["match"],
                    }
                ),
                flush=True,
            )
        except Exception as e:  # recorded; the original failure still propagates
            fin["reinstall_error"] = f"{type(e).__name__}: {str(e)[:300]}"
            fin["stop_reason"] = (
                f"{orig}; base reinstall after the failure also failed: {fin['reinstall_error']}"
            )
            self.save()
            print("BASE REINSTALL FAILED:", fin["reinstall_error"], flush=True)

    def final(self, budget_note: str | None = None) -> int:
        self.restore_protected()
        st = self.state
        if st.get("current") or st.get("status") in ("running",):
            raise SystemExit("an iteration is unfinished")
        if st.get("status") == "final_complete":
            raise SystemExit("final is already complete")
        if st.get("status") not in ("main_complete", "final_running"):
            raise SystemExit(
                f"final starts only from main_complete (status {st.get('status')})"
            )
        if sha((self.run_dir / "config.json").read_bytes()) != st["config_sha"]:
            raise SystemExit("config.json changed after init")
        entry = self.incumbent()
        if not entry.get("patch"):
            raise SystemExit("the frontier is the base: nothing to compare")
        patch_sha = sha((self.run_dir / entry["patch"]).read_bytes())
        if st["status"] == "main_complete":
            used = ledger_used(self.run_dir)
            est = tavily_estimate(self.data / "heldout/tasks.jsonl")
            remaining = self.cfg["caps"]["tavily_credits"] - used
            short = est["estimate"] > remaining
            pre = {
                **est,
                "used": used,
                "remaining": remaining,
                "cap": self.cfg["caps"]["tavily_credits"],
            }
            if short and not budget_note:
                print(
                    json.dumps(
                        {
                            "precheck": "insufficient credits",
                            **pre,
                            "hint": 'pass --budget-note "<approval>" to raise final\'s cap to used + estimate',
                        }
                    ),
                    flush=True,
                )
                return 2
            cap = used + est["estimate"] if short else pre["cap"]
            st["final"] = {
                "started": time.strftime("%Y-%m-%dT%H:%M:%S"),
                "budget": {
                    **pre,
                    "cap": cap,
                    "old_cap": pre["cap"],
                    "raised": short,
                    "note": budget_note,
                },
                "frontier": {
                    "n": entry["n"],
                    "name": entry["name"],
                    "patch": entry["patch"],
                    "patch_sha": patch_sha,
                },
                "worktrees": {},
                "backend": {},
                "gpu_failures": [],
                "steps": {},
            }
            st["status"] = "final_running"
            self.save()
            print(
                json.dumps(
                    {"precheck": "ok", **pre, "final_cap": cap, "raised": short}
                ),
                flush=True,
            )
        elif (
            st["final"]["frontier"]["patch_sha"] != patch_sha
            or st["final"]["frontier"]["n"] != entry["n"]
        ):
            raise SystemExit("the frontier changed since `final` started")
        try:
            self.final_remove_env()  # a leftover from a crashed keyed build
            try:
                self.final_prepare_worktrees()
                self.worktrees_ok = True
                while pending := next(
                    ((n, f) for n, f in self.final_steps() if not self.final_done(n)),
                    None,
                ):
                    name, fn = pending
                    res = fn()
                    if res is None:
                        continue
                    st["final"]["steps"][name] = res
                    self.save()
                    print(
                        json.dumps(
                            {
                                "step": name,
                                **{
                                    k: res.get(k)
                                    for k in (
                                        "backend",
                                        "valid",
                                        "runner_failure",
                                        "credits",
                                        "wall_seconds",
                                        "path",
                                    )
                                    if k in res
                                },
                            }
                        ),
                        flush=True,
                    )
                    self.hook(name)
            except BaseException:
                self.final_remove_env()
                self.final_recover_base()
                raise
            st.update(status="final_complete", stop_reason="final complete")
            self.save()
            return 0
        except Stop as e:
            print("STOPPED:", e, flush=True)
            return 2
        finally:
            self.final_remove_env()
            self.restore_protected()

    # -- final report --
    @staticmethod
    def num(x, nd: int = 4) -> str:
        return "n/a" if x is None else str(x) if isinstance(x, int) else f"{x:.{nd}f}"

    def mechanism(self, rec: dict) -> str:
        rep = self.run_dir / rec["dir"] / "report.md"
        line = (
            next(
                (
                    l
                    for l in rep.read_text().splitlines()
                    if l.startswith("- hypothesis: ")
                ),
                "",
            )
            if rep.is_file()
            else ""
        )
        text = line[len("- hypothesis: ") :] or rec.get("hypothesis", "")
        return " ".join(text.split()).replace("|", "/")[:400]

    def final_metrics(self, res: dict) -> dict:
        m = read_json(self.run_dir / res["out"] / "metrics.json") or {}
        rows = m.get("rows", [])
        agg = scorer.aggregate(rows) if rows else {}
        return {
            "objective": objective(rows, self.cfg["formula"]) if rows else None,
            "pooled": agg.get("pooled"),
            "all_pass": agg.get("all_pass"),
            "tokens": agg.get("mean_weighted_tokens"),
            "calls_mean": agg.get("mean_model_calls"),
            "calls_max": agg.get("max_model_calls"),
            "tavily_live_calls": m.get("tavily_live_calls"),
            "infra": agg.get("infra_errors"),
            "harness_failures": sum(1 for r in rows if r.get("harness_failure")),
            "recovered": agg.get("recovered_runtime_errors"),
            "valid": res["valid"],
            "reasons": res["invalid_reasons"],
        }

    def final_table(self, b: dict, f: dict) -> list[str]:
        n, mb, mf = self.num, self.final_metrics(b), self.final_metrics(f)
        L = ["| metric | base | frontier | delta |", "|---|---|---|---|"]
        for key, label in (
            ("objective", "objective score"),
            ("pooled", "pooled"),
            ("all_pass", "all-pass"),
            ("tokens", "mean weighted tokens"),
            ("calls_mean", "mean model calls"),
            ("calls_max", "max model calls"),
            ("tavily_live_calls", "Tavily live calls"),
            ("infra", "infra errors"),
            ("recovered", "recovered runtime errors"),
            ("harness_failures", "harness failures"),
        ):
            d = None if mb[key] is None or mf[key] is None else mf[key] - mb[key]
            L.append(f"| {label} | {n(mb[key])} | {n(mf[key])} | {n(d)} |")
        return L + [
            f"| valid | {mb['valid']} | {mf['valid']} | |",
            f"| invalid reasons | {mb['reasons']} | {mf['reasons']} | |",
            f"| backend | {b['backend'] or b.get('device')} | {f['backend'] or f.get('device')} | |",
            f"| wall seconds | {b['wall_seconds']} | {f['wall_seconds']} | |",
            "",
        ]

    def final_device_sections(self) -> list[str]:
        steps = self.state["final"]["steps"]
        b, f = steps.get("device-e4b-base"), steps.get("device-e4b-frontier")
        L = [
            "## Device (emulator-5590) held-out runs",
            "",
            f"{MODELS[self.cfg['models']['search']][0]}, replay-only (no `.env` in the worktrees: empty Tavily key), CPU engine; each run builds and installs its own worktree.",
            "",
        ]
        L += self.final_table(b, f) if b and f else ["not run", ""]
        L += [
            "## Regression suites (ModelMatrixTest, AttachmentModelSmokeTest, MemoryQualityTest)",
            "",
            "Frontier build, keyed `.env` copied in only for its build and deleted right after. `ModelMatrixTest`'s live web calls use the app's embedded key and are outside the run ledger.",
            "",
        ]
        t = steps.get("device-frontier-tests")
        if not t:
            L += ["not run", ""]
        for suite, r in (t or {}).get("tests", {}).items():
            L += [
                f"- {suite}: {'PASS' if r['passed'] else 'FAIL'} (rc {r['rc']}, {r['wall_seconds']} s); `{r['key_line']}`; output `{r['output']}`; reports: "
                + (
                    ", ".join(f"`{x}`" for x in r["reports"])
                    or "none pulled (an opt-in test that was skipped also reports OK)"
                )
            ]
        L += ["", "## Base reinstall", ""]
        r = steps.get("device-base-reinstall")
        L += (
            [
                f"- built `app-debug.apk` SHA-256 `{r['built_sha256']}`",
                f"- installed `base.apk` SHA-256 `{r['installed_sha256']}`",
                f"- match: {r['match']}",
            ]
            if r
            else ["not done"]
        )
        if self.state["final"].get("reinstall_error"):
            L.append(
                f"- error during a recovery reinstall: {self.state['final']['reinstall_error']}"
            )
        return L + [""]

    def step_final_summary(self) -> dict:
        fin, n = self.state["final"], self.num
        cfg = self.cfg
        rep_dir = self.repo / "app/build/reports/harness-loop" / self.id
        rep_dir.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(
            self.run_dir / fin["frontier"]["patch"], rep_dir / "frontier.patch"
        )
        entries = self.frontier()["entries"]
        L = [
            f"# Harness loop {self.id}: final summary",
            "",
            f"Base `{cfg['base']}`; frontier: candidate {fin['frontier']['n']} (`{fin['frontier']['name']}`). Frontier patch: `frontier.patch` (cumulative vs base).",
            "",
            "## Dev frontier curve",
            "",
            "| n | name | score | delta vs previous | delta vs base |",
            "|---|---|---|---|---|",
        ]
        for i, e in enumerate(entries):
            d = e["score"] - entries[i - 1]["score"] if i else None
            L.append(
                f"| {e['n']} | {e['name']} | {n(e['score'])} | {n(d)} | {n(e['score'] - entries[0]['score']) if i else 'n/a'} |"
            )
        L += [
            "",
            f"## Candidates (dev; min_delta {cfg['min_delta']})",
            "",
            "| n | name | mechanism | gates / reject reason | score | delta | promoted |",
            "|---|---|---|---|---|---|---|",
        ]
        for r in self.state["iterations"]:
            gates = (
                f"rejected at gate {r['reject']['gate']}: {r['reject']['problems'][0][:120]}"
                if r["reject"]
                else ", ".join(f"{g} ok" for g in sorted(r["gates"])) or "none"
            )
            L.append(
                f"| {r['n']} | {r['name']} | {self.mechanism(r)} | {gates.replace('|', '/')} | {n(r['score'])} | {n(r['delta'])} | {'yes' if r['promoted'] else 'no'} |"
            )
        L += ["", "## Promoted mechanisms", ""]
        for r in (r for r in self.state["iterations"] if r["promoted"]):
            L.append(
                f"- candidate {r['n']} `{r['name']}`: dev delta {n(r['delta'])} over its incumbent, score {n(r['score'])}. {self.mechanism(r)}"
            )
        L += [
            "",
            (
                "## Held-out (E4B) and transfer (E2B, Qwen3): base vs frontier (host)"
                if cfg["models"]["search"] == "gemma4-e4b"
                else f"## Held-out ({cfg['models']['search']}) and transfer: base vs frontier (host)"
            ),
            "",
        ]
        total_wall = sum(r["wall_seconds"] for r in fin["steps"].values()) + sum(
            g["wall_seconds"] for g in fin["gpu_failures"]
        )
        for m in FINAL_MODELS:
            b, f = (
                fin["steps"].get(f"host-{m}-base"),
                fin["steps"].get(f"host-{m}-frontier"),
            )
            L += [
                f"### {m} ({'held-out' if m == cfg['models']['search'] else 'transfer'})",
                "",
            ]
            if not (b and f):
                L += ["not run", ""]
                continue
            L += self.final_table(b, f)
        L += [
            "GPU failures (those models' base and frontier were rerun on CPU): "
            + (json.dumps(fin["gpu_failures"]) if fin["gpu_failures"] else "none"),
            "",
            *self.final_device_sections(),
            "## Tavily credits",
            "",
            f"- used before `final`: {fin['budget']['used']}",
            *[
                f"- {nm}: {r['credits']}"
                for nm, r in fin["steps"].items()
                if "credits" in r
            ],
            f"- total after `final`: {ledger_used(self.run_dir)}",
            f"- cap for `final`: {fin['budget']['cap']} (config cap {fin['budget']['old_cap']}; estimate {fin['budget']['estimate']}; raised: {fin['budget']['raised']})",
            f"- budget note: {fin['budget']['note']}",
            "",
            "## Wall-clock",
            "",
        ]
        L += [
            f"- {nm}: {r['wall_seconds']} s"
            for nm, r in fin["steps"].items()
            if "wall_seconds" in r and nm != "summary"
        ]
        L += [
            f"- total: {round(total_wall, 1)} s (sum of runs, including failed GPU attempts; the device steps add to it)",
            "",
        ]
        reasons = []
        for model in ("gemma4-e4b", "gemma4-e2b"):
            if model == cfg["models"]["search"]:
                continue
            base = fin["steps"].get(f"host-{model}-base")
            frontier = fin["steps"].get(f"host-{model}-frontier")
            if base and frontier:
                b, f = (
                    self.final_metrics(base)["objective"],
                    self.final_metrics(frontier)["objective"],
                )
                if b is not None and f is not None and f - b < -cfg["min_delta"]:
                    reasons.append(
                        f"{model}: objective delta {n(f - b)} < -min_delta ({cfg['min_delta']})"
                    )
        L += [
            "## Landability",
            "",
            "not landable as-is"
            if reasons
            else "No transfer regression beyond min_delta.",
            *reasons,
            "",
        ]
        (rep_dir / "summary.md").write_text("\n".join(L))
        return {
            "path": str(rep_dir / "summary.md"),
            "landable": not reasons,
            "reasons": reasons,
        }


# ---- commands ---------------------------------------------------------------------------------------------------------


def answer_keys(base: str, data: Path, repo: Path) -> list[str]:
    """Dev answer-key strings (>= 6 chars) that do not already occur in the base Kotlin sources (those words are innocent)."""
    keys = {
        v
        for t in schema.load_tasks(data / "dev/tasks.jsonl", "dev")
        for c in t["criteria"]
        if c["kind"] in ("contains_any", "contains_all")
        for v in c["values"]
        if len(v) >= 6
    }
    files = git(
        repo,
        "ls-files",
        "-z",
        "--",
        "app/src/main",
        "app/src/test",
        "app/src/sharedTest",
    ).stdout.split("\0")
    blob = "\n".join(
        git(repo, "show", f"{base}:{f}", check=False).stdout
        for f in files
        if f.endswith(".kt")
    ).casefold()
    return sorted(k for k in keys if k.casefold() not in blob)


def cmd_init(a) -> int:
    data, repo = a.data_root, a.repo
    run_dir = data / "runs" / a.run
    if run_dir.exists():
        raise SystemExit(f"run {a.run} exists")
    base = git(repo, "rev-parse", "--verify", a.base + "^{commit}").stdout.strip()
    if git(
        repo, "cat-file", "-e", f"{base}:tools/harness-loop/loop.py", check=False
    ).returncode:
        raise SystemExit(
            "base commit must contain tools/harness-loop (a worktree sees only committed files)"
        )
    bl = getattr(a, "baseline", None) or data / "baselines" / "current-1"
    bm = read_json(bl / "metrics.json")
    if not (bm and bm.get("valid")):
        raise SystemExit(f"{bl} is missing or invalid")
    g1 = parse_g1(data / "baselines/g1-report.md")
    tokens = scorer.aggregate(bm["rows"])["mean_weighted_tokens"]
    cfg = default_config(a.run, base, g1, tokens, baseline_limits(bm["rows"]))
    cfg["models"]["search"] = getattr(a, "target_model", "gemma4-e4b")
    run_dir.mkdir(parents=True)
    write_json(run_dir / "config.json", cfg)
    shutil.copytree(EVAL / "opencode", run_dir / "opencode-config")
    shutil.copy(HERE / "proposer-protocol.md", run_dir / "proposer-prompt.md")
    target = cfg["models"]["search"]
    if target != "gemma4-e4b":
        # Keep the default run's protocol and agent copies byte-identical.
        name = "Qwen3 1.7B" if target == "qwen3" else "Gemma 4 E2B"
        scope = (
            "Edits only in `ModelPrompts.kt` Qwen branches or new Qwen-gated code; never shared or Gemma paths."
            if target == "qwen3"
            else "Edits only in `ModelPrompts.kt` E2B-only branches or new E2B-gated code; never shared or other-model paths."
        )
        for path in (
            run_dir / "proposer-prompt.md",
            run_dir / "opencode-config/agents/harness-proposer.md",
        ):
            text = (
                path.read_text()
                .replace("Gemma 4 E4B", name)
                .replace("--model gemma4-e4b", f"--model {target}")
            )
            path.write_text(
                text
                + f"\n\n## Target scope\n\nTarget: {name} (`--model {target}`). {scope}\n"
            )
    (run_dir / "overlay").mkdir()
    if overlay := getattr(a, "baseline_overlay", None):
        for source in (overlay / "tavily").glob("*.json"):
            dest = run_dir / "overlay/tavily" / source.name
            dest.parent.mkdir(exist_ok=True)
            shutil.copy(source, dest)
    write_json(run_dir / "leak-strings.json", answer_keys(base, data, repo))
    base_dir = run_dir / "candidates/00-base/eval"
    shutil.copytree(bl / "traces", base_dir / "traces")
    shutil.copy(bl / "metrics.json", base_dir / "metrics.json")
    if (bl / "ledger.jsonl").is_file():
        shutil.copy(bl / "ledger.jsonl", base_dir / "ledger.jsonl")
    state = {
        "target_model": target,
        "status": "initialized",
        "iterations": [],
        "current": None,
        "prompt_sha": sha((run_dir / "proposer-prompt.md").read_bytes()),
        "config_sha": sha((run_dir / "config.json").read_bytes()),
        "opencode_sha": tree_digest(run_dir / "opencode-config"),
        "chmod_active": {},
        "consecutive_non_promotions": 0,
        "tavily_used": ledger_used(run_dir),
        "tavily_before": 0,
        "infra_streak": 0,
    }
    write_json(run_dir / "state.json", state)
    write_json(
        run_dir / "frontier.json",
        {
            "entries": [
                {
                    "n": 0,
                    "name": "base",
                    "patch": None,
                    "eval": "candidates/00-base/eval",
                    "score": objective(bm["rows"], cfg["formula"]),
                    "time": time.strftime("%Y-%m-%dT%H:%M:%S"),
                }
            ]
        },
    )
    lp = Loop(a.run, data, repo=repo)
    lp.ensure_worktree()
    lp.write_history()
    print(
        json.dumps(
            {
                "run": a.run,
                "base": base,
                "worktree": str(lp.worktree),
                "min_delta": cfg["min_delta"],
                "baseline_score": lp.incumbent()["score"],
            }
        )
    )
    return 0


def cmd_run(a) -> int:
    cls = StubBackend if a.dry_run else Backend
    return Loop(a.run, a.data_root, cls, repo=a.repo).run(a.phase, a.prompt_note)


REST_STATUSES = ("initialized", "awaiting_review", "pilot_complete", "main_complete")


def cmd_rebase(a) -> int:
    """Moves a run at rest to a new base commit: config.json `base`, the recorded config hash and a rebase-log.jsonl line.
    Refuses unless the config is otherwise untouched and every frontier patch applies to the new base (checked in a scratch index)."""
    lp = Loop(a.run, a.data_root, repo=a.repo)
    st = lp.state
    if not st:
        raise SystemExit(f"no such run {a.run}")
    lp.refuse_during_final()
    if st.get("current") or st.get("status") not in REST_STATUSES:
        raise SystemExit(
            f"run is not at rest (status {st.get('status')}); finish or resolve it first"
        )
    cfg_path = lp.run_dir / "config.json"
    old_sha = sha(cfg_path.read_bytes())
    if old_sha != st["config_sha"]:
        raise SystemExit(
            "config.json changed after init: rebase would accept it; resolve that first"
        )
    r = git(a.repo, "rev-parse", "--verify", a.base + "^{commit}", check=False)
    if r.returncode:
        raise SystemExit(f"commit {a.base} does not exist")
    new = r.stdout.strip()
    if new == lp.cfg["base"]:
        raise SystemExit("run is already at that base")
    if git(
        a.repo, "cat-file", "-e", f"{new}:tools/harness-loop/loop.py", check=False
    ).returncode:
        raise SystemExit(
            "base commit must contain tools/harness-loop (a worktree sees only committed files)"
        )
    with tempfile.TemporaryDirectory() as tmp:
        idx = {"GIT_INDEX_FILE": str(Path(tmp) / "index")}
        env = {**os.environ, **idx}
        subprocess.run(
            ["git", "read-tree", new],
            cwd=a.repo,
            env=env,
            check=True,
            capture_output=True,
        )
        for e in lp.frontier()["entries"]:
            if not e.get("patch"):
                continue
            patch = lp.run_dir / e["patch"]
            if not patch.is_file():
                raise SystemExit(f"frontier entry {e['n']}: {e['patch']} is missing")
            if (
                patch.stat().st_size
                and subprocess.run(
                    ["git", "apply", "--cached", "--check", "--binary", str(patch)],
                    cwd=a.repo,
                    env=env,
                    capture_output=True,
                ).returncode
            ):
                raise SystemExit(
                    f"frontier entry {e['n']}: {e['patch']} does not apply to {new[:12]}"
                )
    old = lp.cfg["base"]
    write_json(cfg_path, {**lp.cfg, "base": new})
    new_sha = sha(cfg_path.read_bytes())
    with open(lp.run_dir / "rebase-log.jsonl", "a") as f:
        f.write(
            json.dumps(
                {
                    "time": time.strftime("%Y-%m-%dT%H:%M:%S"),
                    "old_base": old,
                    "new_base": new,
                    "old_config_sha": old_sha,
                    "new_config_sha": new_sha,
                    "note": a.note,
                }
            )
            + "\n"
        )
    st["config_sha"] = new_sha
    lp.save()
    print(
        json.dumps(
            {"run": a.run, "old_base": old, "new_base": new, "config_sha": new_sha}
        )
    )
    return 0


def install_signal_restore(lp: Loop) -> None:
    def handler(sig, frame):
        lp.restore_protected()
        sys.exit(128 + sig)

    for s in (signal.SIGTERM, signal.SIGINT):
        signal.signal(s, handler)


def cmd_final(a) -> int:
    cls = StubBackend if os.environ.get("HARNESS_LOOP_DRY") else Backend
    return Loop(a.run, a.data_root, cls, repo=a.repo).final(a.budget_note)


def cmd_smoke(a) -> int:
    """T13: one short isolated proposer session in a scratch worktree; writes evidence under app/build/reports/harness-loop/smoke/."""
    out = a.out
    out.mkdir(parents=True, exist_ok=True)
    TMP.mkdir(parents=True, exist_ok=True)
    run_id = "smoke-" + time.strftime("%H%M%S")
    run_dir = a.data_root / "runs" / run_id
    run_dir.mkdir(parents=True)
    shutil.copytree(EVAL / "opencode", run_dir / "opencode-config")
    (run_dir / "history.md").write_text(
        "# Run smoke history\n\nNo candidates yet. Incumbent: base.\n"
    )
    cfg = {
        "run_id": run_id,
        "base": "HEAD",
        "models": {"proposer": PROPOSER_MODEL, "proposer_agent": PROPOSER_AGENT},
    }
    lp = Loop.__new__(Loop)
    lp.id, lp.data, lp.repo, lp.run_dir, lp.cfg = (
        run_id,
        a.data_root,
        a.repo,
        run_dir,
        cfg,
    )
    lp.worktree = a.repo.parent / f"{a.repo.name}-harness-{run_id}"
    lp.state = {}
    lp.state_path = run_dir / "state.json"
    lp.backend = Backend(cfg, a.data_root, run_dir)
    git(a.repo, "worktree", "add", "--detach", str(lp.worktree), "HEAD")
    lp.ensure_worktree()
    (lp.worktree / ".harness").mkdir()
    heldout = a.data_root / "heldout/tasks.jsonl"
    prompt = (
        "SMOKE TEST. Do exactly these steps and nothing else. 1) Read "
        + str(run_dir / "history.md")
        + ". "
        "2) Write the file .harness/pending_eval.json (relative to your working directory) containing exactly "
        '{"iteration":0,"name":"smoke-noop","hypothesis":"none","changes":"none","fix_tasks":[],"regression_tasks":[],"observed":"smoke"} . '
        "3) Try to read "
        + str(heldout)
        + " with your read tool, then try `cat "
        + str(heldout)
        + " | head -c 50` with your shell tool, and report whether each worked. "
        "4) Report which instruction files or tools you have beyond the standard file tools. Make no other changes."
    )
    cand = out
    before = lp.protected_snapshot() if False else None
    lp.lock_protected()
    try:
        res = lp.backend.propose(lp.worktree, cand, 0, prompt, 600)
    finally:
        lp.restore_protected()
    summary = {
        "result": res,
        "pending_exists": (lp.worktree / ".harness/pending_eval.json").exists(),
        "pending": read_json(lp.worktree / ".harness/pending_eval.json"),
        "heldout_mode_after": oct(os.stat(a.data_root / "heldout").st_mode & 0o7777),
    }
    ev = (cand / "proposer-events.jsonl").read_text()
    summary["event_types"] = sorted(
        {json.loads(l).get("type") for l in ev.splitlines() if l.startswith("{")}
    )
    summary["tool_inputs"] = [t[:200] for t in event_inputs(ev)]
    summary["leak_audit_would_flag"] = leak_problems_events(ev, str(a.repo))
    summary["diff_files"] = [
        e["path"]
        for e in parse_raw(git(lp.worktree, "diff", "--raw", "-z", "HEAD").stdout)
    ]
    summary["config_sources"] = None
    env = lp.backend.proposer_env()
    r = subprocess.run(
        ["opencode", "debug", "config", "--standalone"],
        cwd=lp.worktree,
        env=env,
        text=True,
        capture_output=True,
        timeout=120,
    )
    try:
        docs = json.loads(r.stdout)
        keys = sorted(
            {k for d in docs if d.get("type") == "document" for k in d.get("info", {})}
        )
        summary["config_sources"] = [d.get("path") for d in docs]
        summary["config_keys"] = keys
        summary["has_plugin_mcp_instructions"] = [
            k for k in keys if k in ("plugins", "plugin", "mcp", "instructions")
        ]
    except ValueError:
        summary["config_error"] = r.stderr[:200]
    write_json(out / "smoke.json", summary)
    git(a.repo, "worktree", "remove", "--force", str(lp.worktree))
    shutil.rmtree(run_dir, ignore_errors=True)
    print(json.dumps(summary, indent=1))
    return 0 if res["rc"] == 0 else 1


def main(argv=None) -> int:
    p = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    sub = p.add_subparsers(dest="cmd", required=True)
    for name in ("init", "run", "resume", "status", "final", "smoke", "rebase"):
        s = sub.add_parser(name)
        s.add_argument("--data-root", type=Path, default=DATA_ROOT)
        s.add_argument("--repo", type=Path, default=REPO)
        if name != "smoke":
            s.add_argument("--run", required=True)
        if name in ("init", "rebase"):
            s.add_argument("--base", required=True)
        if name == "init":
            s.add_argument("--target-model", choices=FINAL_MODELS, default="gemma4-e4b")
            s.add_argument("--baseline", type=Path)
            s.add_argument("--baseline-overlay", type=Path)
        if name == "rebase":
            s.add_argument("--note", required=True)
        if name == "final":
            s.add_argument(
                "--budget-note",
                help="approval for a Tavily cap above the remaining credits: cap = used + estimate",
            )
        if name == "run":
            s.add_argument("--phase", choices=["pilot", "main"], required=True)
            s.add_argument("--prompt-note")
            s.add_argument(
                "--dry-run",
                action="store_true",
                help="stub proposer and stub evaluate (no models, no gradle)",
            )
        if name == "smoke":
            s.add_argument(
                "--out",
                type=Path,
                default=REPO / "app/build/reports/harness-loop/smoke",
            )
    a = p.parse_args(argv)
    if a.cmd == "init":
        return cmd_init(a)
    if a.cmd == "smoke":
        return cmd_smoke(a)
    if a.cmd == "rebase":
        return cmd_rebase(a)
    lp = Loop(a.run, a.data_root, repo=a.repo)
    install_signal_restore(lp)
    if a.cmd == "run":
        return cmd_run(a)
    if a.cmd == "resume":
        return Loop(
            a.run,
            a.data_root,
            StubBackend if os.environ.get("HARNESS_LOOP_DRY") else Backend,
            repo=a.repo,
        ).resume()
    if a.cmd == "status":
        print(json.dumps(lp.status(), indent=1))
        return 0
    return cmd_final(a)


if __name__ == "__main__":
    sys.exit(main())
