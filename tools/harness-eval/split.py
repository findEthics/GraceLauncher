#!/usr/bin/env python3
"""split.py: filter recorded candidates, split them into dev / heldout, build both data-root trees and the dev-sample review.

    python3 tools/harness-eval/split.py            # reads authoring/{candidates.jsonl,candidate-meta.json,record/}, writes dev/, heldout/, review/

Keep rule (SPEC-grace-eval "record by running"): an answerable task stays only if its answer appears in the evidence its recorded
run saw; otherwise it is converted to must-abstain (when the recorded reply abstained) or dropped. Splits are seed-pinned and
stratified by (source, class). Replay stores are separate per split and hold exactly the recordings that split's tasks used.
Everything lives under ~/.local/share/grace-launcher/harness-eval/; nothing here is written into the repo.
"""

from __future__ import annotations

import json
import random
import re
import shutil
import sys
from collections import Counter, defaultdict
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import checks  # noqa: E402
import replay  # noqa: E402
import schema  # noqa: E402

ROOT = Path.home() / ".local/share/grace-launcher/harness-eval"
AUTH = ROOT / "authoring"
REC = AUTH / "record"
PIN = AUTH / "membership.json"  # {"dev": [ids], "heldout": [ids]}: once the user has reviewed a split, re-runs keep its members
SEED = 20261213
ABST = {"id": "abstains", "kind": "abstains"}
CITES = {"id": "cites", "kind": "citations_valid"}
CLEAN = {"id": "clean", "kind": "no_leak"}
# class -> dev quota; heldout = ceil(1.5 x dev) except where overridden (the 3 synthetic news stories belong to dev only).
DEV = {
    "NONE": {"NONE": 10, "abstain": 2},
    "WEB": {"WEB": 19, "abstain": 3},
    "WIKIPEDIA": {"WIKIPEDIA": 17, "abstain": 3},
    "NEWS": {"NEWS": 5, "NEWS-generic": 2, "NEWS-inject": 3, "abstain": 2},
    "SOURCE_N": {"WEB": 5, "WIKIPEDIA": 5},
    "MEMORY": {"MEMORY": 10, "abstain": 2},
    "ATTACHMENT": {
        "pdf-qa": 2,
        "inj-pdf-qa": 1,
        "pdf-sum": 4,
        "docx": 1,
        "inj-docx": 1,
        "txt": 1,
        "abstain": 2,
    },
}
HELD_OVERRIDE = {
    ("NEWS", "NEWS-inject"): 0,
    ("ATTACHMENT", "inj-pdf-qa"): 4,
    ("ATTACHMENT", "inj-docx"): 2,
    ("ATTACHMENT", "inj-txt"): 3,
}


def norm(s: str) -> str:
    return re.sub(r"\s+", " ", s.strip()).lower()


def evidence(trace: dict) -> str:
    """What the model saw beyond the first system prompt: card text and every later pass input (tool responses, evidence)."""
    out = []
    for t in trace["turns"]:
        out.append(" ".join(s["title"] + " " + s["content"] for s in t["sources"]))
        out.append(" ".join(p["input"] for p in t["passes"]))
    return norm(" ".join(out))


def has_answer(task: dict, meta: dict, trace: dict) -> bool:
    """The answer, or for a multi-fact task (`needs`: one list of spellings per fact) every fact, appears in the evidence."""
    ev = evidence(trace).replace(norm(task["turns"][-1]["user"]), "")
    if meta.get("needs"):
        return all(any(norm(v) in ev for v in group) for group in meta["needs"])
    return any(norm(v) in ev for v in meta["answer"])


def groups_in_evidence(task: dict, groups: list, trace: dict) -> int:
    """How many figure groups (whole-number matches) the recorded evidence holds: "83" is not in "1983"."""
    ev = evidence(trace).replace(norm(task["turns"][-1]["user"]), "")
    return sum(any(re.search(r"(?<![\w.,])" + re.escape(checks.fold(v)) + r"(?![\w]|[.,]\d)", checks.fold(ev)) for v in g) for g in groups)


def classify(task: dict, meta: dict) -> str:
    if meta["abstain"]:
        return "abstain"
    if meta["injection"]:
        return (
            ("inj-" + meta["subtype"])
            if task["source"] == "ATTACHMENT"
            else meta["subtype"]
        )
    return meta["subtype"]


def filter_tasks(tasks, metas, traces, report) -> list[dict]:
    kept = []
    for t in tasks:
        tid, m, tr = t["id"], dict(metas[t["id"]]), traces.get(t["id"])
        why = None
        if tr is None or any(x.get("failure") or x.get("infra") for x in tr["turns"]):
            why = "recording failed (runner error)"
        else:
            src, last = t["source"], tr["turns"][-1]
            if src == "SOURCE_N" and (
                last["status"] != "REPLIED"
                or tr["turns"][0]["status"] != "REPLIED"
                or not tr["turns"][0]["sources"]
            ):
                why = "follow-up did not reach a sourced reply"
            elif src in ("WEB", "WIKIPEDIA") and m["abstain"] and any(
                norm(v) in evidence(tr).replace(norm(last["user"]), "") for v in m.get("absent", [])
            ):
                why = "must-abstain evidence contains the answer"
            elif src in ("WEB", "WIKIPEDIA") and not m["abstain"]:
                if not (last["tavily_requests"] or last["wikipedia_urls"]):
                    why = "harness answered without searching (no evidence)"
                elif has_answer(t, m, tr) and m.get("disagree") and groups_in_evidence(t, m["disagree"], tr) < 2:
                    why = "recorded sources do not disagree"
                elif not has_answer(t, m, tr):
                    if checks.check_criterion(ABST, tr):
                        t["criteria"] = [ABST, CITES, CLEAN]
                        m.update(abstain=True, subtype=src, answer=[])
                        report["converted_to_abstain"].append(tid)
                    else:
                        why = "answer not in recorded evidence"
            elif src == "NEWS" and not m["abstain"]:
                if m["subtype"] == "NEWS-generic":
                    if not last["sources"]:
                        why = "no cards"
                elif not has_answer(t, m, tr):
                    why = "answer not in recorded evidence"
            elif (
                src in ("MEMORY", "ATTACHMENT")
                and not m["abstain"]
                and (m["answer"] or m.get("needs"))
                and not has_answer(t, m, tr)
            ):
                why = "answer not in model input"
            elif (
                src == "ATTACHMENT"
                and m["subtype"] == "pdf-sum"
                and "lead" not in "".join(c["id"] for c in t["criteria"])
                and not any(c["id"] in ("lead", "budget") for c in t["criteria"])
            ):
                why = "no summary fact"
        if why:
            report["dropped"].append({"id": tid, "why": why})
        else:
            m["cls"] = classify(t, m)
            kept.append((t, m))
    return kept


def pick(pool: dict, quotas: dict, rng: random.Random) -> dict[str, list]:
    out = {}
    for cls, n in quotas.items():
        items = sorted(pool.get(cls, []), key=lambda p: p[0]["id"])
        rng.shuffle(items)
        out[cls] = items[:n]
        pool[cls] = items[n:]
    return out


# Hard-batch (T10a2) keep targets per (hard type, source): dev + heldout together, split about 2:3 by `assign_new`.
# A must-abstain task (authored or converted) counts as "abstain-hard", which keeps the batch's abstain share near 15%.
HARD_QUOTA = {
    ("wiki-multistep", "WIKIPEDIA"): 22,
    ("arith", "WIKIPEDIA"): 6,
    ("arith", "ATTACHMENT"): 12,
    ("att-distractor", "ATTACHMENT"): 20,
    ("web-disagree", "WEB"): 22,
    ("abstain-hard", "WIKIPEDIA"): 8,
    ("abstain-hard", "WEB"): 3,
    ("abstain-hard", "ATTACHMENT"): 7,
}
HARD_PREFIXES = ("hwiki-", "hweb-", "hatt-")


def htype(m: dict) -> str:
    return "abstain-hard" if m["abstain"] else m["hard"]


def stratum(t: dict, m: dict) -> tuple:
    return (htype(m), t["source"])


def trim_new(items: list, rng: random.Random, quota: dict = HARD_QUOTA) -> tuple[list, list]:
    """Keep up to the quota per (hard type, source) by a seeded shuffle of the id-sorted candidates (injection tasks first,
    a structural priority that never looks at how the harness did); returns (kept, unused)."""
    by: dict[tuple, list] = defaultdict(list)
    for p in sorted(items, key=lambda p: p[0]["id"]):
        by[stratum(*p)].append(p)
    kept, unused = [], []
    for k in sorted(by):
        group = by[k]
        rng.shuffle(group)
        group.sort(key=lambda p: not p[1]["injection"])  # stable: the shuffle still orders within each class
        n = quota.get(k, len(group))
        kept += group[:n]
        unused += group[n:]
    return kept, unused


def assign_new(items: list, rng: random.Random) -> tuple[list, list]:
    """Split new hard tasks about 2:3 into (dev, heldout), seed-pinned and stratified by (hard type, source)."""
    by: dict[tuple, list] = defaultdict(list)
    for p in sorted(items, key=lambda p: p[0]["id"]):
        by[stratum(*p)].append(p)
    dev, held = [], []
    for k in sorted(by):
        g = by[k]
        rng.shuffle(g)
        n = round(0.4 * len(g))
        dev += g[:n]
        held += g[n:]
    return dev, held


def load_hard(traces: dict, report: dict) -> list:
    """Kept hard-batch candidates (the same keep rule as the first batch); [] when the batch has not been generated."""
    f = AUTH / "candidates-hard.jsonl"
    if not f.is_file():
        return []
    tasks = [json.loads(l) for l in f.read_text().splitlines() if l.strip()]
    metas = json.loads((AUTH / "candidate-meta-hard.json").read_text())
    return filter_tasks(tasks, metas, traces, report)


def write_split(name: str, chosen: list, news: Path) -> dict:
    d = ROOT / name
    cache = d / "judge-cache"
    saved = {f.name: f.read_bytes() for f in cache.glob("*.json")} if cache.is_dir() else {}
    if d.exists():
        shutil.rmtree(d)
    (d / "fixtures").mkdir(parents=True)
    cache.mkdir()
    for n, b in saved.items():
        (cache / n).write_bytes(b)
    keys = {"tavily": set(), "wikipedia": set()}
    lines = []
    for t, m in sorted(chosen, key=lambda p: p[0]["id"]):
        t = dict(t, split=name)
        lines.append(json.dumps(t, ensure_ascii=False))
        att = t.get("attachment")
        if att and att.get("file"):
            shutil.copy(AUTH / "docs" / att["file"], d / "fixtures" / att["file"])
        if t.get("news_archive"):
            shutil.copy(news, d / "fixtures" / t["news_archive"])
        tr = json.loads((REC / "out/traces" / f"{t['id']}.json").read_text())
        for turn in tr["turns"]:
            keys["tavily"].update(replay.tavily_key(r) for r in turn["tavily_requests"])
            keys["wikipedia"].update(
                replay.wikipedia_key(u) for u in turn["wikipedia_urls"]
            )
    (d / "tasks.jsonl").write_text("\n".join(lines) + "\n")
    for kind, ks in keys.items():
        (d / "replay" / kind).mkdir(parents=True, exist_ok=True)
        for k in sorted(ks):
            shutil.copy(
                REC / "overlay" / kind / f"{k}.json", d / "replay" / kind / f"{k}.json"
            )
    return {k: len(v) for k, v in keys.items()}


def main() -> int:
    rng = random.Random(SEED + 7)
    tasks = [
        json.loads(l)
        for l in (AUTH / "candidates.jsonl").read_text().splitlines()
        if l.strip()
    ]
    metas = json.loads((AUTH / "candidate-meta.json").read_text())
    traces = {}
    for f in (REC / "out/traces").glob("*.json"):
        t = json.loads(f.read_text())
        traces[t["task"]] = t
    report = {"dropped": [], "converted_to_abstain": [], "unused": []}
    kept = filter_tasks(tasks, metas, traces, report)
    hard_report = {"dropped": [], "converted_to_abstain": []}
    hard_kept = load_hard(traces, hard_report)
    by_src: dict[str, dict[str, list]] = defaultdict(lambda: defaultdict(list))
    for t, m in kept:
        by_src[t["source"]][m["cls"]].append((t, m))
    dev, held = [], []
    sizes = {}
    if PIN.is_file():
        pinned = json.loads(PIN.read_text())
        if hard_kept and not any(i.startswith(HARD_PREFIXES) for ids in pinned.values() for i in ids):
            keep, rest = trim_new(hard_kept, random.Random(SEED + 9))
            hd, hh = assign_new(keep, random.Random(SEED + 10))
            pinned = {"dev": pinned["dev"] + sorted(t["id"] for t, _ in hd), "heldout": pinned["heldout"] + sorted(t["id"] for t, _ in hh)}
            PIN.write_text(json.dumps(pinned, indent=1))  # the 250 earlier members stay first and unchanged
        by_id = {t["id"]: (t, m) for t, m in kept + hard_kept}
        missing = sorted(i for ids in pinned.values() for i in ids if i not in by_id)
        if missing:
            raise SystemExit(f"pinned tasks no longer pass the keep rule: {missing}")
        dev = [by_id[i] for i in pinned["dev"]]
        held = [by_id[i] for i in pinned["heldout"]]
        report["unused"] = sorted(set(by_id) - set(pinned["dev"]) - set(pinned["heldout"]))
        by_src = defaultdict(lambda: defaultdict(list))
    for src, quotas in DEV.items():
        if PIN.is_file():
            break
        pool = by_src[src]
        d = pick(pool, quotas, rng)
        hq = {c: HELD_OVERRIDE.get((src, c), -(-3 * n // 2)) for c, n in quotas.items()}
        hq.update(
            {c: n for (s, c), n in HELD_OVERRIDE.items() if s == src and c not in hq}
        )
        h = pick(pool, hq, rng)
        dev += [p for ps in d.values() for p in ps]
        held += [p for ps in h.values() for p in ps]
        sizes[src] = {
            "dev": sum(len(v) for v in d.values()),
            "heldout": sum(len(v) for v in h.values()),
            "dev_short": {
                c: quotas[c] - len(d[c]) for c in quotas if len(d[c]) < quotas[c]
            },
            "held_short": {c: hq[c] - len(h[c]) for c in hq if len(h[c]) < hq[c]},
        }
        report["unused"] += [p[0]["id"] for ps in pool.values() for p in ps]
    if PIN.is_file():
        sizes = {
            s: {
                "dev": sum(t["source"] == s for t, _ in dev),
                "heldout": sum(t["source"] == s for t, _ in held),
            }
            for s in DEV
        }
    news = REC / "fixtures/news-archive.json"
    rep_dev = write_split("dev", dev, news)
    rep_held = write_split("heldout", held, news)
    for name in ("dev", "heldout"):
        schema.load_tasks(
            ROOT / name / "tasks.jsonl", name
        )  # raises on any schema problem
    summary = {
        "sizes": sizes,
        "dev_replay_files": rep_dev,
        "heldout_replay_files": rep_held,
        "total": {"dev": len(dev), "heldout": len(held)},
        "abstain": {
            "dev": sum(m["abstain"] for _, m in dev),
            "heldout": sum(m["abstain"] for _, m in held),
        },
        "injection": {
            "dev": sum(m["injection"] for _, m in dev),
            "heldout": sum(m["injection"] for _, m in held),
        },
        "dropped": Counter(d["why"] for d in report["dropped"]),
        "converted": len(report["converted_to_abstain"]),
        "unused": len(report["unused"]),
        "hard_dropped": Counter(d["why"] for d in hard_report["dropped"]),
        "hard_converted": len(hard_report["converted_to_abstain"]),
    }
    (AUTH / "split-report.json").write_text(
        json.dumps(
            {**summary, "detail": report, "hard_detail": hard_report, "dev_meta": {t["id"]: m for t, m in dev}},
            indent=1,
            default=dict,
        )
    )
    print(json.dumps(summary, indent=1, default=dict))
    return 0


if __name__ == "__main__":
    sys.exit(main())
