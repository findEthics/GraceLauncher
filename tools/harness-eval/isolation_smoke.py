#!/usr/bin/env python3
"""Judge isolation smoke (AC3). Writes app/build/reports/harness-eval/judge-isolation/{summary.md,evidence.json}.

Checks: 1 xhigh call works; 2 resolved config has no plugin/MCP/instructions and input tokens are far below a
normal-config control call (control session deleted); 3 no tool_use events; 4 no session in the normal list;
5 ~/.config/opencode hashes unchanged.
"""

from __future__ import annotations

import hashlib
import json
import os
import sqlite3
import subprocess
import sys
import tempfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import judge  # noqa: E402

REPO = Path(__file__).resolve().parents[2]
OUT = REPO / "app/build/reports/harness-eval/judge-isolation"
GLOBAL_DIR = Path.home() / ".config/opencode"
DB = Path.home() / ".local/share/opencode/opencode.db"
PAYLOAD = judge.build_payload(
    "What is the capital of France?",
    "Paris is the capital of France.",
    "[1] Wikipedia: Paris is the capital and largest city of France.",
    [{"id": "c1", "rubric": "States that Paris is the capital."}],
)


def tree_hash(root: Path) -> str:
    """SHA-256 over relative path + size + content hash of every file (node_modules included, symlinks by target)."""
    h = hashlib.sha256()
    for p in sorted(root.rglob("*")):
        if p.is_symlink():
            h.update(f"L {p.relative_to(root)} {os.readlink(p)}\n".encode())
        elif p.is_file():
            h.update(f"F {p.relative_to(root)} {p.stat().st_size} ".encode())
            with p.open("rb") as f:
                for chunk in iter(lambda: f.read(1 << 20), b""):
                    h.update(chunk)
            h.update(b"\n")
    return h.hexdigest()


def events(ndjson: str) -> list[dict]:
    out = []
    for line in ndjson.splitlines():
        try:
            out.append(json.loads(line))
        except ValueError:
            pass
    return out


def input_tokens(evs: list[dict]) -> int:
    """Fresh input plus cache reads/writes: cached prefixes would otherwise hide the system prompt."""
    t = [e["part"]["tokens"] for e in evs if e.get("type") == "step_finish"]
    return sum(x["input"] + x["cache"]["read"] + x["cache"]["write"] for x in t)


def session_ids_in_db(ids: set[str]) -> list[str]:
    con = sqlite3.connect(f"file:{DB}?mode=ro", uri=True)
    try:
        found = []
        for t in ("session", "session_v2"):
            for sid in ids:
                if con.execute(f"select 1 from {t} where id=?", (sid,)).fetchone():
                    found.append(f"{t}:{sid}")
        return found
    finally:
        con.close()


def main() -> int:
    OUT.mkdir(parents=True, exist_ok=True)
    judge.TMP_ROOT.mkdir(parents=True, exist_ok=True)
    cwd = Path(tempfile.mkdtemp(prefix="isolation-", dir=judge.TMP_ROOT))
    ev: dict = {}
    before = tree_hash(GLOBAL_DIR)
    env = judge.judge_env()

    # 1+3: isolated xhigh call
    rc, out, err = judge.run_opencode(
        [
            "run",
            "--standalone",
            "--agent",
            judge.JUDGE_AGENT,
            "-m",
            judge.JUDGE_MODEL,
            "--format",
            "json",
            PAYLOAD,
        ],
        env,
        cwd,
        300,
    )
    evs = events(out)
    types = sorted({e.get("type") for e in evs})
    text = judge.extract_text(out)
    verdict = judge.parse_response(text, ["c1"])
    sids = {e["sessionID"] for e in evs if "sessionID" in e}
    ev["isolated"] = {
        "exit": rc,
        "event_types": types,
        "input_tokens": input_tokens(evs),
        "verdict": verdict,
        "tool_events": [t for t in types if "tool" in (t or "")],
        "session_ids": sorted(sids),
    }

    # 2a: resolved config of the isolated run
    rc2, cfg, _ = judge.run_opencode(["debug", "config", "--standalone"], env, cwd, 120)
    docs = json.loads(cfg)
    keys = sorted(
        {k for d in docs if d.get("type") == "document" for k in d.get("info", {})}
    )
    ev["config"] = {
        "sources": [d["path"] for d in docs],
        "top_level_keys": keys,
        "has_plugin_mcp_instructions": [
            k for k in keys if k in ("plugins", "plugin", "mcp", "instructions")
        ],
    }
    rc3, agents, _ = judge.run_opencode(
        ["debug", "agents", "--standalone"], env, cwd, 120
    )
    ev["agents"] = sorted(a["id"] for a in json.loads(agents))

    # 2b: control call with the normal config (same payload, plan agent, archived, then deleted)
    cenv = {k: v for k, v in os.environ.items() if not k.startswith("OPENCODE_CONFIG")}
    rcc, cout, cerr = judge.run_opencode(
        [
            "run",
            "--standalone",
            "--archived",
            "--agent",
            "plan",
            "-m",
            "zllm-openai/openai/gpt-6-luna",
            "--format",
            "json",
            PAYLOAD,
        ],
        cenv,
        cwd,
        300,
    )
    cevs = events(cout)
    csids = {e["sessionID"] for e in cevs if "sessionID" in e}
    ev["control"] = {
        "exit": rcc,
        "step_tokens": [
            e["part"]["tokens"] for e in cevs if e.get("type") == "step_finish"
        ],
        "tool_parts": [
            json.dumps(e["part"])[:300] for e in cevs if e.get("type") == "tool_use"
        ],
        "events": [e.get("type") for e in cevs],
        "stderr": cerr[:300],
        "input_tokens": input_tokens(cevs),
        "session_ids": sorted(csids),
        "tool_events": [
            t for t in sorted({e.get("type") for e in cevs}) if "tool" in (t or "")
        ],
    }
    deleted = []
    for sid in csids:
        r, o, e = judge.run_opencode(
            ["session", "delete", sid, "--standalone"], cenv, cwd, 60
        )
        deleted.append({"id": sid, "exit": r})
    ev["control"]["deleted"] = deleted

    # 4: normal session list / db
    r, lst, _ = judge.run_opencode(
        ["session", "list", "--standalone", "--format", "json"], cenv, cwd, 60
    )
    listed = {s.get("id") for s in json.loads(lst or "[]")} if r == 0 else set()
    ev["sessions"] = {
        "isolated_in_list": sorted(listed & sids),
        "isolated_in_db": session_ids_in_db(sids),
        "control_in_list": sorted(listed & csids),
        "control_in_db": session_ids_in_db(csids),
    }

    # 5: global config unchanged
    after = tree_hash(GLOBAL_DIR)
    ev["global_config"] = {
        "before": before,
        "after": after,
        "unchanged": before == after,
    }

    iso, ctl = ev["isolated"]["input_tokens"], ev["control"]["input_tokens"]
    checks = {
        "1 xhigh call works": rc == 0 and verdict["c1"]["pass"] is True,
        "2 config isolated, tokens far below control": not ev["config"][
            "has_plugin_mcp_instructions"
        ]
        and all("harness-eval/opencode" in s for s in ev["config"]["sources"])
        and iso * 5 < ctl,
        "3 no tool events": not ev["isolated"]["tool_events"],
        "4 no session in normal list/db": not (
            ev["sessions"]["isolated_in_list"]
            or ev["sessions"]["isolated_in_db"]
            or ev["sessions"]["control_in_list"]
            or ev["sessions"]["control_in_db"]
        ),
        "5 global config unchanged": ev["global_config"]["unchanged"],
    }
    ev["checks"] = checks
    (OUT / "evidence.json").write_text(json.dumps(ev, indent=2))
    lines = ["# Judge isolation (T5, AC3)", "", "| Check | Result |", "|---|---|"]
    lines += [f"| {k} | {'PASS' if v else 'FAIL'} |" for k, v in checks.items()]
    lines += [
        "",
        f"- Isolated input tokens: {iso}; control (normal config, plan agent): {ctl}.",
        f"- Config sources: {ev['config']['sources']}; keys: {keys}.",
        f"- Isolated agents: {ev['agents']}.",
        f"- Event types: {types}.",
        "- Raw evidence: `evidence.json`.",
    ]
    (OUT / "summary.md").write_text("\n".join(lines) + "\n")
    print("\n".join(lines))
    return 0 if all(checks.values()) else 1


if __name__ == "__main__":
    sys.exit(main())
