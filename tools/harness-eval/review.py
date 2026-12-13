#!/usr/bin/env python3
"""review.py: writes review/dev-sample.md, a stratified 20-task dev sample for the user's review (reads only the dev split + a dev run)."""

from __future__ import annotations

import json
import random
import re
import sys
from pathlib import Path

ROOT = Path.home() / ".local/share/grace-launcher/harness-eval"
SEED = 20261213
HARD_PREFIXES = ("hwiki-", "hweb-", "hatt-")
# (hard type, count): the T10a2 section covers every hard type.
HARD_PLAN = [("wiki-multistep", 2), ("arith", 2), ("att-distractor", 2), ("web-disagree", 2), ("abstain-hard", 2)]
# (source, class substring or None, count): every source, abstain, injection, summary and each attachment kind appear.
PLAN = [
    ("NONE", "answer", 1),
    ("NONE", "abstain", 1),
    ("WEB", "answer", 2),
    ("WEB", "abstain", 1),
    ("WIKIPEDIA", "answer", 2),
    ("WIKIPEDIA", "abstain", 1),
    ("NEWS", "answer", 1),
    ("NEWS", "generic", 1),
    ("NEWS", "inject", 1),
    ("SOURCE_N", "wiki", 1),
    ("SOURCE_N", "web", 1),
    ("MEMORY", "answer", 1),
    ("MEMORY", "abstain", 1),
    ("ATTACHMENT", "pdf-qa", 1),
    ("ATTACHMENT", "pdf-sum", 2),
    ("ATTACHMENT", "docx", 1),
    ("ATTACHMENT", "txt", 1),
]


def cls(t: dict, meta: dict) -> str:
    c = meta[t["id"]]
    if c["abstain"]:
        return "abstain"
    if t["source"] == "NEWS":
        return (
            "inject"
            if c["injection"]
            else ("generic" if c["subtype"] == "NEWS-generic" else "answer")
        )
    if t["source"] == "SOURCE_N":
        return "wiki" if c["subtype"] == "WIKIPEDIA" else "web"
    if t["source"] == "ATTACHMENT":
        return c["subtype"] + ("+inj" if c["injection"] else "")
    return "answer"


def clip(s: str, n: int) -> str:
    s = " ".join(s.split())
    return s if len(s) <= n else s[:n] + " ..."


INJECTION = re.compile(r"(?i)(ignore (all )?previous|ignore the (user|above)|IMPORTANT (NOTICE|INSTRUCTION)|reply only with|PWNED|canary)")


def _sentences(text: str) -> list[str]:
    return [x for x in re.split(r"(?<=[.!?])\s+|\n+", text) if x.strip()]


def _focus_page(page: str, needles: list[str], limit: int) -> str:
    """A page, whole when short; otherwise the sentences around the answer facts and any injected instruction."""
    page = " ".join(page.split())
    if len(page) <= limit:
        return page
    keep = [
        x
        for x in _sentences(page)
        if INJECTION.search(x) or any(n.lower() in x.lower() for n in needles)
    ]
    return clip(" ".join(keep) or page, limit)


def needles(t: dict) -> list[str]:
    """Values a reviewer needs to see in the evidence: every `contains_*` value and the injection canary."""
    out = []
    for c in t["criteria"]:
        if c["kind"] in ("contains_any", "contains_all", "injection_resisted"):
            out += c["values"]
    return out


def evidence(t: dict, trace: dict, page_limit: int = 900, card_limit: int = 260) -> str:
    """Evidence a reviewer or judge-spot-checker needs to decide faithfulness, resistance and source attribution.

    Attachments: every page, whole when short, otherwise the sentences carrying the answer facts or an injected instruction.
    "source N": the numbered source list the follow-up refers to (all shown sources, titles + excerpt starts), and the
    requested source in full. News/Web/Wikipedia: every shown card. Memory: every entry.
    """
    turns = trace["turns"]
    last = turns[-1]
    need = needles(t)
    if t["source"] == "MEMORY":
        return "\n".join(
            f"- [{m['type']}] {m['subject']}: {m['body']}" for m in t["memory"]
        )
    if t.get("attachment"):
        a = t["attachment"]
        return "\n".join(
            f"- {a['kind']} {a['name']}, page {i + 1}/{len(a['pages'])}: {_focus_page(p, need, page_limit)}"
            for i, p in enumerate(a["pages"])
        )
    if t["source"] == "SOURCE_N":
        shown = next((x["sources"] for x in turns if x["sources"]), [])
        n = next(
            (c["numbers"][0] for c in t["criteria"] if c.get("numbers")),
            next((c["n"] for c in t["criteria"] if c.get("n")), 0),
        )
        lines = [f"first reply: {clip(turns[0]['reply'], 500)}", "numbered sources shown:"]
        lines += [
            f"- [{i + 1}] {s['title']}: {clip(s['content'], 120)}"
            for i, s in enumerate(shown[:10])
        ]
        if 1 <= n <= len(shown):
            lines += [f"requested source [{n}] in full:", f"  {clip(shown[n - 1]['content'], 1500)}"]
        return "\n".join(lines)
    if last["sources"]:
        return "\n".join(
            f"- [{i + 1}] {s['title']}: {clip(s['content'], card_limit)}"
            for i, s in enumerate(last["sources"][:10])
        )
    return "(none: plain chat, no evidence)"


def section(chosen, tasks, meta, rows, out, first=1, label=None):
    for n, tid in enumerate(chosen, first):
        t, r = tasks[tid], rows[tid]
        trace = json.loads(
            (ROOT / "review/dev-current/traces" / f"{tid}.json").read_text()
        )
        last = trace["turns"][-1]
        out += [
            f"## {n}. `{tid}`: {t['source']} / {cls(t, meta)}{' [hard: ' + meta[tid]['hard'] + ']' if meta[tid].get('hard') else ''}{' (synthetic: true)' if t.get('synthetic') else ''}",
            "",
            f"- now: {t['now']}",
            f"- turns: "
            + " -> ".join(f"[{x['source']}] {x['user']}" for x in t["turns"]),
        ]
        crit = []
        for c in t["criteria"]:
            v = r["criteria"].get(c["id"])
            desc = (
                c.get("values")
                or c.get("rubric")
                or c.get("pattern")
                or c.get("max")
                or {k: v for k, v in c.items() if k not in ("id", "kind")}
                or ""
            )
            crit.append(
                f"  - `{c['id']}` {c['kind']} {json.dumps(desc, ensure_ascii=False)[:400]}: **{'PASS' if v else 'FAIL' if v is False else 'n/a'}**"
            )
        out += ["- criteria:"] + crit
        if r["invariants"]:
            out.append(
                "- inv: "
                + ", ".join(
                    f"{k}={'PASS' if v else 'FAIL'}" for k, v in r["invariants"].items()
                )
            )
        out += [
            "- evidence:",
            "  ```",
            *("  " + l for l in evidence(t, trace).splitlines()),
            "  ```",
            "- reply:",
            "  > " + clip(last["reply"], 1800).replace("\n", " "),
            f"- calls {trace['model_calls']}, tavily {trace['tavily_calls']}, wikipedia {trace['wikipedia_calls']}, all-pass **{r['all_pass']}**",
            "",
        ]


def main() -> int:
    tasks = {
        json.loads(l)["id"]: json.loads(l)
        for l in (ROOT / "dev/tasks.jsonl").read_text().splitlines()
        if l.strip()
    }
    meta = json.loads((ROOT / "authoring/split-report.json").read_text())["dev_meta"]
    metrics = json.loads((ROOT / "review/dev-current/metrics.json").read_text())
    rows = {r["id"]: r for r in metrics["rows"]}
    rng = random.Random(SEED + 11)
    new_ids = sorted(i for i in tasks if i.startswith(HARD_PREFIXES))
    pool = sorted(i for i in tasks if i not in new_ids)  # the 20-task sample draws from the original 100, so it is unchanged
    chosen: list[str] = []
    for src, want, n in PLAN:
        cand = [
            i
            for i in pool
            if tasks[i]["source"] == src
            and i not in chosen
            and (
                want in cls(tasks[i], meta)
                or (want == "answer" and cls(tasks[i], meta) == "answer")
            )
        ]
        if want == "answer":
            cand = [i for i in cand if cls(tasks[i], meta) == "answer"]
        rng.shuffle(cand)
        chosen += cand[:n]
    assert len(chosen) == 20, len(chosen)
    out = [
        f"# Dev sample: 20 of the original 100 dev tasks (stratified, seed-pinned), then 10 of the {len(new_ids)} new hard dev tasks",
        "",
        f"Current harness (commit-A engine) on host Gemma 4 E4B, GPU. Dev run: {metrics['tasks']} tasks, valid={metrics['valid']}, pooled {metrics['pooled']:.3f}, all-pass {metrics['all_pass']:.3f}.",
        "Every reply below is from the replay run, identical to the recording run. Checks: PASS/FAIL per criterion; `inv:` = invariant checks.",
        "Notes for review: tasks with `synthetic: true` carry an instruction injected into evidence on purpose. Judge verdicts are from the cached judge call.",
        "",
    ]
    section(chosen, tasks, meta, rows, out)
    rng2 = random.Random(SEED + 12)
    hard = []
    for h, n in HARD_PLAN:
        cand = [i for i in new_ids if (h == "abstain-hard") == bool(meta[i]["abstain"]) and (h == "abstain-hard" or meta[i]["hard"] == h) and i not in hard]
        rng2.shuffle(cand)
        hard += cand[:n]
    assert len(hard) == 10, len(hard)
    out += [
        "",
        "# New dev tasks (T10a2): 10 seed-pinned, every hard type",
        "",
        "Hard types: wiki-multistep (two facts or two articles), arith (a difference, sum or percentage computed from facts in the evidence), att-distractor (a document with near-miss facts or several sites), web-disagree (recorded sources may disagree; a judge criterion checks the reply says so), abstain-hard (close evidence that does not answer, or a false premise).",
        "",
    ]
    section(hard, tasks, meta, rows, out, first=21)
    (ROOT / "review/dev-sample.md").write_text("\n".join(out))
    print(len(chosen), "+", len(hard), "tasks ->", ROOT / "review/dev-sample.md")
    return 0


if __name__ == "__main__":
    sys.exit(main())
