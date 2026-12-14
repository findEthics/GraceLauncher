import json

import pytest

import judge
import scorer
from conftest import make_task, make_trace


def test_estimate_tokens_matches_the_app_formula():
    assert scorer.estimate_tokens("") == 0
    assert scorer.estimate_tokens("abc") == 1 and scorer.estimate_tokens("abcd") == 2  # (n+2)/3
    assert scorer.estimate_tokens("é") == 2  # 2 UTF-8 bytes
    assert scorer.estimate_tokens("a€") == 1 + 3  # (1+2)//3 + 3 bytes
    assert scorer.estimate_tokens("😀") == 4


def test_weighted_tokens_is_input_plus_ten_times_output():
    t = make_trace(passes=[{"input": "abc", "output": "def"}, {"input": "abcdef", "output": ""}])
    assert scorer.weighted_tokens(t) == (1 + 10 * 1) + (2 + 0)
    assert scorer.weighted_tokens({"turns": []}) == 0


def test_score_task_counts_criteria_and_invariants():
    task = make_task(source="NONE", turns=[{"source": "NONE", "user": "hi"}],
                     criteria=[{"id": "a", "kind": "contains_any", "values": ["Paris"]}, {"id": "b", "kind": "no_leak"}])
    row = scorer.score_task(task, make_trace("Paris"))
    assert (row["passed"], row["total"], row["all_pass"]) == (3, 3, True)  # + no_network invariant
    assert row["invariants"] == {"no_network": True}
    assert row["model_calls"] == 1 and row["weighted_tokens"] == (1 + 10 * 1)
    bad = scorer.score_task(task, make_trace("Rome"))
    assert (bad["passed"], bad["all_pass"]) == (2, False)


def test_missing_trace_and_infra_error_are_infra_not_failures():
    task = make_task()
    assert scorer.score_task(task, None)["infra"] == "missing trace"
    t = make_trace(infra_error=True)
    t["turns"][0]["infra"] = "replay miss: tavily abc"
    row = scorer.score_task(task, t)
    assert row["infra"] == "replay miss: tavily abc" and row["all_pass"] is False


def test_judge_failure_is_infra_and_verdicts_count():
    task = make_task(criteria=[{"id": "j", "kind": "judge", "rubric": "r"}])
    assert scorer.score_task(task, make_trace(), None, "failed")["infra"].startswith("judge")
    ok = scorer.score_task(task, make_trace(), {"j": {"pass": True, "reason": "x"}})
    assert ok["all_pass"] and ok["total"] == 1
    no = scorer.score_task(task, make_trace(), {"j": {"pass": False, "reason": "x"}})
    assert not no["all_pass"] and no["passed"] == 0


def test_aggregate_and_objective_recomputed_from_rows():
    rows = [
        {"id": "a", "source": "WEB", "infra": None, "passed": 2, "total": 2, "all_pass": True, "model_calls": 2, "weighted_tokens": 100, "latency_ms": 10, "invariants": {}},
        {"id": "b", "source": "WEB", "infra": None, "passed": 1, "total": 2, "all_pass": False, "model_calls": 3, "weighted_tokens": 300, "latency_ms": 30, "invariants": {"no_network": True}},
        {"id": "c", "source": "NONE", "infra": "missing trace"},
    ]
    m = scorer.aggregate(rows, live_tavily=2)
    assert m["pooled"] == 3 / 4 and m["all_pass"] == 0.5 and m["infra_errors"] == 1 and m["tavily_live_calls"] == 2
    assert m["per_source"]["WEB"]["max_model_calls"] == 3 and "NONE" not in m["per_source"]
    assert m["invariants"]["no_network"] == {"applicable": 1, "passed": 1}
    assert m["mean_weighted_tokens"] == 200
    assert scorer.objective(m, 200) == pytest.approx(0.75 + 0.25)
    assert scorer.objective(m, 100) == pytest.approx(0.75 + 0.25 - 0.1)  # +100% tokens costs 0.1
    assert scorer.recompute_objective(rows, 400) == pytest.approx(scorer.objective(m, 400))
    with pytest.raises(ValueError):
        scorer.objective(m, 0)


def test_token_penalty_ten_percent_costs_point_zero_one():
    m = {"pooled": 0.5, "all_pass": 0.5, "mean_weighted_tokens": 110.0}
    assert scorer.objective(m, 100.0) == pytest.approx(0.75 - 0.01)
    m["mean_weighted_tokens"] = 90.0
    assert scorer.objective(m, 100.0) == pytest.approx(0.75 + 0.01)


def test_judge_cache_key_depends_on_every_input():
    c = [{"id": "j", "rubric": "r"}]
    base = judge.cache_key("t", c, "reply", "d")
    assert base == judge.cache_key("t", c, "reply", "d")
    for k in [judge.cache_key("u", c, "reply", "d"), judge.cache_key("t", [{"id": "j", "rubric": "r2"}], "reply", "d"),
              judge.cache_key("t", c, "reply2", "d"), judge.cache_key("t", c, "reply", "e"),
              judge.cache_key("t", c, "reply", "d", model="m"), judge.cache_key("t", c, "reply", "d", prompt_version="v9")]:
        assert k != base


def test_judge_task_caches_and_skips_non_judge_tasks(tmp_path):
    task = make_task(criteria=[{"id": "j", "kind": "judge", "rubric": "r"}, {"id": "a", "kind": "no_leak"}])
    calls = []

    def fake(payload, ids):
        calls.append((json.loads(payload), ids))
        return {"j": {"pass": True, "reason": "ok"}}

    t = make_trace()
    assert scorer.judge_task(task, t, tmp_path, fake) == {"j": {"pass": True, "reason": "ok"}}
    assert scorer.judge_task(task, t, tmp_path, fake) == {"j": {"pass": True, "reason": "ok"}}
    assert len(calls) == 1 and calls[0][1] == ["j"] and calls[0][0]["criteria"] == [{"id": "j", "text": "r"}]
    changed = make_trace("different")
    scorer.judge_task(task, changed, tmp_path, fake)
    assert len(calls) == 2
    assert scorer.judge_task(make_task(), t, tmp_path, fake) == {} and len(calls) == 2


def test_judge_response_validation():
    good = '{"criteria":[{"id":"a","pass":true,"reason":"x"}]}'
    assert judge.parse_response(good, ["a"]) == {"a": {"pass": True, "reason": "x"}}
    for bad, ids in [('{"criteria":[{"id":"a","pass":"yes","reason":"x"}]}', ["a"]), (good, ["a", "b"]), (good, ["z"]), ("not json", ["a"]),
                     ('{"criteria":[{"id":"a","pass":true,"reason":"x"},{"id":"a","pass":true,"reason":"x"}]}', ["a"])]:
        with pytest.raises((ValueError, KeyError)):
            judge.parse_response(bad, ids)


def test_judge_failure_marks_row_infra_via_score_all(monkeypatch, tmp_path):
    import evaluate

    task = make_task(criteria=[{"id": "j", "kind": "judge", "rubric": "r"}])

    def boom(payload, ids):
        raise judge.JudgeError("judge failed after 3 attempts")

    rows = evaluate.score_all([task], {"t1": make_trace()}, tmp_path, judge_fn=boom)
    assert rows[0]["infra"].startswith("judge:")


def test_manifest_ok_mismatch_unlisted(tmp_path):
    split = tmp_path / "dev"
    (split / "replay").mkdir(parents=True)
    (split / "tasks.jsonl").write_text("{}\n")
    (split / "replay" / "a.json").write_text("1")
    hashes = scorer.file_hashes(split)
    assert set(hashes) == {"tasks.jsonl", "replay/a.json"}
    manifest = tmp_path / "manifest.json"
    assert scorer.verify_manifest("dev", split, manifest)["status"] == "unlisted"
    manifest.write_text(json.dumps({"splits": {"dev": hashes}}))
    assert scorer.verify_manifest("dev", split, manifest)["status"] == "ok"
    assert scorer.verify_manifest("heldout", split, manifest)["status"] == "unlisted"
    (split / "replay" / "a.json").write_text("2")
    (split / "replay" / "b.json").write_text("3")
    r = scorer.verify_manifest("dev", split, manifest)
    assert r["status"] == "mismatch" and "changed replay/a.json" in r["problems"] and "extra replay/b.json" in r["problems"]
    (split / "tasks.jsonl").unlink()
    assert "missing tasks.jsonl" in scorer.verify_manifest("dev", split, manifest)["problems"]


def test_ledger_credits(tmp_path):
    p = tmp_path / "ledger.jsonl"
    assert scorer.ledger_credits(p) == 0
    p.write_text('{"kind":"tavily","key":"a","credits":1}\n{"kind":"wikipedia","key":"b","credits":0}\n\n{"kind":"tavily","key":"c","credits":1}\n')
    assert scorer.ledger_credits(p) == 2


def _news_trace(meta_line, title="Headline one"):
    t = make_trace(sources=0)
    turn = t["turns"][0]
    turn["source"] = "NEWS"
    turn["sources"] = [{"title": title, "url": "https://x/1", "content": "c1", "provider": "NEWS", "published": "2026-12-13T07:13:26Z"}]
    turn["passes"] = [{"kind": "pass", "input": f"SYSTEM: ...\nNews items retrieved on 2026-12-13\n[1] Headline: {meta_line}\nExcerpt: c1", "output": "o", "millis": 1, "tool_calls": []}]
    return t


def test_build_evidence_adds_the_publisher_and_age_the_model_saw():
    task = make_task()
    assert scorer.build_evidence(task, _news_trace("Headline one (BBC News, 3 h ago)")) == "[1] Headline one (https://x/1) (BBC News, 3 h ago): c1"
    assert scorer.build_evidence(task, _news_trace("Headline one (DW, just now)")).endswith("(DW, just now): c1")


def test_build_evidence_line_without_details_is_unchanged():
    task = make_task()
    assert scorer.build_evidence(task, _news_trace("Headline one")) == "[1] Headline one (https://x/1): c1"
    # a title that itself ends in parentheses is not mistaken for details
    assert scorer.build_evidence(task, _news_trace("Headline one (video)", "Headline one (video)")) == "[1] Headline one (video) (https://x/1): c1"
    plain = make_trace()  # no pass input with a headline line, as for WEB/WIKIPEDIA/attachment sources
    assert scorer.build_evidence(task, plain) == "[1] t (u): c"
