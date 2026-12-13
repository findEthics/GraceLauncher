import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))


def make_task(**over):
    t = {
        "id": "t1", "split": "dev", "source": "WEB", "now": "2026-12-01T09:00:00+01:00",
        "turns": [{"source": "WEB", "user": "Who won?"}], "memory": [], "attachment": None,
        "criteria": [{"id": "a", "kind": "contains_any", "values": ["Paris"]}],
    }
    t.update(over)
    return t


def make_trace(reply="Paris [1]", sources=1, passes=None, **over):
    turn = {
        "user": "q", "source": "WEB", "reply": reply, "status": "REPLIED", "sources": [{"title": "t", "url": "u", "content": "c"}] * sources,
        "passes": passes if passes is not None else [{"kind": "pass", "input": "abc", "output": "de", "millis": 5, "tool_calls": []}],
        "tavily_requests": [], "wikipedia_urls": [], "millis": 10, "memory_used": False, "infra": None,
    }
    t = {"task": "t1", "reply": reply, "model_calls": len(turn["passes"]), "tavily_calls": 0, "infra_error": False, "turns": [turn]}
    t.update(over)
    return t
