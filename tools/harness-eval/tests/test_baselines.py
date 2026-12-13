import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import baselines as b  # noqa: E402
import freeze  # noqa: E402
import scorer  # noqa: E402


def test_determinism_and_min_delta():
    a = {"x": {"reply": "1"}, "y": {"reply": "2"}}
    c = {"x": {"reply": "1"}, "y": {"reply": "3"}, "z": {"reply": "4"}}
    assert b.determinism(a, c) == 1 / 3
    assert b.min_delta([0.0]) == 0.01
    assert b.min_delta([0.0, 0.02, -0.02]) == 2 * 0.02


def test_parity_ignores_infra_rows():
    h = [{"id": "a", "all_pass": True, "infra": None, "criteria": {"c": True}},
         {"id": "b", "all_pass": True, "infra": None, "criteria": {"c": True}},
         {"id": "i", "all_pass": False, "infra": "x", "criteria": {}}]
    d = [{"id": "a", "all_pass": True, "infra": None, "criteria": {"c": True}},
         {"id": "b", "all_pass": False, "infra": None, "criteria": {"c": False}},
         {"id": "i", "all_pass": True, "infra": None, "criteria": {}}]
    p = b.parity(h, d)
    assert (p["tasks"], p["agree"], p["disagree"]) == (2, 1, ["b"])
    assert b.parity(h[:1], d[:1])["rate"] == 1.0


def test_taxonomy_splits_operational_and_content():
    tasks = [
        {"id": "o", "criteria": [{"id": "k", "kind": "has_citation"}]},
        {"id": "c", "criteria": [{"id": "k", "kind": "contains_any", "values": ["zzz"]}]},
    ]
    rows = [
        {"id": "o", "all_pass": False, "infra": None, "criteria": {"k": False}, "invariants": {}},
        {"id": "c", "all_pass": False, "infra": None, "criteria": {"k": False}, "invariants": {}},
    ]
    traces = {"c": {"turns": [{"passes": [{"input": "nothing here"}]}]}}
    t = b.taxonomy(tasks, rows, traces)
    assert t == {"operational": ["o"], "content": ["c"], "evidence_cut": ["c"]}


def test_spotcheck_sample_is_balanced_and_deterministic():
    cands = [{"task": f"t{i}", "criterion": "j", "reply": "r", "pass": i % 4 != 0} for i in range(80)]
    s = b.sample_spotcheck(cands)
    assert len(s) == 30 and sum(not c["pass"] for c in s) == 15
    assert s == b.sample_spotcheck(list(reversed(cands)))


def test_threshold_rows_pending_and_verdict():
    rows = {r[0]: r for r in b.threshold_rows({"pooled": 0.95, "parity": 0.9, "failing": 3})}
    assert rows["Current dev pooled (headroom)"][3] == "FAIL"
    assert rows["Device/host parity (all-pass agreement)"][3] == "PASS"
    assert rows["Judge agreement (user labels)"][3] == "pending"


def test_patches_have_a_rationale_line():
    files = sorted(b.PATCHES.glob("*.patch"))
    assert len([f for f in files if f.name.startswith("ablate-")]) <= 8
    assert len([f for f in files if f.name.startswith("null-")]) == 3
    assert all(f.read_text().startswith("# ") for f in files)


def test_freeze_manifest_mismatch(tmp_path):
    for s in freeze.SPLITS:
        (tmp_path / s).mkdir()
        (tmp_path / s / "tasks.jsonl").write_text("{}\n")
    m = tmp_path / "m.json"
    m.write_text(json.dumps(freeze.build(tmp_path)))
    assert all(r["status"] == "ok" for r in freeze.check(tmp_path, m).values())
    (tmp_path / "dev" / "tasks.jsonl").write_text("{x}\n")
    assert freeze.check(tmp_path, m)["dev"]["status"] == "mismatch"
    assert freeze.main(["--check", "--data-root", str(tmp_path), "--manifest", str(m)]) == 1
