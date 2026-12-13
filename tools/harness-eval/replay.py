"""Replay key normalization: must match `ReplayKeys` in app/src/sharedTest (cross-checked by a shared test vector)."""

from __future__ import annotations

import hashlib
import json
import re

_WS = re.compile(r"\s+", re.ASCII)
_TAVILY_FIELDS = (
    "query",
    "topic",
    "time_range",
    "country",
    "search_depth",
    "chunks_per_source",
    "include_answer",
)


def _sha(text: str) -> str:
    return hashlib.sha256(text.encode("utf-8")).hexdigest()


def _norm(text: str) -> str:
    return _WS.sub(" ", text.strip()).lower()


def _text(v) -> str:
    return (
        str(v).lower() if isinstance(v, bool) else str(v)
    )  # org.json prints booleans as true/false


def tavily_key(request_json: str) -> str:
    """Query + topic + time_range + country + search_depth + chunks_per_source + include_answer; max_results is not part."""
    o = json.loads(request_json)
    parts = []
    for f in _TAVILY_FIELDS:
        if f == "query":
            parts.append(_norm(str(o.get("query", ""))))
        else:
            parts.append(_norm(_text(o[f])) if f in o else "-")
    return _sha("|".join(parts))


def wikipedia_key(url: str) -> str:
    """Lowercase scheme and host, no fragment, sorted query parameters."""
    no_fragment = url.strip().split("#", 1)[0]
    base, _, query = no_fragment.partition("?")
    query = "&".join(sorted(p for p in query.split("&") if p))
    scheme, _, rest = base.partition("://")
    host, _, path = rest.partition("/")
    return _sha(f"{scheme.lower()}://{host.lower()}/{path}?{query}")
