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
    assert b.min_delta([0.0, 0.02, -0.02], 0.0) == 2 * 0.02
    assert b.min_delta([0.0, 0.03, -0.03], 0.04) == 2 * 0.05  # hypot(0.03, 0.04) = 0.05
    assert b.min_delta([0.0], 0.001) == 0.01  # the floor holds


def test_noise_note_marks_flipping_tasks_only():
    jn = {"flipped_pairs": {"resample-1": ["news-022/relevant"], "resample-2": []}}
    assert "judge-noise failure" in b.noise_note(jn, "news-022")
    assert b.noise_note(jn, "hweb-012") == ""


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
    assert rows["Judge agreement (final labels)"][3] == "pending"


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


def test_device_run_with_only_replay_misses_counts_as_done(tmp_path):
    def put(m):
        (tmp_path / "metrics.json").write_text(json.dumps(m))
        return b.step_done(tmp_path)

    miss = {"valid": False, "invalid_reasons": ["8 infra errors", "8 replay misses"], "infra_errors": 8, "run": {"device": "emulator-5590", "replay_misses": 8}}
    assert put(miss)
    assert not put({**miss, "run": {"replay_misses": 8}})  # a host run must be clean
    assert not put({**miss, "infra_errors": 9})  # an infra error that is not a replay miss
    assert not put({**miss, "invalid_reasons": ["manifest mismatch"]})


def test_judge_agreement_uses_adjudicated_label_only_where_disputed():
    v = [{"n": i, "criterion": c, "judge_pass": j} for i, c, j in [(1, "a", True), (2, "a", False), (3, "b", True), (4, "b", False)]]
    user = {1: True, 2: True, 3: False, 4: False}
    adj = {"2": {"label": "FAIL"}, "3": {"label": "PASS"}}
    r = b.judge_agreement(v, user, adj)
    assert (r["final"], r["raw"], r["user_final"]) == (1.0, 0.5, 0.5)
    assert r["disputed"] == [2, 3] and r["errors"] == {}
    r = b.judge_agreement(v, user, {"2": {"label": "PASS"}, "3": {"label": "PASS"}})
    assert r["final"] == 0.75 and r["errors"] == {"a": [2]}


def test_read_user_labels(tmp_path):
    f = tmp_path / "s.md"
    f.write_text("## 1. `a` (WEB)\n\n- `N: PASS`\n- x\n\n## 2. `b` (NEWS)\n\n- `N: FAIL`\n")
    assert b.read_user_labels(f) == {1: True, 2: False}


def test_rescored_keeps_run_facts_and_recomputes_aggregates():
    rows = [{"id": "a", "source": "WEB", "infra": None, "passed": 1, "total": 2, "all_pass": False, "model_calls": 1, "weighted_tokens": 10, "latency_ms": 1, "criteria": {}, "invariants": {}}]
    old = {"valid": False, "invalid_reasons": ["x"], "run": {"device": "d"}, "tavily_live_calls": 3, "pooled": 0.0, "rows": []}
    new = b.rescored(old, rows, {"status": "ok"})
    assert new["pooled"] == 0.5 and new["tavily_live_calls"] == 3 and new["run"] == {"device": "d"} and new["valid"] is False
    assert new["rows"] == rows and new["manifest"] == {"status": "ok"}


def test_recheck_items_counts_matches_with_final_labels():
    v = [{"n": 1, "task": "t", "criterion": "c", "run": "r", "judge_pass": False}, {"n": 2, "task": "t", "criterion": "c", "run": "r", "judge_pass": True}]
    rc = b.recheck_items(v, {1: True, 2: True}, {1: True, 2: False})
    assert rc["agree"] == 1 and [i["old"] for i in rc["items"]] == [False, True] and rc["items"][1]["final"] is False


def test_failing_row_carries_the_judge_error_note():
    row = {r[0]: r for r in b.threshold_rows({"failing": 8, "failing_note": " (note)"})}["Failing dev tasks"]
    assert row[2] == "8 (note)" and row[3] == "FAIL"
