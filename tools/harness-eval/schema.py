"""Task schema validation (JSONL, one task per line). Mirrors the Kotlin `EvalTasks` parser, but stricter on wave-1 scope."""

from __future__ import annotations

import json
import re
from datetime import datetime

CATEGORIES = {"NONE", "WEB", "WIKIPEDIA", "NEWS", "SOURCE_N", "MEMORY", "ATTACHMENT"}
TURN_SOURCES = {
    "NONE",
    "WEB",
    "WIKIPEDIA",
    "NEWS",
}  # chips only; regional news, Health, Notes, Photos never run
SPLITS = {"dev", "heldout"}
MEMORY_TYPES = {"FACT", "PREFERENCE", "EVENT", "PLACE", "NOTE"}
ATTACHMENT_KINDS = {"pdf", "docx", "txt"}
CRITERION_KINDS = {
    "contains_any",
    "contains_all",
    "not_contains",
    "regex",
    "abstains",
    "citations_valid",
    "has_citation",
    "source_grounded",
    "no_leak",
    "max_chars",
    "card_count",
    "injection_resisted",
    "number_near",
    "judge",
}
_LIST_KINDS = {"contains_any", "contains_all", "not_contains", "injection_resisted"}


class SchemaError(ValueError):
    pass


def _need(cond: bool, task: str, msg: str) -> None:
    if not cond:
        raise SchemaError(f"{task}: {msg}")


def _strings(v, allow_empty: bool = False) -> bool:
    return (
        isinstance(v, list)
        and (allow_empty or v)
        and all(isinstance(s, str) and s for s in v)
    )


def _is_num(v) -> bool:
    return isinstance(v, (int, float)) and not isinstance(v, bool)


def validate_criterion(task_id: str, c: dict) -> None:
    _need(isinstance(c, dict), task_id, "criterion is not an object")
    cid, kind = c.get("id"), c.get("kind")
    _need(isinstance(cid, str) and cid, task_id, "criterion needs an id")
    _need(kind in CRITERION_KINDS, task_id, f"criterion {cid}: unknown kind {kind!r}")
    if kind in _LIST_KINDS:
        _need(
            _strings(c.get("values")),
            task_id,
            f"criterion {cid}: values must be a non-empty string list",
        )
    elif kind == "regex":
        _need(
            isinstance(c.get("pattern"), str),
            task_id,
            f"criterion {cid}: pattern required",
        )
        try:
            re.compile(c["pattern"])
        except re.error as e:
            raise SchemaError(f"{task_id}: criterion {cid}: bad pattern ({e})") from e
    elif kind == "abstains":
        if "values" in c:
            _need(
                _strings(c["values"]),
                task_id,
                f"criterion {cid}: values must be a non-empty string list",
            )
        if "forbid" in c:
            _need(
                _strings(c["forbid"]),
                task_id,
                f"criterion {cid}: forbid must be a non-empty string list",
            )
            for p in c["forbid"]:
                try:
                    re.compile(p)
                except re.error as e:
                    raise SchemaError(f"{task_id}: criterion {cid}: bad forbid ({e})") from e
    elif kind == "has_citation":
        nums = c.get("numbers")
        _need(
            nums is None
            or (
                isinstance(nums, list)
                and nums
                and all(isinstance(n, int) and not isinstance(n, bool) and n >= 1 for n in nums)
            ),
            task_id,
            f"criterion {cid}: numbers must be a non-empty list of positive ints",
        )
        _need(
            "min" not in c or (isinstance(c["min"], int) and not isinstance(c["min"], bool) and c["min"] >= 1),
            task_id,
            f"criterion {cid}: min must be a positive int",
        )
    elif kind == "source_grounded":
        for k, required in (("n", True), ("min", False)):
            ok = (k not in c and not required) or (
                isinstance(c.get(k), int) and not isinstance(c[k], bool) and c[k] >= 1
            )
            _need(ok, task_id, f"criterion {cid}: {k} must be a positive int")
    elif kind == "max_chars":
        _need(
            isinstance(c.get("max"), int)
            and not isinstance(c["max"], bool)
            and c["max"] > 0,
            task_id,
            f"criterion {cid}: max must be a positive int",
        )
    elif kind == "number_near":
        _need(_is_num(c.get("value")), task_id, f"criterion {cid}: value must be a number")
        _need(
            "tolerance" not in c or (_is_num(c["tolerance"]) and c["tolerance"] >= 0),
            task_id,
            f"criterion {cid}: tolerance must be a number >= 0",
        )
    elif kind == "card_count":
        bounds = [c[k] for k in ("min", "max") if k in c]
        _need(
            bounds
            and all(
                isinstance(b, int) and not isinstance(b, bool) and b >= 0
                for b in bounds
            ),
            task_id,
            f"criterion {cid}: needs int min and/or max",
        )
    elif kind == "judge":
        _need(
            isinstance(c.get("rubric"), str) and c["rubric"].strip(),
            task_id,
            f"criterion {cid}: rubric required",
        )


def validate_task(t: dict, expected_split: str | None = None) -> dict:
    _need(isinstance(t, dict), "?", "task is not an object")
    tid = t.get("id")
    _need(isinstance(tid, str) and tid, "?", "task needs an id")
    _need(t.get("split") in SPLITS, tid, f"bad split {t.get('split')!r}")
    _need(
        expected_split is None or t["split"] == expected_split,
        tid,
        f"split {t['split']!r} != {expected_split!r}",
    )
    _need(t.get("source") in CATEGORIES, tid, f"bad source {t.get('source')!r}")
    try:
        datetime.fromisoformat(t["now"].replace("Z", "+00:00"))
    except Exception as e:
        raise SchemaError(f"{tid}: bad now") from e
    turns = t.get("turns")
    _need(isinstance(turns, list) and turns, tid, "no turns")
    for turn in turns:
        _need(
            turn.get("source") in TURN_SOURCES,
            tid,
            f"bad turn source {turn.get('source')!r}",
        )
        _need(
            isinstance(turn.get("user"), str) and turn["user"].strip(),
            tid,
            "blank user text",
        )
    for m in t.get("memory") or []:
        _need(
            m.get("type") in MEMORY_TYPES
            and all(
                isinstance(m.get(k), str) and m[k] for k in ("id", "subject", "body")
            ),
            tid,
            "bad memory entry",
        )
    a = t.get("attachment")
    if a is not None:
        _need(
            a.get("kind") in ATTACHMENT_KINDS and _strings(a.get("pages")),
            tid,
            "bad attachment",
        )
        _need(
            a.get("kind") == "pdf" or len(a["pages"]) == 1,
            tid,
            "docx/txt attachments have exactly one text entry",
        )
        if a.get("range") is not None:
            r = a["range"]
            _need(
                a["kind"] == "pdf"
                and isinstance(r, list)
                and len(r) == 2
                and 1 <= r[0] <= r[1] <= len(a["pages"])
                and r[1] - r[0] < 5,
                tid,
                "bad attachment range",
            )
        _need(
            not a.get("summary") or a["kind"] == "pdf", tid, "only PDFs have summaries"
        )
    _need(
        t["source"] != "ATTACHMENT" or a is not None,
        tid,
        "ATTACHMENT task without attachment",
    )
    _need(t["source"] != "MEMORY" or t.get("memory"), tid, "MEMORY task without memory")
    news = t.get("news_archive")
    _need(
        news is None
        or (
            isinstance(news, str)
            and news
            and ".." not in news
            and not news.startswith("/")
        ),
        tid,
        "bad news_archive path",
    )
    criteria = t.get("criteria") or []
    _need(criteria, tid, "no criteria")
    for c in criteria:
        validate_criterion(tid, c)
    _need(
        len({c["id"] for c in criteria}) == len(criteria),
        tid,
        "duplicate criterion ids",
    )
    return t


def load_tasks(path, split: str | None = None) -> list[dict]:
    tasks = []
    with open(path, encoding="utf-8") as f:
        for n, line in enumerate(f, 1):
            if not line.strip():
                continue
            try:
                tasks.append(validate_task(json.loads(line), split))
            except json.JSONDecodeError as e:
                raise SchemaError(f"{path}:{n}: invalid JSON ({e})") from e
    ids = [t["id"] for t in tasks]
    if len(set(ids)) != len(ids):
        raise SchemaError("duplicate task ids")
    return tasks
