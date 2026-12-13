#!/usr/bin/env python3
"""freeze.py: writes tools/harness-eval/manifest.json, the SHA-256 of every frozen file of both splits (stdlib only).

    python3 tools/harness-eval/freeze.py            # write the manifest from the data root
    python3 tools/harness-eval/freeze.py --check    # verify the data root against it (exit 1 on any mismatch)

Frozen files per split: tasks.jsonl, fixtures/**, replay/** (judge-cache is not frozen: it only memoizes verdicts).
`evaluate.py` verifies the manifest on every run and marks the result `valid: false` on a mismatch.
"""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import scorer  # noqa: E402

DATA_ROOT = Path.home() / ".local/share/grace-launcher/harness-eval"
MANIFEST = HERE / "manifest.json"
SPLITS = ("dev", "heldout")


def build(data_root: Path) -> dict:
    return {
        "version": 1,
        "splits": {s: scorer.file_hashes(data_root / s) for s in SPLITS},
    }


def check(data_root: Path, manifest: Path) -> dict[str, dict]:
    return {s: scorer.verify_manifest(s, data_root / s, manifest) for s in SPLITS}


def main(argv=None) -> int:
    p = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    p.add_argument("--check", action="store_true")
    p.add_argument("--data-root", type=Path, default=DATA_ROOT)
    p.add_argument("--manifest", type=Path, default=MANIFEST)
    a = p.parse_args(argv)
    if a.check:
        res = check(a.data_root, a.manifest)
        print(
            json.dumps(
                {
                    s: {"status": r["status"], "problems": r["problems"][:5]}
                    for s, r in res.items()
                }
            )
        )
        return 0 if all(r["status"] == "ok" for r in res.values()) else 1
    m = build(a.data_root)
    a.manifest.write_text(json.dumps(m, indent=1, sort_keys=True) + "\n")
    print({s: len(h) for s, h in m["splits"].items()}, "files ->", a.manifest)
    return 0


if __name__ == "__main__":
    sys.exit(main())
